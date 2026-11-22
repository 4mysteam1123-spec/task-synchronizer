package org.tasksyncronizer.core.conflictdecisions;

import java.util.Objects;

/**
 * A decision about one pair refused on submission, with the reason named
 * (DEC-2 … DEC-5). Nothing was written: no {@code resolution} row and no
 * journal entry.
 */
public class DecisionRefusedException extends RuntimeException {

    private final DecisionRefusal refusal;

    public DecisionRefusedException(DecisionRefusal refusal, String message) {
        super(message);
        this.refusal = Objects.requireNonNull(refusal, "refusal");
    }

    public DecisionRefusal refusal() {
        return refusal;
    }
}
