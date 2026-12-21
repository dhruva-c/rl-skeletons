# PPO curriculum policy (M6 part 2)

Run `curriculum`: continued from `l1` (3.0M steps at level 1) with `--auto-curriculum --max-level 4` on Hard: level 2 for 2.4M steps (resumed once, see DECISIONS), level 3 for 1.0M, level 4 for 26.6M; 33.0M steps total, 4.8 h on 4 servers. Evaluated deterministically with `trainer/evaluate.py --policy ppo --model runs/curriculum/model.zip` on the same seeds as `vanilla_baseline.md` (500 episodes per cell). Columns as in that file.

| difficulty | level | episodes | win_rate | loss_rate | timeout_rate | hit_rate | arrows_per_episode | blocked_rate | damage_dealt | damage_taken | time_to_kill_s | engagement_distance |
|---|---|---|---|---|---|---|---|---|---|---|---|---|
| hard | 1 | 500 | 0.154 | 0.0 | 0.846 | 0.865 | 2.72 | 0.0 | 12.75 | 0.0 | 33.36 | 21.54 |
| hard | 2 | 500 | 0.33 | 0.67 | 0.0 | 0.893 | 3.82 | 0.0 | 18.09 | 16.58 | 7.3 | 6.08 |
| hard | 3 | 500 | 0.28 | 0.72 | 0.0 | 0.596 | 4.49 | 0.0 | 13.89 | 15.46 | 9.94 | 6.3 |
| hard | 4 | 500 | 0.296 | 0.704 | 0.0 | 0.584 | 4.58 | 0.013 | 13.77 | 14.27 | 10.44 | 6.55 |
| hard | 5 | 500 | 0.252 | 0.562 | 0.186 | 0.715 | 3.92 | 0.003 | 14.5 | 12.18 | 14.06 | 15.77 |
| normal | 1 | 500 | 0.012 | 0.0 | 0.988 | 0.559 | 2.96 | 0.0 | 6.25 | 0.0 | 45.43 | 20.96 |
| normal | 2 | 500 | 0.0 | 1.0 | 0.0 | 0.797 | 2.42 | 0.0 | 7.68 | 17.87 |  | 5.9 |
| normal | 3 | 500 | 0.012 | 0.988 | 0.0 | 0.534 | 3.15 | 0.0 | 6.75 | 17.85 | 16.42 | 5.96 |
| normal | 4 | 500 | 0.008 | 0.992 | 0.0 | 0.519 | 3.21 | 0.009 | 6.59 | 16.79 | 20.0 | 6.15 |
| normal | 5 | 500 | 0.004 | 0.766 | 0.23 | 0.592 | 2.83 | 0.002 | 6.57 | 13.49 | 25.08 | 15.8 |
