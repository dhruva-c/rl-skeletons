"""Milestone 3 check: random policy end to end over N servers (spec §14 M3).

Runs a uniform-random policy through SB3's SubprocVecEnv (one env per server, as training will),
until --episodes episodes have finished or --seconds have passed, then prints decision steps/s and
episode statistics. Any bridge timeout or disconnect is a hang and aborts the run with an error.

Usage: python random_rollout.py --servers 4 --episodes 1000
"""
from __future__ import annotations

import argparse
import functools
import json
import time

import numpy as np
from stable_baselines3.common.vec_env import SubprocVecEnv

from env import SkeletonArenaEnv
from servers import bridge_ports

SEED_STRIDE = 1_000_000  # server i uses episode seeds i * stride + 0, 1, 2, ...


def make_env(port: int, base_seed: int, level: int) -> SkeletonArenaEnv:
    return SkeletonArenaEnv(port, curriculum_level=level, base_seed=base_seed)


def main() -> None:
    p = argparse.ArgumentParser()
    p.add_argument("--servers", type=int, default=1)
    p.add_argument("--episodes", type=int, default=1000)
    p.add_argument("--seconds", type=float, default=float("inf"), help="stop after this long even if episodes remain")
    p.add_argument("--warmup-steps", type=int, default=200, help="vector steps excluded from the steps/s figure")
    p.add_argument("--curriculum", type=int, default=1)
    p.add_argument("--seed", type=int, default=0)
    p.add_argument("--json", help="also write the summary to this file")
    a = p.parse_args()

    ports = bridge_ports(a.servers)
    fns = [functools.partial(make_env, port, a.seed + i * SEED_STRIDE, a.curriculum) for i, port in enumerate(ports)]
    vec = SubprocVecEnv(fns)
    rng = np.random.default_rng(a.seed)
    n = a.servers
    vec.reset()

    ep_len = np.zeros(n, dtype=int)
    ep_ret = np.zeros(n)
    totals = {"episodes": 0, "terminated_kill": 0, "terminated_death": 0, "truncated": 0, "arrows_fired": 0,
              "arrows_hit": 0, "arrows_missed": 0, "arrows_blocked": 0, "damage_dealt": 0.0, "damage_taken": 0.0,
              "steps_without_target": 0}
    lengths, returns = [], []
    steps = 0
    t0 = time.perf_counter()
    t_measure, steps_measure = None, 0
    while totals["episodes"] < a.episodes and time.perf_counter() - t0 < a.seconds:
        actions = rng.integers(0, [5, 2, 6], size=(n, 3))
        _, rewards, dones, infos = vec.step(actions)
        steps += n
        if t_measure is None and steps >= a.warmup_steps * n:
            t_measure, steps_measure = time.perf_counter(), steps
        ep_len += 1
        ep_ret += rewards
        for i, info in enumerate(infos):
            if not info.get("has_target", True):
                totals["steps_without_target"] += 1
            for k in ("arrows_fired", "arrows_hit", "arrows_missed", "arrows_blocked", "damage_dealt", "damage_taken"):
                totals[k] += info["events"][k]
            if dones[i]:
                totals["episodes"] += 1
                if info["events"]["kill"]:
                    totals["terminated_kill"] += 1
                elif info["events"]["death"]:
                    totals["terminated_death"] += 1
                else:
                    totals["truncated"] += 1
                lengths.append(int(ep_len[i]))
                returns.append(float(ep_ret[i]))
                ep_len[i], ep_ret[i] = 0, 0.0
                if totals["episodes"] % 100 == 0:
                    print(f"  {totals['episodes']} episodes, {steps} steps, {time.perf_counter() - t0:.0f}s", flush=True)
    elapsed = time.perf_counter() - t0
    vec.close()

    rate = (steps - steps_measure) / (time.perf_counter() - t_measure) if t_measure else steps / elapsed
    summary = {
        "servers": n, "curriculum_level": a.curriculum, "decision_steps": steps, "seconds": round(elapsed, 1),
        "decision_steps_per_s": round(rate, 1), "game_ticks_per_s": round(rate * 4, 1),
        "mean_episode_steps": round(float(np.mean(lengths)), 1) if lengths else None,
        "mean_return": round(float(np.mean(returns)), 3) if returns else None,
        "hit_rate": round(totals["arrows_hit"] / max(1, totals["arrows_fired"]), 3),
        "fraction_steps_without_target": round(totals["steps_without_target"] / max(1, steps), 3),
        **totals,
    }
    print(json.dumps(summary, indent=2))
    if a.json:
        with open(a.json, "w") as f:
            json.dump(summary, f, indent=2)


if __name__ == "__main__":
    main()
