package org.tasksyncronizer.core.mapping;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import org.tasksyncronizer.core.connector.Cardinality;
import org.tasksyncronizer.core.connector.CanonFieldChange;
import org.tasksyncronizer.core.connector.EntityDraft;
import org.tasksyncronizer.core.connector.EntityPatch;
import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.connector.FieldKind;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * The one path a record takes through a flow's mapping (D135): native record →
 * canonical state → the draft a {@code create} carries or the patch an {@code
 * update} carries.
 *
 * <p><b>It returns outcomes and writes nothing.</b> Not to the database, not to
 * an external system, and not to {@code IncidentIntake}: an incident the mapping
 * produces comes back in the answer and the caller decides what it is. That is
 * the split the two callers need — the transfer path runs under the flow's
 * advisory lock and raises them (D34, OPS-6), while a dry run runs outside a
 * tick and shows them, and an incident raised by a dry run would be
 * indistinguishable from a production one and could stop the flow through the
 * incident threshold (D131).
 *
 * <p>One component rather than two, because the alternative is a second answer
 * to "what would this record become". A second computation does not diverge when
 * someone edits it; it diverges on the first record where nobody can tell any
 * more (D135, DRY-14).
 *
 * <p>Nothing here knows anything about either external system — that is the star
 * topology (D6) — and nothing here decides what happens next.
 */
public final class MappingComputer {

    /**
     * Renders a canonical state as the record a write section's conditions and
     * expressions see (MAP-8.4, MAP-19.2).
     */
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final CrossFlowValueSource lookups;

    /**
     * Whether each field's answer carries what the resolve functions resolved on
     * the way to it (DRY-4). Off for a transfer, which resolves the same handful
     * of values for every record of a whole selection and reads none of it.
     */
    private final boolean tracing;

    /**
     * Where every value the resolve functions are asked about is reported, on
     * the way in and whatever the answer (COV-5). {@link
     * EncounteredValues#ignored()} for a transfer and for a dry run alike:
     * neither asks what a whole selection contains.
     */
    private final EncounteredValues encountered;

    public MappingComputer(CrossFlowValueSource lookups) {
        this(lookups, false, EncounteredValues.ignored());
    }

    /**
     * A computation whose answers carry the provenance of every value — the row
     * of the translation table, the entry of the identity registry, the value
     * taken from another flow's snapshot.
     *
     * <p>The same computation, asked to keep more of what it already knows. Not
     * a second, "detailed" variant beside the ordinary one: that is exactly the
     * second path D135 forbids, and it would part company with the first as
     * quietly as any other copy.
     */
    public static MappingComputer tracing(CrossFlowValueSource lookups) {
        return new MappingComputer(lookups, true, EncounteredValues.ignored());
    }

    /**
     * The same computation, reporting every value it asks a registry about —
     * what a mapping coverage pass accumulates (COV-5).
     *
     * <p>Tracing is off: a pass reads a whole selection and would keep the
     * provenance of every value of every record, none of which it reads. An
     * encounter carries its own address and is reported per call, so the two
     * are independent and neither is the other's flag.
     */
    public static MappingComputer observing(
            CrossFlowValueSource lookups, EncounteredValues encountered) {
        return new MappingComputer(lookups, false, encountered);
    }

    private MappingComputer(
            CrossFlowValueSource lookups, boolean tracing, EncounteredValues encountered) {
        this.lookups = Objects.requireNonNull(lookups, "lookups");
        this.tracing = tracing;
        this.encountered = Objects.requireNonNull(encountered, "encountered");
    }

    /**
     * The context a side's expressions resolve against, tracing or not.
     *
     * <p>The two registries travel the same way and for the same reason: an
     * identity registry belongs to a system and an enum dictionary to a pair of
     * systems (D136), so neither belongs to the mapping and neither may outlive
     * the tick that read it (ENM-9). Both are therefore handed in per call
     * rather than held here.
     */
    private ResolutionContext contextOf(
            SideMapping side, UserIdentityResolver users, EnumDictionary dictionary) {

        if (encountered != EncounteredValues.ignored()) {
            return side.resolutionContext(users, lookups, dictionary,
                    tracing ? ResolutionTrace.recording() : ResolutionTrace.off(), encountered);
        }
        return tracing
                ? side.resolutionContext(users, lookups, dictionary, ResolutionTrace.recording())
                : side.resolutionContext(users, lookups, dictionary);
    }

