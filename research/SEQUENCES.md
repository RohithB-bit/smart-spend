# Sequence study for SmartSpend

From the repository root with JDK 21 on PATH, run

```powershell
javac -d .gradle/sequence app/src/main/java/com/example/smartspend/firebase/BudgetThreshold.java research/SequenceStudy.java
java -cp .gradle/sequence SequenceStudy
```

Compare stdout to sequence-results.csv. The Android app, Firebase, SMS service and real users are outside this model. For the separate 14-pair parser pilot see README.md and run node research/run.mjs.

Each of 80 initial totals (0–79) has four independent integer rupee amounts (2, 6, 12 or 20) and eight truth masks. Stream a,a?,b,b?,c,c?,d. Each ? adds either zero or the preceding amount. The limit is 100. Compare both level and arrival with the fully resolved stream. A wrong-level alert increments both unmatched and missed. Wrong final level compares the last alert with the true ending band. Absolute error is summed only over single-valued totals. Open items count candidates, unresolved totals count traces. No probabilities reflect real traffic.

COUNT_BOTH and MERGE always count or discard the candidate. PAIR_ONLY discards unresolved candidates after each arrival. ASK_ALL asks immediately. FIFO and LARGEST retain uncertainty and ask only when the next action differs between bounds, breaking ties by age. Each question is asked at most once. Silence leaves it unresolved in retaining policies. FIRST_WRONG inverts the first reply in each trace. LATE_EVIDENCE assumes correct replies and free reliable resolution two arrivals after a candidate, before the decision. The last item's evidence falls outside the horizon. No bank data source is implied.

With correct replies, add open_items to prompts to measure the cost if every remaining item must be confirmed at close. For ASK_ALL, FIFO and LARGEST this is 491520 without free evidence. With late evidence it is 491520, 266144 and 266144 respectively. The latter tie occurs because at most one unresolved candidate survives before questioning. This closure calculation is inappropriate for wrong answers and silence.

Independent consistency checks per row: on_time + missed_on_time = true_crossings = 180468. For correct replies and the three retaining methods, the program checks interval containment and exact agreement at every step. A common threshold routine is shared with the truth stream, so this checks policy logic, not independent validation of the Android helper.
