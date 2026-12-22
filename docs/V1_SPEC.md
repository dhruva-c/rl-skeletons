# RL Skeletons: v1 Implementation Spec

This is the build spec for v1. It is self-contained: everything needed to implement v1 is here. Background and the reasoning behind each decision live in the human design doc; you don't need it to build.

## 0. Rules for working on this project

1. **Work milestone by milestone (§14).** Finish a milestone, run its acceptance checks, commit, then report results before starting the next one. Do not start the next milestone until the checks pass.
2. **Verify every Minecraft name against the real source.** Class, method and field names in this spec are Mojang's official names written from memory, and numbers (ranges, tick counts) are approximate. Before using any of them, find them in the decompiled sources of the pinned version (e.g. `./gradlew genSources` in the mod project, then search). If the source differs from this spec, the source wins: follow it and record the difference in `docs/DECISIONS.md`.
3. **Don't change design decisions silently.** The decisions in this spec are made. If one turns out to be impossible or clearly wrong, stop and explain the problem and options to Dhruva before changing it. Record every approved change or deviation in `docs/DECISIONS.md` (date, what, why).
4. **Keep things configurable, not hard-coded:** reward weights, decision interval, curriculum level, observation mode, number of servers, ports.
5. **Out of scope for v1** (do not build): multiple skeletons per arena, continuous lead time, custom PPO, asymmetric critic, partial bow draws, cover arenas (milestone 8 only), daylight, behavior cloning, self-play.

## 1. Goal

A Fabric mod for Minecraft Java Edition that replaces the vanilla skeleton's bow combat goal with a policy trained by PPO. v1: one skeleton vs. one scripted fake player in a walled arena. Success = higher hit rate and win rate than the vanilla skeleton against the same seeded opponents.

## 2. Tech stack

- **Minecraft:** the newest release that **both Fabric API and Carpet** support today. Check both projects' current releases, pick the version, and pin it (mod, server, Carpet, Fabric API, Loom). Never upgrade mid-project. Record the version and its mappings in `docs/DECISIONS.md`.
- **Mod:** Java (JDK version required by that Minecraft version), Gradle, Fabric Loom, from the official Fabric example mod template. Mixins for vanilla overrides.
- **Opponent:** Carpet mod fake players (server-side only, training servers only; the shipped mod must not depend on Carpet).
- **Inference in the mod:** ONNX Runtime for Java (`com.microsoft.onnxruntime:onnxruntime`), bundled with the mod. *(Changed 2026-12-22: plain-Java MLP reading `policy.json`, to keep the jar small; see DECISIONS.md.)*
- **Trainer:** Python 3.11+, `gymnasium`, `stable-baselines3`, `torch`, `onnx`, `tensorboard`. Use a virtual environment (`uv` or `venv`), with pinned versions in `trainer/requirements.txt` or `pyproject.toml`.
- **Machine:** Apple M4 MacBook, 10 CPU cores, 24 GB RAM, macOS. Everything runs on CPU (no MPS/GPU).

## 3. Repo layout

```
rl-skeletons/
  CLAUDE.md
  docs/
    V1_SPEC.md          # this file
    DECISIONS.md        # deviations, pinned versions, measured numbers
  mod/                  # Fabric mod (Java)
  trainer/              # Python package: env, bridge client, training, eval, ONNX export
  server/               # server template, arena setup, launch scripts for N instances
  runs/                 # logs, checkpoints, eval output (gitignored)
```

## 4. Vanilla background you need

Approximate; verify in source (rule 0.2).

- Mobs use a **Goal system**: `goalSelector` (what to do) and `targetSelector` (who to target), each a list of `(priority, Goal)`; lower number = higher priority. Goals implement `canUse`, `canContinueToUse`, `start`, `tick`, `stop`, `requiresUpdateEveryTick` and claim flags (`MOVE`, `LOOK`, `JUMP`, `TARGET`). A higher-priority goal preempts lower ones needing the same flag. Goals tick every other tick unless `requiresUpdateEveryTick()` returns true.
- Controls below goals: `PathNavigation` (A* over blocks), `MoveControl` (incl. `strafe(forward, sideways)`), `LookControl`, `JumpControl`.
- Skeleton combat goal: `RangedBowAttackGoal` (Yarn: `BowAttackGoal`). Fields: `attackIntervalMin`, `attackRadiusSqr`, `attackTime`, `seeTime`, `strafingClockwise`, `strafingBackwards`, `strafingTime`. Releases after ~20 ticks of drawing. Aims at the target's **current** position plus gravity correction, never leading:
  ```java
  dx = target.x - skeleton.x; dy = target.y(1/3 height) - arrow.y; dz = target.z - skeleton.z;
  horiz = sqrt(dx*dx + dz*dz);
  arrow.shoot(dx, dy + horiz * 0.2, dz, 1.6f, 14 - difficulty * 4);
  ```
  Difficulty sets inaccuracy (`14 − 4×d`: Easy 10, Normal 6, Hard 2) and min shot interval (~40 ticks Easy/Normal, ~20 Hard).
