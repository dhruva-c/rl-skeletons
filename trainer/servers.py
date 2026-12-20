"""Reads server/config.env so Python uses the same ports as the launch scripts."""
from __future__ import annotations

from pathlib import Path

CONFIG_ENV = Path(__file__).resolve().parent.parent / "server" / "config.env"


def server_env() -> dict[str, str]:
    env = {}
    for line in CONFIG_ENV.read_text().splitlines():
        line = line.strip()
        if line and not line.startswith("#") and "=" in line:
            k, v = line.split("=", 1)
            env[k.strip()] = v.strip()
    return env


def bridge_ports(n: int) -> list[int]:
    base = int(server_env()["BRIDGE_PORT_BASE"])
    return [base + i for i in range(n)]
