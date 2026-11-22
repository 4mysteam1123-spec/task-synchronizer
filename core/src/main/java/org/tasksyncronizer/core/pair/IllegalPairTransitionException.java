package org.tasksyncronizer.core.pair;

/**
 * A transition outside the closed set of D12 was attempted.
 *
 * <p>Raised rather than answered with a silent no-op: a missing transition is
 * a defect in the calling capability, not a condition of the record being
 * synchronized, and it has to surface while that capability is being written.
 * It is deliberately not an incident against the record either — nothing about
 * the record's data caused it.
 */
public class IllegalPairTransitionException extends RuntimeException {

    private final PairState from;
    private final PairState to;

    public IllegalPairTransitionException(PairState from, PairState to) {
        super("entity_pair has no transition " + from + " -> " + to
                + "; the transition set of D12 is closed, so this is a defect in the caller"
                + " rather than a state the pair can reach");
        this.from = from;
        this.to = to;
    }

    public PairState from() {
        return from;
    }

    public PairState to() {
        return to;
    }
}
