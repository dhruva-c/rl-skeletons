"""Milestone 4 check: each opponent curriculum level behaves as specified (spec §8, §14).

Runs episodes at every curriculum level with a fixed skeleton policy (hold still, release when drawn,
no lead) and checks the opponent controller's per-episode statistics (`opponent_stats` in the final
step's info). Servers must be running: server/launch.sh 4

    .venv/bin/python opponent_check.py --servers 4 --episodes 16
"""
from __future__ import annotations

import argparse
import json
import queue
import threading
from collections import defaultdict
from pathlib import Path

from env import SkeletonArenaEnv
from servers import bridge_ports

POLICY = [4, 1, 0]  # hold, release when drawn, lead 0 s: makes the skeleton draw (shield trigger) but never move
ROOT = Path(__file__).resolve().parent.parent


def run_episode(env: SkeletonArenaEnv, level: int, seed: int) -> dict:
    obs, info = env.reset(seed=seed, options={"curriculum_level": level})
    done = False
    steps = 0
    while not done:
        obs, reward, term, trunc, info = env.step(POLICY)
        steps += 1
        done = term or trunc
    stats = dict(info["opponent_stats"])
    stats.update(requested_level=level, seed=seed, killed_skeleton=bool(info["events"]["death"]), steps=steps)
    return stats


def worker(port: int, jobs: queue.Queue, out: list, lock: threading.Lock) -> None:
    env = SkeletonArenaEnv(port)
    while True:
        try:
            level, seed = jobs.get_nowait()
        except queue.Empty:
            return
        s = run_episode(env, level, seed)
        with lock:
            out.append(s)


def ratio(observed: float, expected: float) -> float:
    return observed / expected if expected > 0 else float("nan")


def main() -> None:
    p = argparse.ArgumentParser()
    p.add_argument("--servers", type=int, default=4)
    p.add_argument("--episodes", type=int, default=16, help="episodes per level")
    p.add_argument("--seed", type=int, default=5000)
    a = p.parse_args()

    jobs: queue.Queue = queue.Queue()
    for level in range(1, 6):
        for k in range(a.episodes):
            jobs.put((level, a.seed + 1000 * level + k))
    results: list[dict] = []
    lock = threading.Lock()
    threads = [threading.Thread(target=worker, args=(port, jobs, results, lock)) for port in bridge_ports(a.servers)]
    for t in threads:
        t.start()
    for t in threads:
        t.join()

    by_level: dict[int, list[dict]] = defaultdict(list)
    for r in results:
        by_level[r["requested_level"]].append(r)

    checks: list[tuple[str, bool, str]] = []

    def check(name: str, ok: bool, detail: str) -> None:
        checks.append((name, ok, detail))
        print(f"[{'PASS' if ok else 'FAIL'}] {name} - {detail}")

    def tot(rs: list[dict], key: str) -> float:
        return sum(r[key] for r in rs)

    summary = {}
    for level in range(1, 6):
        rs = by_level[level]
        summary[level] = {k: round(tot(rs, k) / len(rs), 2) for k in
                          ("ticks", "walked", "chase_ticks", "attack_ticks", "sprint_ticks", "strafe_ticks",
                           "strafe_switches", "jumps", "swings", "skeleton_draws", "shield_raises", "shield_ticks")}
        summary[level]["skeleton_killed"] = sum(r["killed_skeleton"] for r in rs)
        summary[level]["episodes"] = len(rs)
        print(f"level {level}: {json.dumps(summary[level])}")

    # Level 1: stands still, no shield -> the controller presses nothing.
    l1 = by_level[1]
    pressed = tot(l1, "chase_ticks") + tot(l1, "attack_ticks") + tot(l1, "swings") + tot(l1, "shield_raises") + tot(l1, "jumps")
    check("L1 stands still (no inputs)", pressed == 0, f"inputs {pressed}, mean walked {summary[1]['walked']} (arrow knockback only)")

    # Level 2: walks straight at the skeleton: forward, no strafe/jump/shield/sprint; reaches and hits it.
    l2 = by_level[2]
    bad = tot(l2, "strafe_ticks") + tot(l2, "jumps") + tot(l2, "shield_raises") + tot(l2, "sprint_ticks")
    check("L2 no strafe, jump, shield or sprint", bad == 0, f"strafe {tot(l2, 'strafe_ticks')}, jumps {tot(l2, 'jumps')}, "
          f"shield {tot(l2, 'shield_raises')}, sprint {tot(l2, 'sprint_ticks')}")
    check("L2 closes in and attacks", all(r["attack_ticks"] > 0 for r in l2) and tot(l2, "swings") > 0,
          f"episodes reaching melee {sum(r['attack_ticks'] > 0 for r in l2)}/{len(l2)}, swings {tot(l2, 'swings')}")

    # Levels 3 and 4: Markov strafing with per-tick switch probability p_switch.
    for level in (3, 4):
        rs = by_level[level]
        active = [r for r in rs if r["strafe_ticks"] > 0]
        expected = sum(r["p_switch"] * r["strafe_ticks"] for r in rs)
        observed = tot(rs, "strafe_switches")
        check(f"L{level} Markov strafing at rate p_switch", len(active) == len(rs) and 0.8 <= ratio(observed, expected) <= 1.2,
              f"switches {observed:.0f} vs expected {expected:.0f} (ratio {ratio(observed, expected):.2f})")
        sprinters = [r for r in rs if r["sprint"]]
        walkers = [r for r in rs if not r["sprint"]]
        check(f"L{level} sprints only when sprint=true", all(r["sprint_ticks"] > 0 for r in sprinters if r["chase_ticks"] > 0)
              and all(r["sprint_ticks"] == 0 for r in walkers),
              f"{len(sprinters)} sprinting, {len(walkers)} walking episodes")
    l3 = by_level[3]
    check("L3 no jump or shield", tot(l3, "jumps") + tot(l3, "shield_raises") == 0,
          f"jumps {tot(l3, 'jumps')}, shield {tot(l3, 'shield_raises')}")

    # Level 4: jumps at jump_rate (per chase tick on the ground), shield, reaction delay.
    l4 = by_level[4]
    exp_jumps = sum(r["jump_rate"] * r["chase_ticks"] for r in l4)
    check("L4 jumps", tot(l4, "jumps") > 0, f"jumps {tot(l4, 'jumps'):.0f} (upper bound jump_rate x chase ticks {exp_jumps:.0f}; "
          "airborne ticks can't jump)")
    check("L4 raises the shield", tot(l4, "shield_raises") > 0,
          f"raises {tot(l4, 'shield_raises'):.0f} over {tot(l4, 'skeleton_draws'):.0f} skeleton draws, "
          f"{tot(l4, 'shield_ticks'):.0f} shield ticks")
    latencies = [(lat, r["reaction_ticks"]) for r in l4 for lat in r["shield_latency"]]
    on_time = [lat == rt for lat, rt in latencies if lat >= 0]
    check("L4 shield goes up reaction_ticks after the draw starts", len(on_time) > 0 and all(on_time),
          f"{sum(on_time)}/{len(on_time)} raises exactly reaction_ticks after the draw started")

    # Level 5: a mix of 1-4.
    mix = sorted({r["level"] for r in by_level[5]})
    check("L5 mixes levels 1-4", mix == [1, 2, 3, 4], f"levels sampled {mix}")

    out = ROOT / "runs" / "m4" / "opponent_check.json"
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(json.dumps({"summary": summary, "episodes": results}, indent=1))
    print(f"\n{sum(ok for _, ok, _ in checks)}/{len(checks)} checks passed; details in {out}")


if __name__ == "__main__":
    main()
