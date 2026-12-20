"""Milestone 3 check: run gymnasium's env checker against a running training server.

Usage: python check_env.py [--server 0]
"""
import argparse

from gymnasium.utils.env_checker import check_env

from env import SkeletonArenaEnv
from servers import bridge_ports


def main() -> None:
    p = argparse.ArgumentParser()
    p.add_argument("--server", type=int, default=0)
    a = p.parse_args()
    env = SkeletonArenaEnv(bridge_ports(a.server + 1)[a.server])
    try:
        check_env(env, skip_render_check=True)
    finally:
        env.close()
    print("gymnasium env_checker: passed")


if __name__ == "__main__":
    main()
