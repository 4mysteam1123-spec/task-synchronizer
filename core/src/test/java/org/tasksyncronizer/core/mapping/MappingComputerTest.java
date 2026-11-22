package org.tasksyncronizer.core.mapping;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.CanonFieldChange;
import org.tasksyncronizer.core.connector.ExternalEntity;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.tasksyncronizer.core.mapping.MappingTestSides.json;
import static org.tasksyncronizer.core.mapping.MappingTestSides.side;

/**
 * The one place a record is turned into a canonical state, a creation draft and
 * an update patch (D135, DRY-14, IL-19).
 *
 * <p>It returns outcomes and writes nothing — not to the database, not to an
 * external system — so a caller inside a tick raises the incidents and records
 * the pair, and a caller outside one (a dry run) shows them. A second, "simpler
 * for display" computation beside this one is what D135 exists to forbid: it
 * would not diverge when someone edits it, it would diverge on the first record
 * where nobody can tell any more.
 */
class MappingComputerTest {

    private static final MappingComputer COMPUTER =
            new MappingComputer(CrossFlowValueSource.noSubscriptions());

    private static final SideMapping SOURCE = side("""
            {
              "canonFields": {
                "title": {"kind": "scalar"},
                "status": {"kind": "enum"},
                "parent": {"kind": "link", "cardinality": "one"}
              },
              "enumMap": {"status": {"open": "OPEN", "shut": "CLOSED"}},
              "read": {
                "title": "summary",
                "status": [{"nativeField": "state", "expression": "$mapEnum(state)"}],
                "parent": "parentId"
              },
              "write": {}
            }
            """);

    private static final SideMapping TARGET = side("""
            {
              "canonFields": {
                "title": {"kind": "scalar"},
                "status": {"kind": "enum"},
                "parent": {"kind": "link", "cardinality": "one"},
                "readOnly": {"kind": "scalar"}
              },
              "enumMap": {"status": {"Active": "OPEN", "Done": "CLOSED"}},
              "read": {"readOnly": "whatever"},
              "write": {
                "title": "System.Title",
                "status": [{"nativeField": "System.State",
                            "expression": "$mapEnum($)"}],
                "parent": "System.Parent"
              }
            }
            """);

    private static ExternalEntity record(String json) {
        return new ExternalEntity("7", Instant.parse("2026-09-06T00:00:00Z"), false, json(json));
    }

    @Test
    void canonizingKeepsLinksApartFromFields() {
        CanonComputation canon = COMPUTER.canonOf(
                SOURCE, record("""
                        {"summary": "Milestone", "state": "open", "parentId": "42"}
                        """),
                UserIdentityResolver.empty(), EnumDictionary.empty());

        assertThat(canon.values()).containsOnlyKeys("title", "status");
        assertThat(canon.values().get("status").asText()).isEqualTo("OPEN");
        assertThat(canon.links())
                .as("a link's targets are the source system's ids and are attached by their own phase")
                .containsEntry("parent", List.of("42"));
    }

    @Test
    void everyFieldComesBackWithTheEntryThatProducedIt() {
        CanonComputation canon = COMPUTER.canonOf(
                SOURCE, record("""
                        {"summary": "Milestone", "state": "open", "parentId": "42"}
                        """),
                UserIdentityResolver.empty(), EnumDictionary.empty());

        assertThat(canon.computations())
                .extracting(computation -> computation.field().canonField())
                .containsExactly("title", "status", "parent");
        assertThat(canon.computations())
                .allSatisfy(computation -> assertThat(computation.field().entryPosition()).isZero());
    }

    @Test
    void anUnmappedEnumValueComesBackAsAnIncidentRatherThanBeingRaised() {
        CanonComputation canon = COMPUTER.canonOf(
                SOURCE, record("""
                        {"summary": "Milestone", "state": "frozen"}
                        """),
                UserIdentityResolver.empty(), EnumDictionary.empty());

        assertThat(canon.values())
                .as("the field is left out rather than costing the whole record")
                .containsOnlyKeys("title");
        assertThat(outcomeOf(canon.computations(), "status"))
                .isInstanceOfSatisfying(MappingOutcome.Incident.class, incident ->
                        assertThat(incident.code()).isEqualTo("VALUE_NOT_MAPPED"));
    }

