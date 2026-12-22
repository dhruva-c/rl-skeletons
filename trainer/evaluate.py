"""Evaluate a skeleton policy on a fixed seed list (spec §11, §12).

Every policy is evaluated on the same episodes: for curriculum level L and episode k the seed is
seed_base + L * 100000 + k, on both difficulties. Writes to runs/eval/<name>/:
  episodes.csv   one row per episode
  shots.csv      lead and distance of every arrow fired
  summary.json   metrics per (difficulty, level), including the engagement-distance histogram
  summary.md     the same as a table
  engagement_distance.png, lead_vs_distance.png

Trained policy (servers in train mode, e.g. server/launch.sh 4):
    .venv/bin/python evaluate.py --policy ppo --model ../runs/<run>/model.zip --servers 4 --name <run>

Deployed policy network (servers in infer mode with the arena on; the mod jar's bundled policy.json):
    MOD_CONFIG=$PWD/server/infer_eval_mod_config.json server/launch.sh 4
    cd trainer && .venv/bin/python evaluate.py --policy infer --servers 4 --name <run>_infer

Vanilla baseline (servers launched in vanilla mode):
    MOD_CONFIG=$PWD/server/vanilla_mod_config.json server/launch.sh 4
    cd trainer && .venv/bin/python evaluate.py --policy vanilla --servers 4 --name vanilla
"""
from __future__ import annotations

import argparse
import csv
import json
import queue
import threading
import time
from collections import defaultdict
from pathlib import Path

import numpy as np

from env import SkeletonArenaEnv
from servers import bridge_ports

ROOT = Path(__file__).resolve().parent.parent
HOLD = [4, 0, 0]
DIST_BINS = np.arange(0, 34, 2)  # engagement distance histogram, blocks
EPISODE_FIELDS = ["policy", "difficulty", "level", "seed", "opponent_level", "armor", "outcome", "ticks",
                  "arrows_fired", "arrows_hit", "arrows_missed", "arrows_blocked", "damage_dealt", "damage_taken",
                  "time_to_kill_s", "mean_distance", "steps_without_target",
                  # M8: cover arena and line-of-sight behaviour (los_* from the arena's per-tick counts)
                  "cover", "los_fraction", "los_losses", "regain_ticks_mean", "reload_ticks", "hidden_reload_ticks",
                  "opponent_path_ticks"]


class VanillaPolicy:
    """Servers in vanilla mode ignore actions; the skeleton keeps its vanilla AI."""
    name = "vanilla"
    expected_mode = "vanilla"

    def act(self, obs: np.ndarray) -> list[int]:
        return HOLD


class InferPolicy:
    """Servers in infer mode with infer_arena: the mod's policy network drives the skeleton (no Python
    policy); the actions sent here are ignored. Measures the deployed policy itself."""
    name = "infer"
    expected_mode = "infer"

    def act(self, obs: np.ndarray) -> list[int]:
        return HOLD


class PPOPolicy:
    """A trained SB3 model; servers run in train mode and the actions come from here (deterministic).

    One model is shared by the per-server threads. Calls are serialized and torch runs single-threaded:
    concurrent multi-threaded inference changed the floating-point summation order between runs, which
    flipped near-tied actions, so the same seed could give a different episode."""
    expected_mode = "train"

    def __init__(self, model_path: str, name: str | None = None):
        import pickle

        import torch
        from stable_baselines3 import PPO

        from metrics import vecnormalize_path
        path = Path(model_path)
        norm = vecnormalize_path(path)
        self.model = PPO.load(str(path), device="cpu")
        with norm.open("rb") as f:
            vn = pickle.load(f)
        self.mean, self.var = vn.obs_rms.mean, vn.obs_rms.var
        self.clip, self.eps = vn.clip_obs, vn.epsilon
        self.name = name or path.parent.name
        torch.set_num_threads(1)
        self.lock = threading.Lock()

    def act(self, obs: np.ndarray) -> list[int]:
        x = np.clip((obs - self.mean) / np.sqrt(self.var + self.eps), -self.clip, self.clip)
        with self.lock:
            action, _ = self.model.predict(x.astype(np.float32), deterministic=True)
        return [int(v) for v in action]


