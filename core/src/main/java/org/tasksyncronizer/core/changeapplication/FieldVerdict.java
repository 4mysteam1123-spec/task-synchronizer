package org.tasksyncronizer.core.changeapplication;

import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.util.Objects;

/**
 * What the next tick that carries a pair does with one field — the applying
 * half's own decision, computed by {@link TickVerdict} and never re-derived by
 * whoever shows it (D135, OCC-5).
 *
 * <p>A decision and not an act: the tick acts on it and the conflict console
 * shows it, and both get it from the same functions.
 */
public sealed interface FieldVerdict {

    /** Neither side moved away from the snapshot: nothing is owed. */
    record Nothing() implements FieldVerdict {
    }

    /** One side moved, and the change travels to the other (APL-3). */
    record Carry(SideLabel from, SideLabel to) implements FieldVerdict {

        public Carry {
            Objects.requireNonNull(from, "from");
            Objects.requireNonNull(to, "to");
        }
    }

    /**
     * One side moved, and the change does not travel: the way into the other
     * side is closed on this record. It stays outstanding and travels on the
     * first tick the way opens (APL-13, CD-7, APL-6.4).
     */
    record NotCarried(SideLabel from, SideLabel to, Closure why) implements FieldVerdict {

        public NotCarried {
            Objects.requireNonNull(from, "from");
            Objects.requireNonNull(to, "to");
            Objects.requireNonNull(why, "why");
        }
    }

    /**
     * Both sides reached one value: nothing is written, and only the snapshot
     * catches up (§6.1 row 6). For a link field it is also a baseline
     * established where the pair had none and both sides agree (LINK-20.4).
     */
    record CatchUp() implements FieldVerdict {
    }

    /**
     * What moved is that a value — or the record — is gone on one side, and
     * carrying an absence is {@code deletions}' (APL-3.3, D14): the field is
     * left outstanding.
     */
    record LeftToDeletions() implements FieldVerdict {
    }

    /** Both sides moved apart, and the declared master's value wins (CR-7, LINK-14). */
    record ResolvedByMaster(SideLabel master, SideLabel to) implements FieldVerdict {

        public ResolvedByMaster {
            Objects.requireNonNull(master, "master");
            Objects.requireNonNull(to, "to");
        }
    }

    /**
     * Master's set names records with no pair yet, so nothing is decided and the
     * pair waits for them (LINK-14.3).
     */
    record MasterWaits() implements FieldVerdict {
    }

    /**
     * Both sides moved apart and nothing settles it, for the reason named — the
     * same reason {@code BOTH_SIDES_DIVERGED}'s {@code errorType} carries (CR-13).
     *
     * @param presented whether the divergence is presented to an operator. It is
     *                  held, rather than presented, in exactly one case: every
     *                  direction of the record is suppressed (APL-5, CD-7)
     */
    record Residual(UnresolvedBecause because, boolean presented) implements FieldVerdict {

        public Residual {
            Objects.requireNonNull(because, "because");
        }
    }

    /** Why a direction is closed on a record. */
    enum Closure {

        /**
         * The document closes the direction: its source is declared
         * {@code polled: false}, or the receiving side declares no {@code write}
         * at all (FC-10, D139).
         */
        DIRECTION_CLOSED,

        /** A skip rule suppresses the operation on this record (D106, CD-7). */
        SKIP_RULE,

        /** The receiving side declares no {@code write} for the field (APL-6.4, APL-11). */
        NO_WRITE
    }
}
