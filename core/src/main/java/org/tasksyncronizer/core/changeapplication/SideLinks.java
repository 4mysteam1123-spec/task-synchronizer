package org.tasksyncronizer.core.changeapplication;

import org.tasksyncronizer.core.canon.CanonCodec;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.links.LinkResolver;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/**
 * One side's links as the comparison sees them: the pairs each link field
 * names, and the fields this tick may not act on at all.
 *
 * <p><b>Pairs, not identifiers</b> (D140). The snapshot is what both sides are
 * compared against, so the two readings have to meet somewhere that belongs to
 * neither of them; {@code entity_pair} is that place, and D121 already resolves
 * a target through it.
 *
 * <p><b>A target that does not resolve to a pair of this flow is not in the
 * set</b> (D141). A record has links inside its flow and links outside it — to
 * a neighbouring team project, to a record no selection covers — and the
 * counterpart has only the first kind. Left in, the second reads on every
 * comparison as an element the other side removed, on every such record. The
 * cost is stated where it is paid: a link out of the flow is not carried, not
 * removed and not a divergence — for this comparison it does not exist.
 *
 * @param targets  canonical link field to the pairs it names
 * @param reads    the link fields this side's mapping declares a read for — a
 *                 property of the document, so a field outside it means "this
 *                 side has no opinion" rather than "this side has none of them"
 *                 (APL-1.4)
 * @param unusable the fields something is wrong with on this side, which this
 *                 tick therefore leaves exactly as they are: an identifier that
 *                 names more than one pair of the flow is the case today, and
 *                 no reading of it is the record's own (LINK-20, D-U3)
 * @param awaiting per field, the targets this side names that no pair of the
 *                 deployment names yet — in this side's own identifiers, since
 *                 they have no pair to be named by. Not in {@code targets}
 *                 (D141), and still a fact the merge needs: a delta naming one
 *                 of them defers whole (LINK-21), so another side's delta goes
 *                 first (LINK-15), and a master whose set names one decides
 *                 nothing yet (LINK-14.3)
 */
