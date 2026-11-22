package org.tasksyncronizer.core.mapping;

import com.fasterxml.jackson.databind.JsonNode;
import org.tasksyncronizer.core.flowconfig.ConfigViolation;
import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.flowconfig.ValidatedFlow;

import java.time.Duration;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * The rules about this capability's two sections that their JSON Schemas cannot
 * state, run by flow-config's save path right after a schema accepts its
 * subtree.
 *
 * <p>Most of them are cross-references JSON Schema has no way to express: an
 * inline enum section's values against each other (D44), that section's key
 * against the canonical fields its side declares (D45), a directional entry
 * against those same declarations (MAP-18), the entries of one field against
 * each other (MAP-19), and — the one check that spans both sides — the
 * canonical form of a field on side A against its form on side B (MAP-20). The
 * rest are statements about a string that only the code reading it can make:
 * that an expression compiles, that a {@code $mapEnum()} call carries nothing
 * but its value (MAP-3.8) and stands somewhere a canonical field is being
 * evaluated at all, that a {@code $resolveUser()} call restates no direction
 * (MAP-4.4), and that a duration is one {@code java.time} accepts.
 *
 * <p>One of them reaches outside the document altogether. Correspondences are
 * declared in exactly one of two places — inline here or in the connector
 * pair's dictionary — so accepting an inline section means knowing whether that
 * pair already records values under the same canonical field code (MAP-3.9).
 * That is what {@link EnumDictionaryFields} answers and why this check is an
 * object rather than a static method.
 *
 * <p>They are checked here rather than at the moment a value is resolved
 * because each one is a fault of the document: an analyst is still editing at
 * save time, while a sync cycle has an entity in hand and nothing useful to do
 * with the news — a mapping that does not compile would fail every cycle of the
 * flow until someone edits the configuration, and fail it far from the edit
 * that caused it.
 */
final class MappingSectionCheck {

    private final EnumDictionaryFields dictionaryFields;

    /**
     * The last answer the dictionary gave, latched by the document it was about
     * (see {@link #dictionaryFieldsOf}). Deliberately unsynchronized: two saves
     * racing here replace each other's latch, which costs a query and changes no
     * answer.
     */
    private volatile Answered answered;

    MappingSectionCheck(EnumDictionaryFields dictionaryFields) {
        this.dictionaryFields = Objects.requireNonNull(dictionaryFields, "dictionaryFields");
    }

    /**
     * The kinds whose value has to be resolved before it is canonical (D100),
     * and which therefore may not be mapped by direct access to a native field
     * (MAP-18.7).
     */
    private static final Set<String> MUST_RESOLVE = Set.of("enum", "user", "crossFlowLookup");

    List<ConfigViolation> check(
            JsonNode section, String path, JsonNode document, ValidatedFlow flow) {
        Set<String> inDictionary = declaresAnythingInline(section)
                ? dictionaryFieldsOf(document)
                : Set.of();
        List<ConfigViolation> violations = new ArrayList<>();
        section.properties().forEach(side -> {
            String sidePath = path + "/" + side.getKey();
            JsonNode enumMap = side.getValue().path(MappingKeys.ENUM_MAP);
            violations.addAll(reversibility(enumMap, sidePath));
            violations.addAll(inlineSectionsAddressADeclaredField(side.getValue(), enumMap, sidePath));
            violations.addAll(inlineAgainstDictionary(enumMap, inDictionary, sidePath));
            violations.addAll(recalcIntervals(side.getValue(), sidePath));
            violations.addAll(joins(side.getValue(), sidePath));
            violations.addAll(entryRules(side.getValue(), sidePath));
            violations.addAll(declarationsAreUsed(side.getValue(), sidePath));
            violations.addAll(attachmentReferencesAreReadOnly(side.getValue(), sidePath));
        });
        violations.addAll(agreeingCanonForms(section, path));
        violations.addAll(polledSidesHaveSomethingToCarry(section, path, document));
        return List.copyOf(violations);
    }

