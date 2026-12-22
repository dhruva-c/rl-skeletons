"""PPO training over N training servers (spec §11).

    server/launch.sh 4
    .venv/bin/python train.py --servers 4 --curriculum 1 --total-timesteps 3000000 --run-name l1

Everything goes to runs/<run-name>/: TensorBoard logs (tb/), checkpoints with their VecNormalize
stats (checkpoints/), the final model (model.zip + vecnormalize.pkl) and the run config (config.json).

Continue a run, or start the next curriculum level from a trained one:
    .venv/bin/python train.py --load runs/l1/model.zip --curriculum 2 --run-name l2 ...
(--load also loads the VecNormalize stats saved next to the model.)

Automatic curriculum (--auto-curriculum): move up a level when the win rate over the last
--curriculum-window episodes reaches --promote-win-rate, or when neither win rate nor hit rate has
improved by --plateau-delta for --plateau-patience rollouts (spec §14: "move up when win rate or hit
rate plateaus"), after at least --min-level-steps steps at the level.
"""
from __future__ import annotations

import argparse
import functools
import json
import subprocess
import time
from pathlib import Path

import torch
from stable_baselines3 import PPO
from stable_baselines3.common.callbacks import BaseCallback, CallbackList, CheckpointCallback
from stable_baselines3.common.utils import set_random_seed
from stable_baselines3.common.vec_env import SubprocVecEnv, VecMonitor, VecNormalize

from env import SkeletonArenaEnv
from metrics import EpisodeMetrics, MetricsCallback, summarize, vecnormalize_path
from rewards import RewardWeights
from servers import bridge_ports

ROOT = Path(__file__).resolve().parent.parent
# Training episode seeds: server i uses TRAIN_SEED_BASE + i * SEED_STRIDE + k. Evaluation seeds
# (evaluate.py) are 1,100,000-1,599,999, so training never sees an evaluation episode.
TRAIN_SEED_BASE = 10_000_000
SEED_STRIDE = 10_000_000


def make_env(port: int, base_seed: int, level: int, weights: RewardWeights, difficulty: str | None,
             cover_prob: float | None = None):
    return EpisodeMetrics(SkeletonArenaEnv(port, curriculum_level=level, base_seed=base_seed, reward_weights=weights,
                                           difficulty=difficulty, cover_prob=cover_prob))


class CurriculumCallback(BaseCallback):
    def __init__(self, metrics: MetricsCallback, level: int, args, save_dir: Path, vecnorm: VecNormalize):
        super().__init__()
        self.metrics, self.level, self.a, self.save_dir, self.vecnorm = metrics, level, args, save_dir, vecnorm
        self._reset_level_state()

    def _reset_level_state(self) -> None:
        self.level_start = None
        self.best_win = self.best_hit = -1.0
        self.stale = 0
        self.metrics.recent.clear()

    def _on_step(self) -> bool:
        return True

    def _on_rollout_end(self) -> None:
        self.logger.record("curriculum/level", self.level)
        if self.level_start is None:
            self.level_start = self.num_timesteps
        recent = self.metrics.recent
        if not self.a.auto_curriculum or self.level >= self.a.max_level or len(recent) < self.a.curriculum_window:
            return
        s = summarize(recent)
        improved = (s["win_rate"] > self.best_win + self.a.plateau_delta) or (s["hit_rate"] > self.best_hit + self.a.plateau_delta)
        self.best_win, self.best_hit = max(self.best_win, s["win_rate"]), max(self.best_hit, s["hit_rate"])
        self.stale = 0 if improved else self.stale + 1
        self.logger.record("curriculum/plateau_rollouts", self.stale)
        if self.num_timesteps - self.level_start < self.a.min_level_steps:
            return
        reason = ("win rate" if s["win_rate"] >= self.a.promote_win_rate
                  else "plateau" if self.stale >= self.a.plateau_patience else None)
        if reason is None:
            return
        tag = f"level{self.level}_done_{self.num_timesteps}"
        self.model.save(self.save_dir / "checkpoints" / f"{tag}.zip")
        self.vecnorm.save(str(self.save_dir / "checkpoints" / f"{tag}_vecnormalize.pkl"))
        print(f"[curriculum] level {self.level} -> {self.level + 1} at {self.num_timesteps} steps ({reason}: "
              f"win {s['win_rate']:.2f}, hit {s['hit_rate']:.2f} over {s['episodes']} episodes)", flush=True)
        self.level += 1
        self.training_env.env_method("set_curriculum_level", self.level)
        self._reset_level_state()


def git_commit() -> str:
    try:
        return subprocess.check_output(["git", "rev-parse", "--short", "HEAD"], cwd=ROOT, text=True).strip()
    except Exception:  # noqa: BLE001
        return "unknown"