    @Test
    void aCreationDraftCarriesNoLinks() {
        CanonComputation canon = COMPUTER.canonOf(
                SOURCE, record("""
                        {"summary": "Milestone", "state": "open", "parentId": "42"}
                        """),
                UserIdentityResolver.empty(), EnumDictionary.empty());

        DraftComputation draft = COMPUTER.draftOf(TARGET, "milestone", canon, UserIdentityResolver.empty(), EnumDictionary.empty());

        assertThat(draft.draft().selection()).isEqualTo("milestone");
        assertThat(draft.draft().values())
                .extracting(CanonFieldChange.ResolvedValue::nativeField)
                .containsExactly("System.Title", "System.State");
        assertThat(draft.computations())
                .filteredOn(computation -> computation.field().canonField().equals("parent"))
                .singleElement()
                .isInstanceOfSatisfying(FieldComputation.NotEvaluated.class, notEvaluated ->
                        assertThat(notEvaluated.reason())
                                .isEqualTo(FieldComputation.Reason.LINK_ATTACHED_BY_ITS_OWN_PHASE));
    }

    @Test
    void aFieldWithNoCanonicalValueIsReportedAsSuchRatherThanSilentlyDropped() {
        CanonComputation canon = COMPUTER.canonOf(
                SOURCE, record("""
                        {"summary": "Milestone"}
                        """),
                UserIdentityResolver.empty(), EnumDictionary.empty());

        DraftComputation draft = COMPUTER.draftOf(TARGET, "milestone", canon, UserIdentityResolver.empty(), EnumDictionary.empty());

        assertThat(draft.draft().values()).hasSize(1);
        assertThat(draft.computations())
                .filteredOn(computation -> computation.field().canonField().equals("status"))
                .singleElement()
                .isInstanceOfSatisfying(FieldComputation.NotEvaluated.class, notEvaluated ->
                        assertThat(notEvaluated.reason())
                                .isEqualTo(FieldComputation.Reason.NO_CANONICAL_VALUE));
    }

    @Test
    void aPatchCarriesOnlyWhatChangedSinceThePreviousState() {
        Map<String, JsonNode> before = Map.of(
                "title", json("\"Milestone\""), "status", json("\"OPEN\""));
        Map<String, JsonNode> after = Map.of(
                "title", json("\"Milestone\""), "status", json("\"CLOSED\""));

        PatchComputation patch = COMPUTER.patchOf(TARGET, before, after, UserIdentityResolver.empty(), EnumDictionary.empty());

        assertThat(patch.patch()).isPresent();
        assertThat(patch.patch().get().changes())
                .singleElement()
                .isInstanceOfSatisfying(CanonFieldChange.ResolvedValue.class, value -> {
                    assertThat(value.nativeField()).isEqualTo("System.State");
                    assertThat(value.nativeValue().asText()).isEqualTo("Done");
                });
        assertThat(patch.computations())
                .filteredOn(computation -> computation.field().canonField().equals("title"))
                .singleElement()
                .isInstanceOfSatisfying(FieldComputation.NotEvaluated.class, notEvaluated ->
                        assertThat(notEvaluated.reason())
                                .isEqualTo(FieldComputation.Reason.UNCHANGED_SINCE_PREVIOUS_STATE));
    }

    @Test
    void aPatchWithNothingChangedIsEmptyRatherThanAnEmptyPatch() {
        Map<String, JsonNode> state = Map.of("title", json("\"Milestone\""));

        assertThat(COMPUTER.patchOf(TARGET, state, state, UserIdentityResolver.empty(), EnumDictionary.empty()).patch())
                .isEmpty();
    }

