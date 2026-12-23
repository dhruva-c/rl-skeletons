# RL Skeletons

A Fabric mod for Minecraft Java Edition that replaces the vanilla skeleton's bow AI with a PPO-trained policy, plus the Python trainer and server tooling to train it.

**Read `docs/V1_SPEC.md` before doing anything.** It is the source of truth for v1: design, interfaces, milestones and acceptance checks.

## How to work here

- Work one milestone at a time (spec §14). Run its acceptance checks, commit, report results, and wait for Dhruva before starting the next.
- Verify every Minecraft class, method and field name against the decompiled sources of the pinned version (`./gradlew genSources` in `mod/`) before using it. The spec's names are from memory. If the source differs, follow the source and note it in `docs/DECISIONS.md`.
- Don't change a design decision without asking. Record approved changes, pinned versions and measured numbers in `docs/DECISIONS.md`.
- Don't build anything listed as out of scope in spec §0.5.
- Keep tunable values in config, not code.
- Dhruva is learning RL and Minecraft modding through this project: when you finish a milestone, briefly explain what you built and any non-obvious choices.

## Layout

- `mod/` Fabric mod (Java, Gradle, Loom)
- `trainer/` Python: Gymnasium env, bridge client, training, eval, ONNX export
- `server/` server template, arena setup, launch scripts
- `runs/` logs and checkpoints (gitignored)
- `docs/` spec and decisions log

## Commands

- Build mod: `cd mod && ./gradlew build`
- Decompile Minecraft for name lookups: `cd mod && ./gradlew genSources` (sources jar under `mod/.gradle/loom-cache/minecraftMaven/`)
- Build server template (after version or mod changes): `server/setup.sh`
- Start N training servers: `server/launch.sh N` (recreates `server/instances/0..N-1`)
- Stop servers: `server/stop.sh`
- Send an RCON command: `python3 server/rcon.py --port 25700 --password rlskeletons <command>` (ports/password in `server/config.env`)
- TPS check: `python3 server/tps_check.py [--instance 0]`
- M2 hook check: `MOD_CONFIG=$PWD/server/checks/m2_mod_config.json server/launch.sh 1 && python3 server/checks/m2_hook_check.py && server/stop.sh`
- Dev client: `cd mod && ./gradlew runClient` (mod config at `mod/run/config/rlskeletons.json`)
- Python env: `cd trainer && uv venv --python 3.12 .venv && uv pip install --python .venv -r requirements.txt`
- M3 env check (server running): `cd trainer && .venv/bin/python check_env.py`
- Random-policy rollout: `server/launch.sh 4 && cd trainer && .venv/bin/python random_rollout.py --servers 4 --episodes 1000`
- M4 fake-vs-real player comparison: `MOD_CONFIG=$PWD/server/checks/m4_mod_config.json server/launch.sh 1`, then `python3 server/checks/m4_player_compare.py --fake fakecmp`; for a real player, join `127.0.0.1:25600` with `cd mod && ./gradlew runClient --args="--quickPlayMultiplayer 127.0.0.1:25600"` (run `whitelist off` over RCON first), then `--player <name>`; `--summarize` compares
- M4 opponent level check (4 servers running): `cd trainer && .venv/bin/python opponent_check.py --servers 4 --episodes 16`
- Throughput benchmark (1/4/6 servers, sprint vs rate): `server/checks/m3_benchmark.sh [seconds_per_run] [cooldown]` → `runs/bench/`
- Train (servers running, plugged in): `cd trainer && caffeinate -i .venv/bin/python train.py --servers 4 --curriculum 1 --total-timesteps 3000000 --run-name <name>` → `runs/<name>/` (model.zip, vecnormalize.pkl, checkpoints/, tb/, config.json); `--load runs/<name>/model.zip` resumes; `--auto-curriculum --max-level 4` for the full curriculum
- Vanilla baseline: `MOD_CONFIG=$PWD/server/vanilla_mod_config.json server/launch.sh 4 && cd trainer && .venv/bin/python evaluate.py --policy vanilla --servers 4` → `runs/eval/vanilla/` (500 episodes × levels 1–5 × Normal/Hard, ~10 min)
- Evaluate a trained policy (train-mode servers): `cd trainer && .venv/bin/python evaluate.py --policy ppo --model ../runs/<name>/model.zip --servers 4 --name <name>` → `runs/eval/<name>/` (same seeds as the vanilla baseline)
- Export the policy and bundle it in the mod: `cd trainer && .venv/bin/python export_onnx.py --model ../runs/<name>/model.zip --install` (writes `policy.json`, which the mod runs in plain Java, and `policy.onnx` for inspection; then rebuild the mod and `server/setup.sh`)
- Evaluate the deployed policy inside the mod: `MOD_CONFIG=$PWD/server/infer_eval_mod_config.json server/launch.sh 4 && cd trainer && .venv/bin/python evaluate.py --policy infer --servers 4 --name <name>_infer`
- M7 survival-world check (no Carpet, no Python; uses instance ports 0): `python3 server/checks/m7_survival_check.py`
- Cover arenas (M8): add `--cover-prob P` to `train.py` or `evaluate.py` (fraction of episodes with a cover layout; 0 = flat arena, the default). Layout settings `cover_*` in the mod config
- M8 training (stronger shield opponent): `MOD_CONFIG=$PWD/server/m8_train_mod_config.json server/launch.sh 4 && cd trainer && caffeinate -i .venv/bin/python train.py --servers 4 --curriculum 5 --load ../runs/l5ft/model.zip --learning-rate 1e-4 --cover-prob 0.7 --total-timesteps 12000000 --run-name m8` (results: `docs/results/m8_training.md`)
- TensorBoard: `tensorboard --logdir runs/`

## Environment

macOS on Apple M4 (10 cores, 24 GB). CPU only. Python in a virtual environment under `trainer/`.