    /**
     * MAP-21 and MAP-22: a side the flow polls must read something, and must
     * have somewhere to carry it.
     *
     * <p>Both are about the one thing polling a side is for. A polled side with
     * no {@code read} produces a canon with no field in it, so every record it
     * delivers that no pair names becomes an empty draft, a refusal from the
     * receiving system on its first mandatory field and an {@code entity_pair}
     * row reserved for good (F13). A polled side whose counterpart writes
     * nothing has nowhere to send what it reads: every field falls out of the
     * comparison (APL-1.5) and a creation is an empty draft again. Refused here
     * <em>by name</em>, and never turned into "then don't poll it" behind the
     * author's back: an absent section cannot be told from an oversight, which
     * is what the {@code polled} flag exists to say in words (FC-10).
     *
     * <p><b>Structural, both of them.</b> An absent key and an empty object are
     * the same answer, on both rules alike — two checks of one shape reading
     * that differently would be the stranger defect. An entry guarded by
     * {@code when} is a declaration: whether a condition ever holds depends on a
     * record, and nothing here evaluates one (MAP-22.4).
     *
     * <p>The reverse shapes are accepted on purpose: an unpolled side may keep
     * its {@code read} (the receiving side reads back what was applied, APL-6),
     * and the side opposite it may keep its {@code write} — a direction closed
     * by the flag is dormant configuration, like the unpolled side's scope
     * (SEL-4), and the flag exists so that none of it has to be deleted.
     *
     * <p>Reads this section and the envelope and nothing else, which is the
     * reach MAP-3.9 established for a section's rule; the flag comes through
     * the envelope's own reader, and "is the direction open" through the one
     * predicate's own statement of the rule ({@link SelectionMapping#opens}).
     * Only while a {@code mappings} section is declared at all: a selection
     * with none has no rule of this capability's to break.
     */
    private static List<ConfigViolation> polledSidesHaveSomethingToCarry(
            JsonNode section, String path, JsonNode document) {

        String selection = selectionOf(path);
        List<ConfigViolation> violations = new ArrayList<>();
        for (SideLabel side : SideLabel.values()) {
            boolean polled = FlowConfigEnvelope.polled(document, side);
            if (!polled) {
                continue;
            }
            JsonNode mapping = section.path(side.name());
            String sidePath = path + "/" + side.name();
            // Only the own side may stop being polled (FC-11): advising the
            // external one to would send the author straight into the envelope's
            // refusal, and the one fix left to them is the one advised against.
            boolean mayStopPolling = FlowConfigEnvelope.declaredOwn(document, side);
            SideLabel receiving = side.other();
            if (mapping.path(MappingKeys.READ).isEmpty()) {
                violations.add(ConfigViolation.section(MappingSections.MAPPINGS_KEY, sidePath,
                        "Side " + side.name() + " of selection '" + selection + "' is polled but declares"
                                + " no 'read': every record it delivers would canonize to nothing, and one"
                                + " no pair names would become an empty draft and an entity_pair row"
                                + " reserved for good (MAP-21, F13). " + (mayStopPolling
                                ? "Declare what the side reads, or declare the side polled: false in the"
                                        + " envelope if the flow is not to read it."
                                : "Declare what the side reads: it is the external system and the flow's"
                                        + " only source, so it cannot be declared polled: false (FC-11).")));
            }
            if (!SelectionMapping.opens(polled, SideMapping.writesAnything(section.path(receiving.name())))) {
                violations.add(ConfigViolation.section(MappingSections.MAPPINGS_KEY, sidePath,
                        "Side " + side.name() + " of selection '" + selection + "' is polled, but side "
                                + receiving.name() + " declares no 'write', so nothing read from "
                                + side.name() + " has anywhere to go: every field would fall out of the"
                                + " comparison (APL-1.5) and a creation would be an empty draft (MAP-22). "
                                + (mayStopPolling
                                ? "Declare side " + side.name() + " polled: false in the envelope rather"
                                        + " than adding a write to " + receiving.name()
                                        + " for the check's sake."
                                : "Side " + side.name() + " is the external system and the flow's only"
                                        + " source, so it cannot be declared polled: false (FC-11):"
                                        + " declare in side " + receiving.name() + "'s 'write' where what"
                                        + " it reads lands.")));
            }
        }
        return violations;
    }

    /**
     * The selection a {@code /selections/{selection}/mappings} pointer names,
     * unescaped (RFC 6901) — so a violation names it the way the document does.
     */
    private static String selectionOf(String path) {
        String[] segments = path.split("/");
        if (segments.length < 3) {
            return path;
        }
        return segments[2].replace("~1", "/").replace("~0", "~");
    }

    /**
     * Whether either side declares correspondences inline at all — the only
     * thing the dictionary is asked about (MAP-3.9).
     *
     * <p>Asked first so that a document declaring no inline section costs no
     * query. That is the ordinary document once a pair has a dictionary: the
     * whole point of the dictionary is that the correspondences are not in the
     * document.
     */
    private static boolean declaresAnythingInline(JsonNode section) {
        for (JsonNode side : section) {
            if (!side.path(MappingKeys.ENUM_MAP).isEmpty()) {
                return true;
            }
        }
        return false;
    }