    private static final SideMapping TARGET_WITH_GAPS = side("""
            {
              "canonFields": {
                "title": {"kind": "scalar"},
                "status": {"kind": "enum"},
                "note": {"kind": "scalar"},
                "readOnly": {"kind": "scalar"}
              },
              "enumMap": {"status": {"Active": "OPEN"}},
              "read": {"readOnly": "whatever"},
              "write": {
                "title": "System.Title",
                "status": [{"nativeField": "System.State", "expression": "$mapEnum($)"}],
                "note": [{"nativeField": "System.Note", "expression": "$.nothing"}]
              }
            }
            """);

    @Test
    void aDraftNamesAsAGapOnlyTheFieldWhoseValueDidNotResolveOnWrite() {
        CanonComputation canon = new CanonComputation(Map.of(
                "title", json("\"Milestone\""),
                "status", json("\"CLOSED\""),
                "note", json("\"n\""),
                "readOnly", json("\"r\"")), Map.of(), List.of());

        DraftComputation draft = COMPUTER.draftOf(
                TARGET_WITH_GAPS, "milestone", canon, UserIdentityResolver.empty(), EnumDictionary.empty());

        assertThat(draft.holes())
                .as("an unmapped value is a gap; a field with no write channel (D118) and one"
                        + " whose write produced nothing (Absent) are not")
                .containsExactly("status");
    }

    @Test
    void aPatchNamesAsAGapOnlyTheFieldWhoseValueDidNotResolveOnWrite() {
        Map<String, JsonNode> after = Map.of(
                "title", json("\"Milestone\""),
                "status", json("\"CLOSED\""),
                "note", json("\"n\""),
                "readOnly", json("\"r\""));

        PatchComputation patch = COMPUTER.patchOf(
                TARGET_WITH_GAPS, Map.of(), after, UserIdentityResolver.empty(), EnumDictionary.empty());

        assertThat(patch.holes()).containsExactly("status");
    }

    private static final SideMapping TARGET_WITH_A_LOOKUP = side("""
            {
              "canonFields": {
                "title": {"kind": "scalar"},
                "tier": {"kind": "scalar"}
              },
              "read": {},
              "write": {
                "title": "System.Title",
                "tier": [{"nativeField": "Custom.Tier",
                          "expression": "$lookup('crm_sync', 'customer', 'fields.tier', $)"}]
              }
            }
            """);

    @Test
    void aWriteThatDefersOnASourceNotReadyIsAGapInADraftAndInAPatch() {
        // A $lookup() inside an ordinary write expression whose source flow has
        // no value yet defers (D93): the field is left out of what goes, exactly
        // as an unmapped one is, and a snapshot claiming it went would read the
        // source as unmoved once the lookup resolves.
        Map<String, JsonNode> values = Map.of("title", json("\"Milestone\""), "tier", json("\"C-1\""));

        DraftComputation draft = COMPUTER.draftOf(TARGET_WITH_A_LOOKUP, "milestone",
                new CanonComputation(values, Map.of(), List.of()),
                UserIdentityResolver.empty(), EnumDictionary.empty());
        PatchComputation patch = COMPUTER.patchOf(TARGET_WITH_A_LOOKUP, Map.of(), values,
                UserIdentityResolver.empty(), EnumDictionary.empty());

        assertThat(outcomeOf(draft.computations(), "tier")).isInstanceOf(MappingOutcome.Deferred.class);
        assertThat(draft.holes()).containsExactly("tier");
        assertThat(patch.holes()).containsExactly("tier");
    }

    @Test
    void aDraftThatCarriedEverythingHasNoGaps() {
        CanonComputation canon = new CanonComputation(Map.of(
                "title", json("\"Milestone\""), "status", json("\"OPEN\"")), Map.of(), List.of());

        assertThat(COMPUTER.draftOf(TARGET_WITH_GAPS, "milestone", canon,
                UserIdentityResolver.empty(), EnumDictionary.empty()).holes()).isEmpty();
    }

    private static MappingOutcome outcomeOf(List<FieldComputation> computations, String canonField) {
        return computations.stream()
                .filter(computation -> computation.field().canonField().equals(canonField))
                .map(FieldComputation.Evaluated.class::cast)
                .map(FieldComputation.Evaluated::outcome)
                .findFirst()
                .orElseThrow();
    }
}