def run_episode(env: SkeletonArenaEnv, policy, difficulty: str, level: int, seed: int,
                cover_prob: float = 0.0) -> tuple[dict, list[dict], list[float]]:
    obs, info = env.reset(seed=seed, options={"curriculum_level": level, "difficulty": difficulty, "cover_prob": cover_prob})
    if info.get("mode") != policy.expected_mode:
        raise RuntimeError(f"server on port {env.port} is in mode {info.get('mode')!r}, policy {policy.name} needs "
                           f"{policy.expected_mode!r} (relaunch with the right MOD_CONFIG)")
    if info.get("difficulty") != difficulty:
        raise RuntimeError(f"server reports difficulty {info.get('difficulty')}, asked for {difficulty}")
    totals: dict[str, float] = defaultdict(float)
    shots: list[dict] = []
    distances: list[float] = []
    no_target = 0
    done = False
    while not done:
        obs, reward, terminated, truncated, step_info = env.step(policy.act(obs))
        done = terminated or truncated
        for k, v in step_info["events"].items():
            if isinstance(v, (int, float)):
                totals[k] += v
        shots += step_info.get("shots", [])
        if "distance" in step_info:
            distances.append(step_info["distance"])
        if not step_info.get("has_target", True):
            no_target += 1
    win, loss = totals["kill"] > 0, totals["death"] > 0
    ticks = step_info["episode_ticks"]
    los = step_info.get("los_stats", {})
    lived = max(1, ticks - (1 if win or loss else 0))  # the arena counts every tick but a terminal one
    row = {
        "policy": policy.name, "difficulty": difficulty, "level": level, "seed": seed,
        "opponent_level": info["opponent"]["level"], "armor": info.get("armor"),
        "outcome": "win" if win else "loss" if loss else "timeout", "ticks": ticks,
        "arrows_fired": int(totals["arrows_fired"]), "arrows_hit": int(totals["arrows_hit"]),
        "arrows_missed": int(totals["arrows_missed"]), "arrows_blocked": int(totals["arrows_blocked"]),
        "damage_dealt": round(totals["damage_dealt"], 2), "damage_taken": round(totals["damage_taken"], 2),
        "time_to_kill_s": round(ticks / 20.0, 2) if win else "",
        "mean_distance": round(float(np.mean(distances)), 2) if distances else "",
        "steps_without_target": no_target,
        "cover": int(bool(info.get("cover"))),
        "los_fraction": round(los.get("los_ticks", 0) / lived, 4),
        "los_losses": los.get("los_losses", 0),
        "regain_ticks_mean": round(los["regain_ticks"] / los["regains"], 2) if los.get("regains") else "",
        "reload_ticks": los.get("reload_ticks", 0),
        "hidden_reload_ticks": los.get("hidden_reload_ticks", 0),
        "opponent_path_ticks": step_info.get("opponent_stats", {}).get("path_ticks", 0),
    }
    shot_rows = [{"difficulty": difficulty, "level": level, "seed": seed, **s} for s in shots]
    return row, shot_rows, distances


