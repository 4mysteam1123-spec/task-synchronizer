package org.tasksyncronizer.core.canon;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * The canonical links of a pair — the part of the snapshot a link change is
 * detected against (CANON-10, D140).
 *
 * <p><b>A target is a pair, not a record on a side.</b> The snapshot is the
 * baseline both sides are compared with (CANON-8), so a side must not appear in
 * it: a set written in one side's identifiers agrees with at most one of them,
 * and the other reads as diverged on every tick and every record. The pair is
 * what the two sides have in common, which is what D121 already says when it
 * finds a target "by side and identifier" — the answer is a pair.
 *
 * <p><b>"Not written" is not "no links", and both directions of that cost
 * something.</b> Every pair that existed before this part did carries "not
 * written", and read as "this record has no links" the first tick would strip,
 * on the other side, everything the load's link phase wrote — across the whole
 * volume. Read the other way round, an empty set taken for "not written" means
 * the <em>first</em> link added to a record that had none is written as the
 * baseline and never travels: the load's link phase writes no target at all for
 * such a record, so its links are empty on legitimate grounds.
 *
 * <p><b>A set, never a sequence.</b> Most systems guarantee no order among a
 * record's links, and a comparison that reads one finds a change on every tick.
 * A field naming no target is the same fact as a field that is not there — the
 * load leaves such a field out of its patch entirely — so an empty target set
 * is normalized away rather than compared as an entry of its own.
 *
 * @param targets  canonical link field to the pairs it names, empty when
 *                 {@code written} is false
 * @param written  whether this pair's links have been established at all
 */
public record SnapshotLinks(Map<String, Set<UUID>> targets, boolean written) {

    private static final SnapshotLinks NOT_WRITTEN = new SnapshotLinks(Map.of(), false);

    public SnapshotLinks {
        Objects.requireNonNull(targets, "targets");
        Map<String, Set<UUID>> normalized = new LinkedHashMap<>();
        targets.forEach((field, pairs) -> {
            Set<UUID> unique = new LinkedHashSet<>(pairs);
            if (!unique.isEmpty()) {
                normalized.put(field, Collections.unmodifiableSet(unique));
            }
        });
        targets = Collections.unmodifiableMap(normalized);
        if (!written && !targets.isEmpty()) {
            throw new IllegalArgumentException(
                    "links that were never written cannot name a target; the two are different"
                            + " facts and only one of them holds a set (CANON-10)");
        }
    }

    /** This pair's links have never been established (CANON-10.1). */
    public static SnapshotLinks notWritten() {
        return NOT_WRITTEN;
    }

    /**
     * The links a pair is known to hold — possibly none of them, which is a
     * baseline and not the absence of one (CANON-10.2).
     */
    public static SnapshotLinks of(Map<String, ? extends Collection<UUID>> targets) {
        Map<String, Set<UUID>> copied = new LinkedHashMap<>();
        targets.forEach((field, pairs) -> copied.put(field, new LinkedHashSet<>(pairs)));
        return new SnapshotLinks(copied, true);
    }

    /** The pairs this field names, empty when it names none or was never written. */
    public Set<UUID> targetsOf(String canonField) {
        return targets.getOrDefault(canonField, Set.of());
    }

    /** Every canonical link field this baseline says something about. */
    public Set<String> fields() {
        return targets.keySet();
    }

    /**
     * The same baseline with one field's targets replaced — which is how a
     * snapshot advances, field by field, by exactly what was applied (APL-6).
     *
     * <p>Advancing one field of a baseline that was never written establishes
     * it: what is not named by the new field stays unnamed, which is the only
     * honest reading — nothing else has been read back.
     */
    public SnapshotLinks with(String canonField, Collection<UUID> pairs) {
        Map<String, Set<UUID>> advanced = new LinkedHashMap<>(targets);
        advanced.put(canonField, new LinkedHashSet<>(pairs));
        return new SnapshotLinks(advanced, true);
    }
}
