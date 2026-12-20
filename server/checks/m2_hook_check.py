"""Milestone 2 check: RLSkeletonGoal replaces the vanilla bow goal and follows the fixed policy.

Run against a server started with the M2 test config:
    MOD_CONFIG=server/checks/m2_mod_config.json server/launch.sh 1
    python3 server/checks/m2_hook_check.py

Uses a Carpet fake player ("bot", made immune to damage) as the skeleton's target, then checks:
  1. bow skeleton goal list contains RLSkeletonGoal and no RangedBowAttackGoal
  2. the skeleton strafes left (relative to facing the bot) and fires, ~every 40 ticks on Hard
     (20 cooldown + 20 draw)
  3. a sword gives MeleeAttackGoal (and the skeleton closes in); a bow again gives RLSkeletonGoal
  4. a strafing bot gives a non-zero lead offset in the shot log
"""
import math
import re
import sys
import time
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
from rcon import connect_when_ready  # noqa: E402

SKEL = "@e[type=minecraft:skeleton,tag=rltest,limit=1]"
LOG = HERE.parent / "instances" / "0" / "console.log"
results: list[tuple[str, bool, str]] = []


def check(name: str, ok: bool, detail: str = "") -> None:
    results.append((name, ok, detail))
    print(f"[{'PASS' if ok else 'FAIL'}] {name}" + (f" - {detail}" if detail else ""))


def env() -> dict[str, str]:
    out = {}
    for line in (HERE.parent / "config.env").read_text().splitlines():
        if "=" in line and not line.lstrip().startswith("#"):
            k, v = line.split("=", 1)
            out[k.strip()] = v.strip()
    return out


def pos(r, selector: str) -> tuple[float, float, float]:
    out = r.cmd(f"data get entity {selector} Pos")
    nums = re.findall(r"(-?\d+(?:\.\d+)?)d", out)
    if len(nums) != 3:
        raise RuntimeError(f"no position for {selector}: {out!r}")
    return tuple(float(n) for n in nums)  # type: ignore[return-value]


def log_since(offset: int) -> str:
    with LOG.open() as f:
        f.seek(offset)
        return f.read()


def last_goal_line(text: str) -> str:
    lines = [l for l in text.splitlines() if "goals for skeleton" in l]
    return lines[-1] if lines else ""


def reset_positions(r) -> None:
    """Put bot and skeleton back 10 blocks apart (melee knockback moves the bot)."""
    r.cmd("tp bot 0 -60 0")
    r.cmd(f"tp {SKEL} 0 -60 10")
    time.sleep(0.5)