    /**
     * The canonical field codes this flow's pair of systems already records
     * values for.
     *
     * <p><b>One query per document, not per selection.</b> This check is
     * registered at the selection level, so flow-config runs it once for every
     * key under {@code selections} and hands each run the same enclosing
     * document; asked afresh each time, a document with eight selections would
     * issue eight identical queries on every save and on every startup
     * revalidation. It is one question about a pair, and the pair is the same
     * whichever selection is being walked — which is the whole point of the
     * dictionary belonging to the pair (ENM-1) — so the answer is latched
     * against the document node it was read for, the way
     * {@code ResolutionContext} latches a record's converted form. Identity, not
     * equality: the runs of one validation are handed the very node the save
     * path parsed, so identity hits every time it can and a miss costs only the
     * query it was avoiding. Two properties of that, stated rather than left to
     * be found: the latch holds one document — the last one validated — for as
     * long as this bean lives, which is the same retention
     * {@code ResolutionContext} accepts for a record; and validating the very
     * same node object twice reuses the first answer, which no caller does,
     * because every validation parses or reads its document afresh.
     *
     * <p>Silent when the <em>envelope</em> is not readable, and only then. A
     * document whose sides are structurally broken is being rejected by the
     * envelope's own validation, and a rule about which connectors it names
     * would be an answer about a side its author has to rewrite anyway. The
     * dictionary's own refusal is deliberately <em>not</em> caught: swallowed,
     * an exhausted pool or a broken connection would make this rule report
     * nothing, and the document declaring the same field code both inline and in
     * the dictionary would be saved — the state MAP-3.9 exists to prevent,
     * reached without a single failure and without a trace, because the mirror
     * half of the rule on the write path (ENM-8) never fires for a document
     * nobody writes to the dictionary for.
     */
    private Set<String> dictionaryFieldsOf(JsonNode document) {
        Answered last = answered;
        if (last != null && last.document() == document) {
            return last.canonFields();
        }
        String a;
        String b;
        try {
            a = FlowConfigEnvelope.connectorOf(document, SideLabel.A);
            b = FlowConfigEnvelope.connectorOf(document, SideLabel.B);
        } catch (RuntimeException e) {
            return Set.of();
        }
        Set<String> canonFields = dictionaryFields.withValues(a, b);
        answered = new Answered(document, canonFields);
        return canonFields;
    }

    /**
     * The last document the dictionary was asked about, held with the answer so
     * the pair is replaced in one assignment — a torn update would answer one
     * document's question with another document's pair.
     */
    private record Answered(JsonNode document, Set<String> canonFields) {
    }

    /**
     * Every expression of the {@code skipRules} section compiles, for the same
     * reason a mapping's does. A rule is the one part of a flow's configuration
     * whose only reader is a sync cycle, so an uncompilable condition would
     * otherwise be discovered by the first record the flow ever considered.
     */
    static List<ConfigViolation> checkSkipRules(
            JsonNode section, String path, JsonNode document, ValidatedFlow flow) {
        List<ConfigViolation> violations = new ArrayList<>();
        for (int index = 0; index < section.size(); index++) {
            JsonNode condition = section.get(index).path(MappingKeys.CONDITION);
            String conditionPath = path + "/" + index + "/" + MappingKeys.CONDITION;
            compiles(condition, MappingSections.SKIP_RULES_KEY, conditionPath, "the rule's condition")
                    .ifPresent(violations::add);
            mapEnumOutsideAField(condition, conditionPath).ifPresent(violations::add);
            resolveUserArity(condition, MappingSections.SKIP_RULES_KEY, conditionPath)
                    .ifPresent(violations::add);
        }
        return List.copyOf(violations);
    }

    /**
     * A skip rule has no {@code $mapEnum()} to make.
     *
     * <p>The engine derives the correspondences to resolve against from the
     * canonical field being evaluated and the direction from the section the
     * expression sits in (MAP-3); a rule belongs to neither, so the call has no
     * address at all. Refused here rather than left to fail per record: a rule
     * that cannot be evaluated does not suppress, so the rule would quietly
     * stop applying to the very records it was written for.
     */
    private static Optional<ConfigViolation> mapEnumOutsideAField(JsonNode condition, String path) {
        return mapEnumWithNoAddress(condition, MappingSections.SKIP_RULES_KEY, path,
                "the rule's condition",
                "A skip rule belongs to no canonical field and to no direction of one",
                "Test the native value the external system holds instead — a rule decides about"
                        + " the record as that system holds it (D106).");
    }

