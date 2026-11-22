package org.tasksyncronizer.core.mapping;

import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tasksyncronizer.core.connector.FieldKind;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * One side's mapping of one selection: the enum correspondences it declares
 * inline, the canonical fields it declares, and the two directional sections
 * that say where each of them is read from and written to (MAP-18, D100, D45,
 * D79).
 *
 * <p>Per side because the two systems are mapped independently — that is the
 * star topology (D6). Neither side's mapping mentions the other; they meet only
 * in the canon.
 *
 * <p><b>Nothing here is a precomputed list of fields.</b> A canonical field may
 * be read from — or written to — a different native field depending on the
 * record, so which entry applies is not known until there is a record to ask
 * (MAP-19). {@link #fieldsToRead} and {@link #fieldsToWrite} therefore take the
 * record and answer with the entries selected for it.
 */
public final class SideMapping {

    private static final Logger LOG = LoggerFactory.getLogger(SideMapping.class);

    private final SideLabel side;
    private final EnumMappings enums;
    private final Map<String, CanonFieldDeclaration> declarations;
    private final Map<String, List<MappingEntry>> readEntries;
    private final Map<String, List<MappingEntry>> writeEntries;

    private SideMapping(
            SideLabel side,
            EnumMappings enums,
            Map<String, CanonFieldDeclaration> declarations,
            Map<String, List<MappingEntry>> readEntries,
            Map<String, List<MappingEntry>> writeEntries) {
        this.side = side;
        this.enums = enums;
        this.declarations = declarations;
        this.readEntries = readEntries;
        this.writeEntries = writeEntries;
    }

    /** @param sideSection the {@code A} or {@code B} subtree of a {@code mappings} section */
    public static SideMapping of(JsonNode sideSection, SideLabel side) {
        Objects.requireNonNull(sideSection, "sideSection");
        Objects.requireNonNull(side, "side");

        Map<String, CanonFieldDeclaration> declarations = new LinkedHashMap<>();
        sideSection.path(MappingKeys.CANON_FIELDS).properties().forEach(declared ->
                declarations.put(declared.getKey(),
                        CanonFieldDeclaration.of(declared.getKey(), declared.getValue())));

        return new SideMapping(
                side,
                EnumMappings.of(sideSection.path(MappingKeys.ENUM_MAP)),
                // Insertion-ordered, not Map.copyOf: the document's order is the
                // order fields are read and written in, and a patch's order is
                // something the contract lets a connector rely on when one of
                // its API calls has to precede another. Map.copyOf randomizes
                // iteration per JVM run, which would make that order differ
                // between nodes of one deployment.
                Collections.unmodifiableMap(declarations),
                entriesOf(sideSection.path(MappingKeys.READ)),
                entriesOf(sideSection.path(MappingKeys.WRITE)));
    }

    /** A side a flow configures no mapping for — every field of it is unmapped, not defaulted. */
    public static SideMapping empty(SideLabel side) {
        return new SideMapping(side, EnumMappings.empty(), Map.of(), Map.of(), Map.of());
    }

    public SideLabel side() {
        return side;
    }

    /** Everything this side declares, in the order the document declares it. */
    public Collection<CanonFieldDeclaration> declarations() {
        return declarations.values();
    }

    public Optional<CanonFieldDeclaration> declaration(String canonField) {
        return Optional.ofNullable(declarations.get(canonField));
    }

    /**
     * Whether this side writes the field at all — whether the write section
     * names it (MAP-18.2, MAP-10).
     *
     * <p>Structure, not a flag: a field with no write entries has no write
     * channel, and there is no cycle on which it acquires one.
     */
    public boolean writes(String canonField) {
        return writeEntries.containsKey(canonField);
    }

    /**
     * Whether this side writes any field at all — the receiving half of
     * "is a direction into this side open" (FC-10, D139).
     *
     * <p>Structural, like {@link #writes}: an entry guarded by a condition is a
     * declaration, and nothing here asks whether any condition could ever hold
     * — that depends on a record, and the document answers for its shape
     * (MAP-22.4). Not to be combined with a polling flag at a call site; the
     * one place the two halves meet is {@link SelectionMapping#carriesFrom}.
     */
    public boolean writesAnything() {
        return !writeEntries.isEmpty();
    }

    /**
     * The same reading on a {@code mappings} side subtree the save path has not
     * parsed yet — what MAP-22 asks of a document before any
     * {@code SideMapping} of it exists. Absent and {@code {}} read alike, which
     * is what {@link #entriesOf(JsonNode)} makes of them too.
     */
    static boolean writesAnything(JsonNode sideSection) {
        return !sideSection.path(MappingKeys.WRITE).isEmpty();
    }

    /**
     * Whether this side can produce the field at all — whether the read section
     * names it, or it is a {@code crossFlowLookup}, which enters the canon
     * without a read entry of its own (MAP-18.3, D94).
     *
     * <p>The mirror of {@link #writes}, and it exists for the same reason:
     * <b>"this side has no opinion about the field" is not "this side no longer
     * carries a value for it"</b>. Read off {@link #fieldsToRead}'s answer for
     * one record the two are the same map, and a comparison told only that map
     * reads a field the other side alone declares as one this side deleted —
     * which, when the other side then moves it, is a divergence about a field
     * this flow never asked this system about.
     */
    public boolean reads(String canonField) {
        CanonFieldDeclaration declaration = declarations.get(canonField);
        return declaration != null
                && (readEntries.containsKey(canonField)
                        || declaration.kind() == FieldKind.CROSS_FLOW_LOOKUP);
    }

    /**
     * Every canonical field this side can produce from {@code nativeRecord},
     * each paired with the read entry selected for that record (MAP-19).
     *
     * <p>A field whose entries all declined is simply not here: MAP-19.3 makes
     * that the same outcome as an expression producing nothing (D10), so the
     * field stays out of the canon rather than entering it empty.
     */
    public List<MappedField> fieldsToRead(JsonNode nativeRecord, ResolutionContext context) {
        Objects.requireNonNull(nativeRecord, "nativeRecord");
        Objects.requireNonNull(context, "context");

        List<MappedField> selected = new ArrayList<>();
        for (CanonFieldDeclaration declaration : declarations.values()) {
            if (declaration.kind() == FieldKind.CROSS_FLOW_LOOKUP) {
                // Its value comes from the source flow's snapshot, not from
                // this record, so it declares no read entry and there is
                // nothing to select (D94, MAP-18.3).
                selected.add(MappedField.lookup(declaration));
                continue;
            }
            applicable(declaration, readEntries.get(declaration.canonField()), nativeRecord, false, context)
                    .ifPresent(selected::add);
        }
        return List.copyOf(selected);
    }

    /**
     * Every canonical field this side writes for {@code canonRecord}, each
     * paired with the write entry selected for it (MAP-19).
     *
     * <p>The condition is evaluated over the <em>canonical</em> record, because
     * the native record does not exist at write time and fetching it is exactly
     * what D99 and D108 forbid.
     *
     * <p>A {@code crossFlowLookup} is here — it is read-only towards its source
     * flow, not towards this one, and its recomputed value is materialized here,
     * overwriting a manual edit (D94, D103).
     */
    public List<MappedField> fieldsToWrite(JsonNode canonRecord, ResolutionContext context) {
        Objects.requireNonNull(canonRecord, "canonRecord");
        Objects.requireNonNull(context, "context");

        List<MappedField> selected = new ArrayList<>();
        for (CanonFieldDeclaration declaration : declarations.values()) {
            applicable(declaration, writeEntries.get(declaration.canonField()), canonRecord, true, context)
                    .ifPresent(selected::add);
        }
        return List.copyOf(selected);
    }

    /**
     * The fields a {@code create} carries (D118): what {@link #fieldsToWrite}
     * answers, minus the lookups.
     *
     * <p>Two exclusions, two reasons, deliberately not one rule. A field with no
     * write entries is absent because it has no write channel at all (MAP-18.2)
     * — a property of the mapping, not of whether a value happens to be
     * computable right now. A {@code crossFlowLookup} is absent because its
     * value is produced by a recalculation that runs against an existing pair,
     * and no such pair exists yet; it arrives with the first update afterwards.
     * Merging them would either start writing unwritable fields or stop
     * delivering lookups.
     */
    public List<MappedField> fieldsToCreate(JsonNode canonRecord, ResolutionContext context) {
        return fieldsToWrite(canonRecord, context).stream()
                .filter(field -> field.kind() != FieldKind.CROSS_FLOW_LOOKUP)
                .toList();
    }

    /**
     * The context this side's expressions resolve against (D100).
     *
     * @param dictionary this side's half of the connector pair's enum
     *                   dictionary, behind whatever the document declares
     *                   inline. Taken per pass rather than held by the side,
     *                   because it must not outlive the tick that loaded it —
     *                   which is the whole of why a value added to the
     *                   dictionary reaches a running flow (ENM-9)
     */
    public ResolutionContext resolutionContext(
            UserIdentityResolver users, CrossFlowValueSource lookups, EnumDictionary dictionary) {
        return ResolutionContext.of(enums.behind(dictionary), users, lookups);
    }

    /**
     * The same, with a trace of what the resolve functions resolve — what a dry
     * run turns into "this value is the correspondence of X recorded for field
     * Y" (DRY-4).
     *
     * @param dictionary this side's half of the connector pair's enum
     *                   dictionary, exactly as the transfer path takes it: a
     *                   dry run that resolved through the document alone would
     *                   report a value unmapped that the running flow resolves
     *                   (ENM-9, MAP-3)
     */
    public ResolutionContext resolutionContext(
            UserIdentityResolver users,
            CrossFlowValueSource lookups,
            EnumDictionary dictionary,
            ResolutionTrace trace) {
        return ResolutionContext.of(enums.behind(dictionary), users, lookups, trace);
    }

    /**
     * The same, reporting every value the resolve functions are asked about —
     * what a coverage pass accumulates instead of a verdict (COV-5).
     */
    public ResolutionContext resolutionContext(
            UserIdentityResolver users,
            CrossFlowValueSource lookups,
            EnumDictionary dictionary,
            ResolutionTrace trace,
            EncounteredValues encountered) {
        return ResolutionContext.of(enums.behind(dictionary), users, lookups, trace, encountered);
    }

    /**
     * The entries this side declares for one canonical field, in the order the
     * document declares them (MAP-19).
     *
     * <p>Handed out so that a reader asking "which of these are conditional,
     * and where does each stand in the document" — a coverage pass seeding its
     * document sites (COV-9) — reads the section's shape here rather than
     * walking the document a second time. A second walk is a second answer to
     * which entries a field has, and the copy that goes wrong is the one nobody
     * edits.
     */
    public List<MappingEntry> readEntriesOf(String canonField) {
        return entriesOf(readEntries, canonField);
    }

    /** The same, for the entries this side writes the field through. */
    public List<MappingEntry> writeEntriesOf(String canonField) {
        return entriesOf(writeEntries, canonField);
    }

    private static List<MappingEntry> entriesOf(
            Map<String, List<MappingEntry>> entries, String canonField) {
        Objects.requireNonNull(canonField, "canonField");
        return entries.getOrDefault(canonField, List.of());
    }

    /**
     * This side's inline correspondences, as the document declares them
     * (MAP-3).
     *
     * <p>Read by whoever has to answer "is this value covered" <em>outside</em>
     * an evaluation — a coverage report resolving what a pass accumulated
     * (COV-5). Handed out rather than reimplemented from the document, because
     * two readers of {@code enumMap} are two answers to which values a field
     * carries, and the second one to be edited is the one that goes wrong.
     */
    public EnumMappings enums() {
        return enums;
    }

    /**
     * The first entry whose condition holds for {@code record}, in the order
     * the entries were declared (MAP-19).
     *
     * <p>First match rather than "the one match": mutual exclusivity of
     * arbitrary expressions cannot be checked at save time, and reporting an
     * ambiguity at runtime would mean a configuration defect surfacing on one
     * particular record an arbitrary time later. What the save path does
     * enforce instead is that the unconditional entry is at most one and comes
     * last (MAP-19.4, MAP-19.5), which makes the order a complete answer.
     */
    private static Optional<MappedField> applicable(
            CanonFieldDeclaration declaration,
            List<MappingEntry> entries,
            JsonNode record,
            boolean reversed,
            ResolutionContext context) {

        if (entries == null) {
            return Optional.empty();
        }
        // A condition belongs to the same field and the same direction as the
        // entry it guards, so a $mapEnum() inside one resolves through exactly
        // the correspondences the entry itself would (MAP-3).
        context.evaluating(declaration.canonField(), reversed);
        for (int position = 0; position < entries.size(); position++) {
            MappingEntry entry = entries.get(position);
            if (applies(declaration, entry, record, context)) {
                // The position is what this loop knows and nothing past it
                // does: once the entry is selected it is indistinguishable
                // from any other entry of the field (DRY-4).
                return Optional.of(new MappedField(declaration, entry, position));
            }
        }
        return Optional.empty();
    }

    private static boolean applies(
            CanonFieldDeclaration declaration,
            MappingEntry entry,
            JsonNode record,
            ResolutionContext context) {

        if (entry.unconditional()) {
            return true;
        }
        try {
            return entry.when().evaluate(record, context).asBoolean(false);
        } catch (RuntimeException e) {
            // A condition can hold on one record and fail on the next — a
            // comparison against a field this record does not carry, say. This
            // must not take the flow's whole cycle with it, and the answer
            // MAP-19.3 already defines for "no entry applied" is the field
            // being absent (D10), which changes nothing on either side.
            // The failure's type and never its message. A JSONata evaluation
            // failure is worded over the record's own data, so the message can
            // carry a canonical value — business data, which is no more
            // loggable than an external system's response body — and this line
            // is written once per record on a flow whose condition is faulty.
            // The stack trace is the way to the detail, and it is not lost:
            // raising is what this catch deliberately does not do.
            LOG.warn("Applicability condition of field '{}' could not be evaluated for this record"
                            + " ({}); the entry is treated as not applying",
                    declaration.canonField(), e.getClass().getSimpleName());
            return false;
        }
    }

    private static Map<String, List<MappingEntry>> entriesOf(JsonNode section) {
        Map<String, List<MappingEntry>> entries = new LinkedHashMap<>();
        section.properties().forEach(field ->
                entries.put(field.getKey(), MappingEntry.listOf(field.getValue())));
        return Collections.unmodifiableMap(entries);
    }
}
