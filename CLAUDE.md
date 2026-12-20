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

Fill these in as they are created:

- Build mod: `cd mod && ./gradlew build`
- Start N training servers: `server/launch.sh N`
- Stop servers: `server/stop.sh`
- Train: `cd trainer && python train.py --servers N --curriculum 1 --run-name <name>`
- Evaluate: `cd trainer && python evaluate.py ...`
- Export: `cd trainer && python export_onnx.py ...`
- TensorBoard: `tensorboard --logdir runs/`

## Environment

macOS on Apple M4 (10 cores, 24 GB). CPU only. Python in a virtual environment under `trainer/`.
