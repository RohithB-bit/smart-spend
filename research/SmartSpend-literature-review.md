# SmartSpend research review and revision plan

**30 December 2026 · Department project research notes**  
Manuscript reviewed — SmartSpend_Research_Revision(2).pdf, six pages. Comparison covers the working Android code, local role preview and archived evaluations. The manuscript and project remain unchanged.

## Recommendation

**Proposed title**  
*When Should a Student Confirm a Payment? Budget Alerts Under Delayed and Incorrect Transaction Evidence*

**Primary research question**  
At the same number of student prompts per budget period, can a policy that considers the harm of a wrong answer reduce missed or premature 80% and 100% alerts compared with asking about the largest payment first?

The strongest paper would identify when a simple confirmation strategy fails, propose one repair and test it against that failure. The product supplies the setting and the device implementation. A claim of invention, guaranteed acceptance or the first system of its kind is unsupported.

## 1. Manuscript audit

No reviewer report was available. These are revision priorities, not findings about the committee’s decision.

| Location | Keep | Revise |
|---|---|---|
| Page 1, abstract and introduction | The distinction between a wrong amount and an ambiguous duplicate. | The old paper already presents the six-policy simulation, 163,840 histories and 52.3% fewer immediate questions. Identify this as existing work in the project. Lead with a new result only after measuring it. |
| Related work and eight references | The linkage, interruptions and family finance context. | Add score classification, error-prone human matching, uncertain streams and financial SMS systems. Two of the eight references are implementation documentation and one is a patent application. Explain the closest method, not just the product category. |
| Methods and results | Keep the event-level comparison and failure scenarios. | Add a separate reference implementation for the true alert level. Specify when a question is displayed, answered and persisted. Sending at the same sequence index does not establish delivery within a time limit. |
| Parser study | The 14 synthetic pairs exposed errors in the older parser. | Report that pilot separately from current single-message routing. Individual SMS labels cannot validate pair deduplication. Rebuild sequences from the parser’s actual output. |
| Page 6, privacy and application limits | Keep the acknowledgement that the old prototype used a shared identity. | Describe the role-separated emulator as a tested prototype. Student-device notes and restricted summary responses do not establish production security. Report exact fields and direct read tests. |
| Page 6, reproducibility | The old revision identifier and instructions for reproducing the original model. | Local HEAD still reports b9374cf while current research and app changes exist in the working tree. Freeze a new sanitised revision containing the evaluated code before citing it. Check for credentials and personal data first. |

## 2. What current evidence supports

| Evidence | Defensible reading |
|---|---|
| [Sequence results](evaluation/sequences.csv), correct immediate replies | Largest-first asks 234,336 questions versus 491,520 for ask-all. Both match 180,468 events. But 257,184 items remain open across 135,520 histories. With one final question per item, 234,336 + 257,184 = 491,520. There is no saving in total questions under that assumption. |
| Same simulation, wrong first reply | Oldest-first matches 72,732 events versus 45,336 for largest-first. The 27,396-event deficit is an actionable failure case. This is a stress scenario, not a measured student error rate. |
| Same simulation, reliable evidence after two arrivals | Oldest-first and largest-first tie at 154,788 immediate prompts. Counting the 111,356 open items gives 266,144 total, 45.9% below ask-all. This assumes free reliable evidence that the app does not routinely possess. |
| [Question-order sensitivity](EVIDENCE.md) | The probability-based method improved two of 25 constructed settings, tied 15 and regressed in eight. Do not describe it as consistently superior. |
| [SMS routing](evaluation/README.md) | On 160 additional synthetic messages the revised parser matched 120 actions and amounts versus 65 previously. Of 80 valid payment notices, 50 reached the intended debit or credit route. Of 80 reviews, 40 were necessary by design and 40 were avoidable. No incorrect monetary route occurred on this set. The same developer wrote the test. |
| [Role preview](../firebase/roles/README.md) and [session test](../firebase/roles/session.cjs) | The local test covers two families, forbidden reads and link revocation. A parent watching spending change from ₹125 to ₹150 may infer a ₹25 purchase. Test this leakage explicitly. A separate live two-phone trial is pending. |

### A concrete implementation gap

With a ₹1,000 limit and ₹750 confirmed, an unresolved ₹100 payment could put the student at ₹850. A confirmed duplicate leaves the total at ₹750. Asking can change the warning. Now suppose the app cannot establish even the amount. [PaymentReview.java](../app/src/main/java/com/example/smartspend/notifications/PaymentReview.java) excludes uncertain hints from the pending sum. [SequenceStudy.java](SequenceStudy.java) instead gives the model a known amount for each possible duplicate and allows several immediate replies.

