# PPO level-1 policy (M6 part 1)

Run `l1`: PPO trained 3,006,464 steps on curriculum level 1 only (stationary opponent), 4 servers, 28 min, commit b43fb11 + M6 code. Evaluated deterministically with `trainer/evaluate.py --policy ppo --model runs/l1/model.zip` on the same seeds as `vanilla_baseline.md` (500 episodes per cell). Columns as in that file. Levels 2–5 were never seen in training; they are shown to set the starting point for part 2.

| difficulty | level | episodes | win_rate | loss_rate | timeout_rate | hit_rate | arrows_per_episode | blocked_rate | damage_dealt | damage_taken | time_to_kill_s | engagement_distance |
|---|---|---|---|---|---|---|---|---|---|---|---|---|
| hard | 1 | 500 | 1.0 | 0.0 | 0.0 | 0.995 | 5.09 | 0.0 | 20.0 | 0.0 | 9.68 | 11.83 |
| hard | 2 | 500 | 0.01 | 0.99 | 0.0 | 0.787 | 2.32 | 0.0 | 11.35 | 17.55 | 5.24 | 5.57 |
| hard | 3 | 500 | 0.002 | 0.998 | 0.0 | 0.294 | 2.48 | 0.0 | 4.54 | 17.82 | 7.8 | 5.56 |
| hard | 4 | 500 | 0.006 | 0.994 | 0.0 | 0.256 | 2.44 | 0.006 | 3.82 | 16.89 | 7.98 | 5.76 |
| hard | 5 | 500 | 0.24 | 0.76 | 0.0 | 0.656 | 3.04 | 0.001 | 9.94 | 13.37 | 9.3 | 7.79 |
| normal | 1 | 500 | 0.996 | 0.0 | 0.004 | 0.774 | 10.09 | 0.0 | 20.0 | 0.0 | 28.56 | 8.45 |
| normal | 2 | 500 | 0.0 | 1.0 | 0.0 | 0.719 | 1.62 | 0.0 | 4.7 | 17.34 |  | 5.59 |
| normal | 3 | 500 | 0.0 | 1.0 | 0.0 | 0.257 | 1.82 | 0.0 | 1.85 | 17.79 |  | 5.57 |
| normal | 4 | 500 | 0.0 | 1.0 | 0.0 | 0.22 | 1.79 | 0.01 | 1.53 | 16.95 |  | 5.75 |
| normal | 5 | 500 | 0.23 | 0.768 | 0.002 | 0.623 | 3.57 | 0.0 | 6.69 | 13.37 | 26.96 | 7.59 |
