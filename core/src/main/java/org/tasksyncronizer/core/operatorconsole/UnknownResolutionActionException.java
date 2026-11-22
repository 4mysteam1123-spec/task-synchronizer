package org.tasksyncronizer.core.operatorconsole;

import java.util.Arrays;

/**
 * A decision naming a form of resolution that is not in the closed set (D115,
 * OPS-8).
 *
 * <p>Carries what the closed set holds, because that is the whole of what the
 * caller needs to correct the request — and because a value no applier knows is
 * a decision that would otherwise be recorded and silently never applied.
 */
public class UnknownResolutionActionException extends RuntimeException {

    private final String action;

    public UnknownResolutionActionException(String action) {
        super("'" + action + "' is not a form of resolution. The set is closed and holds "
                + Arrays.toString(ResolutionAction.values()) + "; a new form arrives as a migration"
                + " in the change that defines it, never as free text (D115).");
        this.action = action;
    }

    public String action() {
        return action;
    }
}