def main() -> None:
    e = env()
    r = connect_when_ready(int(e["RCON_PORT_BASE"]), e["RCON_PASSWORD"])
    for c in [
        "gamerule advance_time false", "time set midnight", "gamerule advance_weather false", "weather clear",
        "gamerule spawn_mobs false", "difficulty hard", "forceload add -32 -32 31 31",
        "kill @e[type=!minecraft:player]", "player bot kill",
    ]:
        r.cmd(c)
    time.sleep(1)
    print(r.cmd("player bot spawn at 0 -60 0 facing 0 0 in minecraft:overworld in survival"))
    time.sleep(1)
    for c in ["effect give bot minecraft:resistance infinite 255 true", "effect give bot minecraft:saturation infinite 255 true"]:
        r.cmd(c)

    off = LOG.stat().st_size
    r.cmd('summon minecraft:skeleton 0 -60 10 {PersistenceRequired:1b,Tags:["rltest"]}')
    r.cmd(f"item replace entity {SKEL} weapon.mainhand with minecraft:bow")
    time.sleep(1)
    goals = last_goal_line(log_since(off))
    check("bow -> RLSkeletonGoal, no vanilla bow goal",
          "RLSkeletonGoal" in goals and "RangedBowAttackGoal" not in goals and "MeleeAttackGoal" not in goals,
          goals.split("]: ", 1)[-1])

    # Strafing: displacement projected on the skeleton's left (facing the bot). Left of facing f=(fx,fz) is (fz,-fx).
    off = LOG.stat().st_size
    left_moves, samples = [], 40
    t0 = time.monotonic()
    prev = pos(r, SKEL)
    for _ in range(samples):
        time.sleep(0.25)
        cur, bot = pos(r, SKEL), pos(r, "bot")
        fx, fz = bot[0] - prev[0], bot[2] - prev[2]
        n = math.hypot(fx, fz) or 1.0
        dx, dz = cur[0] - prev[0], cur[2] - prev[2]
        left_moves.append((dx * fz / n - dz * fx / n, -(dx * fx + dz * fz) / n))
        prev = cur
    elapsed = time.monotonic() - t0
    left = sum(m[0] for m in left_moves)
    radial = sum(m[1] for m in left_moves)
    check("strafes left (relative to facing target)", left > 2.0 and left > 3 * abs(radial),
          f"moved {left:.2f} blocks left, {radial:.2f} blocks away, over {elapsed:.1f}s")
    shots = re.findall(r"shot: skeleton=\d+ lead=([\d.]+)s distance=([\d.]+) target_velocity=\((.*?)\)", log_since(off))
    rate = len(shots) / elapsed  # shots per second = per 20 ticks
    check("fires when drawn, about one shot per 40 ticks on Hard", 4 <= len(shots) and 0.35 <= rate <= 0.65,
          f"{len(shots)} shots in {elapsed:.1f}s ({rate:.2f} per 20 ticks), lead {set(s[0] for s in shots)}")
    arrows = r.cmd("execute if entity @e[type=minecraft:arrow]")
    check("arrows exist in the world", "passed" in arrows.lower() or "Count" in arrows, arrows)

    # Sword -> melee, then back to bow.
    reset_positions(r)
    off = LOG.stat().st_size
    d0 = math.dist(pos(r, SKEL), pos(r, "bot"))
    r.cmd(f"item replace entity {SKEL} weapon.mainhand with minecraft:iron_sword")
    time.sleep(1)
    goals = last_goal_line(log_since(off))
    check("sword -> MeleeAttackGoal", "MeleeAttackGoal" in goals and "RLSkeletonGoal" not in goals
          and "RangedBowAttackGoal" not in goals, goals.split("]: ", 1)[-1])
    time.sleep(4)
    d1 = math.dist(pos(r, SKEL), pos(r, "bot"))
    check("melee skeleton closes in", d1 < min(d0, 3.5), f"distance {d0:.1f} -> {d1:.1f}")
    off = LOG.stat().st_size
    r.cmd(f"item replace entity {SKEL} weapon.mainhand with minecraft:bow")
    time.sleep(1)
    goals = last_goal_line(log_since(off))
    check("bow again -> RLSkeletonGoal, no vanilla bow goal",
          "RLSkeletonGoal" in goals and "RangedBowAttackGoal" not in goals and "MeleeAttackGoal" not in goals,
          goals.split("]: ", 1)[-1])

    # Lead: a strafing target produces a non-zero aim offset.
    reset_positions(r)
    off = LOG.stat().st_size
    r.cmd("player bot move left")
    time.sleep(6)
    r.cmd("player bot stop")
    print("  shot log while bot strafes:", *re.findall(r"shot: .*", log_since(off))[:3], sep="\n    ")
    moving = [s for s in re.findall(r"target_velocity=\((.*?)\)", log_since(off))
              if any(abs(float(v)) > 1e-3 for v in s.split(","))]
    check("moving target -> non-zero velocity used for lead", len(moving) > 0, f"{len(moving)} shots with velocity, e.g. {moving[:1]}")

    r.cmd("kill @e[tag=rltest]")
    r.cmd("player bot kill")
    r.close()
    failed = [n for n, ok, _ in results if not ok]
    print(f"\n{len(results) - len(failed)}/{len(results)} checks passed")
    sys.exit(1 if failed else 0)


if __name__ == "__main__":
    main()
