"""Export a trained policy's actor for the mod's infer mode (spec §11).

    .venv/bin/python export_onnx.py --model ../runs/l5ft/model.zip [--install]

Writes two files next to the model, both computing the same function: raw observations [batch, 44]
(exactly what ObservationBuilder produces) -> saved VecNormalize statistics
(clip((obs - mean) / sqrt(var + eps), ±clip_obs)) -> actor MLP -> the three action heads' logits
(movement 5, fire 2, lead 6). The action is the argmax of each head, which is what SB3's
deterministic `predict` does. The value network is not exported.

  policy.json  what the mod runs (bundled by --install): normalization stats, each layer's weights,
               bias and activation, metadata and check vectors. The mod evaluates it in plain Java
               (ai/MlpModel), no native runtime; see docs/DECISIONS.md "M7 follow-up".
  policy.onnx  the same network as a standard ONNX model, for inspection (e.g. Netron) and as an
               independent check of the export. Not used by the mod.

Checks before writing (the export fails if any fails):
  1. ONNX logits, and the numpy re-implementation of policy.json (the same float32 math as the Java
     code), vs. PyTorch, within atol + rtol·|value|; log-probs vs. SB3's own distribution likewise,
  2. argmax of both vs. SB3's own `predict(VecNormalize.normalize_obs(obs), deterministic=True)` on
     raw observations, i.e. the full path evaluate.py uses.
Inputs: random observations in [-1, 1] (the observation space) and, if given, real observations
from an evaluation run (`--obs-csv`).

The metadata records the protocol version, observation size, action dims, obs_mode and the source
run, plus a few check inputs with their expected logits; the mod re-runs those at load time, so a
wrong or corrupted policy is caught before any skeleton uses it.
"""

from __future__ import annotations

import argparse
import json
import pickle
import shutil
import subprocess
import warnings
from pathlib import Path

import numpy as np
import onnx
import onnxruntime as ort
import torch
from stable_baselines3 import PPO

from metrics import vecnormalize_path
from protocol import ACTION_DIMS, OBS_DIM, PROTOCOL_VERSION

HEADS = ["movement", "fire", "lead"]
RESOURCES = Path(__file__).resolve().parent.parent / "mod/src/main/resources/rlskeletons"
INSTALL_PATH = RESOURCES / "policy.json"
POLICY_FORMAT = 1  # bump when policy.json's layout changes; MlpModel checks it


class Actor(torch.nn.Module):
    """Normalization + SB3 actor (mlp_extractor.policy_net + action_net), split into heads."""

    def __init__(self, policy, mean, var, eps, clip):
        super().__init__()
        self.pi = policy.mlp_extractor.policy_net
        self.action_net = policy.action_net
        self.register_buffer("mean", torch.as_tensor(mean, dtype=torch.float32))
        self.register_buffer("std", torch.as_tensor(np.sqrt(var + eps), dtype=torch.float32))
        self.clip = float(clip)

    def forward(self, obs):
        x = torch.clamp((obs - self.mean) / self.std, -self.clip, self.clip)
        logits = self.action_net(self.pi(x))
        return tuple(torch.split(logits, ACTION_DIMS, dim=1))


def mlp_layers(policy) -> list[dict]:
    """The actor as a list of dense layers; fails on anything MlpModel can't run."""
    acts = {torch.nn.Tanh: "tanh", torch.nn.ReLU: "relu"}
    layers: list[dict] = []
    for m in [*policy.mlp_extractor.policy_net, policy.action_net]:
        if isinstance(m, torch.nn.Linear):
            layers.append({"weight": m.weight.detach().numpy().astype(np.float32),  # [out, in]
                           "bias": m.bias.detach().numpy().astype(np.float32), "activation": "none"})
        elif type(m) in acts and layers and layers[-1]["activation"] == "none":
            layers[-1]["activation"] = acts[type(m)]
        else:
            raise SystemExit(f"unsupported actor layer for policy.json: {m}")
    return layers