    /**
     * One field's answer, with whatever the resolve functions resolved while it
     * was being evaluated. Drained here, per field, because a resolution belongs
     * to the field that caused it — one list per record would attribute every
     * resolution to whichever field a reader happened to open.
     */
    private static FieldComputation.Evaluated evaluated(
            MappedField field, MappingOutcome outcome, ResolutionContext context) {
        return new FieldComputation.Evaluated(field, outcome, context.drainResolutions());
    }

    /**
     * One state of the record in canonical terms, through the side's own read
     * expressions — fields and links kept apart, because they are written to
     * the counterpart at different moments (D29, D31).
     *
     * @param source     the mapping of the side the record was read from
     * @param users      the identity registry that side resolves against (UM-8)
     * @param dictionary that side's half of the connector pair's enum
     *                   correspondences, behind whatever the document declares
     *                   inline (ENM-9, MAP-3)
     */
    public CanonComputation canonOf(
            SideMapping source,
            ExternalEntity state,
            UserIdentityResolver users,
            EnumDictionary dictionary) {

        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(state, "state");
        ResolutionContext context = contextOf(source, users, dictionary);
        JsonNode nativeRecord = state.nativePayload();

        Map<String, JsonNode> values = new LinkedHashMap<>();
        Map<String, List<String>> links = new LinkedHashMap<>();
        List<FieldComputation> computations = new ArrayList<>();

        List<MappedField> fields = source.fieldsToRead(nativeRecord, context);
        // Choosing which entry applies evaluates the entries' own conditions
        // (MAP-19.2), and a condition may resolve values of its own. Those
        // belong to the choice of entry and to no field's value, so they are
        // dropped here rather than attributed to whichever field is evaluated
        // first.
        context.drainResolutions();

        for (MappedField field : fields) {
            MappingOutcome outcome = FieldEvaluation.read(field, nativeRecord, context);
            computations.add(evaluated(field, outcome, context));
            if (outcome instanceof MappingOutcome.Resolved resolved) {
                if (field.kind() == FieldKind.LINK) {
                    links.put(field.canonField(), targetsOf(resolved.value()));
                } else {
                    values.put(field.canonField(), resolved.value());
                }
            }
        }
        return new CanonComputation(values, links, computations);
    }