    /**
     * The two places an expression is evaluated against no canonical field at
     * all, and therefore the two places {@code $mapEnum()} has no address: a
     * skip rule's condition, and a {@code crossFlowLookup}'s {@code joinBy}.
     *
     * <p>They are one rule because the failure is one. The address slot is
     * filled before each field of a record is evaluated and cleared before these
     * two, so a call here raises instead of resolving; refused at save time so
     * that it is the author who hears about it rather than the first record.
     */
    private static Optional<ConfigViolation> mapEnumWithNoAddress(
            JsonNode expression, String sectionKey, String path, String subject,
            String why, String instead) {

        if (!expression.isTextual()
                || ResolveCalls.argumentCountsOf(ResolveCalls.MAP_ENUM, expression.asText()).isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(ConfigViolation.section(sectionKey, path,
                subject + " calls $mapEnum(), which resolves through the correspondences of the"
                        + " canonical field being evaluated. " + why + ", so the call has no address"
                        + " (MAP-3) and could never be evaluated. " + instead));
    }

    // ---------------------------------------------------------- directional

    /**
     * Everything that is decided by looking at one field's list of entries in
     * one section: that the entries name a field this side declares (MAP-18.5),
     * that direct access is only used where nothing has to be resolved
     * (MAP-18.7), that at most one entry is unconditional (MAP-19.4) and that
     * it is the last one (MAP-19.5), and that every expression compiles
     * (MAP-13.1).
     *
     * <p>One pass over both sections rather than one method per rule: they all
     * need the same walk, and the point of running them together is that a
     * document with several faults is reported whole (MAP-13.3).
     */
    private static List<ConfigViolation> entryRules(JsonNode side, String sidePath) {
        List<ConfigViolation> violations = new ArrayList<>();
        JsonNode declarations = side.path(MappingKeys.CANON_FIELDS);

        for (String section : List.of(MappingKeys.READ, MappingKeys.WRITE)) {
            String sectionPath = sidePath + "/" + section;
            side.path(section).properties().forEach(field -> {
                String canonField = field.getKey();
                String fieldPath = sectionPath + "/" + escaped(canonField);
                JsonNode declaration = declarations.get(canonField);
                if (declaration == null) {
                    violations.add(ConfigViolation.section(MappingSections.MAPPINGS_KEY, fieldPath,
                            "the " + section + " section maps canonical field '" + canonField
                                    + "', which this side does not declare in '"
                                    + MappingKeys.CANON_FIELDS + "'. An entry without a declaration"
                                    + " knows neither the field's kind nor its resolve settings"
                                    + " (MAP-18.5)."));
                    return;
                }
                violations.addAll(entriesOfOneField(
                        canonField, declaration.path(MappingKeys.KIND).asText(),
                        field.getValue(), section, fieldPath));
            });
        }
        return violations;
    }

    private static List<ConfigViolation> entriesOfOneField(
            String canonField, String kind, JsonNode entries, String section, String fieldPath) {

        List<ConfigViolation> violations = new ArrayList<>();
        boolean shortcut = entries.isTextual();
        int count = shortcut ? 1 : entries.size();
        int unconditional = 0;

        for (int index = 0; index < count; index++) {
            JsonNode entry = shortcut ? entries : entries.get(index);
            String entryPath = shortcut ? fieldPath : fieldPath + "/" + index;

            if (!entry.isTextual()) {
                compiles(entry.path(MappingKeys.WHEN), MappingSections.MAPPINGS_KEY,
                        entryPath + "/" + MappingKeys.WHEN,
                        "field '" + canonField + "' decides whether this " + section + " entry applies by")
                        .ifPresent(violations::add);
                compiles(entry.path(MappingKeys.EXPRESSION), MappingSections.MAPPINGS_KEY,
                        entryPath + "/" + MappingKeys.EXPRESSION,
                        "field '" + canonField + "' " + section + "s through")
                        .ifPresent(violations::add);
                mapEnumArity(entry.path(MappingKeys.WHEN), MappingSections.MAPPINGS_KEY,
                        entryPath + "/" + MappingKeys.WHEN)
                        .ifPresent(violations::add);
                mapEnumArity(entry.path(MappingKeys.EXPRESSION), MappingSections.MAPPINGS_KEY,
                        entryPath + "/" + MappingKeys.EXPRESSION)
                        .ifPresent(violations::add);
                resolveUserArity(entry.path(MappingKeys.WHEN), MappingSections.MAPPINGS_KEY,
                        entryPath + "/" + MappingKeys.WHEN)
                        .ifPresent(violations::add);
                resolveUserArity(entry.path(MappingKeys.EXPRESSION),
                        MappingSections.MAPPINGS_KEY, entryPath + "/" + MappingKeys.EXPRESSION)
                        .ifPresent(violations::add);
            }

            if (readsDirectly(entry) && MUST_RESOLVE.contains(kind)) {
                violations.add(ConfigViolation.section(MappingSections.MAPPINGS_KEY, entryPath,
                        "field '" + canonField + "' is kind: " + kind + ", whose value has to be"
                                + " resolved (D100), and this " + section + " entry names a native"
                                + " field with no expression. Direct access would carry the raw value"
                                + " straight past the resolve the kind exists for (MAP-18.7)."));
            }

            if (isUnconditional(entry)) {
                unconditional++;
                if (unconditional > 1) {
                    violations.add(ConfigViolation.section(MappingSections.MAPPINGS_KEY, entryPath,
                            "canonical field '" + canonField + "' declares a second " + section
                                    + " entry without a condition. Selection is by first match, so"
                                    + " it can never be reached, and ignoring it quietly would hide"
                                    + " the mistake (MAP-19.4)."));
                } else if (index < count - 1) {
                    violations.add(ConfigViolation.section(MappingSections.MAPPINGS_KEY, entryPath,
                            "canonical field '" + canonField + "' declares its unconditional "
                                    + section + " entry before a conditional one. Under first match"
                                    + " nothing after it is reachable, so the unconditional entry"
                                    + " belongs last (MAP-19.5)."));
                }
            }
        }
        return violations;
    }

    /**
     * A declaration named by no entry of either section is dead configuration,
     * and most often a typo in a canonical field name that silent acceptance
     * would hide (MAP-18.4).
     *
     * <p>A {@code crossFlowLookup} is exempt, and not as a special case: MAP-18.4
     * rejects a declaration that neither reads nor writes, and a lookup reads —
     * from the source flow's snapshot, through the join its own declaration
     * carries (D94). Its value enters the canon and travels to the other side of
     * the flow even when this side materializes none of it.
     */
    private static List<ConfigViolation> declarationsAreUsed(JsonNode side, String sidePath) {
        List<ConfigViolation> violations = new ArrayList<>();
        JsonNode read = side.path(MappingKeys.READ);
        JsonNode write = side.path(MappingKeys.WRITE);

        side.path(MappingKeys.CANON_FIELDS).properties().forEach(declared -> {
            String canonField = declared.getKey();
            if (read.has(canonField) || write.has(canonField)) {
                return;
            }
            if ("crossFlowLookup".equals(declared.getValue().path(MappingKeys.KIND).asText())) {
                return;
            }
            violations.add(ConfigViolation.section(MappingSections.MAPPINGS_KEY,
                    sidePath + "/" + MappingKeys.CANON_FIELDS + "/" + escaped(canonField),
                    "canonical field '" + canonField + "' is declared and named by no entry of"
                            + " either direction, so nothing reads it and nothing writes it"
                            + " (MAP-18.4). A declaration this side never uses is usually a"
                            + " misspelled canonical field name."));
        });
        return violations;
    }

    /**
     * A {@code kind: attachmentRef} field declares a read and never a write
     * (MAP-23).
     *
     * <p>Written as an ordinary field value, an attachment reference carries
     * the <em>other</em> system's identifier — and both connected systems take
     * such a write without a word. sferaTasks answers {@code 200} to a {@code
     * storageId} it does not hold and creates an attachment whose breakage
     * shows only on a download; TFS records an {@code AttachedFile} relation
     * pointing at a URL its store has no blob for. So a document declaring one
     * works for ever, producing dangling references on both sides, and the save
     * path is the only place it can be caught at all.
     *
     * <p>Reading them is the point of the kind (LINK-27): it is how the
     * platform learns which attachments a record has, and the bytes are carried
     * by a channel of their own.
     */
    private static List<ConfigViolation> attachmentReferencesAreReadOnly(JsonNode side, String sidePath) {
        List<ConfigViolation> violations = new ArrayList<>();
        JsonNode write = side.path(MappingKeys.WRITE);
        side.path(MappingKeys.CANON_FIELDS).properties().forEach(declared -> {
            if (!"attachmentRef".equals(declared.getValue().path(MappingKeys.KIND).asText())) {
                return;
            }
            if (!write.has(declared.getKey())) {
                return;
            }
            violations.add(ConfigViolation.section(MappingSections.MAPPINGS_KEY,
                    sidePath + "/" + MappingKeys.WRITE + "/" + escaped(declared.getKey()),
                    "canonical field '" + declared.getKey() + "' is a kind: attachmentRef, which"
                            + " declares a read and never a write (MAP-23): a reference written as a"
                            + " field value carries the other system's identifier, and both systems"
                            + " accept that silently — the breakage surfaces only when somebody"
                            + " tries to download it. Attachments are written by the byte channel,"
                            + " not by the field mapping."));
        });
        return violations;
    }

    /**
     * The two sides of a flow put one canonical field in the same place of the
     * canonical model (MAP-20).
     *
     * <p>The <em>form</em>, not the {@code kind}: a side that resolves
     * {@code state} through a table it owns and one that keeps the same
     * canonical value as a plain string are a correct pair (MAP-3), because both
     * put a value into the entity's fields. A link against a non-link is not:
     * links live in their own map (D7), so the two sides would write one field
     * into two stores and every three-way comparison would compare emptiness
     * with emptiness.
     */
    private static List<ConfigViolation> agreeingCanonForms(JsonNode section, String path) {
        JsonNode a = section.path("A").path(MappingKeys.CANON_FIELDS);
        JsonNode b = section.path("B").path(MappingKeys.CANON_FIELDS);

        List<ConfigViolation> violations = new ArrayList<>();
        a.properties().forEach(declared -> {
            JsonNode counterpart = b.get(declared.getKey());
            if (counterpart == null) {
                return;
            }
            String here = canonForm(declared.getValue());
            String there = canonForm(counterpart);
            if (here.equals(there)) {
                violations.addAll(agreeingMergeStrategies(
                        declared.getKey(), declared.getValue(), counterpart, path));
                return;
            }
            violations.add(ConfigViolation.section(MappingSections.MAPPINGS_KEY,
                    path + "/B/" + MappingKeys.CANON_FIELDS + "/" + escaped(declared.getKey()),
                    "canonical field '" + declared.getKey() + "' is " + here + " on side A and "
                            + there + " on side B. The two sides would put one field in two places"
                            + " of the canonical model, and every comparison of it would compare"
                            + " emptiness with emptiness (MAP-20)."));
        });
        return violations;
    }

    /**
     * The two sides of a multi-valued link merge it the same way (MAP-20.4).
     *
     * <p>The merge is a property of the pair's field, not of a side: one
     * canonical form cannot be merged two ways, and a rule such as "the stricter
     * declaration wins" would be a rule the author does not see in the text of
     * the document. An undeclared strategy compares as {@code elementwise},
     * because that is what it is.
     */
    private static List<ConfigViolation> agreeingMergeStrategies(
            String canonField, JsonNode onA, JsonNode onB, String path) {

        if (!"link".equals(onA.path(MappingKeys.KIND).asText())
                || !"many".equals(onA.path(MappingKeys.CARDINALITY).asText())) {
            return List.of();
        }
        String here = MergeStrategy.of(onA.path(MappingKeys.MERGE_STRATEGY).asText(null)).configured();
        String there = MergeStrategy.of(onB.path(MappingKeys.MERGE_STRATEGY).asText(null)).configured();
        if (here.equals(there)) {
            return List.of();
        }
        return List.of(ConfigViolation.section(MappingSections.MAPPINGS_KEY,
                path + "/B/" + MappingKeys.CANON_FIELDS + "/" + escaped(canonField),
                "link field '" + canonField + "' merges '" + here + "' on side A and '" + there
                        + "' on side B. The merge is a property of the pair's field, so both sides"
                        + " declare the same one; an undeclared strategy is 'elementwise' (MAP-20)."));
    }

    /**
     * Where this declaration's value lands in the canonical model — the same
     * partition {@code CanonFieldDeclaration.CanonForm} draws, read straight off
     * the document because this check runs before anything is parsed.
     */
    private static String canonForm(JsonNode declaration) {
        String kind = declaration.path(MappingKeys.KIND).asText();
        return switch (kind) {
            case "link" -> "many".equals(declaration.path(MappingKeys.CARDINALITY).asText())
                    ? "a set of links"
                    : "a single link";
            case "attachmentRef" -> "an attachment reference";
            default -> "a value in the canonical entity's fields";
        };
    }

    // ------------------------------------------------------------ expressions

    /**
     * An expression is stored as text and first compiled where it is first
     * used, which without this check is inside a sync cycle: a missing bracket
     * saved on Friday fails every cycle of the flow until someone edits the
     * document, and reports itself as a runtime failure rather than as the typo
     * it is.
     */
    private static List<ConfigViolation> joins(JsonNode side, String sidePath) {
        List<ConfigViolation> violations = new ArrayList<>();
        side.path(MappingKeys.CANON_FIELDS).properties().forEach(declared -> {
            JsonNode joinBy = declared.getValue().path(MappingKeys.JOIN_BY);
            String path = sidePath + "/" + MappingKeys.CANON_FIELDS + "/" + escaped(declared.getKey())
                    + "/" + MappingKeys.JOIN_BY;
            compiles(joinBy, MappingSections.MAPPINGS_KEY, path,
                    "field '" + declared.getKey() + "' joins its source by")
                    .ifPresent(violations::add);
            mapEnumWithNoAddress(joinBy, MappingSections.MAPPINGS_KEY, path,
                    "field '" + declared.getKey() + "' joins its source by an expression that",
                    "A join produces the key a value is looked up by in another flow's snapshot,"
                            + " not a value of the field declaring it, so the field's own"
                            + " correspondences are the wrong ones and there is no way to name"
                            + " another field's",
                    "Join by the native value both flows already agree on.")
                    .ifPresent(violations::add);
            resolveUserArity(joinBy, MappingSections.MAPPINGS_KEY, path).ifPresent(violations::add);
        });
        return violations;
    }

    private static Optional<ConfigViolation> compiles(
            JsonNode expression, String sectionKey, String path, String subject) {

        if (!expression.isTextual()) {
            return Optional.empty();
        }
        try {
            MappingExpression.compile(expression.asText());
            return Optional.empty();
        } catch (MappingExpressionException e) {
            return Optional.of(ConfigViolation.section(sectionKey, path,
                    subject + " an expression that does not compile: " + e.getMessage()
                            + ". An expression is first evaluated inside a sync cycle, so this would"
                            + " otherwise fail every cycle of the flow rather than this save."));
        }
    }

    /**
     * {@code $mapEnum()} takes the value and nothing else (MAP-3.8).
     *
     * <p>Refused at save time and not at evaluation, because the retired form
     * {@code $mapEnum(x, 'status')} is still a legal call: under the current
     * signature its second argument would have been read as a flag, a non-empty
     * string is true, and the document would go on validating while resolving
     * every read backwards. A configuration defect that shows up as wrong data
     * on an arbitrary record an arbitrary time later is exactly what MAP-13 is
     * written against.
     */
    private static Optional<ConfigViolation> mapEnumArity(
            JsonNode expression, String sectionKey, String path) {

        if (!expression.isTextual()) {
            return Optional.empty();
        }
        for (int arguments : ResolveCalls.argumentCountsOf(ResolveCalls.MAP_ENUM, expression.asText())) {
            if (arguments <= 1) {
                continue;
            }
            return Optional.of(ConfigViolation.section(sectionKey, path,
                    "$mapEnum() is called with " + arguments + " arguments; it takes one — the value"
                            + " being resolved. Which correspondences to resolve through is the"
                            + " canonical field this expression belongs to, and which way round is"
                            + " the section it sits in; both used to be written out and are now"
                            + " derived (MAP-3.8). A second argument here would have meant 'resolve"
                            + " backwards'."));
        }
        return Optional.empty();
    }

    /**
     * {@code $resolveUser()} takes the value and the match type, and nothing
     * else (MAP-4.4).
     *
     * <p>The third argument used to say which way round to resolve, and is now
     * derived from the section the expression sits in — the same mechanism, and
     * the same reasoning, as {@code $mapEnum}'s (MAP-4). Refused rather than
     * ignored, for the reason the mechanism exists: an author restating the
     * direction can restate it wrongly, and a {@code true} left in a read
     * expression that is quietly dropped, or one written into a read expression
     * on purpose, are the same three characters.
     */
    private static Optional<ConfigViolation> resolveUserArity(
            JsonNode expression, String sectionKey, String path) {

        if (!expression.isTextual()) {
            return Optional.empty();
        }
        for (int arguments
                : ResolveCalls.argumentCountsOf(ResolveCalls.RESOLVE_USER, expression.asText())) {
            if (arguments <= 2) {
                continue;
            }
            return Optional.of(ConfigViolation.section(sectionKey, path,
                    "$resolveUser() is called with " + arguments + " arguments; it takes two — the"
                            + " value being resolved and the match type. Which way round to resolve"
                            + " is the section the expression sits in, and the engine derives it"
                            + " (MAP-4.4); the flag that used to be written out here could disagree"
                            + " with the section it sat in, and a user field resolved the wrong way"
                            + " round reports every value unmapped as soon as the registry stops"
                            + " being empty."));
        }
        return Optional.empty();
    }

    /**
     * {@code recalcInterval} is an ISO-8601 duration, and JSON Schema can only
     * say it looks like one. The calendar forms it cannot say no to are exactly
     * the ones an author reaches for: {@code P15M} reads as fifteen minutes and
     * is fifteen months, which {@code java.time.Duration} refuses outright —
     * after this document was saved, while a mapping was being built for a poll
     * cycle.
     */
    private static List<ConfigViolation> recalcIntervals(JsonNode side, String sidePath) {
        List<ConfigViolation> violations = new ArrayList<>();
        side.path(MappingKeys.CANON_FIELDS).properties().forEach(declared -> {
            JsonNode interval = declared.getValue().path(MappingKeys.RECALC_INTERVAL);
            if (!interval.isTextual()) {
                return;
            }
            try {
                Duration.parse(interval.asText());
            } catch (DateTimeParseException e) {
                violations.add(ConfigViolation.section(MappingSections.MAPPINGS_KEY,
                        sidePath + "/" + MappingKeys.CANON_FIELDS + "/" + escaped(declared.getKey())
                                + "/" + MappingKeys.RECALC_INTERVAL,
                        "'" + interval.asText() + "' is not a duration this platform can measure."
                                + " Time-based forms only, and the time part needs its 'T': fifteen"
                                + " minutes is 'PT15M', while 'P15M' is fifteen months."));
            }
        });
        return violations;
    }

    // -------------------------------------------- enum correspondences

    /**
     * An inline section is read backwards to produce a native value on write
     * (D44), so two native values sharing one canonical value leave that
     * direction without an answer. Caught while the section is being authored:
     * at write time the engine would have to either pick one arbitrarily or
     * fail a sync cycle over a configuration fault.
     *
     * <p>The same invariant holds for the pair dictionary and is not checked
     * here — it is held by that store's own unique indexes, because the way
     * hundreds of values realistically arrive there is a script that never
     * passes through any check written in Java (ENM-3, ENM-10).
     */
    private static List<ConfigViolation> reversibility(JsonNode enumMap, String sidePath) {
        List<ConfigViolation> violations = new ArrayList<>();
        enumMap.properties().forEach(field -> {
            Map<String, String> firstNativeFor = new LinkedHashMap<>();
            field.getValue().properties().forEach(entry -> {
                String canonical = entry.getValue().asText();
                String first = firstNativeFor.putIfAbsent(canonical, entry.getKey());
                if (first != null) {
                    violations.add(ConfigViolation.section(MappingSections.MAPPINGS_KEY,
                            sidePath + "/" + MappingKeys.ENUM_MAP + "/" + escaped(field.getKey()),
                            "canonical field '" + field.getKey() + "' maps both '" + first + "' and '"
                                    + entry.getKey() + "' to '" + canonical + "'. The same"
                                    + " correspondences are read backwards to produce a native value"
                                    + " on write, and that direction cannot choose between them"
                                    + " (D44)."));
                }
            });
        });
        return violations;
    }

    /**
     * An inline section's key is an address, and the address of a canonical
     * field this side does not declare as {@code kind: enum} resolves nothing.
     *
     * <p>The check that replaced "a field names a table its side does not
     * declare" (MAP-3.5), and the replacement runs the other way round on
     * purpose: with the field code as the address there is no missing table to
     * name — a field whose correspondences are not inline addresses the pair
     * dictionary, which is legitimately empty at save time. What is left to
     * catch is the mistake that used to hide behind an unused table: a section
     * written under a code nothing on this side resolves through, which is a
     * misspelt canonical field name and would otherwise be dead configuration.
     */
    private static List<ConfigViolation> inlineSectionsAddressADeclaredField(
            JsonNode side, JsonNode enumMap, String sidePath) {

        List<ConfigViolation> violations = new ArrayList<>();
        JsonNode declarations = side.path(MappingKeys.CANON_FIELDS);
        enumMap.fieldNames().forEachRemaining(canonField -> {
            JsonNode declaration = declarations.get(canonField);
            String kind = declaration == null ? null : declaration.path(MappingKeys.KIND).asText();
            if ("enum".equals(kind)) {
                return;
            }
            violations.add(ConfigViolation.section(MappingSections.MAPPINGS_KEY,
                    sidePath + "/" + MappingKeys.ENUM_MAP + "/" + escaped(canonField),
                    declaration == null
                            ? "'" + canonField + "' addresses a canonical field this side does not"
                                    + " declare. Correspondences are keyed by canonical field code"
                                    + " (MAP-3), so a code nothing declares resolves for no field —"
                                    + " which is what a misspelt field name looks like."
                            : "'" + canonField + "' addresses canonical field '" + canonField
                                    + "', which this side declares as kind: " + kind + ". Only a"
                                    + " kind: enum field resolves through correspondences (D100)."));
        });
        return violations;
    }

    /**
     * A canonical field's correspondences live in exactly one place (MAP-3.9).
     *
     * <p>Both places are legitimate — the dictionary for the long ones, inline
     * for the short — and a merge of the two is not: joined, they may be
     * irreversible while nobody saved a document and nothing ran this check,
     * and either one silently overriding the other leaves an operator who added
     * a value with nothing to tell them it will never be read.
     *
     * <p>This is one half of the rule. The other is on the write path into the
     * dictionary, which reads the pair's stored documents (ENM-8): without it
     * the collision would first arise after the document was saved, and nothing
     * would report it.
     */
    private static List<ConfigViolation> inlineAgainstDictionary(
            JsonNode enumMap, Set<String> inDictionary, String sidePath) {

        if (inDictionary.isEmpty()) {
            return List.of();
        }
        List<ConfigViolation> violations = new ArrayList<>();
        enumMap.fieldNames().forEachRemaining(canonField -> {
            if (!inDictionary.contains(canonField)) {
                return;
            }
            violations.add(ConfigViolation.section(MappingSections.MAPPINGS_KEY,
                    sidePath + "/" + MappingKeys.ENUM_MAP + "/" + escaped(canonField),
                    "canonical field '" + canonField + "' declares correspondences inline while this"
                            + " pair of systems already records values for it in the enum dictionary."
                            + " Correspondences are declared in one place or the other, never both"
                            + " (MAP-3.9): remove this section, or remove that field's values from"
                            + " the dictionary."));
        });
        return violations;
    }

    // ---------------------------------------------------------------- helpers

    /** Whether an entry takes its value straight out of its native field (MAP-18.6). */
    private static boolean readsDirectly(JsonNode entry) {
        return entry.isTextual() || !entry.hasNonNull(MappingKeys.EXPRESSION);
    }

    private static boolean isUnconditional(JsonNode entry) {
        return entry.isTextual() || !entry.hasNonNull(MappingKeys.WHEN);
    }

    /**
     * A canonical field name is an unconstrained string, and a JSON Pointer
     * segment escapes {@code ~} and {@code /} (RFC 6901) — unescaped, a name
     * carrying either would point a violation at a place in the document that
     * does not exist.
     */
    private static String escaped(String segment) {
        return segment.replace("~", "~0").replace("/", "~1");
    }
}
