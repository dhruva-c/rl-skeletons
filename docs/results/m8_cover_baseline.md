# M8 cover arenas: baseline before cover training

> **Superseded numbers:** these layouts came from the cover RNG before its seed-mixing fix (see
> `DECISIONS.md`, 2026-12-22, M8 training setup). The same comparison on the fixed layouts, plus the
> trained policy, is in `m8_training.md`. The conclusions are unchanged.

Every episode in a cover arena (`evaluate.py --cover-prob 1`), the same 5,000 seeds as the flat
evaluations (500 per level and difficulty). Vanilla = `server/vanilla_mod_config.json`; policy = the
deployed `l5ft` network in infer mode (never trained with cover). Cover defaults: 8–16 pillars (1×1 or
2×2), 5–10 walls of length 3–8, 3 blocks tall, at least 3 blocks from the arena walls (about 50–90 block
columns in the 40×40 arena).

Columns are **vanilla / policy** unless marked. Line-of-sight (LOS) metrics: `los_fraction` = share of
ticks the skeleton could see the opponent; `regain_s` = mean time to see it again after losing sight;
`hidden_reload` = share of reload time (one attack interval after each shot) spent out of the
opponent's sight.

| difficulty | level | vanilla win flat / cover | policy win flat / cover | timeout | hit rate | los_fraction | regain_s | hidden_reload | engagement distance |
|---|---|---|---|---|---|---|---|---|---|
| hard | 1 | 1.0 / 0.988 | 0.986 / 0.622 | 0.012 / 0.378 | 0.968 / 0.96 | 0.775 / 0.646 | 2.61 / 8.2 | 0.041 / 0.031 | 10.11 / 17.22 |
| hard | 2 | 0.316 / 0.186 | 0.464 / 0.422 | 0.0 / 0.0 | 0.88 / 0.893 | 0.902 / 0.93 | 0.96 / 1.19 | 0.018 / 0.007 | 5.15 / 6.08 |
| hard | 3 | 0.222 / 0.124 | 0.346 / 0.302 | 0.0 / 0.0 | 0.579 / 0.586 | 0.895 / 0.939 | 0.87 / 1.11 | 0.022 / 0.008 | 5.06 / 5.96 |
| hard | 4 | 0.22 / 0.148 | 0.348 / 0.326 | 0.0 / 0.0 | 0.583 / 0.597 | 0.905 / 0.942 | 0.8 / 1.09 | 0.023 / 0.006 | 5.2 / 6.18 |
| hard | 5 | 0.416 / 0.356 | 0.53 / 0.438 | 0.006 / 0.086 | 0.775 / 0.737 | 0.874 / 0.86 | 1.36 / 3.21 | 0.022 / 0.015 | 6.71 / 11.57 |
| normal | 1 | 0.954 / 0.78 | 0.924 / 0.438 | 0.22 / 0.562 | 0.645 / 0.605 | 0.749 / 0.672 | 2.22 / 7.8 | 0.105 / 0.033 | 9.84 / 14.82 |
| normal | 2 | 0.002 / 0.002 | 0.0 / 0.0 | 0.0 / 0.0 | 0.803 / 0.818 | 0.899 / 0.928 | 0.99 / 1.17 | 0.018 / 0.012 | 5.09 / 5.88 |
| normal | 3 | 0.006 / 0.0 | 0.014 / 0.03 | 0.0 / 0.0 | 0.554 / 0.559 | 0.895 / 0.938 | 0.92 / 1.05 | 0.025 / 0.01 | 4.98 / 5.68 |
| normal | 4 | 0.012 / 0.002 | 0.024 / 0.032 | 0.0 / 0.0 | 0.534 / 0.547 | 0.906 / 0.942 | 0.83 / 1.06 | 0.022 / 0.008 | 5.13 / 5.87 |
| normal | 5 | 0.226 / 0.208 | 0.234 / 0.116 | 0.032 / 0.134 | 0.653 / 0.637 | 0.857 / 0.857 | 1.23 / 3.36 | 0.072 / 0.022 | 8.02 / 11.69 |

Takeaways:
- **The policy still beats vanilla against moving opponents with cover** (Hard L2–L4 win 0.42 / 0.30 /
  0.33 vs vanilla 0.19 / 0.12 / 0.15). Cover hurts both about equally there.
- **Against a stationary opponent (L1) the policy breaks down:** Hard win 0.62 vs vanilla 0.99, with 38%
  timeouts. It learned to fight from about 14 blocks and, when cover blocks the shot, it doesn't go
  looking: it regains sight after 8.2 s on average vs 2.6 s for vanilla (whose bow goal walks toward a
  target it can't see).
- **Neither uses cover while reloading** (hidden_reload 0.6–4%): neither hides between shots.
- These are the numbers cover training has to beat.

Checks: with `cover_prob` 0 (the default), flat episodes are unchanged by the M8 code: 5,000 / 5,000
identical for vanilla (vs `vanilla_v2`) and for the deployed policy (vs the M7 infer run). Cover episodes
replay identically from their seed (120 / 120, also with a different number of servers).
