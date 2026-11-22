package org.tasksyncronizer.core.connector;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Turns a connector's declared capabilities into the limitation text §12 of the
 * requirements doc asks each connector to carry (task 6.4).
 *
 * <p>Derived rather than hand-written, because a hand-written limitations list
 * is one that goes stale the first time a connector's capabilities change. The
 * declaration in {@code capabilities} is the single source, and this is a view
 * of it — so a connector that switches to an API with ETag support stops
 * claiming a race window on the same commit that stops having one.
 */
public final class ConnectorLimitations {

    private ConnectorLimitations() {
    }

    /**
     * @return the limitations to document for {@code connectorName}, one
     * paragraph per declared shortfall, or empty if its declared capabilities
     * imply none
     */
    public static Optional<String> describe(String connectorName, ConnectorCapabilities capabilities) {
        List<String> limitations = new ArrayList<>();
        if (capabilities.hasUnguardedWriteRaceWindow()) {
            limitations.add(
                    "Connector '" + connectorName + "': the external system supports neither partial update nor"
                            + " an optimistic-concurrency primitive, so the connector's read-modify-write window"
                            + " is unguarded. A third-party write landing between the connector's read and its"
                            + " write is overwritten without a CONCURRENT_MODIFICATION incident being raised,"
                            + " because there is nothing to detect it with. Accepted and documented per §12"
                            + " (D108); mitigate with more frequent reconciliation (D3) for flows using this"
                            + " connector.");
        }
        if (!capabilities.supportsIdCursorPagination()) {
            limitations.add(
                    "Connector '" + connectorName + "': the external system cannot promise a deterministic"
                            + " id tiebreak among records sharing one updated_at, so this connector declares"
                            + " supportsIdCursorPagination: false (D119). The core's composite cursor is then"
                            + " not a guarantee of zero loss at a page boundary: where a boundary falls inside"
                            + " a group of records with equal updated_at and the system re-orders that group"
                            + " between requests, a record can be passed over entirely. That is not the same"
                            + " failure as a duplicate and is not covered by idempotency — a duplicate reaches"
                            + " the engine and is absorbed, a skipped record never reaches it, so nothing"
                            + " downstream can notice or report it. Accepted and documented per §12; mitigate"
                            + " with more frequent reconciliation (D3) for flows using this connector, which"
                            + " does not depend on stable ordering to catch a missed record eventually.");
        }
        if (!capabilities.supportsDeletion()) {
            limitations.add(
                    "Connector '" + connectorName + "': the external system offers no deletion, so this"
                            + " connector's delete raises rather than reporting an operation that did not"
                            + " happen. A deletion detected on the other side of a flow using this connector"
                            + " cannot be propagated here and is reported instead. Accepted and documented per"
                            + " §12 (F9).");
        }
        return limitations.isEmpty() ? Optional.empty() : Optional.of(String.join("\n\n", limitations));
    }
}
