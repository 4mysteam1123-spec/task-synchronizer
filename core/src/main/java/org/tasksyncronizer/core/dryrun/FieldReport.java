package org.tasksyncronizer.core.dryrun;

import com.fasterxml.jackson.databind.JsonNode;
import org.tasksyncronizer.core.connector.FieldKind;
import org.tasksyncronizer.core.mapping.Resolution;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * One canonical field on one stage of a dry run: what came out, and how
 * (DRY-4).
 *
 * <p>The native <em>input</em> values are not repeated here. The record is
 * returned whole and exactly as the system answered it (DRY-13), the native
 * fields this entry addresses are named, and an entry may legitimately draw on
 * several of them — so copying the inputs in would be a second, partial copy of
 * a record the reader already has.
 *
 * @param nativeFields the native fields this stage's entry addresses: where the
 *                     value was read from, or the one address it would be
 *                     written to (MAP-8.5)
 * @param value        what this stage produced, or {@code null} when it
 *                     produced nothing
 * @param detail       what an incident or a deferral said, or {@code null}
 * @param pointer      where the entry that applied stands in the submitted
 *                     document, or {@code null} when the document has no such
 *                     place — a field with no entry in this direction, above
 *                     all (DRY-4)
 * @param provenance   the table rows, registry entries and cross-flow values
 *                     that produced this value, named through the resolution
 *                     itself rather than by reading the document
 */
public record FieldReport(
        String canonField,
        FieldKind kind,
        List<String> nativeFields,
        JsonNode value,
        FieldStatus status,
        String detail,
        String pointer,
        List<Resolution> provenance) {

    public FieldReport {
        Objects.requireNonNull(canonField, "canonField");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(status, "status");
        nativeFields = List.copyOf(Objects.requireNonNull(nativeFields, "nativeFields"));
        provenance = List.copyOf(Objects.requireNonNull(provenance, "provenance"));
    }

    public Optional<String> pointerIfKnown() {
        return Optional.ofNullable(pointer);
    }
}
