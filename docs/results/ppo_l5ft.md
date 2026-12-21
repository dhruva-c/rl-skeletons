# PPO level-5 fine-tune (M6 part 3, current best policy)

> Re-measured in M7 after two determinism fixes: see `m7_deploy.md` for the current numbers (differences are within noise).

Run `l5ft`: continued from `curriculum` (33.0M steps) on curriculum level 5 (opponent level 1–4 drawn per episode) on Hard, learning rate 1e-4 (was 3e-4), 8.0M steps, 65 min on 4 servers; 41.0M steps in total. Evaluated deterministically with `trainer/evaluate.py --policy ppo --model runs/l5ft/model.zip` on the same seeds as `vanilla_baseline.md` (500 episodes per cell). Columns as in that file.

| difficulty | level | episodes | win_rate | loss_rate | timeout_rate | hit_rate | arrows_per_episode | blocked_rate | damage_dealt | damage_taken | time_to_kill_s | engagement_distance |
|---|---|---|---|---|---|---|---|---|---|---|---|---|
| hard | 1 | 500 | 0.986 | 0.0 | 0.014 | 0.998 | 5.07 | 0.0 | 19.9 | 0.0 | 10.25 | 14.22 |
| hard | 2 | 500 | 0.448 | 0.552 | 0.0 | 0.902 | 4.03 | 0.0 | 18.64 | 15.57 | 7.51 | 6.13 |
| hard | 3 | 500 | 0.308 | 0.692 | 0.0 | 0.587 | 4.8 | 0.0 | 14.4 | 14.68 | 10.71 | 6.29 |
| hard | 4 | 500 | 0.358 | 0.642 | 0.0 | 0.591 | 4.88 | 0.014 | 14.13 | 13.66 | 11.47 | 6.42 |
| hard | 5 | 500 | 0.514 | 0.484 | 0.002 | 0.76 | 4.66 | 0.003 | 16.71 | 11.33 | 9.65 | 8.22 |
| normal | 1 | 500 | 0.928 | 0.0 | 0.072 | 0.654 | 12.01 | 0.0 | 19.88 | 0.0 | 33.64 | 12.45 |
| normal | 2 | 500 | 0.0 | 1.0 | 0.0 | 0.835 | 2.49 | 0.0 | 8.33 | 17.88 |  | 5.88 |
| normal | 3 | 500 | 0.016 | 0.984 | 0.0 | 0.521 | 3.31 | 0.0 | 6.88 | 17.75 | 16.12 | 5.87 |
| normal | 4 | 500 | 0.024 | 0.976 | 0.0 | 0.505 | 3.42 | 0.009 | 6.74 | 16.85 | 17.83 | 5.99 |
| normal | 5 | 500 | 0.224 | 0.762 | 0.014 | 0.624 | 4.93 | 0.001 | 9.97 | 13.51 | 30.96 | 9.29 |
