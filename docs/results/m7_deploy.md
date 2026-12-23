# Deployed policy in infer mode (M7)

> The bundled policy is now `runs/m8` (M8, cover training); its deployment checks are in `m8_training.md`. This page records the `l5ft` deployment.

Policy: `runs/l5ft/model.zip` (41.0M steps), exported with `trainer/export_onnx.py` to
`mod/src/main/resources/rlskeletons/policy.json` (90 KB) and bundled in the mod jar (118 KB in total).

**Update 2026-12-22:** the mod first ran the policy with ONNX Runtime (`policy.onnx`, 57 MB jar). It now
evaluates the same network in plain Java (`ai/MlpModel`; see DECISIONS.md, "M7 follow-up"). All checks were
re-run: the export check below includes the numpy copy of the Java math, the infer evaluation gives
**5,000 / 5,000 episodes identical to the ONNX Runtime run** (so the comparison with PyTorch below is
unchanged), and the survival check passes 8 / 8. The numbers below that changed are marked.

## Export check (ONNX vs. PyTorch)

40,001 observations (20,000 uniform in [−1, 1], 20,000 random 0/1, all-zeros): max |ONNX − PyTorch|
logit difference 7.5e-5 (logits reach ~55), max log-prob difference vs. SB3's own distribution 1.3e-4,
**argmax agreement with SB3 `predict(deterministic=True)` 100%**. The numpy copy of the Java math
(`policy.json`): max logit difference 8.0e-5, log-prob difference 1.35e-4, argmax agreement 100%.
Five of these inputs and their expected logits are stored in `policy.json`; the mod re-runs them when it
loads the policy.

## Infer mode vs. training-time evaluation

Same 5,000 seeds as `vanilla_baseline.md` (500 per level and difficulty), 4 servers.
- `--policy ppo`: servers in train mode, actions from the PyTorch model in Python.
- `--policy infer`: servers in infer mode with the arena on (`infer_arena`), actions from the bundled
  policy network inside the mod; Python only resets episodes and records results.

**4,984 / 5,000 episodes are identical** (every tick: outcome, length, every arrow, damage, distance).
All 16 that differ are episodes in which the skeleton lost its target (beyond the 16-block follow range).
There, training keeps making decisions with no target, while the deployed policy has nothing to observe
and skips them; every episode that never lost its target matches exactly (4,971 / 4,971).

Infer-mode results (the PPO-path table differs only in those 16 episodes; win rates within 0.002):

| difficulty | level | episodes | win_rate | loss_rate | timeout_rate | hit_rate | arrows_per_episode | blocked_rate | damage_dealt | damage_taken | time_to_kill_s | engagement_distance |
|---|---|---|---|---|---|---|---|---|---|---|---|---|
| hard | 1 | 500 | 0.986 | 0.0 | 0.014 | 0.997 | 5.06 | 0.0 | 19.87 | 0.0 | 10.12 | 14.38 |
| hard | 2 | 500 | 0.464 | 0.536 | 0.0 | 0.914 | 4.01 | 0.0 | 18.67 | 15.27 | 7.41 | 6.15 |
| hard | 3 | 500 | 0.346 | 0.654 | 0.0 | 0.611 | 4.83 | 0.0 | 14.88 | 14.48 | 10.56 | 6.29 |
| hard | 4 | 500 | 0.348 | 0.652 | 0.0 | 0.595 | 4.8 | 0.012 | 14.33 | 13.24 | 10.98 | 6.44 |
| hard | 5 | 500 | 0.53 | 0.47 | 0.0 | 0.769 | 4.75 | 0.003 | 17.04 | 11.0 | 9.59 | 7.98 |
| normal | 1 | 500 | 0.924 | 0.0 | 0.076 | 0.654 | 12.08 | 0.0 | 20.0 | 0.0 | 33.51 | 12.32 |
| normal | 2 | 500 | 0.0 | 1.0 | 0.0 | 0.841 | 2.52 | 0.0 | 8.5 | 17.87 |  | 5.87 |
| normal | 3 | 500 | 0.014 | 0.986 | 0.0 | 0.521 | 3.34 | 0.0 | 6.93 | 17.72 | 15.47 | 5.85 |
| normal | 4 | 500 | 0.024 | 0.976 | 0.0 | 0.522 | 3.47 | 0.008 | 7.09 | 16.98 | 18.13 | 5.97 |
| normal | 5 | 500 | 0.234 | 0.754 | 0.012 | 0.637 | 5.04 | 0.001 | 10.47 | 13.45 | 30.47 | 9.13 |

Vanilla on the same seeds (re-run with the M7 mod: 5,000 / 5,000 episodes identical to `vanilla_baseline.md`):
win rate Hard L1–L5 1.00 / 0.32 / 0.22 / 0.22 / 0.42, Normal 0.95 / 0.00 / 0.01 / 0.01 / 0.23.

These numbers replace the ones in `ppo_l5ft.md`, which were measured before two determinism fixes
(see DECISIONS.md, 2026-12-21); the differences are within run-to-run noise (Hard L2–L5 win
0.45/0.31/0.36/0.51 then, 0.46/0.35/0.35/0.53 now).

## Survival world (`server/checks/m7_survival_check.py`): 8 / 8

Normal world generation, Hard, the mod's default config (mode infer, bundled policy), no Carpet in the
mods folder, no Python running, bridge port closed. Three skeletons from a plain `/summon` (equipped
like natural spawns) and a stationary iron golem: all three got `RLSkeletonGoal` (never the vanilla bow
goal), the policy made 150 decisions in 15 s with ONNX Runtime and the skeletons fired 14 arrows
(golem 100 → 48 HP); re-run with the plain-Java network: 223 decisions, 21 shots (golem 100 → 69 HP).
The counts vary run to run because the survival world isn't seeded.

Inference cost: **~3.9 µs per decision in plain Java** (batch of 1, after JIT warm-up), previously
~8 µs with ONNX Runtime (one thread, batch of 1), against a 50,000 µs tick.
