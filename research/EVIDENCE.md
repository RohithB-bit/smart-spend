# When should SmartSpend ask before warning a parent?

## Question-order sensitivity experiment

Run `node research/optimal-questions.mjs --stress` and compare stdout to
`research/probability-stress.csv`. The default run reproduces the original
benchmark. Both use the seven-arrival grid in SEQUENCES.md. The SMS parser
experiment below is separate.

Each slash-separated triple gives the probabilities that the three candidate
payments are distinct purchases, in arrival order. Each row uses the same
20,480 amount histories. Actual probabilities weight the eight possible
hidden label combinations. Estimated probabilities guide the online policy
only. For each disputed arrival this policy minimizes the estimated expected
questions needed for that decision, breaking ties by size then age. Both
policies resolve the same thresholds under immediate truthful replies.

Positive percentages mean fewer questions than largest-first. Over this
five-by-five grid there are 2 improvements, 15 ties and 8 regressions.
For true probabilities 0.9/0.5/0.1 the matched policy saves 4.88% while
using the reverse estimate costs 6.21% more. The largest observed penalty
is 7.50% for the reverse mismatch. These are constructed sensitivities,
not estimated frequencies, independent trials or evidence of field accuracy.
The metric excludes questions to close the ledger. If each open candidate
must still be confirmed manually, both policies need three answers in total.

For a new evaluation, freeze estimates on separate development families.
Compare against largest-first on held-out streams and report both immediate
and closing effort. Preserve all adverse results. Probability estimates
should influence which item to ask about, never authorize a payment or
cause an unverified amount to be presented as confirmed.

Run `node research/run.mjs --evidence` from the project root with Node and JDK 21.
The original command without the flag still runs the paper's pilot. Neither
command reads a phone, sends an SMS or connects to Firebase.

The experimental parser checks the status and the amount adjacent to a debit
phrase. It can return DEBIT (integer paise), IGNORE or REVIEW. The pair replay
is deliberately limited to whole-rupee fixtures with a known starting state
and no first-message crossing. It evaluates the decision after the pair,
before any answer. REVIEW holds the pair for inspection. An uncertain repeat
with bounds in the same band leaves the balance open without asking.

## Development results

The 14 parser checks are regression tests. The 14 message pairs in cases.tsv
are the same examples used to develop the method, not independent test data.

| Parser | Handling of pairs | False | Missed or deferred | Questions | Wrong or open totals |
|---|---|---:|---:|---:|---:|
| Original | Count both | 6 | 0 | 0 | 8 |
| Context | Count both | 4 | 0 | 0 | 6 |
| Original | Conditional | 2 | 2 | 4 | 8 |
| Context | Conditional | 0 | 2 | 4 | 6 |

The two parser improvements address the balance-first and failed-payment
examples. The other four false alerts disappear only with pair handling.
No conclusion about real bank messages or delivery rates follows from these counts.
The parser covers selected English templates. It does not authenticate senders,
handle every negation or reconcile a reversal. Matching references are assumed
reliable only within a synthetic pair. The app has not been changed.

## Next evaluation

1. Freeze the rules before viewing the test cases. Keep complete template
   families and account sequences together. Use independent labels for event
   status, actual amount, transaction identity and time. Use consenting adults
   and locally de-identified data only. Exclude credentials and raw SMS from Git.
2. Include genuine repeated purchases, duplicate notifications, missing IDs,
   conflicting statuses, late reversals and debits with balances or fees.
   Include a direct jump past both thresholds and a period change.
3. Compare all four combinations on the same streams plus an amount/time
   window and reference-only baseline. Record the first correct arrival at
   each level, late alerts, misses, premature alerts, questions and unresolved
   amounts at close. Count closing questions too. Report results by family.
4. Before any live integration, run a local, opt-in shadow evaluation.
   Show the disputed amount and reason on the student phone. Keep uncertain
   records separate from actual expenses. Test correction, silence, restart
   and delayed evidence without sending parent messages.