    /**
     * The draft the counterpart is created from — every field of the receiving
     * side that has a write channel and a canonical value to write.
     *
     * <p>{@code fieldsToCreate} is what excludes the two things that must not be
     * written at creation: a field with no entries in that side's write section,
     * which has no write channel at all (MAP-18.2), and a {@code
     * crossFlowLookup}, whose value is recomputed against a pair that does not
     * exist yet and arrives with the first update (D118).
     *
     * @param selection the flow's own label for what is being created, opaque to
     *                  the connector that receives it (D78)
     */
    public DraftComputation draftOf(
            SideMapping target,
            String selection,
            CanonComputation canon,
            UserIdentityResolver users,
            EnumDictionary dictionary) {

        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(canon, "canon");
        ResolutionContext context = contextOf(target, users, dictionary);
        Map<String, JsonNode> canonValues = canon.values();
        JsonNode canonRecord = MAPPER.valueToTree(canonValues);

        List<CanonFieldChange.ResolvedValue> values = new ArrayList<>();
        List<FieldComputation> computations = new ArrayList<>();

        List<MappedField> fields = target.fieldsToCreate(canonRecord, context);
        // Choosing which entry applies evaluates the entries' own conditions
        // (MAP-19.2), and a condition may resolve values of its own. Those
        // belong to the choice of entry and to no field's value, so they are
        // dropped here rather than attributed to whichever field is evaluated
        // first.
        context.drainResolutions();

        for (MappedField field : fields) {
            if (field.kind() == FieldKind.LINK) {
                // An entity is created without its links and they are attached
                // by a second pass (D29). Written here, a link would either name
                // a record the target system has not been given yet or, where it
                // has, carry the *source* system's id for it — and a pair of
                // entities linking to each other could never be created at all,
                // since whichever went first would have nothing to point at.
                computations.add(new FieldComputation.NotEvaluated(
                        field, FieldComputation.Reason.LINK_ATTACHED_BY_ITS_OWN_PHASE));
                continue;
            }
            JsonNode canonValue = canonValues.get(field.canonField());
            if (canonValue == null) {
                computations.add(new FieldComputation.NotEvaluated(
                        field, FieldComputation.Reason.NO_CANONICAL_VALUE));
                continue;
            }
            MappingOutcome outcome = FieldEvaluation.write(field, canonValue, canonRecord, context);
            computations.add(evaluated(field, outcome, context));
            if (outcome instanceof MappingOutcome.Resolved resolved) {
                values.add(new CanonFieldChange.ResolvedValue(
                        field.canonField(), field.nativeField(), field.kind(), resolved.value()));
            }
        }
        return new DraftComputation(
                new EntityDraft(selection, List.copyOf(values)), computations);
    }

    /**
     * What one step changed, as the patch {@code update} takes (D99) — the
     * fields whose canonical value differs from the state applied before it, and
     * nothing else.
     */
    public PatchComputation patchOf(
            SideMapping target,
            Map<String, JsonNode> before,
            Map<String, JsonNode> after,
            UserIdentityResolver users,
            EnumDictionary dictionary) {

        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(before, "before");
        Objects.requireNonNull(after, "after");
        ResolutionContext context = contextOf(target, users, dictionary);
        JsonNode canonRecord = MAPPER.valueToTree(after);

        List<CanonFieldChange> changes = new ArrayList<>();
        List<FieldComputation> computations = new ArrayList<>();

        // Which entry of the write section applies is decided against the whole
        // canonical record, not against the field's own value (MAP-19.2) — the
        // native record does not exist at write time and D99 forbids fetching
        // it.
        List<MappedField> fields = target.fieldsToWrite(canonRecord, context);
        // Choosing which entry applies evaluates the entries' own conditions
        // (MAP-19.2), and a condition may resolve values of its own. Those
        // belong to the choice of entry and to no field's value, so they are
        // dropped here rather than attributed to whichever field is evaluated
        // first.
        context.drainResolutions();

        for (MappedField field : fields) {
            if (field.kind() == FieldKind.LINK) {
                // Asked first, and not after the value checks, because it is the
                // true reason: a link is not written here whatever its value.
                // Reported as "no canonical value" — which it also is, since
                // canonOf holds links apart from fields — it reads to an analyst
                // as a link mapping that produces nothing, and they go looking
                // for a defect that is not there. A link written here would
                // carry the *source* system's id for its target, and a many-link
                // written as a value would replace the whole set rather than
                // change it (D29, D117).
                computations.add(new FieldComputation.NotEvaluated(
                        field, FieldComputation.Reason.LINK_ATTACHED_BY_ITS_OWN_PHASE));
                continue;
            }
            JsonNode canonValue = after.get(field.canonField());
            if (canonValue == null) {
                computations.add(new FieldComputation.NotEvaluated(
                        field, FieldComputation.Reason.NO_CANONICAL_VALUE));
                continue;
            }
            if (canonValue.equals(before.get(field.canonField()))) {
                computations.add(new FieldComputation.NotEvaluated(
                        field, FieldComputation.Reason.UNCHANGED_SINCE_PREVIOUS_STATE));
                continue;
            }
            MappingOutcome outcome = FieldEvaluation.write(field, canonValue, canonRecord, context);
            computations.add(evaluated(field, outcome, context));
            if (outcome instanceof MappingOutcome.Resolved resolved) {
                changes.add(new CanonFieldChange.ResolvedValue(
                        field.canonField(), field.nativeField(), field.kind(), resolved.value()));
            }
        }
        return new PatchComputation(
                changes.isEmpty() ? Optional.empty() : Optional.of(new EntityPatch(changes)),
                computations);
    }

