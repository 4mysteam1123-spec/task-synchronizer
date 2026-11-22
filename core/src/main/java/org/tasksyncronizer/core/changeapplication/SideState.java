package org.tasksyncronizer.core.changeapplication;

import com.fasterxml.jackson.databind.JsonNode;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.mapping.SideMapping;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * What one side of a pair carries right now, in canonical terms.
 *
 * <p><b>Presence is carried separately from emptiness, and that is the whole
 * reason this type exists.</b> A record the receiving system no longer serves
 * and a record whose every mapped field happens to be empty are the same map;
 * folded together, the second would be carried to the other side as a deletion
 * (D14, D15). The flag says which of the two was read.
 *
 * <p><b>And what the side never maps at all is a third thing.</b> {@code reads}
 * is the set of canonical fields this side's mapping can produce; a field
 * outside it is {@link ComparedValue#unknown()} rather than absent, because a
 * side that was never asked about a field has not deleted it (APL-1.4).
 *
 * @param present whether the side served the record at all
 * @param reads   the canonical fields this side's mapping declares a way to
 *                read — a property of the document, the same for every record
 * @param values  the canonical field values, links excluded — those are held
 *                apart by {@code MappingComputer.canonOf} and have no baseline
 *                in the snapshot to be compared against (APL-1.3)
 */
public record SideState(
        SideLabel side, boolean present, Set<String> reads, Map<String, JsonNode> values) {

    public SideState {
        Objects.requireNonNull(side, "side");
        reads = Collections.unmodifiableSet(new LinkedHashSet<>(Objects.requireNonNull(reads, "reads")));
        values = Collections.unmodifiableMap(new LinkedHashMap<>(Objects.requireNonNull(values, "values")));
    }

    public static SideState of(SideLabel side, Set<String> reads, Map<String, JsonNode> values) {
        return new SideState(side, true, reads, values);
    }

    /** The side does not serve this record: every field it maps is absent. */
    public static SideState deleted(SideLabel side, Set<String> reads) {
        return new SideState(side, false, reads, Map.of());
    }

    /** The canonical fields {@code mapping} declares a read for on this side. */
    public static Set<String> readableFieldsOf(SideMapping mapping) {
        Set<String> readable = new LinkedHashSet<>();
        mapping.declarations().stream()
                .map(declaration -> declaration.canonField())
                .filter(mapping::reads)
                .forEach(readable::add);
        return readable;
    }

    /**
     * This side's corner of the comparison for one field.
     *
     * <p>A field of a record that is not there is absent, and so is a field the
     * record does not carry — the two are the same to the comparison on
     * purpose, because a mapping that stopped producing a value and a record
     * that went away are indistinguishable to a poll (D1). A field this side's
     * mapping never reads is neither: it is unknown, and folding it into
     * absence turns the other side's first edit of it into a divergence.
     */
    public ComparedValue valueOf(String field) {
        if (!reads.contains(field)) {
            return ComparedValue.unknown();
        }
        return present ? ComparedValue.of(values.get(field)) : ComparedValue.absent();
    }

    public Set<String> fields() {
        return values.keySet();
    }
}
