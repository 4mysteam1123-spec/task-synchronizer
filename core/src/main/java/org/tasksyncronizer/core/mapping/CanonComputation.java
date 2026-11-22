package org.tasksyncronizer.core.mapping;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * One state of a record in canonical terms, with what produced each field
 * (D6, D7, D135).
 *
 * <p>Links are held apart from fields because they are written to the
 * counterpart at different moments: the fields are what a {@code create}
 * writes, the links are what the attachment phase writes afterwards (D29,
 * D31). A link's targets are ids of the system this state was read from and
 * stay that way here — translating them into the counterpart's ids needs the
 * pairs of the records they name.
 *
 * @param values       the canonical fields, in the order the side declares them
 * @param links        each link field's targets, as the source system names them
 * @param computations one entry per field the side selected for this record,
 *                     including the ones that produced no value
 */
public record CanonComputation(
        Map<String, JsonNode> values,
        Map<String, List<String>> links,
        List<FieldComputation> computations) {

    public CanonComputation {
        // Insertion order is the document's order, and a patch's field order is
        // something a connector is allowed to rely on; Map.copyOf would
        // randomize it per JVM run.
        values = Collections.unmodifiableMap(Objects.requireNonNull(values, "values"));
        links = Collections.unmodifiableMap(Objects.requireNonNull(links, "links"));
        computations = List.copyOf(Objects.requireNonNull(computations, "computations"));
    }

    /**
     * This state less the given fields — what a draft or a patch actually
     * carried, when {@code fields} are the ones it could not (IL-22, RR-5.4).
     * Links and computations are kept as they are: the first travel their own
     * phase, the second are a record of what was evaluated, not of what went.
     */
    public CanonComputation without(Set<String> fields) {
        if (fields.isEmpty()) {
            return this;
        }
        Map<String, JsonNode> kept = new LinkedHashMap<>(values);
        kept.keySet().removeAll(fields);
        return new CanonComputation(kept, links, computations);
    }
}
