"""Milestone 7 check: in a normal survival world, bow skeletons run the bundled policy network, with no
Carpet and no Python involved (spec §14 M7).

    python3 server/checks/m7_survival_check.py

Builds server/instances/survival from server/template, minus the Carpet jar, with a normally generated
world (default world type), difficulty Hard, and the mod's *default* config (mode infer), plus logging.
Then, over RCON: a stone platform in the sky (away from terrain), a stationary iron golem (NoAI; vanilla
skeletons target iron golems) and three skeletons from a plain /summon, which equips them like a natural
spawn (with a bow). Checks:
  1. the server runs without Carpet and the mod loaded the bundled policy network (checks passed), no arena
  2. each skeleton's goal list has RLSkeletonGoal and no RangedBowAttackGoal
  3. the policy network makes decisions for the skeletons, and they shoot the golem
  4. no Python process is connected (the bridge port is closed)
"""
import json
import re
import shutil
import socket
import subprocess
import sys
import time
from pathlib import Path

HERE = Path(__file__).resolve().parent
SERVER = HERE.parent
sys.path.insert(0, str(SERVER))
from rcon import connect_when_ready  # noqa: E402

INST = SERVER / "instances" / "survival"
LOG = INST / "console.log"
Y = 200  # platform height
results: list[tuple[str, bool, str]] = []


def check(name: str, ok: bool, detail: str = "") -> None:
    results.append((name, ok, detail))
    print(f"[{'PASS' if ok else 'FAIL'}] {name}" + (f" - {detail}" if detail else ""), flush=True)


def env() -> dict[str, str]:
    out = {}
    for line in (SERVER / "config.env").read_text().splitlines():
        if "=" in line and not line.lstrip().startswith("#"):
            k, v = line.split("=", 1)
            out[k.strip()] = v.strip()
    return out


def setup(cfg: dict[str, str]) -> subprocess.Popen:
    if not (SERVER / "template").is_dir():
        sys.exit("No template; run server/setup.sh first.")
    shutil.rmtree(INST, ignore_errors=True)
    shutil.copytree(SERVER / "template", INST, symlinks=True)
    for jar in (INST / "mods").glob("*carpet*.jar"):
        jar.unlink()
    for world in ("world",):
        shutil.rmtree(INST / world, ignore_errors=True)
    props = (INST / "server.properties").read_text().splitlines()
    keep = [p for p in props if not p.startswith(("level-type=", "generator-settings=", "server-port=", "rcon.port=", "level-name="))]
    keep += ["level-type=minecraft\\:normal", "level-name=world_survival",
             f"server-port={cfg['GAME_PORT_BASE']}", f"rcon.port={cfg['RCON_PORT_BASE']}"]
    (INST / "server.properties").write_text("\n".join(keep) + "\n")
    (INST / "config").mkdir(exist_ok=True)
    # Default config (mode infer, bundled policy) plus logging; written in full by the mod on load.
    (INST / "config" / "rlskeletons.json").write_text(json.dumps({"log_goals": True, "log_shots": True, "log_policy": True}))
    mem = cfg["JVM_MEMORY"]
    return subprocess.Popen(["java", f"-Xms{mem}", f"-Xmx{mem}", "-jar", "fabric-server-launch.jar", "nogui"],
                            cwd=INST, stdout=LOG.open("w"), stderr=subprocess.STDOUT, stdin=subprocess.DEVNULL)


def golem_health(r) -> float:
    out = r.cmd("data get entity @e[type=minecraft:iron_golem,tag=m7,limit=1] Health")
    m = re.search(r"(-?\d+(?:\.\d+)?)f", out)
    return float(m.group(1)) if m else float("nan")