- **`AbstractSkeleton.reassessWeaponGoal()`** removes the bow and melee goals and re-adds whichever matches the held item. It runs on construction, on NBT load, and when the held item changes. **If you only swap in our goal, vanilla re-adds its bow goal and they fight.**
- Targeting: `NearestAttackableTargetGoal` (Yarn `ActiveTargetGoal`) with `mustSee = true`; follow range 16 blocks; `TargetGoal` drops a target after `unseenMemoryTicks` (~60) ticks unseen.
- Line of sight: `mob.getSensing().hasLineOfSight(target)` (cached per tick).

## 5. Mod design

### 5.1 Modes

One config file (`config/rlskeletons.json`), field `mode`:

- `train`: bow skeletons use `RLSkeletonGoal`, actions come from the Python bridge. Arena manager and opponent controller active.
- `infer`: bow skeletons use `RLSkeletonGoal`, actions come from the bundled ONNX actor (argmax per head). This is how the shipped mod runs. No Carpet, no bridge.
- `vanilla`: arena manager and opponent active, skeleton keeps vanilla AI; metrics logged. Used for baselines.

Other config: `decision_interval` (default 4), `bridge_port`, `obs_mode` (`vanilla` default; `fair` and `full` optional), `curriculum_level` (1 to 5), `difficulty` (default `hard`), `episode_timeout_ticks` (1200), `seed`.

### 5.2 Components

- **`ReassessWeaponGoalMixin`**: overrides `reassessWeaponGoal()`. Holding a bow → remove vanilla bow and melee goals, add `RLSkeletonGoal` at the vanilla bow goal's priority (modes `train`/`infer`). Anything else → vanilla behavior. In `vanilla` mode, do nothing.
- **`RLSkeletonGoal`**: flags `MOVE`, `LOOK`. `canUse` = has a living target (vanilla `targetSelector` stays untouched). `requiresUpdateEveryTick` = true. Counts ticks; every `decision_interval` ticks requests an action (bridge or ONNX); applies the current action every tick in between.
- **`ObservationBuilder`**: builds the vector in §6.
- **`ActionExecutor`**: applies actions (§7) via `MoveControl`, `PathNavigation`, `LookControl`, and our bow logic.
- **Aim override**: replace the aim point in the skeleton's ranged attack (mixin on `performRangedAttack` or our own arrow spawn) with the lead-adjusted point (§7.3), keeping vanilla gravity correction, arrow speed and difficulty inaccuracy exactly.
- **`ArenaManager`** (train/vanilla): builds and resets the arena, spawns skeleton and opponent, detects episode end, counts reward events, logs metrics.
- **`OpponentController`** (train/vanilla): drives the Carpet fake player each tick (§8).
- **`ArrowTracker`**: tags each fired arrow with its shooter; reports a hit (with damage) or a miss (lands in a block or despawns without hitting the target).
- **`EnvBridge`** (train): TCP server on `bridge_port`, lockstep protocol (§10).
- **`OnnxPolicy`** (infer; now `NetworkPolicy` running `policy.json` in plain Java, see DECISIONS.md 2026-12-22): loads `policy.onnx` from the mod's resources or config dir; batches all skeletons' observations per tick.

## 6. Observation (OBS_DIM = 44)

Built only while the skeleton has a target. Everything in the skeleton's local frame: rotate horizontally so +forward points from skeleton to target; "left" is +left. Clip every feature to [−1, 1] after scaling. Define the layout once in a shared constants file on each side (Java and Python) with a version number, and assert dimensions at connect time.

