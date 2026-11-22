package org.tasksyncronizer.core.changeapplication;

import com.fasterxml.jackson.databind.JsonNode;
import org.tasksyncronizer.core.canon.CanonCodec;

/**
 * One corner of the three-way comparison, as the thing that is compared rather
 * than as the thing that is written.
 *
 * <p>A canonical hash and not a value, for the reason §6.3 gives: a snapshot
 * already stores per-field hashes over the RFC 8785 canonical form, and
 * comparing Jackson trees instead would make the verdict depend on how a
 * connector happened to spell a number. The value itself is the applier's
 * business; deciding what moved is this type's.
 *
 * <p><b>Absence is a value here, not a missing one</b> (D14, D15, APL-1.2). A
 * record deleted on a side, and a field the snapshot never carried, both arrive
 * as {@link #absent()} and travel the one algorithm every other value travels.
 * It is deliberately not the hash of JSON {@code null}: a field explicitly set
 * to null is a value somebody wrote, and folding the two together would read a
 * deletion as an edit to null and an edit to null as a deletion.
 *
 * <p><b>Not knowing is a third thing, and it is not absence</b> (APL-1.4). A
 * side whose mapping declares no way to read a canonical field says nothing
 * about it — ever, on any record — while a side that reads it and found nothing
 * says the record does not carry it. Folded together, the first reads as "this
 * side deleted the field": on the flows in this repository the external side
 * declares fields the own side does not, so the first change to any of them
 * would be two sides moving apart, and every record with one would be parked in
 * {@code NEEDS_ATTENTION} on the tick that first touched it.
 */
public record ComparedValue(String hash, boolean known) {

    private static final ComparedValue ABSENT = new ComparedValue(null, true);
    private static final ComparedValue UNKNOWN = new ComparedValue(null, false);

    /** The value is not there: deleted, or never carried at all. */
    public static ComparedValue absent() {
        return ABSENT;
    }

    /**
     * This side's mapping declares no way to read the field, so this corner of
     * the comparison has nothing to say about it.
     */
    public static ComparedValue unknown() {
        return UNKNOWN;
    }

    /** The canonical hash of a value a side carries (§6.3). */
    public static ComparedValue of(JsonNode value) {
        return value == null ? ABSENT : new ComparedValue(CanonCodec.hashFieldValue(value), true);
    }

    /**
     * A hash the snapshot already stores, taken as it stands.
     *
     * <p>Re-hashing the stored value instead would be a second way of arriving
     * at the same number, and the two would part company on the day the canon
     * version moved (D47) — with the comparison silently finding every field
     * changed on every pair.
     */
    public static ComparedValue ofHash(String hash) {
        return hash == null ? ABSENT : new ComparedValue(hash, true);
    }

    public boolean isAbsent() {
        return known && hash == null;
    }
}