def main() -> None:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--servers", type=int, default=4)
    p.add_argument("--curriculum", type=int, default=1, help="starting curriculum level (1-5)")
    p.add_argument("--total-timesteps", type=int, default=3_000_000)
    p.add_argument("--run-name", required=True)
    p.add_argument("--load", help="model .zip to continue from (its vecnormalize.pkl is loaded too)")
    p.add_argument("--seed", type=int, default=0, help="offsets the training episode seeds and torch")
    p.add_argument("--difficulty", choices=["normal", "hard"], help="default: the servers' config")
    p.add_argument("--cover-prob", type=float, help="chance of a cover arena per episode (M8); default: the servers' config (0)")
    # PPO (spec §11 defaults)
    p.add_argument("--n-steps", type=int, default=2048)
    p.add_argument("--batch-size", type=int, default=64)
    p.add_argument("--n-epochs", type=int, default=10)
    p.add_argument("--learning-rate", type=float, default=3e-4)
    p.add_argument("--gamma", type=float, default=0.99)
    p.add_argument("--gae-lambda", type=float, default=0.95)
    p.add_argument("--clip-range", type=float, default=0.2)
    p.add_argument("--ent-coef", type=float, default=0.01)
    p.add_argument("--net-arch", default="64,64", help="hidden sizes for both actor and critic")
    p.add_argument("--norm-reward", action="store_true", help="also normalize rewards in VecNormalize")
    # rewards (spec §11 defaults)
    for name, default in RewardWeights().to_dict().items():
        p.add_argument(f"--reward-{name.replace('_', '-')}", type=float, default=default)
    # checkpoints and curriculum
    p.add_argument("--checkpoint-every", type=int, default=250_000, help="timesteps between checkpoints")
    p.add_argument("--auto-curriculum", action="store_true")
    p.add_argument("--max-level", type=int, default=4)
    p.add_argument("--curriculum-window", type=int, default=300, help="episodes")
    p.add_argument("--promote-win-rate", type=float, default=0.8)
    p.add_argument("--plateau-delta", type=float, default=0.02)
    p.add_argument("--plateau-patience", type=int, default=60, help="rollouts without improvement")
    p.add_argument("--min-level-steps", type=int, default=1_000_000)
    p.add_argument("--torch-threads", type=int, default=2, help="keep CPU free for the servers")
    a = p.parse_args()

    torch.set_num_threads(a.torch_threads)
    # Seed torch/numpy only. Passing seed= to PPO would also reseed the envs (base seed i on server i),
    # making episode seeds overlap across servers; episode seeds come from TRAIN_SEED_BASE instead.
    set_random_seed(a.seed)
    weights = RewardWeights(**{k: getattr(a, f"reward_{k}") for k in RewardWeights().to_dict()})
    run_dir = ROOT / "runs" / a.run_name
    (run_dir / "checkpoints").mkdir(parents=True, exist_ok=True)

    env_fns = [functools.partial(make_env, port, TRAIN_SEED_BASE + a.seed + i * SEED_STRIDE, a.curriculum, weights, a.difficulty, a.cover_prob)
               for i, port in enumerate(bridge_ports(a.servers))]
    venv = VecMonitor(SubprocVecEnv(env_fns, start_method="spawn"))

    if a.load:
        load = Path(a.load)
        norm_path = vecnormalize_path(load)
        venv = VecNormalize.load(str(norm_path), venv)
        venv.training = True
        venv.norm_reward = a.norm_reward
        model = PPO.load(str(load), env=venv, device="cpu", tensorboard_log=str(run_dir / "tb"),
                         custom_objects={"learning_rate": a.learning_rate, "clip_range": a.clip_range,
                                         "ent_coef": a.ent_coef, "n_epochs": a.n_epochs, "batch_size": a.batch_size})
    else:
        venv = VecNormalize(venv, norm_obs=True, norm_reward=a.norm_reward, gamma=a.gamma)
        sizes = [int(x) for x in a.net_arch.split(",")]
        model = PPO("MlpPolicy", venv, device="cpu", verbose=1, tensorboard_log=str(run_dir / "tb"),
                    n_steps=a.n_steps, batch_size=a.batch_size, n_epochs=a.n_epochs, learning_rate=a.learning_rate,
                    gamma=a.gamma, gae_lambda=a.gae_lambda, clip_range=a.clip_range, ent_coef=a.ent_coef,
                    policy_kwargs=dict(net_arch=dict(pi=sizes, vf=sizes), activation_fn=torch.nn.Tanh))

    config = {"args": vars(a), "reward_weights": weights.to_dict(), "git_commit": git_commit(),
              "started": time.strftime("%Y-%m-%d %H:%M:%S"), "train_seed_base": TRAIN_SEED_BASE, "seed_stride": SEED_STRIDE}
    (run_dir / "config.json").write_text(json.dumps(config, indent=1))

    metrics = MetricsCallback(window=a.curriculum_window)
    checkpoints = CheckpointCallback(save_freq=max(1, a.checkpoint_every // a.servers), save_path=str(run_dir / "checkpoints"),
                                     name_prefix="model", save_vecnormalize=True)
    curriculum = CurriculumCallback(metrics, a.curriculum, a, run_dir, venv)
    start = time.time()
    try:
        model.learn(total_timesteps=a.total_timesteps, callback=CallbackList([metrics, checkpoints, curriculum]),
                    tb_log_name="ppo", reset_num_timesteps=not a.load, progress_bar=False)
    finally:
        model.save(run_dir / "model.zip")
        venv.save(str(run_dir / "vecnormalize.pkl"))
        config["finished"] = time.strftime("%Y-%m-%d %H:%M:%S")
        config["seconds"] = round(time.time() - start, 1)
        config["timesteps"] = model.num_timesteps
        config["final_level"] = curriculum.level
        (run_dir / "config.json").write_text(json.dumps(config, indent=1))
        venv.close()
        print(f"saved {run_dir}/model.zip after {model.num_timesteps} steps in {config['seconds']} s", flush=True)


if __name__ == "__main__":
    main()
