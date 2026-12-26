# SmartSpend research pilot

## When should a student be asked to confirm a payment?

**Research question.** Can an on-device tracker reduce false parent alerts and student interruptions without an unacceptable increase in missed or late warnings? This is a hypothesis for a study. It has not been validated in the field.

## Reproduce the offline check

From the repository root with Node.js and JDK 21 on PATH (or JAVA_HOME pointing to that JDK), run `node research/run.mjs`. The adapter extracts the amount matcher and debit filters from UpiSmsReceiver, then compiles them with the actual BudgetThreshold class and a separate replay program. It does not call Android, Firebase or a carrier. The app is unchanged.

Each row in cases.tsv starts a new ₹100 period scenario with prior spending and prior alerts already accounted for. Two messages arrive within one minute for one account. The final field is the combined new debit value, independent of the starting balance. All values are whole rupees. An output of 0 means no new warning. The fixture pairs with indistinguishable text and opposite truth are intentional. One describes a repeat notification and the other two real purchases. No text-only method can distinguish these cases with certainty.

| Policy | Decision |
|---|---|
| Current | Count every accepted debit as a new transaction. |
| Window | Merge equal amounts in the same one-minute pair. |
| Reference only | Merge equal amounts with the same nonempty reference. Otherwise count both. |
| Review all ambiguous | Request confirmation on all equal-amount pairs lacking a reliable reference. |
| Proposed | Ask only when counting once or twice changes the next alert. Otherwise retain an unresolved range for the ledger. |

The prototype recognizes only synthetic numeric Ref fields. In this pilot a reference is assumed reliable within one account. The prototype handles pairs only, with no persistence, prompt response or later reconciliation. The range covers duplicate uncertainty only. It can exclude the true amount for a failed payment or a misread balance.

## Observed counts

```csv
policy,cases,false_alerts,missed_or_deferred,reviews,wrong_or_unresolved_total
current,14,6,0,0,8
window,14,2,4,0,8
reference_only,14,4,0,0,5
review_all_ambiguous,14,2,2,6,8
proposed,14,2,2,4,8
```

There are four real crossings and ten non-crossings in these intentionally selected cases. A true warning awaiting a response counts as deferred, even if someone might resolve it later. Wrong or unresolved totals include all open ranges. The two remaining false alerts in the proposed policy came from the balance-first and failed-payment rows. Do not report these results as population estimates or Android device accuracy.

## Study plan for the team

1. Freeze the tested APK. Implement a separate research version. Separate event status (successful, pending, failed, reversed) from amount extraction. Pick the debit amount using its surrounding words. Retain a pending event when the evidence is insufficient. Store amounts in paise. Redact sender and body before any cloud write. The existing description builder stores a sender and up to 60 message characters.
2. Maintain candidate events per account and period. Link repeats with matching identifiers, distinguish equal payments with distinct identifiers, handle late reversals, and persist decisions across restarts. Avoid calculating the upper bound by counting mutually exclusive interpretations together. Revisit unresolved events whenever later spending changes the threshold decision. Never silently discard a genuine transaction. Show the student the range, reason, and correction action. Report delays and timeouts.
3. Freeze the study protocol before final testing. With faculty approval, recruit consenting adults or use licensed data with appropriate permissions. Prefer locally redacted template patterns and controlled, independently labeled sequences. Keep synthetic stress tests separate from real data. Do not upload raw banking texts, account numbers, PINs or OTPs. Use two labelers and adjudicate disagreements against the underlying transaction record. A convenient starting target is 500 messages from 5 or more institutions and 100 multi-message sequences. Use pilot variance and crossing frequency to justify final sample size.
4. Hold out entire banks or template families. Keep duplicates and all events from one sequence together. Tune only on development data. Compare the five policies with identical extracted events, then separately compare improved and original parsing. Include a strong reference-plus-time baseline. Test same-amount purchases, missing identifiers, balance-first messages, failures, mixed debit/credit, reversals, period boundaries, direct jumps past both thresholds and delayed or repeated delivery.
5. Report false parent warnings per 100 periods, correct on-time crossings per 100 true crossings, delayed and missed alerts separately, prompts per 100 events, unresolved share, absolute ledger error, and median and 95th-percentile delay. Match alerts by period and level. Keep SMS delivery receipts separate from decisions. Show paired uncertainty intervals by independent sequence or participant and results by bank. A system that suppresses every warning must fail the evaluation.
6. Present a benefit only if it survives unseen templates and a prespecified tolerance for extra delay or misses. If it does not, document failure modes and consider a measurement or demonstration track. Release only permitted fixtures and replay scripts. Review IP options before public release.

## Manuscript edits

- Replace the feature-list novelty claim with one research question, an algorithm, comparative evaluation and limitations. Place the functional checklist in supplementary material.
- Reconcile the report (sections 3.1.7 and 5.1) with the tested version. Describe parent SMS at both thresholds, the shared Firebase identity, temporary allowance, actual network dependency and foreground/background conditions. The software observes debits and cannot prevent UPI payments.
- The six-page draft cites [8] through [13] without corresponding entries. Check references [3] and [4] against publisher records. Replace unrelated evidence for UPI adoption. Repair the duplicate section VI and reformat Table 2. Remove unconditional claims of SMS delivery.
- Keep the paper separate from patent claims. Prior examples worth comparing include [SMS processing](https://patents.google.com/patent/US20150281920A1/en), [time-window deduplication](https://github.com/Al1sh-creator/payment-tracker/blob/master/README.md) and [threshold queries on uncertain streams](https://www.sciencedirect.com/science/article/pii/S0020025520301055). These sources are a starting point, not a comprehensive prior-art search.
