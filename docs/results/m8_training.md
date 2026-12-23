# M8 cover training: results

Run `m8`: fine-tuned from `l5ft` (and its VecNormalize) for 12M steps (41.0M → 53.0M total) at
curriculum level 5, learning rate 1e-4, `--cover-prob 0.7`, against the **stronger shield opponent**
in `server/m8_train_mod_config.json` (`opponent_shield_prob` [0.2, 0.9], `opponent_shield_min_distance`
3.5; old: [0, 0.6] and 6). 4 servers, 6,063 s (≈ 2,000 steps/s). Rolling training win rate ≈ 0.45 → ≈ 0.52.

All evaluations: the same 5,000 seeds as before (500 per level × difficulty). "Old opp" = the default
opponent config (all earlier results); "new opp" = the training opponent. Shields exist only at level 4
(and in the level-4 quarter of level 5), so levels 1–3 are identical under both. Cover layouts use the
fixed cover RNG (see `DECISIONS.md`), so the cover numbers below replace the part-1 baseline's.

## Win rate

| cell | vanilla flat | vanilla cover | l5ft flat | **m8 flat** | l5ft cover | **m8 cover** | l5ft flat, new opp | **m8 flat, new opp** | l5ft cover, new opp | **m8 cover, new opp** |
|---|---|---|---|---|---|---|---|---|---|---|
| Hard L1 | 1.0 | 0.998 | 0.986 | 0.994 | 0.642 | 0.934 | 0.986 | 0.994 | 0.642 | 0.934 |
| Hard L2 | 0.316 | 0.166 | 0.464 | 0.45 | 0.406 | 0.424 | 0.464 | 0.45 | 0.406 | 0.424 |
| Hard L3 | 0.222 | 0.158 | 0.346 | 0.344 | 0.326 | 0.368 | 0.346 | 0.344 | 0.326 | 0.368 |
| Hard L4 | 0.22 | 0.134 | 0.348 | 0.384 | 0.362 | 0.366 | 0.27 | 0.302 | 0.256 | 0.264 |
| Hard L5 | 0.416 | 0.354 | 0.53 | 0.536 | 0.42 | 0.504 | 0.498 | 0.53 | 0.386 | 0.458 |
| Normal L1 | 0.954 | 0.82 | 0.926 | 0.93 | 0.422 | 0.814 | 0.926 | 0.93 | 0.422 | 0.814 |
| Normal L2 | 0.002 | 0.006 | 0.0 | 0.0 | 0.002 | 0.0 | 0.0 | 0.0 | 0.002 | 0.0 |
| Normal L3 | 0.006 | 0.0 | 0.014 | 0.028 | 0.022 | 0.03 | 0.014 | 0.028 | 0.022 | 0.03 |
| Normal L4 | 0.012 | 0.004 | 0.024 | 0.04 | 0.036 | 0.034 | 0.006 | 0.02 | 0.01 | 0.026 |
| Normal L5 | 0.226 | 0.2 | 0.234 | 0.236 | 0.122 | 0.204 | 0.224 | 0.234 | 0.124 | 0.2 |

## Line of sight with cover (old opp): timeout / regain_s / hidden_reload

