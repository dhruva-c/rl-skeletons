"""Milestone 1 check: measure how fast a running server ticks, under /tick rate and /tick sprint.

TPS is measured from outside the server: read the world's game time over RCON, wait,
read it again, divide by wall-clock time. The server's own sprint report is printed alongside.

Usage: python3 server/tps_check.py [--instance 0] [--seconds 10]
"""
import argparse
import re
import time
from pathlib import Path

from rcon import connect_when_ready

HERE = Path(__file__).resolve().parent


def load_env() -> dict[str, str]:
    env = {}
    for line in (HERE / "config.env").read_text().splitlines():
        line = line.strip()
        if line and not line.startswith("#") and "=" in line:
            k, v = line.split("=", 1)
            env[k] = v
    return env


def gametime(r) -> int:
    out = r.cmd("time query gametime")
    nums = re.findall(r"-?\d+", out)
    if not nums:
        raise RuntimeError(f"unexpected reply to 'time query gametime': {out!r}")
    return int(nums[-1])


def measure(r, seconds: float) -> float:
    t0, g0 = time.perf_counter(), gametime(r)
    time.sleep(seconds)
    t1, g1 = time.perf_counter(), gametime(r)
    return (g1 - g0) / (t1 - t0)


def main() -> None:
    p = argparse.ArgumentParser()
    p.add_argument("--instance", type=int, default=0)
    p.add_argument("--seconds", type=float, default=10.0)
    p.add_argument("--sprint-ticks", type=int, default=100_000)
    a = p.parse_args()
    env = load_env()
    port = int(env["RCON_PORT_BASE"]) + a.instance
    r = connect_when_ready(port, env["RCON_PASSWORD"])
    log = HERE / "instances" / str(a.instance) / "console.log"

    r.cmd("tick rate 20")
    print(f"baseline (tick rate 20):  {measure(r, a.seconds):8.1f} TPS")

    r.cmd("tick rate 10000")  # TickCommand.MAX_TICKRATE in 26.4
    print(f"tick rate 10000:          {measure(r, a.seconds):8.1f} TPS")
    r.cmd("tick rate 20")

    log_offset = log.stat().st_size if log.exists() else 0
    g0, t0 = gametime(r), time.perf_counter()
    r.cmd(f"tick sprint {a.sprint_ticks}")
    while gametime(r) - g0 < a.sprint_ticks and time.perf_counter() - t0 < 300:
        time.sleep(0.25)
    elapsed = time.perf_counter() - t0
    done = gametime(r) - g0
    print(f"tick sprint {a.sprint_ticks}:     {done / elapsed:8.1f} TPS (external, {done} ticks in {elapsed:.1f}s)")
    time.sleep(1.0)
    if log.exists():
        with log.open() as f:
            f.seek(log_offset)
            for line in f:
                if "Sprint completed" in line or "sprint" in line.lower():
                    print("  server says:", line.strip().split("]: ", 1)[-1])
    r.close()


if __name__ == "__main__":
    main()