public record SideLinks(
        SideLabel side,
        Map<String, Set<UUID>> targets,
        Set<String> reads,
        Set<String> unusable,
        Map<String, Set<String>> awaiting) {

    public SideLinks(
            SideLabel side, Map<String, Set<UUID>> targets, Set<String> reads, Set<String> unusable) {
        this(side, targets, reads, unusable, Map.of());
    }

    public SideLinks {
        Objects.requireNonNull(side, "side");
        Map<String, Set<UUID>> copied = new LinkedHashMap<>();
        Objects.requireNonNull(targets, "targets").forEach(
                (field, pairs) -> copied.put(field, Collections.unmodifiableSet(new LinkedHashSet<>(pairs))));
        targets = Collections.unmodifiableMap(copied);
        reads = Collections.unmodifiableSet(new LinkedHashSet<>(Objects.requireNonNull(reads, "reads")));
        unusable = Collections.unmodifiableSet(
                new LinkedHashSet<>(Objects.requireNonNull(unusable, "unusable")));
        Map<String, Set<String>> waiting = new LinkedHashMap<>();
        Objects.requireNonNull(awaiting, "awaiting").forEach(
                (field, ids) -> waiting.put(field, Collections.unmodifiableSet(new LinkedHashSet<>(ids))));
        awaiting = Collections.unmodifiableMap(waiting);
    }

    /** The targets of a field that have no pair anywhere yet, as this side names them. */
    public Set<String> awaitingOf(String canonField) {
        return awaiting.getOrDefault(canonField, Set.of());
    }

    public Set<UUID> targetsOf(String canonField) {
        return targets.getOrDefault(canonField, Set.of());
    }

    /**
     * This side's corner of the comparison for one link field.
     *
     * @param present whether the side served the record at all — a record that
     *                is gone has no links rather than an empty set of them, and
     *                what to do about a record one side no longer has belongs
     *                to {@code deletions} (D14)
     */
    public ComparedValue cornerOf(String canonField, boolean present) {
        if (!reads.contains(canonField) || unusable.contains(canonField)) {
            return ComparedValue.unknown();
        }
        return present ? asCompared(targetsOf(canonField)) : ComparedValue.absent();
    }

    /**
     * A set of pairs as the one value the comparison takes.
     *
     * <p>Sorted before it is hashed, because the set is the fact and the order
     * is not: a system that returns a record's links in no fixed order would
     * otherwise produce a change on every tick (LINK-20.2). Hashed through
     * {@link CanonCodec} rather than by {@code Set.hashCode}, so that what this
     * comparison is made of is the same canonical form everything else in the
     * platform compares by (§6.3).
     */
    public static ComparedValue asCompared(Set<UUID> pairs) {
        return ComparedValue.of(asValue(pairs));
    }

    /**
     * A set of pairs as the canonical value it is — sorted, as strings. What a
     * link field's journal row keeps of the set master overwrote (CR-8, CR-17):
     * the same form the comparison hashes, so the row and the comparison cannot
     * disagree about what the value was.
     */
    public static ArrayNode asValue(Set<UUID> pairs) {
        ArrayNode sorted = JsonNodeFactory.instance.arrayNode();
        new TreeSet<>(pairs).forEach(pair -> sorted.add(pair.toString()));
        return sorted;
    }

    /** The link fields either side of this pair has anything to say about. */
    public static Set<String> fieldsOf(SideLinks a, SideLinks b) {
        Set<String> fields = new LinkedHashSet<>(a.reads());
        fields.addAll(b.reads());
        return fields;
    }

    /** A side that was not read at all — it serves the record no longer, or never did. */
    public static SideLinks noneOf(SideLabel side, Set<String> reads) {
        return new SideLinks(side, Map.of(), reads, Set.of());
    }

    /**
     * One side's link targets as the pairs they name, out of the resolver's
     * classification (D140, D141) — the one statement of it, read by the tick
     * and by the conflict console alike (D135).
     *
     * <p>A target that resolves to no pair of this flow is not in the answer: a
     * record has links inside the flow and links outside it, and the second kind
     * read as part of the set would show up, on every comparison, as an element
     * the other side had removed. A target waiting for its counterpart is held
     * apart (LINK-15, LINK-14.3). An identifier that names more than one pair
     * makes its field unusable on this side: choosing one of the pairs would
     * point the link at an arbitrary record (LINK-20) — saying so is the
     * caller's.
     */
    public static SideLinks fromClassified(
            SideLabel side,
            List<LinkResolver.ResolvedTarget> classified,
            Set<String> reads) {

        Map<String, List<UUID>> targets = new LinkedHashMap<>();
        Set<String> unusable = new LinkedHashSet<>();
        Map<String, Set<String>> awaiting = new LinkedHashMap<>();
        for (LinkResolver.ResolvedTarget resolved : classified) {
            if (resolved.verdict() == LinkResolver.TargetVerdict.AMBIGUOUS) {
                unusable.add(resolved.canonField());
                continue;
            }
            if (resolved.pair() != null) {
                targets.computeIfAbsent(resolved.canonField(), field -> new ArrayList<>())
                        .add(resolved.pair());
            } else if (resolved.verdict() == LinkResolver.TargetVerdict.AWAITING_COUNTERPART
                    || resolved.verdict()
                            == LinkResolver.TargetVerdict.AWAITING_SUPPRESSED_COUNTERPART) {
                awaiting.computeIfAbsent(resolved.canonField(), field -> new LinkedHashSet<>())
                        .add(resolved.externalId());
            }
        }
        return of(side, targets, reads, unusable, awaiting);
    }

    /** A convenience for callers holding the resolver's answer as lists. */
    public static SideLinks of(
            SideLabel side, Map<String, List<UUID>> targets, Set<String> reads, Set<String> unusable) {
        return of(side, targets, reads, unusable, Map.of());
    }

    /** The same, with the targets that wait for a pair (LINK-15, LINK-14.3). */
    public static SideLinks of(
            SideLabel side,
            Map<String, List<UUID>> targets,
            Set<String> reads,
            Set<String> unusable,
            Map<String, Set<String>> awaiting) {
        Map<String, Set<UUID>> sets = new LinkedHashMap<>();
        targets.forEach((field, pairs) -> sets.put(field, new LinkedHashSet<>(pairs)));
        return new SideLinks(side, sets, reads, unusable, awaiting);
    }
}
