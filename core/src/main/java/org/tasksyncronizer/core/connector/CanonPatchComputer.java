package org.tasksyncronizer.core.connector;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.flipkart.zjsonpatch.DiffFlags;
import com.flipkart.zjsonpatch.JsonDiff;
import org.tasksyncronizer.core.canon.CanonEntity;
import org.tasksyncronizer.core.canon.EntityPairSnapshot;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Builds what a connector receives on write: the patch for {@code update}
 * (D99) and the full draft for {@code create}.
 *
 * <p>Doing this once, here, is the point of D99. A connector handed the whole
 * desired entity cannot distinguish a field this flow does not map from one it
 * deliberately cleared, so it would flatten every unmapped external field on
 * every cycle; and a diff reimplemented per connector is a diff with
 * per-connector bugs.
 *
 * <p><b>The diff is RFC 6902 (zjsonpatch), as D99 names</b>, taken over
 * <em>canonical</em> values and only then resolved to native ones (D104). The
 * other order would compare native values, so two canonical values that resolve
 * to the same native value would register as a change on every single cycle.
 *
 * <p><b>Link fields.</b> A canonical entity carries {@code kind: link} fields
 * in {@link CanonEntity#links()} while a snapshot records only
 * {@link EntityPairSnapshot#fields()} — and {@link EntityPairSnapshot#of}
 * builds that map from {@link CanonEntity#fields()} alone, so a link kept where
 * D7 puts it has <em>no</em> baseline in the snapshot at all. Not "not yet
 * after a restart": never, on every cycle, for the whole life of the pair.
 * Left implicit, that means removals are undetectable (there is nothing to
 * diff against) and the entire link set re-reads as additions forever.
 *
 * <p>So the baseline link sets are a separate, required argument rather than
 * something read off the snapshot and quietly found empty. Both sides are then
 * flattened into one name-to-value map before diffing, a link becoming a JSON
 * array of its target ids. Once canon-model snapshots links itself, the
 * argument becomes a projection of the snapshot and this parameter can go — the
 * caller, not this class, is what has to change.
 */
public final class CanonPatchComputer {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * Move and copy are folded into plain add/remove so that every operation
     * names a value rather than another path — reconstructing an element from
     * a {@code move} would mean replaying the patch, which is far more
     * machinery than a link diff needs. The original value on a replace is
     * requested because it is what a removal from a link set is derived from.
     */
    private static final EnumSet<DiffFlags> DIFF_FLAGS = EnumSet.of(
            DiffFlags.OMIT_MOVE_OPERATION,
            DiffFlags.OMIT_COPY_OPERATION,
            DiffFlags.ADD_ORIGINAL_VALUE_ON_REPLACE);

    private CanonPatchComputer() {
    }

    /**
     * The patch for {@code update}, or empty when nothing a connector cares
     * about changed — the common case on a poll cycle, and the one where no
     * external call should happen at all.
     *
     * @param baseline      the last mutually agreed state's field values
     * @param baselineLinks the last mutually agreed state's link sets, in
     *                      {@link CanonEntity#links()}'s shape. Required
     *                      separately because the snapshot does not carry them
     *                      (see this class's javadoc); {@link Map#of()} is a
     *                      valid answer only when the pair genuinely had no
     *                      links, since passing it otherwise makes every
     *                      existing link re-read as an addition and no removal
     *                      ever reach the external system
     */
    public static Optional<EntityPatch> patchFor(
            EntityPairSnapshot baseline,
            Map<String, List<String>> baselineLinks,
            CanonEntity desired,
            List<PatchFieldSpec> specs,
            CanonFieldResolver resolver) {

        Objects.requireNonNull(baseline, "baseline");
        Objects.requireNonNull(baselineLinks, "baselineLinks");
        Objects.requireNonNull(desired, "desired");
        Objects.requireNonNull(resolver, "resolver");
        Map<String, PatchFieldSpec> mapped = indexed(specs);

        Map<String, JsonNode> before = restrict(flatten(baseline.fields(), baselineLinks), mapped.keySet());
        Map<String, JsonNode> after = restrict(flatten(desired), mapped.keySet());

        List<CanonFieldChange> changes = new ArrayList<>();
        for (String canonField : changedFields(before, after)) {
            PatchFieldSpec spec = mapped.get(canonField);
            if (spec.isManyLink()) {
                linkSetChange(spec, before.get(canonField), after.get(canonField), resolver).ifPresent(changes::add);
            } else {
                changes.add(new CanonFieldChange.ResolvedValue(canonField, spec.nativeField(),
                        spec.kind(), resolveFor(spec, resolver, after.get(canonField))));
            }
        }
        return changes.isEmpty() ? Optional.empty() : Optional.of(new EntityPatch(changes));
    }

    /**
     * {@link #patchFor} for a caller that has already established there is
     * something to write.
     *
     * @throws IllegalStateException if nothing changed — sending an empty
     *                               update to an external API is a caller bug,
     *                               not a no-op worth a round trip
     */
    public static EntityPatch computePatch(
            EntityPairSnapshot baseline,
            Map<String, List<String>> baselineLinks,
            CanonEntity desired,
            List<PatchFieldSpec> specs,
            CanonFieldResolver resolver) {

        return patchFor(baseline, baselineLinks, desired, specs, resolver).orElseThrow(
                () -> new IllegalStateException("Refusing to build an update for entity " + desired.id()
                        + ": no changes against the snapshot"));
    }

    /**
     * The whole-entity payload for {@code create} (D99): no diff, because there
     * is no snapshot yet to diff against.
     *
     * <p>Every value is resolved exactly as in a patch, but a
     * {@code cardinality: many} link arrives as its full list rather than an
     * {@code added}/{@code removed} pair — that shape describes a transition,
     * and there is no prior state to transition from (D117). "Full list"
     * means a list of resolved elements: the resolver is called per target id
     * here exactly as it is on the patch path, because that is the input its
     * contract names and the only input a {@code $lookup} can act on.
     */
    public static EntityDraft computeDraft(
            CanonEntity desired, List<PatchFieldSpec> specs, CanonFieldResolver resolver) {

        Objects.requireNonNull(desired, "desired");
        Objects.requireNonNull(resolver, "resolver");
        Map<String, PatchFieldSpec> mapped = indexed(specs);
        Map<String, JsonNode> values = flatten(desired);

        List<CanonFieldChange.ResolvedValue> resolved = new ArrayList<>();
        for (PatchFieldSpec spec : mapped.values()) {
            JsonNode value = values.get(spec.canonField());
            if (value == null || value.isNull()) {
                // Omitted, not sent as null: at creation there is no prior
                // value to clear, so "no value" and "cleared" are the same
                // thing, and the external system's own default should win.
                continue;
            }
            resolved.add(new CanonFieldChange.ResolvedValue(spec.canonField(), spec.nativeField(),
                    spec.kind(), resolveFor(spec, resolver, value)));
        }
        return new EntityDraft(desired.type(), resolved);
    }

    /**
     * A canonical entity as one name-to-value map: declared fields plus link
     * fields rendered as arrays of target ids, which is the form the diff
     * compares them in.
     */
    public static Map<String, JsonNode> flatten(CanonEntity entity) {
        return flatten(entity.fields(), entity.links());
    }

    private static Map<String, JsonNode> flatten(
            Map<String, JsonNode> fields, Map<String, List<String>> links) {

        Map<String, JsonNode> flattened = new LinkedHashMap<>(fields);
        links.forEach((name, targets) -> {
            ArrayNode array = MAPPER.createArrayNode();
            targets.forEach(array::add);
            flattened.put(name, array);
        });
        return flattened;
    }

    // ---------------------------------------------------------------- diffing

    /**
     * The mapped fields RFC 6902 reports as differing, in the order the diff
     * produced them.
     */
    private static Set<String> changedFields(Map<String, JsonNode> before, Map<String, JsonNode> after) {
        JsonNode operations = JsonDiff.asJson(objectOf(before), objectOf(after), DIFF_FLAGS);

        Set<String> changed = new LinkedHashSet<>();
        operations.forEach(operation -> changed.add(topLevelField(operation.get("path").asText())));
        return changed;
    }

    /**
     * {@code added}/{@code removed} for a many-cardinality link (D117),
     * as sets: a link collection is union-merged (D107), so element order
     * carries no meaning and a reordering must not read as a change — otherwise
     * an external API listing links in whatever order it likes would produce a
     * remove-and-re-add on every poll.
     */
    private static Optional<CanonFieldChange> linkSetChange(
            PatchFieldSpec spec, JsonNode before, JsonNode after, CanonFieldResolver resolver) {

        Set<JsonNode> beforeElements = elementsOf(before);
        Set<JsonNode> afterElements = elementsOf(after);

        List<JsonNode> added = new ArrayList<>();
        afterElements.forEach(element -> {
            if (!beforeElements.contains(element)) {
                added.add(resolve(resolver, spec.canonField(), element));
            }
        });
        List<JsonNode> removed = new ArrayList<>();
        beforeElements.forEach(element -> {
            if (!afterElements.contains(element)) {
                removed.add(resolve(resolver, spec.canonField(), element));
            }
        });

        if (added.isEmpty() && removed.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new CanonFieldChange.LinkSetChange(
                spec.canonField(), spec.nativeField(), added, removed));
    }

    private static Set<JsonNode> elementsOf(JsonNode value) {
        Set<JsonNode> elements = new LinkedHashSet<>();
        if (value != null && value.isArray()) {
            value.forEach(elements::add);
        } else if (value != null && !value.isNull()) {
            elements.add(value);
        }
        return elements;
    }

    /**
     * Resolves one field's value in the shape {@link CanonFieldResolver}
     * documents.
     *
     * <p>The distinction that matters is links. {@link #flatten} renders every
     * link as a JSON array — that is the form the <em>diff</em> needs, and it
     * is emphatically not the form the resolver takes: its input is a single
     * target id, since resolving a link means looking one up. Handing it the
     * array instead is not a shape quibble but a silent data fault: a real
     * {@code $lookup} answers null or nonsense for an array, and the write goes
     * out with the link quietly corrupted. So link values are resolved
     * element-wise and reassembled — as an array for {@code cardinality: many}
     * (D117's "full resolved list"), and unwrapped back to the single value for
     * {@code cardinality: one}, which {@link CanonEntity} only stores as a
     * one-element list as a matter of representation.
     */
    private static JsonNode resolveFor(PatchFieldSpec spec, CanonFieldResolver resolver, JsonNode value) {
        if (spec.kind() != FieldKind.LINK || value == null || value.isNull() || !value.isArray()) {
            return resolve(resolver, spec.canonField(), value);
        }
        if (!spec.isManyLink()) {
            // A malformed one-link (zero or several targets) is left to the
            // resolver as-is rather than guessed at here: dropping targets to
            // force the expected shape would hide the mapping bug that produced
            // it behind a plausible-looking write.
            return value.size() == 1
                    ? resolve(resolver, spec.canonField(), value.get(0))
                    : resolve(resolver, spec.canonField(), value);
        }
        ArrayNode resolved = MAPPER.createArrayNode();
        value.forEach(element -> resolved.add(resolve(resolver, spec.canonField(), element)));
        return resolved;
    }

    /**
     * A field that vanished from the entity is written as an explicit null, not
     * dropped: to a connector, "not in the patch" means "leave it alone", so
     * clearing a value has to be said out loud.
     */
    private static JsonNode resolve(CanonFieldResolver resolver, String canonField, JsonNode value) {
        if (value == null || value.isNull()) {
            return NullNode.getInstance();
        }
        JsonNode resolved = resolver.resolve(canonField, value);
        return resolved == null ? NullNode.getInstance() : resolved;
    }

    // ---------------------------------------------------------------- helpers

    private static Map<String, PatchFieldSpec> indexed(List<PatchFieldSpec> specs) {
        Objects.requireNonNull(specs, "specs");
        Map<String, PatchFieldSpec> indexed = new LinkedHashMap<>();
        for (PatchFieldSpec spec : specs) {
            if (indexed.put(spec.canonField(), spec) != null) {
                throw new IllegalArgumentException(
                        "Field '" + spec.canonField() + "' has more than one mapping spec");
            }
        }
        return indexed;
    }

    private static Map<String, JsonNode> restrict(Map<String, JsonNode> values, Set<String> mappedFields) {
        Map<String, JsonNode> restricted = new LinkedHashMap<>();
        values.forEach((name, value) -> {
            if (mappedFields.contains(name)) {
                restricted.put(name, value);
            }
        });
        return restricted;
    }

    private static ObjectNode objectOf(Map<String, JsonNode> values) {
        ObjectNode node = MAPPER.createObjectNode();
        values.forEach(node::set);
        return node;
    }

    /**
     * The field a JSON Pointer's first segment names, un-escaped per RFC 6901 —
     * a canonical field name may contain {@code /} or {@code ~}, and splitting
     * on a raw slash would silently attribute its change to a field that does
     * not exist.
     */
    private static String topLevelField(String pointer) {
        String withoutLeadingSlash = pointer.startsWith("/") ? pointer.substring(1) : pointer;
        int nextSegment = withoutLeadingSlash.indexOf('/');
        String escaped = nextSegment < 0 ? withoutLeadingSlash : withoutLeadingSlash.substring(0, nextSegment);
        return escaped.replace("~1", "/").replace("~0", "~");
    }
}
