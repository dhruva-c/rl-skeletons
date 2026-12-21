"""Per-episode metrics (spec §12) for training logs.

`EpisodeMetrics` wraps a SkeletonArenaEnv and, on the final step of each episode, adds
info["episode_metrics"]: outcome, return and each reward term, arrows fired/hit, damage dealt/taken,
length, mean engagement distance and the fraction of steps without a target.
`MetricsCallback` averages those over each PPO rollout and writes them to TensorBoard.
"""
from __future__ import annotations

import re
from collections import defaultdict
from pathlib import Path

import gymnasium as gym
import numpy as np
from stable_baselines3.common.callbacks import BaseCallback


class EpisodeMetrics(gym.Wrapper):
    def reset(self, **kwargs):
        self._terms: dict[str, float] = defaultdict(float)
        self._events: dict[str, float] = defaultdict(float)
        self._distances: list[float] = []
        self._no_target = 0
        self._steps = 0
        obs, info = self.env.reset(**kwargs)
        self._opponent_level = info.get("opponent", {}).get("level")
        return obs, info

    def step(self, action):
        obs, reward, terminated, truncated, info = self.env.step(action)
        self._steps += 1
        for k, v in info.get("reward_terms", {}).items():
            self._terms[k] += v
        for k, v in info.get("events", {}).items():
            if isinstance(v, (int, float)):
                self._events[k] += v
        if "distance" in info:
            self._distances.append(info["distance"])
        if not info.get("has_target", True):
            self._no_target += 1
        if terminated or truncated:
            e = self._events
            win, loss = e["kill"] > 0, e["death"] > 0
            info["episode_metrics"] = {
                "outcome": "win" if win else "loss" if loss else "timeout",
                "return": float(sum(self._terms.values())),
                "terms": dict(self._terms),
                "arrows_fired": e["arrows_fired"], "arrows_hit": e["arrows_hit"], "arrows_blocked": e["arrows_blocked"],
                "damage_dealt": e["damage_dealt"], "damage_taken": e["damage_taken"],
                "ticks": info.get("episode_ticks", 0), "steps": self._steps,
                "distance": float(np.mean(self._distances)) if self._distances else None,
                "no_target": self._no_target,
                "opponent_level": self._opponent_level,
            }
        return obs, reward, terminated, truncated, info


class MetricsCallback(BaseCallback):
    """Logs §12 metrics per rollout; `recent` keeps the last episodes for the curriculum callback."""

    def __init__(self, window: int = 200):
        super().__init__()
        self.window = window
        self.recent: list[dict] = []
        self._rollout: list[dict] = []

    def _on_step(self) -> bool:
        for info in self.locals["infos"]:
            m = info.get("episode_metrics")
            if m is not None:
                self._rollout.append(m)
                self.recent.append(m)
        del self.recent[:-self.window]
        return True

    def _on_rollout_end(self) -> None:
        eps = self._rollout
        self._rollout = []
        if not eps:
            return
        n = len(eps)
        rec = self.logger.record
        rec("episode/count", n)
        rec("episode/return", np.mean([e["return"] for e in eps]))
        for term in eps[0]["terms"]:
            rec(f"reward/{term}", np.mean([e["terms"][term] for e in eps]))
        wins = [e for e in eps if e["outcome"] == "win"]
        rec("metrics/win_rate", len(wins) / n)
        rec("metrics/loss_rate", sum(e["outcome"] == "loss" for e in eps) / n)
        rec("metrics/timeout_rate", sum(e["outcome"] == "timeout" for e in eps) / n)
        fired = sum(e["arrows_fired"] for e in eps)
        if fired:
            rec("metrics/hit_rate", sum(e["arrows_hit"] for e in eps) / fired)
            rec("metrics/blocked_rate", sum(e["arrows_blocked"] for e in eps) / fired)
        rec("metrics/arrows_per_episode", fired / n)
        dealt, taken = sum(e["damage_dealt"] for e in eps), sum(e["damage_taken"] for e in eps)
        rec("metrics/damage_dealt", dealt / n)
        rec("metrics/damage_taken", taken / n)
        rec("metrics/damage_ratio", dealt / max(taken, 1.0))
        if wins:
            rec("metrics/time_to_kill_s", np.mean([e["ticks"] for e in wins]) / 20.0)
        dists = [e["distance"] for e in eps if e["distance"] is not None]
        if dists:
            rec("metrics/engagement_distance", np.mean(dists))
        steps = sum(e["steps"] for e in eps)
        rec("metrics/no_target_fraction", sum(e["no_target"] for e in eps) / max(1, steps))
        rec("episode/length_s", np.mean([e["ticks"] for e in eps]) / 20.0)


def summarize(eps: list[dict]) -> dict:
    """Win rate and hit rate over a list of episode_metrics."""
    if not eps:
        return {"episodes": 0, "win_rate": 0.0, "hit_rate": 0.0}
    fired = sum(e["arrows_fired"] for e in eps)
    return {"episodes": len(eps),
            "win_rate": sum(e["outcome"] == "win" for e in eps) / len(eps),
            "hit_rate": sum(e["arrows_hit"] for e in eps) / fired if fired else 0.0}


def vecnormalize_path(model_path: str | Path) -> Path:
    """The VecNormalize stats saved with a model: runs/<name>/model.zip -> vecnormalize.pkl,
    SB3 checkpoints model_<N>_steps.zip -> model_vecnormalize_<N>_steps.pkl,
    curriculum checkpoints <tag>.zip -> <tag>_vecnormalize.pkl."""
    p = Path(model_path)
    if p.name == "model.zip":
        return p.with_name("vecnormalize.pkl")
    m = re.fullmatch(r"(.+)_(\d+)_steps", p.stem)
    if m:
        return p.with_name(f"{m.group(1)}_vecnormalize_{m.group(2)}_steps.pkl")
    return p.with_name(p.stem + "_vecnormalize.pkl")
