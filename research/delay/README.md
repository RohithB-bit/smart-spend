# SmartSpend | Confirmation timing experiment

**Decision.** Retain the current Android behaviour. Early questions improve timing in several simulated settings, but the final reported alert level can be less accurate. This is an offline model of ambiguous debits. Neither a bank feed nor SMS delivery nor observed student behaviour is part of the test.

## Why timing could matter

Imagine a Rs. 1,000 limit, Rs. 700 of confirmed spending and an unresolved Rs. 60 debit. Both Rs. 700 and Rs. 760 are below the warning level. If another Rs. 50 payment arrives, only one interpretation reaches Rs. 800. A question at Rs. 700 can resolve the next decision if a reply takes one message arrival. A question after the Rs. 50 arrives may be too late.

## Results at equal question volume

Original grid, one-arrival delay. Every policy asked exactly 122,880 questions across 163,840 histories. Rows are means of three runs, rounded to whole events. There were 180,468 true alert events per run.

| Policy | On time | Missed | Unmatched | Histories with wrong final band |
|---|---:|---:|---:|---:|
| Threshold only | 76,634 | 103,834 | 44,004 | 40,186 |
| Threshold with deadline | 78,747 | 101,721 | 45,588 | 38,137 |
| Early with deadline | 82,256 | 98,212 | 36,392 | 42,056 |
| Eager with deadline | 75,868 | 104,600 | 32,173 | 48,454 |

Early versus threshold raised on-time recall from 42.46% to 45.58% and reduced unmatched events by about 7,612. Wrong final bands increased by about 1,870. Against the deadline-only control, early prompted 3,509 additional timely matches. Eager had the fewest unmatched events. At this budget, the early policy still missed over half of true crossings. A real system requires a mechanism for later correction.

| Sensitivity at 122,880 prompts | Threshold on time | Early on time | Threshold unmatched | Early unmatched |
|---|---:|---:|---:|---:|
| Original grid, two arrivals | 63,654 | 68,408 | 43,591 | 44,281 |
| Original grid, mixed replies | 81,026 | 81,812 | 37,456 | 33,524 |
| Alternate grid, one arrival | 87,206 | 94,038 | 45,472 | 35,573 |
| Alternate grid, mixed replies | 94,662 | 96,558 | 35,973 | 30,666 |

Two-arrival delay increased unmatched events on the original grid. In the mixed setting on that grid, deadline-only had 82,762 timely events, more than early. With immediate replies the early rule is disabled by design. Under complete silence no rule can resolve a payment through an answer. The original-grid one-arrival comparison without matching used about 301,698 questions for threshold and 291,334 for early. Do not mix the unrestricted and matched findings.

## Protocol

- A history contains seven arrivals with confirmed amounts a,b,c,d and an ambiguous candidate after each of the first three. Each candidate either repeats that expense or is a separate purchase. Enumerate all eight truth patterns, 80 starting totals (0 through 79) and four independent choices for each amount. Grid 0 uses 2, 6, 12 and 20. Grid 1 uses 1, 3, 9 and 35. The limit is 100 units. No negative entries or period resets occur.
- For every candidate, simulate a possible wrong reply with probabilities 5%, 15% and 35% by arrival position. These assumptions are illustrative. Use fixed seeds 41, 72 and 103 and identical per-item replies across policies. NOW, ONE and TWO use delays of zero, one and two arrivals. MIXED combines 25% immediate, 50% one arrival, 15% two arrivals and 10% silent. SILENT gives no replies. A delayed reply is processed before the decision at its due arrival. Each candidate can be asked once, with multiple outstanding questions allowed.
- THRESHOLD asks largest first when the next actions for minimum and maximum spending differ. DEADLINE adds a cutoff if the expected reply is beyond the last arrival. EARLY adds at most one proactive question per arrival when the bounds agree but a further debit of up to ten units could separate them. EAGER asks at the first opportunity subject to the cutoff. The assumed lag is zero for NOW, two for TWO and one otherwise. The study grants knowledge of the seven-arrival horizon and the delay regime, never the next amount, true label or individual reply delay. Real users do not supply a known arrival horizon.
- Caps run from zero to three per history. For each policy, raise caps in a common randomly shuffled history order until the total question count reaches the selected budget. Use prompt counts alone for calibration. Replay the assigned caps to verify the matched result. This is a retrospective comparison at equal aggregate cost. Different histories may receive different caps. It does not imply that an online scheduler can guarantee that budget. Unrestricted runs permit three questions.
- The initial 204,800 target exceeded the available useful questions for some deadline policies. For example the original grid, TWO, seed 41 allowed 166,595 deadline prompts. We lowered the common budgets to 81,920 and 122,880. A supplementary 163,840 comparison appears only when achievable for all policies and seeds. This exploratory analysis needs evaluation with a frozen policy on new inputs.
- Score on time only when level and arrival match the independently computed first crossing. A jump to 100 from below 80 triggers only 100. A wrong level can count both missed and unmatched. The final band compares the last alert level to the true ending band, not the exact ledger balance. Open items include unanswered and unasked candidates. Equal prompt counts do not imply equal attention or equal work at ledger close.

## Reproduction

From the repository root on Windows with JDK 21 and Node 22 or later, run:

    research\delay\run.cmd
    node research/delay/summary.mjs

[DelayStudy.java](DelayStudy.java) generates [results.csv](results.csv). [summary.mjs](summary.mjs) verifies matched prompt counts, silent and immediate controls, and writes [means.csv](means.csv). The simulator checks a clean one-arrival grid against the earlier 301,624-prompt count. The three seeds repeat the same grid and are not independent student samples.

**Next experiment.** Separate provisional decisions from reconciled end-of-period totals. Compare an explicit correction after a delayed response against the current irreversible alert state. Report correction messages and additional student work alongside the initial alert metrics. Use actual elapsed-time deadlines before testing on a phone.
