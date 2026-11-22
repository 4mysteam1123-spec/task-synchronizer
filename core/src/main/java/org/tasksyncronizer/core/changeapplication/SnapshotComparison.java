package org.tasksyncronizer.core.changeapplication;

import org.tasksyncronizer.core.canon.EntityPairSnapshot;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * The three-way comparison over a whole record: {@link ThreeWayComparison}
 * once per canonical field, and nothing else (APL-1).
 *
 * <p><b>Field by field, and the result is what moved.</b> A record's unchanged
 * fields do not enter the answer (APL-1.1), so a pair with one contested field
 * cannot hold back the fields nobody contests (APL-4) — the two never meet.
 *
 * <p><b>What is excluded is excluded by name.</b> Not by its absence from a
 * patch and not by its absence from the snapshot: the caller states the set,
 * and it holds two kinds of field. Link fields, because the pair's snapshot
 * holds no canonical links at all and a link compared as a scalar would read as
 * "the other side removed it" on every tick and every record — carrying a link
 * change is {@code link-change-propagation}'s (D107, APL-1.3). And fields no
 * direction of this flow can carry, because an outcome for one of them can only
 * ever be "nothing was done": compared, they produce an answer every cycle that
 * nothing can act on (APL-1.5).
 */
public final class SnapshotComparison {

    private SnapshotComparison() {
    }

    /**
     * The same comparison over every compared field, the ones that did not move
     * included — what a display of the comparison lists (OCC-5). {@link #of} is
     * this, less {@link ThreeWayOutcome.InAgreement}.
     */
    public static Map<String, ThreeWayOutcome> everyField(
            EntityPairSnapshot snapshot, SideState a, SideState b, Set<String> excluded) {

        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(a, "a");
        Objects.requireNonNull(b, "b");
        Objects.requireNonNull(excluded, "excluded");

        Map<String, ThreeWayOutcome> every = new LinkedHashMap<>();
        for (String field : fieldsToCompare(snapshot, a, b, excluded)) {
            every.put(field, ThreeWayComparison.compare(
                    ComparedValue.ofHash(snapshot.fieldHashes().get(field)),
                    a.valueOf(field),
                    b.valueOf(field)));
        }
        return every;
    }

    /**
     * @param excluded the canonical fields that take no part: those either side
     *                 declares {@code kind: link}, and those no direction of the
     *                 flow can carry — excluded whole, from both sides and from
     *                 the snapshot alike
     * @return what moved, in a stable order, with the fields nothing happened
     *         to left out
     */
    public static Map<String, ThreeWayOutcome> of(
            EntityPairSnapshot snapshot, SideState a, SideState b, Set<String> excluded) {

        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(a, "a");
        Objects.requireNonNull(b, "b");
        Objects.requireNonNull(excluded, "excluded");

        Map<String, ThreeWayOutcome> moved = new LinkedHashMap<>();
        everyField(snapshot, a, b, excluded).forEach((field, outcome) -> {
            if (!(outcome instanceof ThreeWayOutcome.InAgreement)) {
                moved.put(field, outcome);
            }
        });
        return moved;
    }

    /**
     * Whether one side stands anywhere apart from the snapshot in its
     * <em>values</em> — the question that decides whether the counterpart is
     * read at all.
     *
     * <p>Here rather than in the one applier it started in, because there is now
     * more than one asking it, and because it is the cheap half of the
     * comparison: it costs nothing beyond canonizing a record the tick already
     * holds, while the answer "nothing moved" saves an external call per record
     * per cycle under the flow's advisory lock. The overlap window re-delivers
     * every record edited within Δ on every cycle, and the platform's own writes
     * come back through it too (CD-8), so most records of most cycles answer
     * false here.
     *
     * <p>Values only, deliberately. A pair's links have a baseline of their own
     * and a comparison of their own ({@link LinkComparison}, CANON-10), so a
     * caller that carries links asks about them separately; one that carries
     * none — a replay patch carries no link field at all (D29) — has its whole
     * answer here.
     */
    public static boolean movedInValues(
            EntityPairSnapshot snapshot, SideState side, Set<String> excluded) {

        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(side, "side");
        Objects.requireNonNull(excluded, "excluded");

        Set<String> fields = new LinkedHashSet<>(snapshot.fieldHashes().keySet());
        fields.addAll(side.fields());
        fields.removeAll(excluded);
        for (String field : fields) {
            ComparedValue current = side.valueOf(field);
            if (current.known()
                    && !current.equals(ComparedValue.ofHash(snapshot.fieldHashes().get(field)))) {
                return true;
            }
        }
        return false;
    }

    /**
     * Every canonical field any of the three corners knows about.
     *
     * <p>The union rather than the snapshot's keys: a field a side has begun to
     * carry since the pair was created has no snapshot entry, and read off the
     * snapshot alone it would never be compared and never travel. A field only
     * the snapshot has is the mirror case — a mapping that stopped producing a
     * value — and it is compared too, so that it is at least seen.
     */
    private static Set<String> fieldsToCompare(
            EntityPairSnapshot snapshot, SideState a, SideState b, Set<String> excluded) {

        Set<String> fields = new LinkedHashSet<>(snapshot.fieldHashes().keySet());
        fields.addAll(a.fields());
        fields.addAll(b.fields());
        fields.removeAll(excluded);
        return fields;
    }

    /**
     * One hash of a side's whole state over the fields D76 looks at — what a
     * decision to carry a contested deletion is shown of the surviving record
     * and what its executor compares against before anything is destroyed
     * (DEC-6, D153).
     *
     * <p>Computed here, once, for both of them: the comparison block of the card
     * and the applying half read the surviving record through the same mapping
     * and must arrive at the same number, or every such decision goes stale on
     * the way (D135). Fields the side does not read take no part, and a field it
     * reads and the record does not carry is left out like an absent value.
     *
     * @param excluded {@link ComparedFields#outsideTheDeletionCheck}, the set
     *                 the deletion check itself ignores
     */
    public static String stateHash(SideState side, Set<String> excluded) {
        Objects.requireNonNull(side, "side");
        Objects.requireNonNull(excluded, "excluded");
        java.util.TreeMap<String, String> hashes = new java.util.TreeMap<>();
        for (String field : side.reads()) {
            if (excluded.contains(field)) {
                continue;
            }
            String hash = side.valueOf(field).hash();
            if (hash != null) {
                hashes.put(field, hash);
            }
        }
        StringBuilder canonical = new StringBuilder();
        hashes.forEach((field, hash) -> canonical.append(field.length()).append(':').append(field)
                .append('=').append(hash).append(';'));
        return org.tasksyncronizer.core.canon.CanonCodec.hash(
                canonical.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
}
