package org.tasksyncronizer.core.deletions;

import java.util.Objects;
import java.util.UUID;

/**
 * A pair whose identifier on one side the completed enumeration did not return
 * — a reason to ask that system about the record, and nothing more (DEL-12).
 *
 * <p><b>A candidate is not a deletion.</b> The flow creates records on both
 * sides for as long as a pass is accumulating (F17), so a page read early does
 * not contain a record created late, while the pair for it exists by the time
 * the diff runs. The enumeration is how a candidate is <em>found</em>; an
 * addressed read of that identifier is how anything is <em>concluded</em>.
 *
 * @param externalId the identifier on the side this pass enumerated, which is
 *                   what the confirming read is addressed to
 */
public record ReconciliationCandidate(UUID pairId, String externalId) {

    public ReconciliationCandidate {
        Objects.requireNonNull(pairId, "pairId");
        Objects.requireNonNull(externalId, "externalId");
    }
}
