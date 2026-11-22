package org.tasksyncronizer.core.changeapplication;

import org.jooq.DSLContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tasksyncronizer.core.canon.EntityPairSnapshot;
import org.tasksyncronizer.core.canon.EntityPairSnapshotRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.initialload.LoadedRecord;
import org.tasksyncronizer.core.pair.EntityPair;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.PairState;

import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * The pair a detected change may be carried to, and everything an applier needs
 * about it — resolved once, in one place (APL-1, APL-10, D143).
 *
 * <p><b>One gate, because there is more than one applier.</b> Which pairs are
 * worked on at all is a question about the state machine and about what a
 * comparison needs, not about how a particular applier carries a change: the
 * ordinary path and the steady-state replay both ask it, and two copies of the
 * answer would not fail anything — they would simply disagree on the day
 * {@code conflict-resolution} or {@code deletions} widens or narrows the set,
 * sending records the ordinary path would have handled down the replay path or
 * the other way about, with no test comparing the two.
 *
 * @param counterpartId the identifier the other side knows the record by, never
 *                      {@code null} — a pair naming none is refused here
 * @param snapshot      the pair's baseline, and never one that has not been
 *                      canonized
 */
public record CarriedPair(
        EntityPair pair,
        SideLabel here,
        SideLabel there,
        String counterpartId,
        EntityPairSnapshot snapshot) {

    private static final Logger LOG = LoggerFactory.getLogger(CarriedPair.class);

    /**
     * The states a pair may be carried in — and the one of them that is not
     * obvious is {@code DEFERRED} (APL-10, D143).
     *
     * <p>Four of the seven states hold the <b>record</b>: {@code PENDING} is a
     * creation not finished, {@code SKIPPED} a rule about the record as a
     * whole, {@code ERROR} and {@code NEEDS_ATTENTION} an operator. {@code
     * DEFERRED} holds an <b>operation</b> — an unfinished link (F11), a
     * cross-flow lookup (D93), a recompute (D101) — that is, a wait about one
     * field, which is exactly why it is the one state a pair accumulates
     * without leaving (PAIR-10).
     *
     * <p>Frozen whole, such a pair does not receive the edits made to its other
     * fields while it waits, and the tick cannot come back for them: their
     * snapshot never moved, but the watermark went past the record. So the
     * fields it does not wait for travel, and the ones it waits for are held by
     * the carrier and by the pass's own refusal to write a deferred pair — not
     * by a condition stated a second time in an applier.
     */
    private static final Set<PairState> ACTED_ON = Set.of(PairState.SYNCED, PairState.DEFERRED);

    public CarriedPair {
        Objects.requireNonNull(pair, "pair");
        Objects.requireNonNull(here, "here");
        Objects.requireNonNull(there, "there");
        Objects.requireNonNull(counterpartId, "counterpartId");
        Objects.requireNonNull(snapshot, "snapshot");
    }

    /** Whether a pair in this state is one an applier may write through. */
    public static boolean mayBeCarriedTo(PairState state) {
        return ACTED_ON.contains(state);
    }

    /**
     * The pair naming {@code record} on the side it was read from, if it is one
     * a change may be carried to at all.
     *
     * <p>Empty for four different reasons, each of which is a decision and none
     * of which is an error: no pair names the record (creating one is the
     * sink's, and it has either just done so or decided not to); the pair is
     * held whole by somebody else, so writing around it would answer a question
     * that is open; the pair names no counterpart, so there is nothing to read
     * the other side from and nothing to write to; or it has never been
     * canonized, so there is no baseline to compare against — compared against
     * an empty one, every field of both sides reads as moved and the record is
     * rewritten on both sides.
     */
    public static Optional<CarriedPair> of(
            DSLContext lockedContext, EntityPairRepository pairs, LoadedRecord record) {

        Objects.requireNonNull(lockedContext, "lockedContext");
        Objects.requireNonNull(pairs, "pairs");
        Objects.requireNonNull(record, "record");

        Optional<EntityPair> found = pairs.findBySideId(lockedContext, record.flowId(),
                record.selection(), record.side(), record.entity().id());
        if (found.isEmpty()) {
            return Optional.empty();
        }
        EntityPair pair = found.get();
        if (!mayBeCarriedTo(pair.state())) {
            LOG.debug("Pair {} of flow {} is {}, so nothing is applied to it",
                    pair.id(), record.flowId(), pair.state());
            return Optional.empty();
        }
        SideLabel here = record.side();
        SideLabel there = here.other();
        String counterpartId = pair.identity().idOn(there);
        if (counterpartId == null) {
            return Optional.empty();
        }
        // A present snapshot is not a canonized pair: a freshly reserved one
        // reads back with canonVersion 0 and holds no baseline at all.
        Optional<EntityPairSnapshot> baseline = new EntityPairSnapshotRepository(lockedContext)
                .findById(pair.id())
                .filter(snapshot -> snapshot.canonVersion() != 0);
        if (baseline.isEmpty()) {
            LOG.debug("Pair {} of flow {} has never been canonized; there is nothing to compare with",
                    pair.id(), record.flowId());
            return Optional.empty();
        }
        return Optional.of(new CarriedPair(pair, here, there, counterpartId, baseline.get()));
    }
}
