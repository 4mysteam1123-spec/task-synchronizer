package org.tasksyncronizer.core.pair;

import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.util.Objects;
import java.util.UUID;

/**
 * Which two records an {@code entity_pair} links: one record of the own
 * system and one of the external system, inside one flow and one selection
 * (F13, D78, D79).
 *
 * <p>Always 1:1. The cardinality of an individual link field on the entity is
 * a property of that field's configuration (owned by links-attachments), not
 * of pair identity: an entity linking to three others is still exactly one
 * pair, with the three targets as field content on its snapshot.
 *
 * <p>Either side id may be absent while the counterpart has not been created
 * yet. Any number of such pairs coexist; what cannot coexist is two pairs
 * naming the same <em>existing</em> record, which is enforced by a unique
 * index per side rather than by convention.
 *
 * @param flowId     the flow that owns the pair, and the only one whose jobs
 *                   may write it (D34)
 * @param selection the selection within that flow (D78)
 * @param externalIdA the record named on side {@code A}, or null if none yet
 * @param externalIdB the record named on side {@code B}, or null if none yet
 */
public record EntityPairIdentity(
        UUID flowId, String selection, String externalIdA, String externalIdB) {

    public EntityPairIdentity {
        Objects.requireNonNull(flowId, "flowId");
        Objects.requireNonNull(selection, "selection");
    }

    /**
     * The record this pair names on {@code side}, or {@code null} while that
     * side has no record yet.
     *
     * <p>Here rather than at each call site. The branch is one conditional, and
     * it was written out separately in the repository, in link resolution, in
     * the attachment phase and in the replay resumer — four chances for one of
     * them to read the wrong column and hand back the id of the side it was not
     * asked about, which is exactly the dangling cross-system reference link
     * resolution exists to prevent.
     */
    public String idOn(SideLabel side) {
        Objects.requireNonNull(side, "side");
        return side == SideLabel.A ? externalIdA : externalIdB;
    }
}
