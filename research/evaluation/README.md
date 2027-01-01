# SmartSpend SMS routing | Third evaluation

## Finding

With 32 additional synthetic message templates, the revised practice parser matched the expected action and amount on 120 of 160 messages (75%). The previous parser matched 65 (40.6%). The 55 additional matches correspond to 11 template families at five amounts each. The 160 messages are correlated examples. They cannot support a claim of 75% accuracy on real payment messages.

| Dataset | Templates | Keyword rule | Prior parser | Revised parser |
|---|---:|---:|---:|---:|
| Original | 34 | 70/170 | 160/170 | 170/170 |
| Challenge | 32 | 60/160 | 160/160 | 160/160 |
| Stress | 20 | 55/100 | 60/100 | 100/100 |
| Additional variants | 32 | 80/160 | 65/160 | 120/160 |

The first three suites were visible during development and are regression checks. The last set was written after the parser changes by the same developer, with no subsequent tuning. It tests transfer to new phrasing but remains synthetic and shares vocabulary with the earlier cases. No independent human annotation or sender validation was performed.

## What happened on the additional variants

| Intended route | Debit saved | Credit for classification | Skipped | Review |
|---|---:|---:|---:|---:|
| Debit | 25 | 0 | 0 | 15 |
| Credit | 0 | 25 | 0 | 15 |
| Nonpayment | 0 | 0 | 30 | 10 |
| Uncertain | 0 | 0 | 0 | 40 |

Of 80 genuine synthetic transactions, 50 reached the correct monetary route (62.5%). In total 80 messages went to review, including 40 that should have taken another route. Both parser versions made zero incorrect monetary routes here. The keyword rule made 40. This measures Java routing only. A credit still requires classification and no SMS was actually sent. These are not counts of delivered alerts or measured user interruptions.

The revised code handles numeric Ref, UTR and RRN identifiers, masked accounts, multiword counterparties and some balance suffixes. Pending or conflicting information must take precedence. Formats such as a merchant containing a number, account-ending wording and an unfamiliar transfer order still require review. The separate USB example now uses a pending payment so it continues to exercise the manual queue.

## Reproduction

Run run.cmd then compare.cmd from this directory with JDK 21. The first command compiles the current parser and runs the three earlier suites and the sequence model. The second compares the archived parser and current compiled code on variants.txt. Do not use stale compiled classes after editing source. Prior outputs and a parser snapshot are in round2. Each row in variants.csv includes the expected action, prediction and correctness flag. SAVE and CREDIT require exact paise. For SKIP and REVIEW the amount is not scored. The unsafe_auto_post column indicates an incorrect monetary route, not a completed transfer.

## Next research milestone

Freeze this version before collecting independent evidence. Have a second person label a separate set of redacted templates without seeing model output. Replace all names, account fragments, identifiers and amounts with synthetic values, keeping the wording and punctuation. Keep entire template families apart between development and evaluation. Compare the parsers on identical inputs, report incorrect automatic actions and review counts by class, and record whether delayed review changes threshold timing. Do not combine the three development suites with independent results.