| Index | Feature | Scaling |
|---|---|---|
| 0–2 | target position rel. to skeleton (forward, up, left) | / 32 |
| 3 | distance to target | / 32 |
| 4–6 | target velocity (forward, up, left), blocks/tick | / 0.5 |
| 7 | target on ground | 0/1 |
| 8 | target sprinting | 0/1 |
| 9 | target blocking with shield | 0/1 |
| 10–12 | target held item: sword, bow, other | one-hot |
| 13 | skeleton health | fraction of max |
| 14 | target health | fraction of max |
| 15 | line of sight to target | 0/1 |
| 16 | ticks since target last seen | / 60, clip to 1 |
| 17 | bow draw progress | ticks drawn / 20, clip to 1 |
| 18 | fire cooldown remaining | / attack interval |
| 19–34 | 16 horizontal ray casts at eye height, evenly spaced starting at "forward": distance to first solid block | / 16, clip to 1 |
| 35 | height difference (skeleton y − target y) | / 8 |
| 36–40 | previous movement tactic | one-hot |
| 41 | previous fire decision | 0/1 |
| 42 | previous lead bin | index / 5 |
| 43 | skeleton currently has this target (added 2026-12-20, see DECISIONS.md) | 0/1 |

**`obs_mode`:**
- `vanilla` (default): the above, with the target's live state while vanilla has it targeted (matches vanilla's information, including its brief tracking after losing sight).
- `fair`: when line of sight is lost, features 0–9 freeze at their last-seen values.
- `full`: append extra features (target attack-cooldown progress, invulnerability ticks) after index 43. Optional; implement last.

## 7. Action: `MultiDiscrete([5, 2, 6])`

Chosen every `decision_interval` ticks, repeated in between. The skeleton always looks at the target (`LookControl.setLookAt`).

### 7.1 Movement tactic (index 0)

| Value | Tactic | Implementation |
|---|---|---|
| 0 | approach | if line of sight: `MoveControl.strafe(+1, 0)`; else `PathNavigation.moveTo(target)` |
| 1 | retreat | `MoveControl.strafe(−1, 0)`; if blocked, pathfind to a point away from the target |
| 2 | strafe left | `MoveControl.strafe(0, −1)` (check sign convention in source) |
| 3 | strafe right | `MoveControl.strafe(0, +1)` |
| 4 | hold | stop navigation and movement |

Use vanilla's strafe speed scaling as the baseline magnitude; record the value used in `DECISIONS.md`.

### 7.2 Fire (index 1)

- The skeleton **automatically starts drawing** whenever it has a target, line of sight, and the attack cooldown has elapsed.
- `1` = release: fires only if drawn ≥ 20 ticks; otherwise no-op (keep drawing). `0` = hold (keep drawing / keep the drawn bow).
- After firing, cooldown = vanilla's attack interval for the current difficulty. Arrow speed, damage and inaccuracy stay vanilla.

### 7.3 Lead time (index 2)

Bins (seconds): `[0.0, 0.25, 0.5, 0.75, 1.0, 1.5]`. On fire:

```
lead_ticks = lead_seconds * 20
aim_point  = target_position + target_velocity_per_tick * lead_ticks
```

Then apply vanilla's aim math (gravity correction from horizontal distance, speed 1.6, inaccuracy `14 − 4×difficulty`) to `aim_point` instead of the target's current position. Log the chosen lead and distance for every shot (for the lead-vs-distance plot).

## 8. Opponent (Carpet fake player)

- Spawn a Carpet fake player per arena. Drive it from Java by calling Carpet's player action API directly (its "action pack"), **not** by issuing chat commands each tick. Find the API in Carpet's source for the pinned version.
- Loadout: iron sword, shield in offhand. Armor per episode: random from none / leather / iron set.
- **Controller** (ticked server-side every tick), a state machine with per-episode randomized parameters:
  - *Chase* (distance > ~3): face the skeleton, move forward, sprint if `sprint` param; strafe left or right concurrently; jump with probability `jump_rate` per tick when on ground.
  - *Strafing*: Markov chain. Each tick, switch strafe direction with probability `p_switch`. Never a fixed period.
  - *Shield*: when the skeleton is drawing and distance > ~6, raise shield (use item) with probability `shield_prob` (decided per draw); lower it when closing in or when the skeleton isn't drawing.
  - *Attack* (in reach ~3): attack when attack-strength (cooldown) ≥ 0.9; keep strafing between swings.
  - *Reaction delay*: apply decisions with a delay of `reaction_ticks`.
