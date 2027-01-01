# SmartSpend | First experimental evaluation
30 December 2026 · Synthetic development tests · No personal messages or bank records

## Research question

Can a student budget monitor reduce incorrect automatic entries and interrupt the student less often while preserving the timing of 80% and 100% alerts? Measure the cost of deferred decisions separately from immediate interruptions.

## Message routing

We set an expected action before replay for 34 hand-written English UPI templates. Each was expanded to five amounts (0.01, 10, 125.50, 800 and 1,000 rupees) with distinct numeric references. All inputs use an enabled synthetic sender. These 170 related examples are a diagnostic set. They do not estimate real bank traffic or provide independent samples. The unit is one SMS. SAVE and CREDIT require exact paise. SKIP and REVIEW require the expected action. CREDIT means routing for credit review, not verified receipt or income.

The comparison rule selects the first currency amount, prioritises "credited", and records "debited", "paid" or "spent" as a debit. It never defers. The app uses PracticePayment.evaluate. The four-class score favours methods capable of deferral, so report the full counts.

| Expected | App SAVE | CREDIT | SKIP | REVIEW |
|---|---:|---:|---:|---:|
| SAVE | 30 | 0 | 0 | 20 |
| CREDIT | 0 | 15 | 20 | 5 |
| SKIP | 5 | 0 | 20 | 15 |
| REVIEW | 0 | 0 | 0 | 40 |

The keyword rule matched 70/170 actions (41.2%) and misrouted 75 messages into a monetary action. The app matched 105/170 (61.8%), misrouted 5 into SAVE and deferred 80. Of these 80 reviews, 40 were expected. On the 130 cases outside the REVIEW class the app matched 65 and the baseline 70. The improvement in overall score therefore depends on review handling. Only 15/40 expected credits were identified. The five false debits are variants of one sample-message template (IDs 116–120). These counts describe routing before any database writes.

Median batch-average time per message was 18.00 microseconds for the app and 5.26 for keywords on this laptop. See results.txt for 95th percentiles. Ten warm-up passes preceded 31 timed passes per method in fixed order with a single Java process. Times exclude Android, SMS delivery, UI, network and database operations. Repeated timings will vary.

## Decision logic and reconciliation

* ReviewPolicy.crossing was checked for confirmed spending from 0 through 1,100 whole rupees and eight possible pending totals against a 1,000 rupee limit. It flagged 2,802 of 8,808 states for immediate review, with zero mismatches against a direct threshold calculation. This is a rule check, not a user study.
* Repayments.split passed 168 arithmetic checks spanning linked and unlinked credits, prior repayments, and excess amounts. The link was given. This test does not measure the ability to infer who repaid whom.
* PaymentStream, a lab component, handled 400 two-message cases. Each of 100 amounts had four variants covering repeated references, different references at the same amount, distinct amounts, and conflicting amounts on one reference. Correctness requires the second action and total. It matched 400, compared with 200 for always counting and 200 for merging equal amounts. These idealised references exclude missing IDs. This does not validate end-to-end Firestore deduplication.

## Alert timing and the cost of delay

The existing sequence model reproduced all archived rows. See ../SEQUENCES.md for the seven-arrival grid, assumptions and event matching. Each policy sees the same 163,840 histories. Under immediate truthful answers, asking every time and asking about the largest pending candidate first both preserved all 180,468 threshold events. Largest-first used 234,336 immediate prompts versus 491,520 (52.3% fewer). It left 257,184 items unresolved across 135,520 histories. Asking about every remaining item at close eliminates that saving. FIFO required 276,388 immediate prompts.

With the first answer wrong, largest-first missed 135,132 on-time events versus 107,736 for asking every time. Under silence both missed 127,328. A paper must report these adverse outcomes. This simulation is separate from the Android UI and does not prove behaviour change.

## Privacy and reproduction

Four local emulator check groups passed for synthetic families, including denied raw reads, student updates and revoked links. The checks are functional tests. Changes in a total can reveal an individual payment. A two-physical-phone trial is pending.

From the repository root run research\evaluation\run.cmd with JDK 21. Outputs are predictions.csv, sequences.csv and results.txt. The separate Start-Parent-Test.cmd check command uses the local emulator setup documented in ../..//firebase/roles/README.md and requires free ports. Its PASS lines are captured in privacy.txt. No phone is required. Keep this development set separate from any later independently labelled evaluation. Freeze new templates and expected actions before evaluating revisions. Compare a stronger baseline with a review option and measure unanswered prompts and time to ledger closure.
