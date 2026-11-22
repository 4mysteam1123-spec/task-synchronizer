package org.tasksyncronizer.core.operatorconsole;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.Objects;
import java.util.Optional;

/**
 * The threshold a flow declares, or the absence of one (OPS-11).
 *
 * <p><b>Optional, and its absence means no threshold.</b> A default value would
 * turn a version upgrade into a change of behaviour in a running deployment:
 * flows would begin stopping themselves on a number that appeared implicitly,
 * which nobody chose and nobody could point at. Making it required would fail
 * startup validation for every existing document at once. So it is optional,
 * and a flow's card shows that no threshold is set rather than staying silent
 * about it.
 *
 * @param pairsPerCause the most distinct pairs one cause may hold before the
 *                      flow is stopped
 */
public record IncidentThresholdSettings(int pairsPerCause) {

    /** The flow-level key this capability reserves. */
    public static final String INCIDENT_THRESHOLD_KEY = "incidentThreshold";

    static final String PAIRS_PER_CAUSE = "pairsPerCause";

    public IncidentThresholdSettings {
        if (pairsPerCause < 1) {
            throw new IllegalArgumentException(
                    "a threshold of zero stops a flow on its first incident, which every flow has;"
                            + " to declare no threshold, leave the section out (OPS-11.2)");
        }
    }

    /**
     * What {@code document} declares, or empty where it declares nothing.
     *
     * <p>Reads the raw document rather than the envelope, because the envelope
     * interprets only {@code sides} and {@code selections} — everything else is
     * its section owner's to read (the flow-config registration contract).
     */
    public static Optional<IncidentThresholdSettings> from(JsonNode document) {
        Objects.requireNonNull(document, "document");
        JsonNode section = document.get(INCIDENT_THRESHOLD_KEY);
        if (section == null || !section.has(PAIRS_PER_CAUSE)) {
            return Optional.empty();
        }
        return Optional.of(new IncidentThresholdSettings(section.get(PAIRS_PER_CAUSE).asInt()));
    }
}