- Per-episode parameter ranges (sample uniformly): `p_switch` 0.03–0.15, `jump_rate` 0–0.05, `shield_prob` 0–0.6, `sprint` true/false, `reaction_ticks` 0–6.
- **Curriculum levels** (config `curriculum_level`, 5 = mix of 1–4 sampled per episode):
  1. stands still, no shield
  2. walks straight at the skeleton (no strafe, no jump, no shield)
  3. chase with Markov strafing (no jump, no shield)
  4. full controller (strafe, jump, shield)
  5. mixed
- All opponent randomness comes from the episode seed.

## 9. Arena and episodes

- **Server world:** superflat, `doMobSpawning false`, `doDaylightCycle false`, time = midnight, `naturalRegeneration false`, `doMobLoot false`, `doWeatherCycle false`, difficulty from config (default Hard). Force-load the arena chunks. Small view/simulation distance.
- **Arena:** 40×40 blocks, enclosed by barrier-block walls at least 4 high. Flat floor.
- **Spawn:** skeleton (with bow) and opponent at uniformly random positions inside the arena, 8–16 blocks apart (max = follow range; changed from 20, see DECISIONS.md), at least 2 blocks from walls, random facing. Set the skeleton's target to the opponent immediately.
- **End:** skeleton dies (terminated), opponent dies (terminated), or `episode_timeout_ticks` (1200) reached (truncated).
- **Reset:** remove all arrows and items in the arena, remove/respawn skeleton, restore/respawn opponent (full health, loadout), new random positions. Seed = base seed + episode counter, logged per episode.
- **Speed:** run the server as fast as possible (highest allowed `/tick rate`, or repeated `/tick sprint`); benchmark both in milestone 3 and record which is faster in `DECISIONS.md`.

## 10. Bridge protocol (train mode)

- One TCP connection per server, mod = server, Python = client. Newline-delimited JSON for the prototype (switch to binary float32 only if measured as a bottleneck).
- **Lockstep:** at each decision tick, the mod sends a `step` message and **blocks the server tick thread** until the matching `act` arrives (with a timeout that logs an error and holds the last action). The game must never advance while Python is thinking.
- Messages:
  ```json
  // Python -> mod: start a new episode
  {"type": "reset", "seed": 1234, "curriculum_level": 3}
  // mod -> Python: first observation of the episode
  {"type": "obs", "episode": 17, "obs": [44 floats]}
  // Python -> mod: action for the current decision
  {"type": "act", "action": [m, f, l]}
  // mod -> Python: after decision_interval ticks
  {"type": "step", "obs": [44 floats], "terminated": false, "truncated": false,
   "events": {"damage_dealt": 0.0, "damage_taken": 0.0, "kill": 0, "death": 0,
              "arrows_fired": 0, "arrows_missed": 0},
   "info": {"distance": 12.3, "shots": [{"lead": 0.5, "distance": 14.1}]}}
  ```
- Events are raw counts since the last step; arrow hits and misses are reported in the step during which the arrow lands. **Python computes the reward** from events and configurable weights (§11), so weights can be tuned without rebuilding the mod.
- Version handshake on connect: protocol version, `OBS_DIM`, action dims. Refuse mismatches.

## 11. Trainer (Python)

- `trainer/env.py`: Gymnasium env `SkeletonArenaEnv(port)`; `observation_space = Box(-1, 1, (44,))`, `action_space = MultiDiscrete([5, 2, 6])`. `reset(seed)` sends `reset`; `step(action)` sends `act`, waits for `step`, computes reward.
- Reward weights (config, defaults):

  | Event | Weight |
  |---|---|
  | damage dealt | +0.1 per HP |
  | damage taken | −0.05 per HP |
  | kill | +5 |
  | death | −1 |
  | arrow missed | −0.02 each |
  | every step | −0.001 |

  Timeout = truncation (so the critic bootstraps), not termination. Log each reward term separately.
