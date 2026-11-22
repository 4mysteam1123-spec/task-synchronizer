package org.tasksyncronizer.core.mapping;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.tasksyncronizer.core.connector.Cardinality;
import org.tasksyncronizer.core.connector.FieldKind;

import java.util.Objects;

/**
 * Evaluates one mapped field in one direction (D100, MAP-18).
 *
 * <p>Reading turns an external system's native record into a canonical value;
 * writing turns a canonical value into what that system expects. They are
 * separate entry points because they are separate channels: a field may have
 * entries in one direction's section and none in the other's, and a field with
 * no write entries has no write channel at all.
 *
 * <p><b>Which entry applies has already been decided</b> by {@link SideMapping},
 * which selects it from the record at hand (MAP-19) — so what arrives here is a
 * declaration paired with exactly one entry, and a field for which no entry
 * applied never arrives at all.
 *
 * <p>Nothing here decides what happens next. An incident or a deferral is
 * returned, not raised and not acted on — creating the incident, suppressing the
 * write and resuming the deferred operation belong to the capabilities that own
 * those moments.
 */
public final class FieldEvaluation {

    private FieldEvaluation() {
    }

    /**
     * @param record the external system's native representation, as the
     *               connector returned it (D104: a connector canonizes nothing)
     */
    public static MappingOutcome read(MappedField field, JsonNode record, ResolutionContext context) {
        Objects.requireNonNull(field, "field");
        Objects.requireNonNull(record, "record");
        Objects.requireNonNull(context, "context");

        if (field.kind() == FieldKind.CROSS_FLOW_LOOKUP) {
            return lookup(field, record, context);
        }
        return evaluate(field, record, null, record.path(entryFieldName(field)), false, context);
    }

    /**
     * @param canonValue  the canonical value being written out; the expression
     *                    sees it as {@code $}
     * @param canonRecord the whole canonical record, which the expression sees
     *                    as {@code $record} (MAP-8.4). Passed alongside the
     *                    value rather than instead of it, so every write
     *                    expression written before this existed keeps working
     */
    public static MappingOutcome write(
            MappedField field, JsonNode canonValue, JsonNode canonRecord, ResolutionContext context) {

        Objects.requireNonNull(field, "field");
        Objects.requireNonNull(canonValue, "canonValue");
        Objects.requireNonNull(canonRecord, "canonRecord");
        Objects.requireNonNull(context, "context");

        if (field.entry() == null) {
            // A field with no write entries never reaches a write path: it is
            // absent from what SideMapping.fieldsToWrite answers (MAP-18.2), so
            // getting here is a bug in the caller, not a configuration fault to
            // report.
            throw new IllegalStateException(
                    "Field '" + field.canonField() + "' has no write channel on this side"
                            + " (no entries in the write section, MAP-18.2)");
        }
        return evaluate(field, canonValue, canonRecord, canonValue, true, context);
    }

    /**
     * The value of a {@code crossFlowLookup} comes from the source flow's
     * snapshot, not from this flow's record (D94) — the record supplies only the
     * join. What an absent join means and when a missing value is a deferral
     * are {@link CrossFlowLookup}'s, so that this kind and a {@code $lookup()}
     * call written by hand answer the same way.
     */
    private static MappingOutcome lookup(MappedField field, JsonNode record, ResolutionContext context) {
        LookupSource source = field.lookupSource();
        // A join produces the key the value is looked up by in another flow's
        // snapshot, not a value of this field, so there is no address for
        // $mapEnum() here — this field's correspondences are the wrong ones and
        // no other field's can be named. Cleared rather than left standing: the
        // same context has just evaluated the record's other fields, and a
        // lookup declares no entry, so SideMapping selects none and sets no
        // address of its own before this runs (MAP-18.3). A call is refused at
        // save time and raises here, instead of silently resolving the join
        // through whichever field happened to come last (MAP-3).
        context.evaluatingNothingAddressable();
        JsonNode join = source.joinBy().evaluate(record, context);
        return CrossFlowLookup.valueOf(
                source.flow(), source.selection(), source.path(), join, context);
    }

