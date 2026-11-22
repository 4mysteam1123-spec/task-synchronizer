package org.tasksyncronizer.core.operatorconsole;

/**
 * What an operator decided to do about an incident (D57, OPS-8).
 *
 * <p>A closed set, and "open to forms other capabilities define" means a new
 * form arrives as a migration in the change that defines it — not as free text
 * here. A value no applier knows is a decision that is silently never applied,
 * which is the one outcome an operator cannot distinguish from a platform that
 * ignored them.
 */
public enum ResolutionAction {

    /**
     * "I fixed the cause; try everything it was holding again" (OPS-10).
     *
     * <p>The form for everything the platform cannot observe: a right granted
     * in the external system, data corrected there, a directory filled in. What
     * it <em>can</em> observe — an edited flow document — needs no action at
     * all, because the tick compares versions and re-evaluates by itself.
     *
     * <p>One such action releases every pair the cause holds, because the
     * incident row is one per cause (OPS-4) and therefore <em>is</em> the cause.
     */
    RETRY_CAUSE,

    /**
     * "This one revision cannot be expressed in the target system; go on from
     * the next" (D115).
     *
     * <p>The only form with a consumer today: a per-revision replay stopped by
     * {@code REVISION_REPLAY_BLOCKED} has exactly two ways out, and this is the
     * one the platform cannot reach on its own. Restarting the replay would
     * rewrite history already applied, and jumping to the latest state is the
     * collapsed creation D84 forbids.
     */
    SKIP_REVISION,

    /**
     * "Read this flow's window again from the bound I name" (APL-7).
     *
     * <p>The one form that is about the <b>flow</b> rather than about an
     * incident, so it names no incident and its application does not end in one
     * pair being reworked. It exists because {@code change-detection} shipped
     * without the applying half: a change to an already-paired record was
     * found, counted and passed over while the watermark advanced past it
     * (CD-19), so the edits made in that period are behind the cursor and will
     * not be found again. Winding back is the only remedy, and it is safe by
     * construction — re-delivery produces no other outcome than a single
     * delivery (D4, CD-4).
     *
     * <p>It carries its own bound and its own reason, and a row without a bound
     * is refused rather than defaulted: a rewind with no subject is not a
     * narrower decision, it is a cursor moved to wherever the applier happened
     * to look.
     */
    REWIND_WATERMARK,

    /**
     * "On this field of this pair, side X's value stands" — a one-off master of
     * one event of one pair (DEC-2, D153).
     *
     * <p>Not a declaration of master (CR-10): the next edit of the same field on
     * both sides is a divergence again. Executed by the applying half where the
     * master rule is asked, and only over the values the operator was shown —
     * the decision carries their hashes and goes {@link DecisionOutcome#STALE}
     * where a re-read finds others (DEC-6).
     */
    TAKE_SIDE,

    /**
     * "Carry this contested deletion" — standing in for D76's unmet condition
     * for one pair, executed by the one deletion transfer under its own
     * declarations (DEC-3, D153).
     */
    CARRY_DELETION,

    /**
     * "Re-create this record where it went" — the one rebinding and the one
     * creation door, also on a flow that does not declare {@code restore}
     * (DEC-4, RST-4, D152).
     */
    RESTORE_RECORD,

    /**
     * "Read this pair again" — a debt on both its sides, for a pair with no
     * incident to decide about (DEC-5, PAIR-26, D150).
     *
     * <p>About the <b>pair</b>, as {@link #REWIND_WATERMARK} is about the flow:
     * it names a pair and never an incident.
     */
    REREAD_PAIR;

    /**
     * Whether this form is settled by the executor that meets it rather than by
     * being taken off the queue (DEC-7).
     */
    public boolean settledByItsExecutor() {
        return this == TAKE_SIDE || this == CARRY_DELETION || this == RESTORE_RECORD;
    }

    /**
     * The action this name spells, refusing anything else by that name.
     *
     * <p>Here rather than at the surface, and never a bare {@code valueOf}: the
     * name arrives in a request body, so an unknown one is a caller's mistake
     * and has to be told apart from a defect of the service. {@code valueOf}
     * answers both with the same {@link IllegalArgumentException}, which a
     * surface can only render as a 500.
     *
     * @throws UnknownResolutionActionException naming what was asked for and
     *         what the closed set holds
     */
    public static ResolutionAction of(String name) {
        for (ResolutionAction action : values()) {
            if (action.name().equals(name)) {
                return action;
            }
        }
        throw new UnknownResolutionActionException(name);
    }
}
