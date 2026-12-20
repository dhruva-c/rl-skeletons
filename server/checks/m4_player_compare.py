"""Milestone 4 check: Carpet fake player vs. real player against a vanilla skeleton (spec §14, M4).

Measures, for one player at a time, from server-side `rlskeletons-hit` log lines (PlayerHitLogger):
  arrows  - skeleton arrows hitting a standing player: damage and knockback displacement
  shield  - the same with a raised shield: fraction blocked, damage taken, knockback
  sword   - the player's iron-sword hits on a dummy zombie: damage per hit (cooldown dependence)

Server: MOD_CONFIG=$PWD/server/checks/m4_mod_config.json server/launch.sh 1   (vanilla mode, 20 TPS)

  Fake player (fully automatic):
    python3 server/checks/m4_player_compare.py --fake fakecmp
  Real player (`python3 server/rcon.py --port 25700 --password rlskeletons "whitelist off"`, then join
  127.0.0.1:25600 with `cd mod && ./gradlew runClient --args="--quickPlayMultiplayer 127.0.0.1:25600"`):
    python3 server/checks/m4_player_compare.py --player <name> [--phases arrows,shield,sword]
    The script asks you to hold right-click (shield) or click at the dummy (sword) where needed.

Results go to runs/m4/compare_<player>.json; `--summarize` prints fake vs. real side by side.
"""
import argparse
import functools
import json
import statistics
import sys
import time
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent.parent
sys.path.insert(0, str(HERE.parent))
from rcon import connect_when_ready  # noqa: E402

print = functools.partial(print, flush=True)  # noqa: A001

LOG = HERE.parent / "instances" / "0" / "console.log"
OUT = ROOT / "runs" / "m4"
Y = -60
CENTER = (0.5, Y, 0.5)
SKEL_POS = (10.5, Y, 0.5)
DUMMY_POS = (2.5, Y, 0.5)
SKEL = "@e[type=minecraft:skeleton,tag=m4cmp,limit=1]"
DUMMY = "@e[type=minecraft:zombie,tag=m4dummy,limit=1]"


def env() -> dict[str, str]:
    out = {}
    for line in (HERE.parent / "config.env").read_text().splitlines():
        if "=" in line and not line.lstrip().startswith("#"):
            k, v = line.split("=", 1)
            out[k.strip()] = v.strip()
    return out


class LogTail:
    def __init__(self) -> None:
        self.offset = LOG.stat().st_size

    def hits(self) -> list[dict]:
        with LOG.open() as f:
            f.seek(self.offset)
            text = f.read()
            self.offset = f.tell()
        out = []
        for line in text.splitlines():
            i = line.find("rlskeletons-hit ")
            if i >= 0:
                out.append(json.loads(line[i + len("rlskeletons-hit "):]))
        return out


def reset_player(r, name: str, offhand: str) -> None:
    r.cmd(f"tp {name} {CENTER[0]} {CENTER[1]} {CENTER[2]} facing entity {SKEL}")
    r.cmd(f"effect give {name} minecraft:instant_health 1 10 true")
    r.cmd(f"effect give {name} minecraft:saturation 1 10 true")
    r.cmd(f"item replace entity {name} weapon.mainhand with minecraft:iron_sword")
    r.cmd(f"item replace entity {name} weapon.offhand with {offhand}")


def spawn_skeleton(r) -> None:
    r.cmd("kill @e[type=minecraft:skeleton]")
    r.cmd("kill @e[type=minecraft:arrow]")
    r.cmd(f"summon minecraft:skeleton {SKEL_POS[0]} {SKEL_POS[1]} {SKEL_POS[2]} "
          "{Tags:[\"m4cmp\"],PersistenceRequired:1b,equipment:{mainhand:{id:\"minecraft:bow\",count:1}}}")


def arrow_phase(r, tail: LogTail, name: str, fake: bool, shield: bool, n: int, timeout: float) -> list[dict]:
    offhand = "minecraft:shield" if shield else "air"
    spawn_skeleton(r)
    reset_player(r, name, offhand)
    if shield:
        if fake:
            r.cmd(f"player {name} use continuous")
        else:
            input(f"  {name}: hold RIGHT-CLICK (shield up) facing the skeleton, then press Enter here...")
    out: list[dict] = []
    tail.hits()
    deadline = time.time() + timeout
    while len(out) < n and time.time() < deadline:
        time.sleep(0.1)
        new = [h for h in tail.hits() if h["kind"] == "taken" and h["player"].lower() == name.lower() and h["source"] == "minecraft:arrow"]
        if new:
            out += new
            print(f"  {len(out)}/{n}: taken {new[-1]['taken']:.2f} blocked {new[-1]['blocked']} kb15 {new[-1]['kb15']:.3f}")
            # knockback was already measured over 15 ticks; put the player back for the next shot
            r.cmd(f"tp {name} {CENTER[0]} {CENTER[1]} {CENTER[2]} facing entity {SKEL}")
            r.cmd(f"effect give {name} minecraft:instant_health 1 10 true")
    if shield and fake:
        r.cmd(f"player {name} stop")
    r.cmd("kill @e[type=minecraft:skeleton]")
    return out