def summarize(rows: list[dict], dist: dict) -> dict:
    groups: dict[tuple[str, int], list[dict]] = defaultdict(list)
    for r in rows:
        groups[(r["difficulty"], r["level"])].append(r)
    out = {}
    for (difficulty, level), rs in sorted(groups.items()):
        n = len(rs)
        fired = sum(r["arrows_fired"] for r in rs)
        wins = [r for r in rs if r["outcome"] == "win"]
        hist, _ = np.histogram(dist[(difficulty, level)], bins=DIST_BINS)
        out[f"{difficulty}/L{level}"] = {
            "difficulty": difficulty, "level": level, "episodes": n,
            "win_rate": round(len(wins) / n, 3),
            "loss_rate": round(sum(r["outcome"] == "loss" for r in rs) / n, 3),
            "timeout_rate": round(sum(r["outcome"] == "timeout" for r in rs) / n, 3),
            "hit_rate": round(sum(r["arrows_hit"] for r in rs) / fired, 3) if fired else None,
            "arrows_per_episode": round(fired / n, 2),
            "blocked_rate": round(sum(r["arrows_blocked"] for r in rs) / fired, 3) if fired else None,
            "damage_dealt": round(sum(r["damage_dealt"] for r in rs) / n, 2),
            "damage_taken": round(sum(r["damage_taken"] for r in rs) / n, 2),
            "time_to_kill_s": round(float(np.mean([r["time_to_kill_s"] for r in wins])), 2) if wins else None,
            "engagement_distance": round(float(np.mean(dist[(difficulty, level)])), 2) if dist[(difficulty, level)] else None,
            "distance_hist": {"bins": DIST_BINS.tolist(), "counts": hist.tolist()},
            "fraction_steps_without_target": round(sum(r["steps_without_target"] for r in rs) /
                                                   max(1, len(dist[(difficulty, level)])), 3),
            "cover_rate": round(sum(r["cover"] for r in rs) / n, 3),
            "los_fraction": round(float(np.mean([r["los_fraction"] for r in rs])), 3),
            "los_losses": round(float(np.mean([r["los_losses"] for r in rs])), 2),
            "regain_s": round(float(np.mean(regains)) / 20.0, 2) if (regains := [r["regain_ticks_mean"] for r in rs if r["regain_ticks_mean"] != ""]) else None,
            "hidden_reload_fraction": round(sum(r["hidden_reload_ticks"] for r in rs) / reload, 3)
                                      if (reload := sum(r["reload_ticks"] for r in rs)) else None,
        }
    return out


def write_markdown(summary: dict, path: Path, title: str) -> None:
    cols = ["episodes", "win_rate", "loss_rate", "timeout_rate", "hit_rate", "arrows_per_episode", "blocked_rate",
            "damage_dealt", "damage_taken", "time_to_kill_s", "engagement_distance",
            "cover_rate", "los_fraction", "los_losses", "regain_s", "hidden_reload_fraction"]
    lines = [f"# {title}", "", "| difficulty | level | " + " | ".join(cols) + " |", "|---|---|" + "---|" * len(cols)]
    for s in summary.values():
        lines.append(f"| {s['difficulty']} | {s['level']} | " + " | ".join("" if s[c] is None else str(s[c]) for c in cols) + " |")
    path.write_text("\n".join(lines) + "\n")


def plot(summary: dict, shots: list[dict], out: Path, title: str) -> None:
    import matplotlib
    matplotlib.use("Agg")
    import matplotlib.pyplot as plt

    difficulties = sorted({s["difficulty"] for s in summary.values()})
    levels = sorted({s["level"] for s in summary.values()})
    fig, axes = plt.subplots(len(difficulties), len(levels), figsize=(3 * len(levels), 2.6 * len(difficulties)),
                             sharex=True, squeeze=False)
    for i, d in enumerate(difficulties):
        for j, lv in enumerate(levels):
            ax = axes[i][j]
            s = summary.get(f"{d}/L{lv}")
            if s:
                counts = np.asarray(s["distance_hist"]["counts"], dtype=float)
                ax.bar(DIST_BINS[:-1], counts / max(1.0, counts.sum()), width=np.diff(DIST_BINS), align="edge",
                       color="#4C72B0")
            ax.set_title(f"{d}, level {lv}", fontsize=9)
            if i == len(difficulties) - 1:
                ax.set_xlabel("distance (blocks)")
    fig.suptitle(f"{title}: engagement distance (fraction of decision steps)")
    fig.tight_layout()
    fig.savefig(out / "engagement_distance.png", dpi=120)
    plt.close(fig)

    fig, ax = plt.subplots(figsize=(6, 4))
    if shots:
        dist = np.array([s["distance"] for s in shots])
        lead = np.array([s["lead"] for s in shots])
        jitter = np.random.default_rng(0).uniform(-0.03, 0.03, len(lead))
        ax.scatter(dist, lead + jitter, s=4, alpha=0.2, color="#4C72B0")
    ax.set_xlabel("distance at release (blocks)")
    ax.set_ylabel("lead (s)")
    ax.set_title(f"{title}: lead vs. distance ({len(shots)} shots)")
    fig.tight_layout()
    fig.savefig(out / "lead_vs_distance.png", dpi=120)
    plt.close(fig)