    /**
     * What one step changed about a record's <em>links</em>, as the patch
     * {@code update} takes (D117) — computed here and not by whoever writes it
     * (D135, LINK-20 … LINK-22).
     *
     * <p><b>The sets are already the receiving side's identifiers.</b>
     * Translating a target into the id its counterpart system knows it by is
     * {@code entity_pair}'s answer (D121, LINK-2) and reaches no mapping; what
     * is left for the mapping is the same thing it does for a value — decide
     * which entry applies, run its {@code write} expression, and name the
     * native field.
     *
     * <p><b>Before and after, exactly as {@link #patchOf} takes them.</b> The
     * phase that attaches a created entity's links passes an empty {@code
     * before}, because an entity is created without them (D29); a tick carrying
     * a later change passes what the pair's snapshot says the receiving side
     * holds. One shape for both, because "add every target" is the special case
     * of "make the set this" and a second entry point for it would be a second
     * answer to the same question.
     *
     * <p>Compared as <b>sets</b> and never as sequences: most systems guarantee
     * no order among a record's links, and a comparison that reads one produces
     * a change on every tick for ever (LINK-20.2).
     *
     * @param before what the receiving side already holds, per canonical link
     *               field, in its own identifiers
     * @param after  what it is to hold
     */
    public PatchComputation linkPatchOf(
            SideMapping target,
            Map<String, ? extends Collection<String>> before,
            Map<String, ? extends Collection<String>> after,
            UserIdentityResolver users,
            EnumDictionary dictionary) {

        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(before, "before");
        Objects.requireNonNull(after, "after");
        ResolutionContext context = contextOf(target, users, dictionary);
        // Which entry of the write section applies is decided against the
        // record as it is to stand (MAP-19.2), and for a patch about links
        // that record is the link sets themselves — this writes links and
        // nothing else, so a condition branching on an ordinary field of the
        // entity will not find one here.
        JsonNode canonRecord = linkRecord(after);

        List<CanonFieldChange> changes = new ArrayList<>();
        List<FieldComputation> computations = new ArrayList<>();

        List<MappedField> fields = target.fieldsToWrite(canonRecord, context);
        // Choosing which entry applies evaluates the entries' own conditions
        // (MAP-19.2), and those resolutions belong to no field's value.
        context.drainResolutions();

        for (MappedField field : fields) {
            if (field.kind() != FieldKind.LINK) {
                continue;
            }
            Set<String> held = setOf(before.get(field.canonField()));
            Set<String> wanted = setOf(after.get(field.canonField()));
            if (held.equals(wanted)) {
                computations.add(new FieldComputation.NotEvaluated(
                        field, FieldComputation.Reason.UNCHANGED_SINCE_PREVIOUS_STATE));
                continue;
            }
            linkChangeOf(field, held, wanted, canonRecord, context, computations)
                    .ifPresent(changes::add);
        }
        return new PatchComputation(
                changes.isEmpty() ? Optional.empty() : Optional.of(new EntityPatch(changes)),
                computations);
    }

