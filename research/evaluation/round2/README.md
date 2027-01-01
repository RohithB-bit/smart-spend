# SmartSpend SMS routing | Second evaluation

## What changed

PracticePayment now recognises additional English debit and credit structures, checks the reference and separates a trailing balance from the payment amount. It filters explicit examples and scheduled payments, and flags ambiguous evidence. Credits still require student classification. Matching a configured sender is not proof that a bank sent the message.

## Results

Each template yields five messages with distinct amounts and references. Correctness requires the intended route and, for a monetary action, the exact number of paise. The numbers below count messages, not people or independent trials.

| Synthetic suite | Keyword | Previous app | Updated app | Incorrect monetary routes, previous → updated |
|---|---:|---:|---:|---:|
| Original, 34 templates | 70/170 | 105/170 | 160/170 | 5 → 0 |
| Challenge, 32 templates | 60/160 | 75/160 | 160/160 | 15 → 0 |
| Stress, 20 templates | 55/100 | 50/100 | 60/100 | 0 → 0 |

**Primary limitation.** The developer saw both the original and challenge templates before revising the parser. The challenge file was fixed before coding but its labels were visible. The stress suite was written after the revision and the parser was left unchanged after scoring it. All three suites were authored in the same workflow. None is independently labelled field evidence.

On the original suite, credit recognition rose from 15/40 to 40/40. The remaining ten errors were five offers and five expired requests routed to REVIEW instead of SKIP. On stress inputs only 5/25 credits and 15/25 debits were correctly routed. The other 30 payment messages were deferred. In total the revised parser returned REVIEW for 65 stress messages, including 25 expected reviews and ten nonpayments. This trade-off limits how far the gains on familiar templates can be generalised.

The CSV column unsafe_auto_post counts incorrect SAVE or CREDIT routes. A CREDIT starts a credit review, it does not prove income was posted. A REVIEW with zero paise warns the student without creating a pending transaction. Only REVIEW with positive paise queues an uncertain debit. These tests cover Java decisions, not SMS delivery or database writes.

## Reproduction

Run run.cmd from this directory with JDK 21. It regenerates predictions.csv, challenge.csv, stress.csv and the corresponding results text files. Timing was measured on a laptop with concurrent build activity and is unsuitable for latency claims. The baseline folder preserves earlier predictions and the original practice parser. The earlier README there covers the sequence model, privacy checks and arithmetic tests. To rerun the previous parser, copy its archived source to a temporary PracticePayment.java and use that path in the javac command with a separate output directory.

For the next evaluation, have a teammate independently label unseen, de-identified message formats and freeze the expected outcomes before running the code. Report performance by template family and count uncertain outcomes separately. Keep these three synthetic suites for regression testing.