    /**
     * The selected entry applied to {@code input}: its expression, or — when it
     * declares none — the named native field read straight out of the record
     * (MAP-18.6).
     *
     * <p>Direct access is not "an expression compiled from the name". A native
     * name with a dot in it, which in TFS is all of them, would parse as a path
     * into an object and evaluate to nothing at all; a name that is a JSONata
     * keyword would not even compile.
     */
    private static MappingOutcome evaluate(
            MappedField field,
            JsonNode input,
            JsonNode boundRecord,
            JsonNode direct,
            boolean reversed,
            ResolutionContext context) {

        MappingEntry entry = field.entry();
        if (entry == null) {
            return MappingOutcome.absent();
        }
        // The address $mapEnum() resolves against: this field, travelling in
        // this direction. Set here rather than passed into the call, because
        // the section the expression sits in is what says both, and an author
        // restating them in the call could restate them wrongly (MAP-3).
        context.evaluating(field.canonField(), reversed);
        JsonNode value;
        if (entry.readsDirectly()) {
            // What "directly" means is the direction's own: reading, it is the
            // named field's value out of the native record; writing, it is the
            // canonical value itself, because the address is the native field
            // and the payload is the value — there is nothing to dig into.
            value = direct;
        } else {
            try {
                value = entry.expression().evaluate(input, boundRecord, context);
            } catch (UnresolvedValueException e) {
                return unresolved(field, e);
            }
        }
        if (value.isMissingNode()) {
            return MappingOutcome.absent();
        }
        return shape(field, value);
    }

    /** The one field a read entry names, or an unreachable name for a lookup. */
    private static String entryFieldName(MappedField field) {
        return field.entry() == null ? "" : field.entry().nativeField();
    }

    /**
     * The field's declared policy answers for a value nothing could resolve
     * (D26, D70) — except a source that is not ready, which is a deferral
     * whatever the field's unmapped policy says (D93): the value is not
     * unmappable, it does not exist yet.
     *
     * <p>The policy is the selected entry's when it declares one and the
     * declaration's otherwise (MAP-3.6): a default substituted while reading
     * enters the canon and reaches both systems, while one substituted while
     * writing goes no further than the system being written to, and the two are
     * not the same decision.
     */
    private static MappingOutcome unresolved(MappedField field, UnresolvedValueException unresolved) {
        if (unresolved.cause() == UnresolvedValueException.Cause.SOURCE_NOT_READY) {
            return new MappingOutcome.Deferred(unresolved.getMessage());
        }
        UnmappedPolicy policy = field.onUnmapped();
        if (policy.kind() == UnmappedPolicy.Kind.DEFAULT_VALUE && policy.defaultValue() != null) {
            return MappingOutcome.resolved(policy.defaultValue());
        }
        return new MappingOutcome.Incident(policy.code(),
                "field '" + field.canonField() + "': " + unresolved.getMessage());
    }

    /**
     * Two kinds constrain the shape of what their expression produced: a
     * multi-valued link is a set even when it holds one element, and an
     * attachment reference is flat metadata.
     */
    private static MappingOutcome shape(MappedField field, JsonNode value) {
        if (value.isNull()) {
            // A field the external system cleared has no shape to constrain:
            // wrapping the clearing in a one-element set would sync "this task
            // links to nothing" as a link to nothing in particular.
            return MappingOutcome.resolved(value);
        }
        if (field.kind() == FieldKind.LINK && field.cardinality() == Cardinality.MANY) {
            return MappingOutcome.resolved(asArray(value));
        }
        if (field.kind() == FieldKind.ATTACHMENT_REF) {
            return attachmentReferences(field, value);
        }
        return MappingOutcome.resolved(value);
    }

    /**
     * A single link read out of a record arrives as a scalar; leaving it that
     * way would make union-merge (D107) see a set on one entity and a value on
     * the next, purely because of how many links it happened to have.
     */
    private static JsonNode asArray(JsonNode value) {
        if (value.isArray()) {
            return value;
        }
        ArrayNode array = JsonNodeFactory.instance.arrayNode();
        array.add(value);
        return array;
    }

    /**
     * An attachment's bytes travel their own channel and are deduplicated by
     * content hash (D16, D17). A reference carrying a nested structure is
     * content that took the field channel instead — it would be canonized,
     * hashed and diffed as if it were a value, which is what the separate
     * channel exists to prevent.
     */
    private static MappingOutcome attachmentReferences(MappedField field, JsonNode value) {
        for (JsonNode reference : value.isArray() ? value : JsonNodeFactory.instance.arrayNode().add(value)) {
            for (JsonNode property : reference) {
                if (property.isContainerNode()) {
                    return new MappingOutcome.Incident("ATTACHMENT_CONTENT_INLINE",
                            "field '" + field.canonField() + "' maps an attachment reference carrying"
                                    + " nested content; the bytes belong to the attachment channel (D16),"
                                    + " and the canonical field carries reference metadata only");
                }
            }
        }
        return MappingOutcome.resolved(value);
    }
}
