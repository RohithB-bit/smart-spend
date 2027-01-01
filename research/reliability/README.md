# When does confirmation order matter?

**Decision.** Keep the reliability-weighted rule experimental. Its small reduction in combined errors in some settings comes at the cost of more missed events. Keep the current Android policy while investigating when to ask.

## Primary comparison

The grid has 163,840 constructed histories and 180,468 true warning or exhaustion events. Under a cap of two prompts per history, suppose the three candidate answers have independent error probabilities of 5%, 15% and 35%, known to the weighted policy. Numbers below are expected counts rounded to the nearest event.

| Policy | On time | Missed | Unmatched | Prompts |
|---|---:|---:|---:|---:|
| Largest first | 143,585 | 36,883 | 25,087 | 206,016 |
| Impact only | 143,326 | 37,142 | 24,383 | 208,048 |
| Reliability-weighted impact | 143,260 | 37,208 | 24,232 | 208,792 |

Against largest-first, weighting removes about 855 unmatched alerts but misses about 325 more and asks 2,776 additional questions. The combined error count falls by 0.86%. Equal caps allow different actual prompt counts. Ignoring the extra questions, the benefit disappears if missing one event costs more than roughly 2.63 unmatched alerts. Under reversed rates the combined count rises from 101,345.56 to 101,376.90. No production improvement follows from this comparison.

## Why several policies tie

**Proposition.** Consider one fixed allowance period with nonnegative debits and uncertain binary duplicates. Each candidate has an immediate answer fixed independently of the order in which questions are asked. Assume enough prompts to query every open candidate if needed. At any arrival, ask while the next alert at the minimum feasible total differs from that at the maximum feasible total. Every choice of query order then gives the same alert sequence as immediately accepting all these answers.

**Argument.** Initially the previous alert levels agree. Given the same previous level, the next action for a fixed budget is monotone in the total (none, 80%, 100%). The total obtained by accepting all fixed answers lies between the two endpoints at every step. When the endpoints agree, that total has the same action. Each new reply removes one binary uncertainty, so the procedure terminates at latest when both endpoints coincide. This gives the same action and previous level for the next arrival, completing induction. Fixed answers can themselves be wrong. Agreement is with the all-replies stream, not necessarily with true spending. This elementary property is a baseline sanity check, not a claim of theoretical novelty.

The code checks that equivalence at each arrival for cap three with immediate fixed replies, including every weighted error mask. With correct replies, largest-first asks 234,336 immediate questions against 238,436 for weighted impact. Both match all events. With first-answer inversion, error depends on question order, violating the assumption. Oldest-first then matches 72,732 events, weighted impact 47,464 and largest-first 45,336. This artificial stress test should never be interpreted as a measured student error rate.

## Design and limitations

Run run.cmd from this folder on Windows with JDK 21. The runner compiles into the ignored local Gradle directory and replaces results.csv only after assertions succeed. It uses the historical sequence-results.csv as a regression fixture. The new simulator computes truth events independently by comparing integer totals before and after each arrival. Two successive runs produced identical 126-row outputs. Nine uncapped baseline combinations were checked against the original simulator.

* The original grid uses starting totals 0 through 79, four amounts chosen from 2, 6, 12 and 20, and eight binary truth patterns. Arrival order is a, a?, b, b?, c, c?, d. Each question mark is either another purchase or a duplicate. Ground truth is available only to scoring and the answer simulator.
* The six policies are eager questioning up to the cap, oldest-first, largest-first, highest assumed reliability, impact only and reliability-weighted impact. The latter five wait for disagreement between bounds. Reliability alone duplicates oldest-first in this grid because assumed reliability declines by arrival position. It is a control, not independent evidence. Ties favour the oldest.
* Impact is the squared distance between distributions of the next action when a candidate is a repeat versus a new expense. Enumerate all equally likely completions of the other unknown bits. With symmetric independent answer error e and fair binary priors, the difference between those conditional distributions shrinks by 1-2e. Weight the squared distance by (1-2e)^2. This local ranking treats previous replies as fixed and ignores future arrivals. It is not an optimal strategy for the full history.
* Each history permits one, two or three questions. CORRECT, SILENT and FIRST_WRONG implement immediate truth, no response and inversion of the first question respectively. MIXED, REVERSED and UNIFORM use actual error percentages (5,15,35), (35,15,5) and (15,15,15). Estimated rates stay fixed. DELAY_ONE uses the mixed rates with responses one arrival later. Multiple questions can be outstanding. All eight error masks are integrated exactly with integer weights. These probabilities are hypothetical.
* On-time means same threshold at the same arrival. A wrong level can create both a missed event and an unmatched alert. The sum is a cost, not a count of unique failed histories. Open items are counted separately. Timing is in sequence arrivals, not seconds or SMS delivery time. The grid excludes changing budgets, repayments, parsing errors and real user behaviour.

## Next experiment

Test whether asking earlier helps when responses take time. Under one-arrival delay and cap three, eager questioning matched approximately 113,565 events versus 93,076 for largest-first, while using 491,520 versus 301,624 questions. Compare a limited early prompt with threshold-only questioning at matched actual prompt counts. Include immediate, delayed and missing replies, test on different amount distributions and record both closing questions and unresolved balances. Keep the real implementation separate until the trade-off is measured.
