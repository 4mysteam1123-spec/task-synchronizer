package org.tasksyncronizer.core.conflictconsole;

import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.util.Map;
import java.util.UUID;

/**
 * What the pair card's live read hands its two answers to, to have them compared
 * (OCC-5). A port, so pair inspection asks for a comparison without knowing how
 * one is computed, and a deployment that computes none answers so in words.
 */
@FunctionalInterface
public interface ComparisonOfALiveRead {

    /**
     * @param answered   the sides that answered with a record
     * @param unanswered the sides that did not, each with the live read's outcome
     */
    PairComparison of(UUID pairId, Map<SideLabel, ExternalEntity> answered, Map<SideLabel, String> unanswered);

    static ComparisonOfALiveRead none() {
        return (pairId, answered, unanswered) -> PairComparison.notOffered();
    }
}