def main() -> int:
    cfg = env()
    proc = setup(cfg)
    try:
        r = connect_when_ready(int(cfg["RCON_PORT_BASE"]), cfg["RCON_PASSWORD"], wait_s=180)
        log = LOG.read_text()
        mods = re.search(r"Loading \d+ mods:(.*?)\n\[", log, re.S)
        check("server runs without Carpet", mods is not None and "carpet" not in mods.group(1).lower() and "rlskeletons" in mods.group(1),
              "mods: " + ", ".join(sorted(set(re.findall(r"- (\S+) ", mods.group(1) if mods else "")))))
        loaded = re.search(r"Loaded policy network from (.*)", log)
        mode = re.search(r"RL Skeletons loaded: (.*)", log)
        check("bundled policy network loaded and self-checked", loaded is not None and "checks passed" in loaded.group(1), loaded.group(1) if loaded else "")
        check("default config: mode infer, RL goal on, no arena", mode is not None and "mode=infer" in mode.group(1)
              and "rl_goal=true" in mode.group(1) and "arena=false" in mode.group(1), mode.group(1) if mode else "")
        with socket.socket() as s:
            s.settimeout(1)
            bridge_closed = s.connect_ex(("127.0.0.1", int(cfg["BRIDGE_PORT_BASE"]))) != 0
        check("no bridge (nothing for Python to connect to)", bridge_closed)

        for c in ("time set midnight", "gamerule advance_time false", "gamerule spawn_mobs false", "difficulty hard",
                  "forceload add -32 -32 31 31", f"fill -12 {Y - 1} -12 12 {Y - 1} 12 minecraft:stone",
                  "kill @e[type=!minecraft:player]"):
            r.cmd(c)
        time.sleep(1)
        r.cmd(f'summon minecraft:iron_golem 0 {Y} 8 {{NoAI:1b,Tags:["m7"],PersistenceRequired:1b}}')
        start_health = golem_health(r)
        offset = LOG.stat().st_size
        for x in (-6, 0, 6):
            # No NBT: /summon then runs the normal spawn setup (finalizeSpawn), which gives skeletons their bow.
            r.cmd(f"summon minecraft:skeleton {x} {Y} -6")
        r.cmd("tag @e[type=minecraft:skeleton] add m7s")
        bows = r.cmd("execute if entity @e[type=minecraft:skeleton,tag=m7s,nbt={equipment:{mainhand:{id:\"minecraft:bow\"}}}]")
        print("skeletons holding a bow:", bows, flush=True)
        time.sleep(15)  # 300 ticks at 20 TPS
        text = LOG.read_text()[offset:]
        end_health = golem_health(r)
        alive = r.cmd("execute if entity @e[type=minecraft:skeleton,tag=m7s]")

        goal_lines = [l for l in text.splitlines() if "goals for skeleton" in l]
        bow_lines = [l for l in goal_lines if "RLSkeletonGoal" in l]
        check("skeletons got RLSkeletonGoal, never RangedBowAttackGoal", len(bow_lines) >= 3 and not any("RangedBowAttackGoal" in l for l in goal_lines),
              f"{len(bow_lines)} goal lists with RLSkeletonGoal; e.g. {bow_lines[-1].split(': ', 1)[-1] if bow_lines else '-'}")
        shots = [l for l in text.splitlines() if "shot: skeleton=" in l]
        check("skeletons shoot the golem", len(shots) >= 6 and end_health < start_health,
              f"{len(shots)} shots in 15 s, golem health {start_health} -> {end_health}, skeletons alive {alive}")
        r.cmd("stop")
        proc.wait(timeout=60)
        total = re.search(r"Policy network: (\d+) decisions in (\d+) batches", LOG.read_text())
        # 3 skeletons x 300 ticks / decision_interval 4 = 225 if all had a target the whole time; they
        # acquire the golem a few ticks after spawning. Each skeleton keeps its own decision clock (as in a
        # training episode), so skeletons due on the same tick share a batch, but most ticks have one.
        check("policy network keeps deciding for the skeletons", total is not None and int(total.group(1)) >= 100,
              f"{total.group(1)} decisions in {total.group(2)} batches" if total else "no summary")
        crashed = any(s in LOG.read_text() for s in ("Policy network failed", "Could not load the policy network"))
        check("no policy network errors in the log", not crashed)
    finally:
        if proc.poll() is None:
            proc.terminate()
            proc.wait(timeout=60)
    failed = [n for n, ok, _ in results if not ok]
    print(f"\n{len(results) - len(failed)}/{len(results)} checks passed")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
