package scheduler;

import ledger.Ledger;
import ledger.Model.*;
import scheduler.AskWaitSkipModel.*;
import java.util.*;

/**
 * Enforces the causal decision-time and ledger-prefix contract uniformly across both
 * {@link ClockMode#ABSOLUTE_EPOCH} and {@link ClockMode#RELATIVE_SIMULATION}.
 *
 * <p>In both clock modes, the causal cutoff epoch is computed strictly from {@code config}:
 * {@code decisionEpoch = config.decisionEpochSeconds() = Math.addExact(simulationEpochOriginSeconds, nowSeconds)}.
 * The origin is never inferred from {@code visible.snapshot().clock()}.
 *
 * <p>Guarantees that no event observed after {@code decisionEpoch} ({@code Event.seen() > decisionEpoch}),
 * no notice issued after {@code decisionEpoch} ({@code Notice.issued() > decisionEpoch}), and no
 * future snapshot state can influence a decision:
 * <ul>
 *   <li>Internal prefix consistency is always checked first (monotonic {@code seen()} and
 *       {@code issued()}, neither exceeding {@code visible.snapshot().clock()}).</li>
 *   <li>Observation-time filtering strictly uses {@code Event.seen() <= decisionEpoch}, preserving
 *       observation-time versus economic-time ({@code at}) distinctions.</li>
 *   <li>Under {@link CausalPolicy#REJECT_FUTURE}, any prefix containing information after
 *       {@code decisionEpoch} throws {@link IllegalArgumentException}.</li>
 *   <li>Under {@link CausalPolicy#RECONSTRUCT_HISTORICAL}, only events with
 *       {@code seen <= decisionEpoch} are replayed into a fresh {@link Ledger}, and replayed
 *       historical notices must exactly equal {@code visible.history()} up to {@code decisionEpoch}.</li>
 * </ul>
 */
public final class CausalPrefixResolver {
    private CausalPrefixResolver() {}

    /**
     * Resolves {@code visible} into a causally valid {@link Prefix} for {@code config}.
     *
     * @throws IllegalArgumentException if {@code visible} is internally inconsistent (non-monotonic
     *         events/notices, events or notices after {@code snapshot.clock()}), violates
     *         {@link CausalPolicy#REJECT_FUTURE}, or cannot be authentically reconstructed because
     *         replayed historical notices diverge from {@code visible.history()}.
     */
    public static CausalResolution resolve(Prefix visible, ScheduleConfig config) {
        Objects.requireNonNull(visible);
        Objects.requireNonNull(config);

        validateInternalConsistency(visible);

        long decisionEpoch = config.decisionEpochSeconds();
        int futureEvents = 0;
        for (Event e : visible.events()) {
            if (e.seen() > decisionEpoch) {
                futureEvents++;
            }
        }
        int futureNotices = 0;
        for (Notice n : visible.history()) {
            if (n.issued() > decisionEpoch) {
                futureNotices++;
            }
        }
        boolean futureClock = visible.snapshot().clock() > decisionEpoch;

        if (futureEvents == 0 && futureNotices == 0 && !futureClock) {
            return new CausalResolution(
                    visible,
                    config.clockMode(),
                    config.causalPolicy(),
                    decisionEpoch,
                    false,
                    0,
                    0);
        }

        if (config.causalPolicy() == CausalPolicy.REJECT_FUTURE) {
            throw new IllegalArgumentException(
                    "Future information leakage rejected (" + config.clockMode()
                            + "): prefix contains information after decisionEpoch=" + decisionEpoch
                            + " (snapshotClock=" + visible.snapshot().clock()
                            + ", futureEvents=" + futureEvents
                            + ", futureNotices=" + futureNotices + ")");
        }

        // RECONSTRUCT_HISTORICAL: replay only events observed at or before decisionEpoch.
        Ledger replay = new Ledger();
        for (Event e : visible.events()) {
            if (e.seen() <= decisionEpoch) {
                replay.append(e);
            }
        }

        List<Notice> expectedNotices = new ArrayList<>();
        for (Notice n : visible.history()) {
            if (n.issued() <= decisionEpoch) {
                expectedNotices.add(n);
            }
        }

        List<Notice> replayedNotices = replay.history();
        if (!replayedNotices.equals(expectedNotices)) {
            throw new IllegalArgumentException(
                    "Cannot safely reconstruct authentic historical prefix at decisionEpoch=" + decisionEpoch
                            + ": replayed notice history (" + replayedNotices.size()
                            + " notices) differs from supplied prefix history up to decisionEpoch ("
                            + expectedNotices.size() + " notices).");
        }

        return new CausalResolution(
                replay.prefix(),
                config.clockMode(),
                CausalPolicy.RECONSTRUCT_HISTORICAL,
                decisionEpoch,
                true,
                futureEvents,
                futureNotices);
    }

    /**
     * Validates that {@code visible} has monotonically non-decreasing event observation times,
     * no event observed after {@code snapshot.clock()}, and no notice issued after
     * {@code snapshot.clock()}.
     */
    private static void validateInternalConsistency(Prefix visible) {
        long snapClock = visible.snapshot().clock();
        long prevSeen = Long.MIN_VALUE;
        for (Event e : visible.events()) {
            Objects.requireNonNull(e);
            long seen = e.seen();
            if (seen < prevSeen) {
                throw new IllegalArgumentException(
                        "Invalid prefix: non-monotonic event observation timestamps ("
                                + seen + " < " + prevSeen + ")");
            }
            if (seen > snapClock) {
                throw new IllegalArgumentException(
                        "Invalid prefix: event " + e.id() + " observed at " + seen
                                + " exceeds snapshot clock " + snapClock);
            }
            prevSeen = seen;
        }
        long prevIssued = Long.MIN_VALUE;
        for (Notice n : visible.history()) {
            Objects.requireNonNull(n);
            long issued = n.issued();
            if (issued < prevIssued) {
                throw new IllegalArgumentException(
                        "Invalid prefix: non-monotonic notice issue timestamps ("
                                + issued + " < " + prevIssued + ")");
            }
            if (issued > snapClock) {
                throw new IllegalArgumentException(
                        "Invalid prefix: notice #" + n.number() + " issued at " + issued
                                + " exceeds snapshot clock " + snapClock);
            }
            prevIssued = issued;
        }
    }
}
