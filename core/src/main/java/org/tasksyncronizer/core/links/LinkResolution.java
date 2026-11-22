package org.tasksyncronizer.core.links;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * What resolving one entity's links produced: the targets that have a
 * counterpart, the records that do not have a pair yet, and the fields that
 * cannot be resolved at all.
 *
 * <p>All of it at once, rather than one or the other. A link set is attached
 * whole or not at all — attaching the resolvable half and waiting on the rest
 * would write a set the source never had, and a {@code cardinality: many} field
 * carrying half its members reads, to every later comparison, as a member the
 * other side removed.
 *
 * @param resolved   canonical link field to the counterpart ids it names
 * @param pairs      the same targets as the pair's snapshot records them
 *                   (CANON-10): one entry per resolved target of {@code
 *                   resolved}, in the same order. Pairs and not side
 *                   identifiers, because the baseline both sides are compared
 *                   with cannot carry a side without reading as diverged on
 *                   whichever side it does not carry (D140)
 * @param missing    the records that have to be loaded before this entity's
 *                   links can be written, in the order they were met
 * @param suppressed the subset of {@code missing} whose record does have a pair
 *                   and will not gain a counterpart while a skip rule stands
 *                   (D106). Listed apart because it is the one kind of wait an
 *                   operator can act on before the deferred-work TTL runs out:
 *                   the flow is configured to skip a record another record
 *                   links to, and nothing but a configuration edit ends that
 *                   wait (D69)
 * @param faults     the link fields no target could be derived from — a
 *                   configuration defect, reported rather than waited for
 */
public record LinkResolution(
        Map<String, List<String>> resolved,
        Map<String, List<UUID>> pairs,
        List<LinkDependency> missing,
        List<LinkDependency> suppressed,
        List<LinkFault> faults) {

    public LinkResolution {
        Objects.requireNonNull(resolved, "resolved");
        Objects.requireNonNull(pairs, "pairs");
        Objects.requireNonNull(missing, "missing");
        Objects.requireNonNull(suppressed, "suppressed");
        Objects.requireNonNull(faults, "faults");

        Map<String, List<String>> ordered = new LinkedHashMap<>();
        resolved.forEach((field, targets) -> ordered.put(field, List.copyOf(targets)));
        resolved = Collections.unmodifiableMap(ordered);

        Map<String, List<UUID>> orderedPairs = new LinkedHashMap<>();
        pairs.forEach((field, targets) -> orderedPairs.put(field, List.copyOf(targets)));
        pairs = Collections.unmodifiableMap(orderedPairs);
        missing = List.copyOf(missing);
        suppressed = List.copyOf(suppressed);
        faults = List.copyOf(faults);
    }

    /** Whether every target this entity links to has a counterpart to point at. */
    public boolean complete() {
        return missing.isEmpty() && faults.isEmpty();
    }

    /**
     * Whether waiting can still end this: a fault never resolves itself, so an
     * entity carrying one is reported and left, never deferred.
     *
     * <p>A fault that does not park the pair does not stop a wait either. A
     * target another flow pairs is a link this flow will never carry (LINK-23),
     * and a target that is merely unloaded is one it will — the second is worth
     * waiting for whatever the first is doing on the same record.
     */
    public boolean waitable() {
        return !parksThePair() && !missing.isEmpty();
    }

    /**
     * The link fields a fault makes unwritable, which the pass leaves out
     * whole (LINK-23.1).
     *
     * <p>Per field and never per target: dropping the faulted target and
     * writing the rest of its field is the one outcome that must not happen — a
     * {@code many} field would be written as a set the source never had, and a
     * {@code one} field as an explicit null over a target that resolved. The
     * field's companions are a different matter: they resolved, and holding
     * them back on account of a neighbour would lose the record's parent over
     * a "relates to" nobody carries.
     */
    public Set<String> faultedFields() {
        Set<String> fields = new LinkedHashSet<>();
        faults.forEach(fault -> fields.add(fault.canonField()));
        return fields;
    }

    /**
     * Whether one of these faults is a reason to move the pair out of the
     * pass's way (D12, NEEDS_ATTENTION).
     *
     * <p>Left in {@code SYNCED}, a pair the pass can never write stays in the
     * attachable window for ever — offered first on every batch, since that
     * window is ordered by pair id, spending a slot and re-issuing the same
     * incident on every tick. That is the right answer for a defect somebody
     * has to fix and the wrong one for a link this flow simply does not carry,
     * whose record is otherwise synchronized.
     */
    public boolean parksThePair() {
        return faults.stream().anyMatch(LinkFault::parksThePair);
    }
}