    /**
     * One link field's change, with every target run through the side's own
     * {@code write} expression (D104) — never the raw identifier.
     *
     * <p><b>Nothing is emitted for a field one of whose targets could not be
     * written.</b> Dropping the value and carrying the rest is the one outcome
     * that must not happen: a {@code many} field would be written as a set the
     * source never had, and a {@code one} field as an explicit null over a
     * target that resolved. The incident is in {@code computations} and the
     * caller decides what to do with it — which, for every caller today, is to
     * write nothing for this record at all.
     */
    private static Optional<CanonFieldChange> linkChangeOf(
            MappedField field,
            Set<String> held,
            Set<String> wanted,
            JsonNode canonRecord,
            ResolutionContext context,
            List<FieldComputation> computations) {

        Set<String> added = new LinkedHashSet<>(wanted);
        added.removeAll(held);
        Set<String> removed = new LinkedHashSet<>(held);
        removed.removeAll(wanted);

        List<JsonNode> addedValues = new ArrayList<>();
        List<JsonNode> removedValues = new ArrayList<>();
        boolean refused = false;
        for (String id : added) {
            refused |= !written(field, id, canonRecord, context, computations, addedValues);
        }
        for (String id : removed) {
            refused |= !written(field, id, canonRecord, context, computations, removedValues);
        }
        if (refused) {
            return Optional.empty();
        }
        if (field.cardinality() == Cardinality.MANY) {
            return addedValues.isEmpty() && removedValues.isEmpty()
                    ? Optional.empty()
                    : Optional.of(new CanonFieldChange.LinkSetChange(
                            field.canonField(), field.nativeField(), addedValues, removedValues));
        }
        // A `cardinality: one` link names one target or none. Cleared, it
        // travels as an explicit null — the same removal as any other, and the
        // one the receiving side would otherwise go on pointing at a record the
        // source no longer names (LINK-22).
        JsonNode value = addedValues.isEmpty() ? NullNode.getInstance() : addedValues.get(0);
        if (addedValues.isEmpty() && removedValues.isEmpty()) {
            // Every target was written away by the side's own write expression,
            // and an explicit null here would clear a link nobody asked to
            // clear.
            return Optional.empty();
        }
        return Optional.of(new CanonFieldChange.ResolvedValue(
                field.canonField(), field.nativeField(), field.kind(), value));
    }

    /** @return whether this target may be carried at all */
    private static boolean written(
            MappedField field,
            String id,
            JsonNode canonRecord,
            ResolutionContext context,
            List<FieldComputation> computations,
            List<JsonNode> into) {

        MappingOutcome outcome = FieldEvaluation.write(field, TextNode.valueOf(id), canonRecord, context);
        computations.add(new FieldComputation.Evaluated(field, outcome, context.drainResolutions()));
        if (outcome instanceof MappingOutcome.Resolved resolved) {
            // One target at a time, so the array a `cardinality: many` field's
            // value is normalized into (MAP-18, `FieldEvaluation.shape`) is the
            // wrong shape here: D117's `added` and `removed` hold one native
            // value per target, and an array put in either of them reaches a
            // connector as a target it cannot write. Unwrapped rather than
            // special-cased on cardinality, so an expression that answers with
            // several values for one target contributes all of them.
            if (resolved.value().isArray()) {
                resolved.value().forEach(into::add);
            } else {
                into.add(resolved.value());
            }
        }
        return !(outcome instanceof MappingOutcome.Incident);
    }

    /**
     * The link sets as a canonical record, for the write section's
     * applicability conditions to be evaluated over (MAP-19.2).
     */
    private static JsonNode linkRecord(Map<String, ? extends Collection<String>> links) {
        ObjectNode record = MAPPER.createObjectNode();
        links.forEach((canonField, targets) -> {
            ArrayNode array = record.putArray(canonField);
            targets.forEach(array::add);
        });
        return record;
    }

    private static Set<String> setOf(Collection<String> targets) {
        return targets == null ? Set.of() : new LinkedHashSet<>(targets);
    }

    /**
     * A link field's targets, as the ids the source system names them by. A
     * {@code cardinality: one} link arrives as a scalar and a {@code many} one
     * as an array (the mapping layer already normalized the second); a cleared
     * link arrives as a JSON null and names nothing.
     */
    private static List<String> targetsOf(JsonNode value) {
        if (value.isNull()) {
            return List.of();
        }
        if (!value.isArray()) {
            return List.of(value.asText());
        }
        List<String> targets = new ArrayList<>();
        value.forEach(element -> {
            if (!element.isNull()) {
                targets.add(element.asText());
            }
        });
        return List.copyOf(targets);
    }
}
