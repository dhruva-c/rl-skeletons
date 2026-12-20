# Vanilla skeleton baseline (M5)

Vanilla bow AI against the scripted opponent; 500 episodes per cell, seeds `1000000 + level·100000 + k` (k < 500), the same seeds on both difficulties. Rates are fractions of episodes; damage is the mean per episode (opponent has 20 HP); time to kill is the mean over wins (s); engagement distance is the mean distance over decision steps (blocks). Produced by `trainer/evaluate.py --policy vanilla` (2026-12-20).

| difficulty | level | episodes | win_rate | loss_rate | timeout_rate | hit_rate | arrows_per_episode | blocked_rate | damage_dealt | damage_taken | time_to_kill_s | engagement_distance |
|---|---|---|---|---|---|---|---|---|---|---|---|---|
| hard | 1 | 500 | 1.0 | 0.0 | 0.0 | 0.989 | 5.14 | 0.0 | 20.0 | 0.0 | 9.7 | 11.36 |
| hard | 2 | 500 | 0.316 | 0.684 | 0.0 | 0.893 | 3.58 | 0.0 | 17.34 | 17.07 | 7.4 | 5.23 |
| hard | 3 | 500 | 0.222 | 0.778 | 0.0 | 0.513 | 4.3 | 0.0 | 11.91 | 16.52 | 10.15 | 5.14 |
| hard | 4 | 500 | 0.22 | 0.78 | 0.0 | 0.513 | 4.42 | 0.002 | 12.01 | 15.43 | 10.87 | 5.27 |
| hard | 5 | 500 | 0.416 | 0.584 | 0.0 | 0.714 | 4.35 | 0.0 | 15.15 | 12.59 | 9.39 | 6.75 |
| normal | 1 | 500 | 0.954 | 0.0 | 0.046 | 0.664 | 11.9 | 0.0 | 20.0 | 0.0 | 32.91 | 10.77 |
| normal | 2 | 500 | 0.002 | 0.998 | 0.0 | 0.826 | 2.26 | 0.0 | 7.53 | 17.92 | 13.2 | 5.14 |
| normal | 3 | 500 | 0.006 | 0.994 | 0.0 | 0.472 | 2.83 | 0.0 | 5.34 | 17.95 | 15.17 | 5.05 |
| normal | 4 | 500 | 0.012 | 0.988 | 0.0 | 0.474 | 2.96 | 0.003 | 5.62 | 16.92 | 15.16 | 5.16 |
| normal | 5 | 500 | 0.226 | 0.768 | 0.006 | 0.648 | 4.65 | 0.0 | 9.63 | 13.61 | 30.43 | 8.14 |

![engagement distance](vanilla_engagement_distance.png)
