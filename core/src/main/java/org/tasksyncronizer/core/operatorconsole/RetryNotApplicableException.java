package org.tasksyncronizer.core.operatorconsole;

import java.util.Objects;

/**
 * A {@code RETRY_CAUSE} named an incident whose cause a retry cannot fix by
 * construction (OPS-26).
 *
 * <p>Refused on submission rather than accepted and later stamped applied with
 * nothing moved — a decision marked done that did nothing is exactly what the
 * retry's own entry point refuses to answer (PAIR-24). The message is the
 * platform's own and names the cause and why, which is what the caller needs to
 * stop asking.
 */
public class RetryNotApplicableException extends RuntimeException {

    private final IncidentClassifier classifier;

    public RetryNotApplicableException(IncidentClassifier classifier) {
        super("A retry cannot fix " + Objects.requireNonNull(classifier, "classifier")
                + ": a creation whose outcome is unknown may already have written a record, and"
                + " a second one would be a duplicate (IL-8.2). Look in the target system for the"
                + " record; there is no form of decision for this cause yet.");
        this.classifier = classifier;
    }

    public IncidentClassifier classifier() {
        return classifier;
    }
}
