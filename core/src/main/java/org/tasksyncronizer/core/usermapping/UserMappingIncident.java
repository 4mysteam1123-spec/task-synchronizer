package org.tasksyncronizer.core.usermapping;

import org.tasksyncronizer.core.operatorconsole.IncidentClassifier;

import java.util.Objects;

/**
 * Something the registry could not settle on its own, carried out on the
 * operation's outcome (D70).
 *
 * <p>Carried rather than stored, and that is <em>not</em> the shortfall
 * {@code operator-console} closed elsewhere. A {@code sync_incident} row names
 * a flow (OPS-2), and the registry is not a flow's: it belongs to a connector
 * and is shared by every flow whose side names one, which is the same reason a
 * registry write takes no flow's advisory lock. An import is a programmatic
 * call that returns its outcome to the caller; the surface that will put
 * something in front of it is {@code user-mapping-surface}'s.
 *
 * <p>The classifier is the platform's one vocabulary all the same
 * ({@link IncidentClassifier}, OPS-5): a capability with nowhere to store an
 * incident is still not licensed to name its causes differently from every
 * other.
 *
 * @param classifier one of D70's fixed codes — this capability raises
 *                   {@code MATCH_AMBIGUOUS}, for the same reason link
 *                   resolution does (D121): more than one candidate and nothing
 *                   to choose by, so choosing would assign a person's work to
 *                   an arbitrary someone and hide the collision for good
 */
public record UserMappingIncident(
        IncidentClassifier classifier, String connector, String detail) {

    public UserMappingIncident {
        Objects.requireNonNull(classifier, "classifier");
        Objects.requireNonNull(connector, "connector");
        Objects.requireNonNull(detail, "detail");
    }

    static UserMappingIncident ambiguous(String connector, String detail) {
        return new UserMappingIncident(IncidentClassifier.MATCH_AMBIGUOUS, connector, detail);
    }
}
