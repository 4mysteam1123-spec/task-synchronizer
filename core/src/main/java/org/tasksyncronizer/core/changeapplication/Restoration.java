package org.tasksyncronizer.core.changeapplication;

import com.fasterxml.jackson.databind.JsonNode;
import org.jooq.DSLContext;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.initialload.LoadedRecord;
import org.tasksyncronizer.core.pair.EntityPair;
import org.tasksyncronizer.core.pair.RestoreReason;

/**
 * What {@code entity-restore} answers the applying half: whether this flow
 * re-creates a record under a new number, and the performing of one (RST-1,
 * RST-2, RST-3, D152).
 *
 * <p><b>A port, in the form of {@link DeletionTransfer} and {@link MasterRule}.</b>
 * The applying half is where a restore is <em>met</em> — the one place that has
 * read both sides and knows that one of them is gone — and decides which of the
 * outcomes applies: whether the way into the lost side is open is its own
 * question, asked of the flow's mapping ({@code SelectionMapping#carriesFrom}).
 * What it cannot answer is the flag and the mechanics of a restore, which are
 * another capability's; and it must not decide "restore is on" off whether the
 * bean was wired, which is why the flag is read from the document it is handed.
 *
 * <p>{@link #none()} is a supported shape and not a stub: a deployment that
 * wires no executor presents every restore as not enabled, exactly as a flow
 * that declares none.
 */
public interface Restoration {

    /** Whether the flow whose document this is declares {@code restore} (RST-1). */
    boolean enabledFor(JsonNode document);

    /**
     * Rebinds {@code pair} — whose record on {@code lost} is confirmed gone — and
     * hands the surviving record to the creation path in the same tick (RST-4,
     * RST-5).
     *
     * <p>Once this returns the pair is either created again or waiting in
     * {@code PENDING} with the permit, for the pass that creates permitted pairs
     * (IL-21); a failure of the hand-over after the rebinding committed is that
     * pass's to finish, not the caller's to handle.
     *
     * @param surviving the record as the surviving side serves it now, read by
     *                  this tick — what the new record is created from
     */
    void restore(DSLContext lockedContext, EntityPair pair, SideLabel lost, RestoreReason reason,
                 LoadedRecord surviving);

    /**
     * Whether an executor is wired at all — what an operator's decision to
     * restore one record asks instead of {@link #enabledFor}, since it is taken
     * on a flow that need not declare the section (DEC-4).
     */
    default boolean deployed() {
        return true;
    }

    /** A deployment without the executor: nothing is enabled and nothing is restored. */
    static Restoration none() {
        return new Restoration() {
            @Override
            public boolean enabledFor(JsonNode document) {
                return false;
            }

            @Override
            public boolean deployed() {
                return false;
            }

            @Override
            public void restore(DSLContext lockedContext, EntityPair pair, SideLabel lost,
                                RestoreReason reason, LoadedRecord surviving) {
                throw new IllegalStateException(
                        "no restore executor is wired, and a restore was asked of it for pair " + pair.id()
                                + "; enabledFor answers false for every document here, so the caller"
                                + " should never have got this far");
            }
        };
    }
}