def main() -> None:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--policy", choices=["vanilla", "ppo", "infer"], default="vanilla",
                   help="vanilla: servers in vanilla mode; ppo: servers in train mode, actions from --model; "
                        "infer: servers in infer mode (infer_arena), actions from the mod's policy network")
    p.add_argument("--model", help="for --policy ppo: runs/<name>/model.zip or a checkpoint .zip")
    p.add_argument("--servers", type=int, default=4)
    p.add_argument("--levels", default="1,2,3,4,5")
    p.add_argument("--difficulties", default="normal,hard")
    p.add_argument("--episodes", type=int, default=500, help="per level and difficulty")
    p.add_argument("--seed-base", type=int, default=1_000_000)
    p.add_argument("--name", help="output directory name under runs/eval (default: the policy name)")
    p.add_argument("--cover-prob", type=float, default=0.0,
                   help="chance of a cover arena per episode (M8); 1 = every episode, 0 = the flat arena")
    a = p.parse_args()

    if a.policy == "ppo":
        if not a.model:
            p.error("--policy ppo needs --model")
        policy = PPOPolicy(a.model)
    elif a.policy == "infer":
        policy = InferPolicy()
    else:
        policy = VanillaPolicy()
    name = a.name or policy.name
    out = ROOT / "runs" / "eval" / name
    out.mkdir(parents=True, exist_ok=True)
    levels = [int(x) for x in a.levels.split(",")]
    difficulties = a.difficulties.split(",")

    jobs: queue.Queue = queue.Queue()
    for d in difficulties:
        for lv in levels:
            for k in range(a.episodes):
                jobs.put((d, lv, a.seed_base + lv * 100_000 + k))
    total = jobs.qsize()
    rows: list[dict] = []
    shots: list[dict] = []
    dist: dict[tuple[str, int], list[float]] = defaultdict(list)
    errors: list[BaseException] = []
    lock = threading.Lock()
    start = time.time()

    def worker(port: int) -> None:
        env = SkeletonArenaEnv(port)
        try:
            while not errors:
                try:
                    d, lv, seed = jobs.get_nowait()
                except queue.Empty:
                    return
                row, shot_rows, distances = run_episode(env, policy, d, lv, seed, a.cover_prob)
                with lock:
                    rows.append(row)
                    shots.extend(shot_rows)
                    dist[(d, lv)].extend(distances)
                    if len(rows) % 250 == 0 or len(rows) == total:
                        print(f"{len(rows)}/{total} episodes, {time.time() - start:.0f} s", flush=True)
        except BaseException as e:  # noqa: BLE001 - surface worker failures in the main thread
            errors.append(e)
        finally:
            env.close()

    threads = [threading.Thread(target=worker, args=(port,)) for port in bridge_ports(a.servers)]
    for t in threads:
        t.start()
    for t in threads:
        t.join()
    if errors:
        raise errors[0]

    rows.sort(key=lambda r: (r["difficulty"], r["level"], r["seed"]))
    shots.sort(key=lambda s: (s["difficulty"], s["level"], s["seed"]))
    with (out / "episodes.csv").open("w", newline="") as f:
        w = csv.DictWriter(f, fieldnames=EPISODE_FIELDS)
        w.writeheader()
        w.writerows(rows)
    with (out / "shots.csv").open("w", newline="") as f:
        w = csv.DictWriter(f, fieldnames=["difficulty", "level", "seed", "lead", "distance"])
        w.writeheader()
        w.writerows(shots)
    summary = summarize(rows, dist)
    meta = {"policy": policy.name, "episodes_per_cell": a.episodes, "seed_base": a.seed_base, "cover_prob": a.cover_prob,
            "seconds": round(time.time() - start, 1), "servers": a.servers}
    (out / "summary.json").write_text(json.dumps({"meta": meta, "cells": summary}, indent=1))
    write_markdown(summary, out / "summary.md", f"Evaluation: {name}")
    plot(summary, shots, out, name)
    print((out / "summary.md").read_text())
    print(f"wrote {out} in {meta['seconds']} s")


if __name__ == "__main__":
    main()
