package org.tasksyncronizer.core.changeapplication;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * One line of the journal of what a declared master destroyed (D52, CR-8).
 *
 * <p><b>Written per field, including where a whole record is discarded.</b> A
 * row of its own carrying a whole canonical record would be a second format for
 * one question, and the display that shows "why does this field hold this
 * value" would take it apart again anyway.
 *
 * <p><b>The value is canonical and is never accompanied by a native one.</b>
 * Canon is the engine's contract (§6.2); a native copy would be the first place
 * the core kept an external system's business data on disk (D6, D91).
 *
 * <p>Declared beside the port that carries it rather than in the capability that
 * owns the table, for the same reason {@code DeletionTransfer}'s types are: the
 * applying half has to be able to say what it is handing over without depending
 * on who stores it.
 *
 * @param value     what the losing side held, or {@code null} for a row that
 *                  discarded nothing — a replayed batch stopped on a target
 *                  that had moved (RR-6.1). It declines to write; it overwrites
 *                  nothing
 * @param confirmed whether the external write this row preceded went through.
 *                  A row is written <em>before</em> that write and confirmed
 *                  after it (CR-8.2), so an unconfirmed row is evidence of a
 *                  decision taken and not of one carried out
 */
public record DiscardedValue(
        UUID flowId,
        String selection,
        UUID pairId,
        String canonField,
        Instant at,
        JsonNode value,
        Kind kind,
        boolean confirmed) {

    /**
     * Why the row exists — what is counted per row, and what is counted per
     * event.
     *
     * <p><b>The kind is what keeps one aggregate from mixing two units.</b>
     * {@link #MASTER_RESOLUTION} and {@link #REPLAY_STOPPED} write one row per
     * event, so counting rows by field answers D73 directly.
     * {@link #MASTER_DELETION} writes a row per <em>field of the record it
     * destroyed</em>, because CR-8 requires the discarded state to be kept
     * whole — so a record of twenty fields would read as twenty resolutions of
     * one carried deletion, and a count over all kinds together would overstate
     * carried deletions by the width of the record.
     */
    public enum Kind {

        /** A master resolution overwrote the other side's value (CR-7, CR-16). */
        MASTER_RESOLUTION,

        /**
         * A carried master deletion took the surviving side's record with it
         * (CR-6, D15).
         *
         * <p>One row per non-empty field of that record, and every row of one
         * destruction carries the <em>same</em> moment — so the event is
         * {@code (pair_id, at)} and the count of carried deletions is over
         * distinct moments rather than over rows. Kept apart from
         * {@link #MASTER_RESOLUTION} for exactly that: the two are the same
         * decision and not the same unit.
         */
        MASTER_DELETION,

        /**
         * A replayed batch of accumulated revisions stopped because the target
         * had moved away from the snapshot (RR-6.1, D113).
         *
         * <p>One row per stopped batch however many revisions went through
         * before it, carrying no discarded value: the stop writes nothing, and
         * the only reason it is here at all is that D113 counts it — as one
         * aggregate over this journal rather than as a second number beside it.
         */
        REPLAY_STOPPED,

        /**
         * An operator took a side on one field of one pair, and the other
         * side's value was overwritten (DEC-2, DEC-8, D153).
         *
         * <p>A row per event, like {@link #MASTER_RESOLUTION}, and kept out of
         * the count D73 asks for: that count measures how often the
         * <em>rule</em> outweighs somebody's work, and a person's decision
         * folded into it would distort it the way a lookup recomputation would
         * (D103).
         */
        OPERATOR_CHOICE,

        /**
         * An operator carried a contested deletion, and the surviving record
         * went with it (DEC-3, DEC-8). A row per field of that record sharing
         * one moment, like {@link #MASTER_DELETION}, and outside D73 like
         * {@link #OPERATOR_CHOICE}.
         */
        OPERATOR_DELETION;

        /** Whether rows of this kind are an operator's decision rather than the rule's (D153). */
        public boolean byAnOperator() {
            return this == OPERATOR_CHOICE || this == OPERATOR_DELETION;
        }
    }

    public DiscardedValue {
        Objects.requireNonNull(flowId, "flowId");
        Objects.requireNonNull(selection, "selection");
        Objects.requireNonNull(pairId, "pairId");
        Objects.requireNonNull(canonField, "canonField");
        Objects.requireNonNull(at, "at");
        Objects.requireNonNull(kind, "kind");
    }

    /**
     * A value the master rule is about to overwrite, before the write is made.
     *
     * @param value what the losing side held, or {@code null} where what it did
     *              was <em>remove</em> the field: there is no value to keep, and
     *              the row exists because the count D73 asks for is of how often
     *              master's word outweighed somebody's action, not only of how
     *              often it outweighed a value (CR-16.1)
     */
    public static DiscardedValue resolvedByMaster(
            UUID flowId, String selection, UUID pairId, String canonField, JsonNode value,
            Instant at) {

        return new DiscardedValue(
                flowId, selection, pairId, canonField, at, value, Kind.MASTER_RESOLUTION, false);
    }

    /**
     * One field of a record a carried master deletion is about to destroy
     * (CR-6, CR-8).
     *
     * <p>The whole record goes to the journal, field by field, because the
     * record is what the decision destroys and this is the last account of it
     * anywhere (D23). What must not follow from that is a count that reads the
     * width of the record as a number of resolutions, which is why the rows
     * carry a kind of their own and share the {@code at} their caller took once
     * for the whole record.
     */
    public static DiscardedValue discardedByMasterDeletion(
            UUID flowId, String selection, UUID pairId, String canonField, JsonNode value,
            Instant at) {

        return new DiscardedValue(
                flowId, selection, pairId, canonField, at, value, Kind.MASTER_DELETION, false);
    }

    /** A value an operator's {@code TAKE_SIDE} is about to overwrite (DEC-2, DEC-8). */
    public static DiscardedValue chosenByAnOperator(
            UUID flowId, String selection, UUID pairId, String canonField, JsonNode value,
            Instant at) {

        return new DiscardedValue(
                flowId, selection, pairId, canonField, at, value, Kind.OPERATOR_CHOICE, false);
    }

    /** One field of a record an operator's carried deletion is about to destroy (DEC-3, DEC-8). */
    public static DiscardedValue discardedByAnOperatorsDeletion(
            UUID flowId, String selection, UUID pairId, String canonField, JsonNode value,
            Instant at) {

        return new DiscardedValue(
                flowId, selection, pairId, canonField, at, value, Kind.OPERATOR_DELETION, false);
    }

    /**
     * A batch of accumulated revisions that stopped on a target that had moved
     * (RR-6.1).
     *
     * <p>Confirmed as it is written, and that is not a shortcut: nothing
     * follows it that could confirm it. The ordering rule exists because an
     * external write comes after the row and may not happen; here there is no
     * write at all, and the stop is the event D113 asks to be counted.
     */
    public static DiscardedValue replayStopped(
            UUID flowId, String selection, UUID pairId, String canonField, Instant at) {

        return new DiscardedValue(
                flowId, selection, pairId, canonField, at, null, Kind.REPLAY_STOPPED, true);
    }
}