In addition, the Android code checks that the activity is resumed and records that an item was already asked. Selecting Later can therefore leave the item open. The simulation does not reproduce that lifecycle. Test known amounts, unknown amounts and explicit deferrals as separate states. Never treat an unknown amount as a known zero. Record a missing decision if the evidence is insufficient.

## 3. Literature and product comparison

This is a targeted scoping review of 24 scholarly records and four product documents. Searches covered stochastic score classification, online feature acquisition, uncertain threshold queries, entity resolution with human error, financial SMS extraction, financial alerts, family banking and repeated disclosure. Sources included publisher abstracts, proceedings, repository manuscripts and indexing records. Some records were screened at abstract level. This is not an exhaustive systematic review or a patent search. Verify author lists, editions and publication metadata from the linked sources before submitting. Related work is grouped by the design decision it informs.

### Costly questions and threshold monitoring

| Source | What it covers | Implication for SmartSpend |
|---|---|---|
| 1. [Approximation Algorithms for Stochastic Boolean Function Evaluation and Stochastic Submodular Set Cover](https://doi.org/10.1137/1.9781611973402.107) | Studies how to learn enough costly inputs to determine an outcome. | Explain the cost of a student question and what makes an alert determined. |
| 2. [The Stochastic Score Classification Problem](https://drops.dagstuhl.de/entities/document/10.4230/LIPIcs.ESA.2018.36) | Tests can stop once a score lies in one known interval. This is the closest conceptual predecessor. | Map payment amounts to weights and alert levels to intervals. Claiming the stopping rule itself would be weak. |
| 3. [Nonadaptive Stochastic Score Classification and Explainable Half-Space Evaluation](https://doi.org/10.1287/opre.2023.0431) | A fixed ordering can be competitive under probabilistic assumptions. | Include a fixed ranking alongside the adaptive policy. Do not assume adaptation wins. |
| 4. [Simple Algorithms for Stochastic Score Classification with Small Approximation Ratios](https://doi.org/10.1137/22M1523492) | Investigates approximation quality under a specified independent test model. | Use exact enumeration on small instances to quantify how far the heuristic is from a specified objective. Avoid claiming optimality. |
| 5. [Efficient Online Decision Tree Learning with Active Feature Acquisition](https://ijcai.org/proceedings/2023/463) | Considers the cost of requesting unseen information during online learning. | Separate the choice to request information from learning a classifier. SmartSpend currently uses rules. |
| 6. [A Geometric Approach to Monitoring Threshold Functions over Distributed Data Streams](https://cris.haifa.ac.il/en/publications/a-geometric-approach-to-monitoring-threshold-functions-over-distr/) | Uses local conditions to decide when a distributed computation needs attention. | Distinguish server communication, student prompts and actual parent messages. |
| 7. [Sliding-Window Probabilistic Threshold Aggregate Queries on Uncertain Data Streams](https://www.sciencedirect.com/science/article/pii/S0020025520301055) | Studies uncertain aggregates within moving windows. | Test items leaving the budget period while a student response remains outstanding. A daily reset differs from a sliding window. |
| 8. [Threshold Query Optimization for Uncertain Data](https://orion.cs.purdue.edu/docs/thresholdQuery.pdf#page=1) | Considers uncertainty and correlation when processing threshold queries. | Simulate correlated repeat messages. Multiple copies of one payment cannot all be independent purchases. |

### Duplicate resolution and human error

| Source | What it covers | Implication for SmartSpend |
|---|---|---|
| 9. [CrowdER — Crowdsourcing Entity Resolution](https://amplab.cs.berkeley.edu/publication/crowder-crowdsourcing-entity-resolution-2/) | Combines human judgment and automatic matching. | Separate high-confidence reference matching from cases needing a student. |
| 10. [Question Selection for Crowd Entity Resolution](https://www.vldb.org/pvldb/vol6/p349-whang.pdf#page=1) | Selects questions by expected improvement in matching accuracy. | Compare against a policy targeting duplicate accuracy rather than timely budget decisions. |
| 11. [Crowdsourcing Algorithms for Entity Resolution](https://www.vldb.org/pvldb/vol7/p1071-vesdapunt.pdf#page=1) | Studies human effort in matching potentially duplicate records. | Report the number of items still open at close alongside questions already asked. |
| 12. [Entity Resolution with Crowd Errors](https://www.dit.unitn.it/~p2p/RelatedWork/Matching/ERCrowdErrorsTR.pdf#page=1) | Studies question choice when human answers can be wrong. | Test an incorrect high-value answer, corrections, and the same error rate across ordering policies. |
| 13. [Online Entity Resolution Using an Oracle](https://doi.org/10.14778/2876473.2876474) | Examines online identification with an external source of answers. | Specify when information becomes available. A student reply is fallible and may never arrive. |

### Family oversight and mobile interruptions

| Source | What it covers | Implication for SmartSpend |
|---|---|---|
| 14. [Parental Digital Tracking of Adolescents’ School Performance, Location, and Finances](https://onlinelibrary.wiley.com/doi/10.1002/jad.70229) | Cross-sectional evidence links forms of tracking with family perceptions. This design cannot establish causation. | Do not claim improved autonomy or reduced conflict from a dashboard test. |
| 15. [Investigating the Balance of Privacy Versus Security in Online Family Banking](https://doi.org/10.1145/3628516.3659858) | Describes a planned exploratory interview study in family banking. | Use the tension between protection and disclosure as motivation. Do not cite the proposal as completed user evidence. |
| 16. [From Parental Control to Joint Family Oversight](https://arxiv.org/abs/2204.07749) | A parent–teen study examines transparency and shared oversight of mobile privacy. | Make the information shown to parents visible to students. Test whether both parties understand it. |
| 17. [Attention and Engagement-Awareness in the Wild](https://doi.org/10.1109/PERCOM.2017.7917856) | Evaluates adaptive notifications under real-world conditions. | Prompt count, delivery, attention and response are distinct outcomes. |
| 18. [My Phone and Me — Understanding People’s Receptivity to Mobile Notifications](https://doi.org/10.1145/2858036.2858566) | Investigates when people are receptive to notifications. | Measure delay by foreground and background state. A backgrounded phone cannot supply an immediate dialog response. |
| 19. [Batching Smartphone Notifications Can Improve Well-Being](https://www.sciencedirect.com/science/article/pii/S0747563219302596) | Tests grouping notifications on different schedules. | Compare immediate prompting with a periodic digest. A benefit in general notifications may not transfer to urgent payments. |

### Financial messages, outcomes and privacy

| Source | What it covers | Implication for SmartSpend |
|---|---|---|
| 20. [On-Device Financial Named Entity Recognition Using Deep Learning](https://doi.org/10.1109/ICDISS68238.2025.11320704) | Examines extracting financial entities from SMS and evaluating mobile resource use. | Report amount extraction separately from routing. Entity F1 and four-way decision accuracy are different metrics. |
| 21. [Smart Personal Finance Manager with Intelligent Reminders and Analytical Insights](https://doi.org/10.1109/ICKECS70176.2026.11528082) | Combines personal finance tracking, reminders and analytics. | Treat dashboard features as application context. Compare the decision made under ambiguity. |
| 22. [An AI-Powered On-Device Expense Tracking System Using BiLSTM-Based Named Entity Recognition on Financial SMS Notifications](https://journals.mriindia.com/index.php/ijacte/article/view/2996?articlesBySimilarityPage=29) | Describes Notitrack and local extraction from payment notices. | On-device extraction is established prior work. Compare coverage and resource cost before claiming a parser advantage. |
| 23. [Sending Out an SMS — Automatic Enrollment Experiments for Overdraft Alerts](https://onlinelibrary.wiley.com/doi/full/10.1111/jofi.13404) | Tests the effect of enrolment in real financial alert systems. | A timely simulated alert is an engineering outcome. A claim about financial behaviour needs a separate field evaluation. |
| 24. [Differential Privacy Under Continual Observation](https://www.microsoft.com/en-us/research/publication/differential-privacy-under-continual-observation/) | Formalises privacy concerns when statistics are repeatedly released. | Demonstrate what can be inferred from consecutive exact totals. SmartSpend implements access restrictions and data minimisation, with no differential privacy guarantee. |

### Product comparisons, excluded from the paper count

| Source | What it covers | Implication for SmartSpend |
|---|---|---|
| 25. [BHIM UPI Circle full delegation](https://www.npci.org.in/uploads/NBSL_Press_release_BHIM_Goes_Live_with_UPI_Circle_Full_Delegation_Enabling_Authorised_UPI_Payments_within_set_limits_7b308e643d.pdf#page=1) | Enables delegated payment authority with configured limits. | SmartSpend observes payment evidence after the event. Never describe it as blocking UPI payments. |
| 26. [Greenlight spending restrictions](https://help.greenlight.com/hc/en-us/articles/235833027-What-restrictions-can-I-put-on-spending) | Provides controls for how children spend allocated funds. | Parent-defined limits cannot carry a novelty claim. |
| 27. [YNAB pending transactions](https://support.ynab.com/en_us/pending-transactions-an-overview-Bk0WoOcA5) | Documents pending amounts that may change when a transaction clears. | A pending record is established practice. Measure the impact of acting on it too early. |
| 28. [YNAB reimbursements](https://support.ynab.com/en_us/reimbursements-faq-Sy9qDvtvgg) | Documents partial and combined reimbursements. | Demonstrate whether repayment allocation changes alerts and ensure surplus income does not increase the parent-approved limit. |

## 4. Research gap and proposed experiment

Prior studies already cover buying information until a score band is known [1–4], asking humans about duplicate records [9–13] and adapting when notifications arrive [17–19]. Financial extraction systems [20–22] make the input problem concrete. The reviewed records leave a narrower question open for this project. How should a shared student budget system choose which payment to confirm when answers can be late or wrong, a later reimbursement can change the ledger, and an alert already sent cannot be unsent? The search did not establish that no other work studies this combination.

### Proposed method to test

1. Keep a confirmed ledger, an unresolved set with known amounts and a separate list of unknown amounts. Include only feasible combinations. Repeated notifications sharing one valid reference cannot create independent expenses.
2. For each feasible unresolved payment, simulate both answers and the possibility of no reply before the deadline. Estimate premature and missed warnings at each threshold. Ask the question with the greatest expected reduction in alert errors, subject to a fixed prompt budget. Use oldest-first for ties. When the estimated gain is negligible, defer. Specify the assumed response probabilities and error costs before seeing test results.
3. Start with a small exhaustive model. Use a fixed grid of error and delay assumptions, then rerun with deliberately wrong assumptions. If the more complex method loses to oldest-first, report where the simpler policy is preferable.
4. Separate a temporary warning from confirmed exhaustion. If a repayment is linked later, update net spending for the original period. Retain the alert log, track corrections and keep unrelated income separate. Decide in advance whether a warning that was correct when sent but later reversed counts as a correction. Do not silently rewrite the past.

### Minimum evaluation plan

| Stage | Protocol | Required output |
|---|---|---|
| Independent labels | A teammate prepares de-identified templates without seeing parser output. Another labels direction, amount, reference relationship and certainty. Resolve disagreements before running. Keep entire template families and sender formats together across splits. Do not upload raw bank SMS. | Counts by source, template and class, disagreements and a frozen evaluation manifest. |
| Decision replay | Compare count-all, merge, ask-all, oldest-first, largest-first, fixed time batching and the proposed method on identical histories. Include correct replies, silence, delay, first-error stress and errors independent of order. Compare equal prompt budgets. | Misses and premature alerts per 1,000 histories, event matches at each threshold, immediate and closing prompts, unresolved items and final absolute error in paise. |
| End-to-end check | Replay a labelled SMS stream through the real parser, then through its downstream queue. Repeat with perfect input labels to isolate parser effects. Compute the reference independently using integer comparisons against 80% and 100%. | Two result tables. Report uncertain inputs and review volume even if no false payment is saved. |
| Physical devices | Use distinct parent and student identities. Record event time, app detection, parent summary update, notification receipt and user response separately. Include 79→80%, 99→100%, one jump across both, an offline retry, a duplicate, late repayment and next-day rollover. | Device and build details, delivery failures, repeat alerts, median and tail latency. Report the trial as a functional demonstration unless sampling supports broader inference. |
| Privacy | Check what the parent can read directly and infer by subtracting consecutive totals. Compare exact updates with batched summaries and threshold-only disclosure while holding alerts fixed. | Exposed fields, forbidden read outcomes, amount inference success and information lost to parents. Avoid claiming differential privacy. |

**Paper decision rule.** A worthwhile result is fewer premature or missed alerts at equal question cost across independently held-out histories, or a reproducible finding that the simpler strategy performs better in identifiable conditions. Publish negative findings alongside favourable ones. Repeated amounts from one template and exhaustive grid points are not independent people. Restrict confidence intervals to samples with a defensible independent unit.

## 5. Six-page conference structure

1. Problem, example, precise contribution and limits of the earlier experiment.
2. Closest literature and problem definition, including the cost of late and wrong replies.
3. Decision policy, baseline definitions and edge cases.
4. Frozen datasets, independent reference logic, Android implementation and evaluation protocol.
5. Main matched-budget results, timing and sensitivity to errors, with immediate and closing prompts separated.
6. Limitations, privacy trade-offs, conclusion and references. Adjust for the selected conference’s actual page rules.

Confirm the exact rejected submission and its review comments before attributing any decision to this PDF. The earlier rejection screenshot in the conversation names a different paper, Dhan Virasat. It cannot establish the reason for a SmartSpend rejection.
