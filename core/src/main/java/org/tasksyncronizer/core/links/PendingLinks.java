package org.tasksyncronizer.core.links;

import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * The links an entity was created without (D29), waiting for the phase that
 * attaches them (D31).
 *
 * <p>The targets are ids on {@code sourceSide} — the system the load read them
 * from. Resolving them to the counterpart's ids is the attachment phase's, and
 * deliberately not done here: at creation time the target of a link may have no
 * pair at all, and a row that stored the resolved answer would have nothing to
 * store for exactly the links that need waiting for.
 *
 * @param pairId     the pair whose counterpart is missing these links
 * @param flowId     the flow that owns the pair
 * @param selection the pair's selection — the linking record's, not the
 *                   linked-to record's
 * @param sourceSide the side {@code links}' target ids belong to
 * @param links      canonical link field name to the targets it names
 */
public record PendingLinks(
        UUID pairId,
        UUID flowId,
        String selection,
        SideLabel sourceSide,
        Map<String, List<String>> links) {

    public PendingLinks {
        Objects.requireNonNull(pairId, "pairId");
        Objects.requireNonNull(flowId, "flowId");
        Objects.requireNonNull(selection, "selection");
        Objects.requireNonNull(sourceSide, "sourceSide");
        Objects.requireNonNull(links, "links");

        Map<String, List<String>> ordered = new LinkedHashMap<>();
        links.forEach((field, targets) -> ordered.put(field, List.copyOf(targets)));
        links = java.util.Collections.unmodifiableMap(ordered);
    }

    public boolean isEmpty() {
        return links.isEmpty();
    }

    /**
     * Whether the source named no target at all — in any link field.
     *
     * <p>Not the same question as {@link #isEmpty()}, and the difference is a
     * field the record carries with nothing in it: a cleared {@code
     * cardinality: one} link arrives as a field naming no target, so the map is
     * not empty while there is still nothing to attach. What reads this is the
     * establishing of the pair's links (CANON-10.2), which asks about targets
     * rather than about fields.
     */
    public boolean namesNoTarget() {
        return links.values().stream().allMatch(List::isEmpty);
    }
}
