package org.tasksyncronizer.core.operatorconsole;

import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.util.Objects;
import java.util.UUID;

/**
 * What a capability hands the intake point: everything the stored row needs,
 * held by the raiser at the moment it raises.
 *
 * <p><b>Carried, not looked up.</b> The intake is deliberately not allowed to
 * fill the gaps by reading {@code entity_pair}: the enrichment would find
 * nothing in exactly the cases the columns exist for — a
 * {@code CREATE_UNCONFIRMED} has no counterpart and a flow-level refusal has no
 * pair — while re-deriving what the raiser already had in its hands.
 *
 * @param flowId       the flow whose work stuck
 * @param selection    the selection the record belongs to, or null on a
 *                     flow-level incident
 * @param pairId       the pair, or null: its absence <em>is</em> the level
 *                     (OPS-3)
 * @param side         the side the cause is about — the side that refused,
 *                     which is not necessarily the side the record was read
 *                     from
 * @param externalIdA  the record on side {@code A}, or null while that side has
 *                     none
 * @param externalIdB  the record on side {@code B}, or null while that side has
 *                     none — which is what "counterpart unknown" looks like in
 *                     the row (OPS-2.2)
 * @param urlA         a direct address of the side-{@code A} record, or null
 * @param urlB         a direct address of the side-{@code B} record, or null
 * @param detail       why, in its classifier's closed vocabulary
 * @param configVersion the flow document version this was raised under, which
 *                      is what the pull compares against (OPS-10)
 */
public record RaisedIncident(
        UUID flowId,
        String selection,
        UUID pairId,
        SideLabel side,
        String externalIdA,
        String externalIdB,
        String urlA,
        String urlB,
        IncidentDetail detail,
        long configVersion) {

    public RaisedIncident {
        Objects.requireNonNull(flowId, "flowId");
        Objects.requireNonNull(detail, "detail");
    }

    /**
     * An incident about one record of one pair.
     *
     * @param side       the side the cause is about; the external ids are laid
     *                   out into their own columns from it, so that the row
     *                   reads the same whichever side raised
     * @param externalId the record on {@code side}
     * @param counterpartExternalId the record on the other side, or null when
     *                   there is not one — left empty rather than filled, since
     *                   its emptiness is the subject of some of these incidents
     */
    public static RaisedIncident onPair(
            UUID flowId,
            String selection,
            UUID pairId,
            SideLabel side,
            String externalId,
            String counterpartExternalId,
            IncidentDetail detail) {

        Objects.requireNonNull(side, "side");
        Objects.requireNonNull(pairId, "pairId");
        boolean sideIsA = side == SideLabel.A;
        return new RaisedIncident(
                flowId,
                Objects.requireNonNull(selection, "selection"),
                pairId,
                side,
                sideIsA ? externalId : counterpartExternalId,
                sideIsA ? counterpartExternalId : externalId,
                null,
                null,
                detail,
                0L);
    }

    /**
     * A refusal that touched no record at all: rights on an enumeration, a
     * spent call budget, a credential refused (CONN-21).
     *
     * <p>Never attributed to some pair to fill the column. A row naming a pair
     * sends an operator to a record that has nothing wrong with it, and the
     * threshold — which counts pairs — would read one arbitrary pair where the
     * truth is the whole flow.
     */
    public static RaisedIncident onFlow(UUID flowId, IncidentDetail detail) {
        return new RaisedIncident(flowId, null, null, null, null, null, null, null, detail, 0L);
    }

    /** The same incident, raised under a known flow document version (OPS-10). */
    public RaisedIncident under(long configVersion) {
        return new RaisedIncident(flowId, selection, pairId, side, externalIdA, externalIdB,
                urlA, urlB, detail, configVersion);
    }

    /** The same incident, carrying the addresses an operator goes to (D67). */
    public RaisedIncident at(String urlA, String urlB) {
        return new RaisedIncident(flowId, selection, pairId, side, externalIdA, externalIdB,
                urlA, urlB, detail, configVersion);
    }

    /** Which of the two kinds this is — read off the pair, never carried beside it. */
    public IncidentLevel level() {
        return pairId == null ? IncidentLevel.FLOW : IncidentLevel.PAIR;
    }

    public IncidentClassifier classifier() {
        return detail.classifier();
    }
}