def sword_phase(r, tail: LogTail, name: str, fake: bool, n: int, timeout: float) -> dict[str, list[dict]]:
    r.cmd("kill @e[type=minecraft:skeleton]")
    r.cmd("kill @e[type=minecraft:zombie]")
    r.cmd(f"summon minecraft:zombie {DUMMY_POS[0]} {DUMMY_POS[1]} {DUMMY_POS[2]} "
          "{Tags:[\"m4dummy\"],NoAI:1b,PersistenceRequired:1b,attributes:[{id:\"minecraft:max_health\",base:1024}],Health:1024f}")
    # face +x, level (`facing entity` aims from the feet, which tilts the view up and misses)
    r.cmd(f"tp {name} {CENTER[0]} {CENTER[1]} {CENTER[2]} -90 0")
    r.cmd(f"item replace entity {name} weapon.mainhand with minecraft:iron_sword")
    r.cmd(f"item replace entity {name} weapon.offhand with air")
    results: dict[str, list[dict]] = {}
    # iron sword: attack speed 1.6 -> full charge after 12.5 ticks
    cases = [("full", 25), ("half", 6)] if fake else [("manual", 0)]
    for label, interval in cases:
        tail.hits()
        if fake:
            r.cmd(f"player {name} attack interval {interval}")
        else:
            print(f"  {name}: click at the zombie {n} times — mix slow (full charge) and fast (spam) clicks.")
        got: list[dict] = []
        deadline = time.time() + timeout
        while len(got) < n and time.time() < deadline:
            time.sleep(0.1)
            got += [h for h in tail.hits() if h["kind"] == "dealt" and h["player"].lower() == name.lower()]
        if fake:
            r.cmd(f"player {name} stop")
        results[label] = got[:n]
        print(f"  {label}: {len(got[:n])} hits, damage {sorted({round(h['taken'], 2) for h in got[:n]})}")
        time.sleep(1.0)
    r.cmd("kill @e[type=minecraft:zombie]")
    return results


def stats(hits: list[dict]) -> dict:
    if not hits:
        return {"n": 0}
    def mean(key):
        return round(statistics.fmean(h[key] for h in hits), 4)
    def sd(key):
        return round(statistics.pstdev(h[key] for h in hits), 4)
    return {"n": len(hits), "taken_mean": mean("taken"), "taken_sd": sd("taken"),
            "blocked_frac": round(sum(h["blocked"] for h in hits) / len(hits), 3),
            "kb5_mean": mean("kb5"), "kb5_sd": sd("kb5"), "kb15_mean": mean("kb15"), "kb15_sd": sd("kb15")}


def summarize() -> None:
    files = sorted(OUT.glob("compare_*.json"))
    for f in files:
        d = json.loads(f.read_text())
        print(f"== {d['player']} (fake={d['fake']})")
        for phase in ("arrows", "shield"):
            if phase in d:
                print(f"  {phase:7s} {stats(d[phase])}")
        for label, hits in d.get("sword", {}).items():
            dmg = [round(h["taken"], 2) for h in hits]
            print(f"  sword/{label}: n={len(dmg)} damage={dmg}")


def main() -> None:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    who = p.add_mutually_exclusive_group()
    who.add_argument("--fake", metavar="NAME", help="spawn and drive a Carpet fake player")
    who.add_argument("--player", metavar="NAME", help="an already-connected real player")
    p.add_argument("--phases", default="arrows,shield,sword")
    p.add_argument("--hits", type=int, default=20, help="hits per phase")
    p.add_argument("--timeout", type=float, default=180.0, help="seconds per phase")
    p.add_argument("--summarize", action="store_true")
    a = p.parse_args()
    if a.summarize:
        summarize()
        return
    if not (a.fake or a.player):
        p.error("give --fake NAME or --player NAME")
    e = env()
    r = connect_when_ready(int(e["RCON_PORT_BASE"]), e["RCON_PASSWORD"])
    fake = a.fake is not None
    name = a.fake or a.player
    if fake:
        r.cmd(f"player {name} spawn at {CENTER[0]} {CENTER[1]} {CENTER[2]} facing 0 0 in minecraft:overworld in survival")
        time.sleep(5.0)  # join + client-loaded timeout (fake players are invulnerable until then)
    r.cmd(f"gamemode survival {name}")
    tail = LogTail()
    result: dict = {"player": name, "fake": fake}
    phases = a.phases.split(",")
    if "arrows" in phases:
        print("arrows (no shield):")
        result["arrows"] = arrow_phase(r, tail, name, fake, False, a.hits, a.timeout)
    if "shield" in phases:
        print("arrows (shield raised):")
        result["shield"] = arrow_phase(r, tail, name, fake, True, a.hits, a.timeout)
    if "sword" in phases:
        print("sword:")
        result["sword"] = sword_phase(r, tail, name, fake, a.hits, a.timeout)
    if fake:
        r.cmd(f"player {name} kill")
    OUT.mkdir(parents=True, exist_ok=True)
    path = OUT / f"compare_{name.lower()}.json"
    path.write_text(json.dumps(result, indent=1))
    print(f"wrote {path}")
    for phase in ("arrows", "shield"):
        if phase in result:
            print(f"{phase}: {stats(result[phase])}")


if __name__ == "__main__":
    main()