| cell | vanilla | l5ft | **m8** |
|---|---|---|---|
| Hard L1 | 0.002 / 2.47 / 0.035 | 0.358 / 8.19 / 0.029 | 0.066 / 4.23 / 0.011 |
| Hard L2 | 0.0 / 1.03 / 0.017 | 0.0 / 1.34 / 0.008 | 0.0 / 1.25 / 0.006 |
| Hard L3 | 0.0 / 0.84 / 0.021 | 0.0 / 1.14 / 0.007 | 0.0 / 1.04 / 0.01 |
| Hard L4 | 0.0 / 0.87 / 0.019 | 0.0 / 1.1 / 0.009 | 0.0 / 1.05 / 0.01 |
| Hard L5 | 0.002 / 1.09 / 0.026 | 0.08 / 2.99 / 0.016 | 0.012 / 1.66 / 0.011 |
| Normal L1 | 0.18 / 2.47 / 0.09 | 0.578 / 7.64 / 0.034 | 0.186 / 4.11 / 0.012 |
| Normal L2 | 0.0 / 1.0 / 0.014 | 0.0 / 1.32 / 0.011 | 0.0 / 1.22 / 0.01 |
| Normal L3 | 0.0 / 0.85 / 0.027 | 0.0 / 1.11 / 0.013 | 0.0 / 1.02 / 0.01 |
| Normal L4 | 0.0 / 0.89 / 0.028 | 0.0 / 1.11 / 0.009 | 0.0 / 1.05 / 0.012 |
| Normal L5 | 0.042 / 1.22 / 0.074 | 0.126 / 2.91 / 0.024 | 0.044 / 1.89 / 0.014 |

## Shields (level 4, blocked share of arrows): l5ft → m8

| cell | old opp flat | old opp cover | new opp flat | new opp cover |
|---|---|---|---|---|
| Hard L4 | 0.012 → 0.015 | 0.012 → 0.011 | 0.079 → 0.082 | 0.088 → 0.089 |
| Normal L4 | 0.008 → 0.01 | 0.01 → 0.009 | 0.062 → 0.062 | 0.074 → 0.075 |

## What it learned

- **Looking for a hidden target: yes.** Against a standing opponent behind cover (Hard L1), the win rate went
  0.642 → 0.934 and timeouts 36% → 7%. Mean time to regain sight went 8.2 s → 4.2 s. Vanilla is still faster
  (2.5 s) because it walks straight at the target with mob pathfinding. Normal L1 is similar: 0.42 → 0.81.
- **Moving opponents with cover:** small gains (Hard L3 0.33 → 0.37, L5 0.42 → 0.50). It still beats vanilla
  everywhere on Hard.
- **Flat arena kept** (30% of training was flat): every flat cell is equal or slightly better (Hard L4
  0.348 → 0.384, Hard L5 0.530 → 0.536).
- **Shields: not learned.** The blocked share at L4 is unchanged (≈ 0.08–0.09 against the new opponent). L4
  wins rose by about as much as against the old opponent (+0.03), so that gain is general skill, not
  shield play. Likely reasons: shields appear in only a quarter of level-5 episodes and block about 9% of
  arrows there. A blocked arrow costs only the miss penalty (−0.02) plus time. And the opponent keeps the
  shield up for the whole draw, so the only counters are flanking or closing in, which are hard to find
  by chance.
- **Hiding while reloading: not learned** (about 1% of reload time out of sight, the same as before
  training and below vanilla's 2–3%, which comes from vanilla's path-following).
- Normal L2–L4 stay near 0 for everyone. That predates M8: the Normal-difficulty attack interval is
  40 ticks.

## Deployment checks (m8 policy bundled in the mod)

- Export: max logit difference vs PyTorch 7.25e-5, argmax agreement 1.000000 on 40,001 inputs (both
  the ONNX and plain-Java MLP math).
- In-mod inference vs the PyTorch policy, same seeds, old opponent: flat **4,988 / 5,000** identical
  (M7 had 4,984), cover **4,923 / 5,000**. All 77 cover differences and 11 of the 12 flat ones are
  lost-target episodes (the known M7 difference: training keeps deciding with no target, the deployed
  policy skips). The remaining flat episode (Normal L4 seed 1,400,044) diverges mid-episode with the
  same outcome; the likely cause is a float32 near-tie between two action logits (about 1.5M decisions
  per run vs 40,001 checked at export). Not confirmed.

- In-mod win rate with cover: Hard L1–L5 0.936, 0.424, 0.368, 0.366, 0.502.
- Cover determinism after the RNG fix: 180 / 180 identical on 2 vs 4 servers (`cover_prob` 0.7, cover
  rate 0.71).
- M7 survival check (no Carpet, real world): 8 / 8.

Eval directories: `runs/eval/m8eval_*` (gitignored).