def mlp_forward(obs, mean, std, clip, layers) -> np.ndarray:
    """policy.json evaluated in float32, the same math as MlpModel.java."""
    x = np.clip((obs - mean) / std, -clip, clip).astype(np.float32)
    for layer in layers:
        x = (x @ layer["weight"].T + layer["bias"]).astype(np.float32)
        if layer["activation"] == "tanh":
            x = np.tanh(x)
        elif layer["activation"] == "relu":
            x = np.maximum(x, 0)
    return x


def f32(a) -> list:
    """float32 values as the shortest decimals that read back to the same float32 (Java Float.parseFloat)."""
    return [float(str(v)) for v in np.asarray(a, dtype=np.float32).ravel()]


def git_commit() -> str:
    try:
        return subprocess.check_output(["git", "rev-parse", "--short", "HEAD"], text=True).strip()
    except Exception:
        return "unknown"


def main() -> None:
    p = argparse.ArgumentParser()
    p.add_argument("--model", required=True, help="SB3 model .zip (its VecNormalize stats are found next to it)")
    p.add_argument("--out", help="ONNX path (policy.json goes next to it); default: policy.onnx next to the model")
    p.add_argument("--obs-mode", default="vanilla", help="obs_mode the servers used in training")
    p.add_argument("--checks", type=int, default=20000, help="random observations for the checks")
    p.add_argument("--obs-csv", help="optional CSV of real observations (one per row, 44 columns) to check too")
    # float32 rounding grows with the logit size (|logits| reach ~50), hence a relative term too
    p.add_argument("--atol", type=float, default=1e-4, help="check passes if |ONNX - PyTorch| <= atol + rtol * |PyTorch|")
    p.add_argument("--rtol", type=float, default=1e-5)
    p.add_argument("--install", action="store_true", help=f"also copy to {INSTALL_PATH} (bundled in the mod jar)")
    a = p.parse_args()

    model_path = Path(a.model).resolve()
    out = Path(a.out) if a.out else model_path.with_name("policy.onnx")
    json_out = out.with_suffix(".json")
    model = PPO.load(str(model_path), device="cpu")
    with vecnormalize_path(model_path).open("rb") as f:
        vn = pickle.load(f)
    assert model.observation_space.shape == (OBS_DIM,), model.observation_space
    assert list(model.action_space.nvec) == ACTION_DIMS, model.action_space

    actor = Actor(model.policy, vn.obs_rms.mean, vn.obs_rms.var, vn.epsilon, vn.clip_obs).eval()
    with warnings.catch_warnings():
        warnings.simplefilter("ignore", DeprecationWarning)  # legacy exporter: enough for a plain MLP
        torch.onnx.export(actor, (torch.zeros(1, OBS_DIM),), str(out), dynamo=False, opset_version=17,
                          input_names=["obs"], output_names=HEADS,
                          dynamic_axes={"obs": {0: "batch"}, **{h: {0: "batch"} for h in HEADS}})

    # ---- checks
    rng = np.random.default_rng(0)
    obs = rng.uniform(-1, 1, size=(a.checks, OBS_DIM)).astype(np.float32)
    binary = rng.integers(0, 2, size=obs.shape).astype(np.float32)  # many features are 0/1 flags
    obs = np.concatenate([obs, binary, np.zeros((1, OBS_DIM), np.float32)])
    if a.obs_csv:
        real = np.loadtxt(a.obs_csv, delimiter=",", dtype=np.float32, ndmin=2)
        assert real.shape[1] == OBS_DIM, real.shape
        obs = np.concatenate([obs, real])

    layers = mlp_layers(model.policy)
    norm_mean = actor.mean.numpy()
    norm_std = actor.std.numpy()
    sess = ort.InferenceSession(str(out), providers=["CPUExecutionProvider"])
    candidates = {
        "onnx": sess.run(HEADS, {"obs": obs}),
        "mlp": list(np.split(mlp_forward(obs, norm_mean, norm_std, actor.clip, layers),
                             np.cumsum(ACTION_DIMS)[:-1], axis=1)),
    }
    with torch.no_grad():
        torch_heads = [t.numpy() for t in actor(torch.as_tensor(obs))]
    sb3_actions, _ = model.predict(vn.normalize_obs(obs), deterministic=True)
    # The SB3 policy's own distribution, to be sure the split heads are in SB3's order.
    with torch.no_grad():
        dist = model.policy.get_distribution(torch.as_tensor(vn.normalize_obs(obs), dtype=torch.float32))
        sb3_logp = [d.logits.numpy() for d in dist.distribution]
    results = {}
    for name, heads in candidates.items():
        max_diff = max(float(np.abs(o - t).max()) for o, t in zip(heads, torch_heads))
        close = all(np.allclose(o, t, rtol=a.rtol, atol=a.atol) for o, t in zip(heads, torch_heads))
        actions = np.stack([h.argmax(axis=1) for h in heads], axis=1)
        agree = float((actions == sb3_actions).all(axis=1).mean())
        logp = [torch.log_softmax(torch.as_tensor(o), 1).numpy() for o in heads]
        logp_diff = max(float(np.abs(o - s).max()) for o, s in zip(logp, sb3_logp))
        close = close and all(np.allclose(o, s, rtol=a.rtol, atol=a.atol) for o, s in zip(logp, sb3_logp))
        results[name] = {"max_logit_diff": max_diff, "max_logprob_diff_vs_sb3": logp_diff,
                         "argmax_agreement": agree, "passed": close and agree == 1.0}
        print(f"{name}: checked {len(obs)} observations: max logit diff vs PyTorch {max_diff:.2e}, "
              f"max log-prob diff vs SB3 {logp_diff:.2e}, argmax agreement with SB3 predict {agree:.6f}")
    ok = all(r["passed"] for r in results.values())

    # ---- metadata (incl. check vectors the mod re-runs at load time)
    idx = [0, 1, 2, a.checks, len(obs) - 1]
    checks = [{"obs": f32(obs[i]), **{h: f32(torch_heads[k][i]) for k, h in enumerate(HEADS)}} for i in idx]
    cfg = model_path.parent / "config.json"
    run_cfg = json.loads(cfg.read_text()) if cfg.exists() else {}
    meta = {
        "protocol_version": str(PROTOCOL_VERSION),
        "obs_dim": str(OBS_DIM),
        "action_dims": json.dumps(ACTION_DIMS),
        "heads": json.dumps(HEADS),
        "obs_mode": a.obs_mode,
        "source_model": str(model_path.relative_to(model_path.parents[2]) if len(model_path.parents) > 2 else model_path),
        "timesteps": str(model.num_timesteps),
        "train_git_commit": str(run_cfg.get("git_commit", "unknown")),
        "export_git_commit": git_commit(),
        "checks": json.dumps(checks),
    }
    m = onnx.load(str(out))
    del m.metadata_props[:]
    for k, v in meta.items():
        m.metadata_props.add(key=k, value=v)
    onnx.checker.check_model(m)
    onnx.save(m, str(out))
    report = {"observations": len(obs), **results, "atol": a.atol, "rtol": a.rtol, "passed": ok,
              **{k: v for k, v in meta.items() if k != "checks"}}
    check_path = out.with_name(out.stem + "_check.json")
    check_path.write_text(json.dumps(report, indent=2) + "\n")
    if not ok:
        json_out.unlink(missing_ok=True)
        raise SystemExit(f"export check FAILED (see {check_path})")
    print(f"wrote {out} ({out.stat().st_size} bytes)")

    policy_json = {
        "format": POLICY_FORMAT,
        "metadata": {k: v for k, v in meta.items() if k != "checks"},
        "normalization": {"mean": f32(norm_mean), "std": f32(norm_std), "clip": actor.clip},
        "layers": [{"in": int(l["weight"].shape[1]), "out": int(l["weight"].shape[0]), "activation": l["activation"],
                    "weight": f32(l["weight"]), "bias": f32(l["bias"])} for l in layers],  # weight row-major [out][in]
        "checks": checks,
    }
    json_out.write_text(json.dumps(policy_json, separators=(",", ":")) + "\n")
    print(f"wrote {json_out} ({json_out.stat().st_size} bytes)")
    if a.install:
        RESOURCES.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(json_out, INSTALL_PATH)
        print(f"installed {INSTALL_PATH}")


if __name__ == "__main__":
    main()