- `trainer/train.py`: SB3 `PPO("MlpPolicy", ...)` over `SubprocVecEnv` (one env per server) wrapped in `VecNormalize` (normalize observations; rewards optional, decide by experiment). Settings: `net_arch=dict(pi=[64, 64], vf=[64, 64])`, activation tanh, `n_steps=2048`, `batch_size=64`, `n_epochs=10`, `learning_rate=3e-4`, `gamma=0.99`, `gae_lambda=0.95`, `clip_range=0.2`, `ent_coef=0.01`. CLI flags for all of these, plus curriculum level, number of servers, total timesteps, run name. Save checkpoints and `VecNormalize` stats to `runs/<name>/`.
- Logging (TensorBoard): episode return, each reward term, hit rate, win rate, damage dealt/taken ratio, time to kill, mean engagement distance, PPO stats (explained variance, entropy, clip fraction, KL).
- `trainer/export_onnx.py`: export the **actor only**, with observation normalization folded in (apply saved `VecNormalize` mean/var before the network), outputting the three heads' logits. Verify ONNX output matches PyTorch on random inputs.
- `trainer/evaluate.py`: runs a policy (ONNX in `infer` mode, or vanilla in `vanilla` mode) on a fixed seed list (500 episodes per curriculum level and difficulty, same seeds for every policy) and writes a CSV + summary of the §12 metrics, plus the lead-vs-distance plot.

## 12. Evaluation metrics

Hit rate (hits / arrows fired), win rate, damage dealt / taken, time to kill, engagement distance (mean and histogram), learned lead vs. distance. Compare RL vs. vanilla on identical seeds, on Normal and Hard.

## 13. Server orchestration

- `server/setup.sh`: creates a server template (Fabric server, pinned versions, our mod, Carpet, Fabric API, `server.properties`: offline mode, flat world, small view distance, unique ports).
- `server/launch.sh N`: copies the template into N instance dirs with unique game and bridge ports, starts them headless (`nogui`), with JVM memory ~1.5 GB each. `server/stop.sh` stops them.
- Training on the MacBook: start with N = 4, then try 6. Measure throughput and pick the best.

## 14. Milestones and acceptance checks

Report results (numbers, logs, what was verified) at the end of each milestone and wait for Dhruva before continuing.

1. **Setup.** Pick and pin versions. Fabric mod builds; a headless dev server starts with the mod, Fabric API and Carpet loaded; sped-up tick rate works.
   *Check:* `./gradlew build` passes; server log shows all three mods; a scripted test shows the server running well above 20 TPS.
2. **Hook.** Mixin + `RLSkeletonGoal` with a hard-coded policy (e.g. always strafe left, release when drawn, lead 0.5 s).
   *Check:* in a dev client, a spawned skeleton visibly follows the hard-coded policy; changing its held item to a sword gives vanilla melee and back to a bow restores our goal; no vanilla bow goal reappears (log the goal list).
3. **Bridge + arena.** Arena, episodes, reset, `EnvBridge`, Python env; random policy end to end.
   *Check:* `gymnasium.utils.env_checker` passes; 1,000 random episodes complete without hangs; measured decision steps/s for 1, 4 and 6 servers recorded in `DECISIONS.md`.
4. **Opponent.** Carpet fake player + controller + curriculum levels.
   *Check (do first):* compare fake player vs. real player against a vanilla skeleton: knockback, shield blocking arrows, sword cooldown, damage. Record findings; if they differ meaningfully, stop and report options (Puppet Players, custom fake player). Then: each curriculum level behaves as specified (short recorded demo or logs).
5. **Baseline.** `vanilla` mode evaluation.
   *Check:* `evaluate.py` produces vanilla metrics for levels 1–5 on Normal and Hard.
6. **Train v1.** PPO through the curriculum (start at level 1; move up when win rate or hit rate plateaus).
   *Check:* learning curves rise; at level 1 the skeleton reliably hits a stationary target; evaluation vs. vanilla at each level.
7. **Deploy.** ONNX export + `infer` mode.
   *Check:* ONNX matches PyTorch outputs; in a normal survival world, skeletons with bows run the policy with no Python running; evaluation in `infer` mode matches training-time evaluation.
8. **Cover (stretch).** Arenas with walls and pillars; retrain or fine-tune; check for line-of-sight behavior.

## 15. Things to watch

- Blocking the server tick thread during lockstep must not trip the server watchdog; disable or extend the watchdog (`max-tick-time`) on training servers.
- Make sure no other mobs exist in the arena (spawning off, arena cleared on reset).
- The skeleton must keep vanilla targeting; if vanilla drops the target, `RLSkeletonGoal` stops.
- Keep vanilla spread, arrow speed, damage and fire interval identical between RL and vanilla, so comparisons isolate decision-making.
- Seed everything (Python, Java arena RNG, opponent RNG) from the episode seed.
