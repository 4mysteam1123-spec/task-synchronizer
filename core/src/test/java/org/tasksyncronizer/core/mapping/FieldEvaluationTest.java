package org.tasksyncronizer.core.mapping;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.tasksyncronizer.core.mapping.MappingTestSides.NO_REGISTRIES;
import static org.tasksyncronizer.core.mapping.MappingTestSides.json;
import static org.tasksyncronizer.core.mapping.MappingTestSides.reading;
import static org.tasksyncronizer.core.mapping.MappingTestSides.side;
import static org.tasksyncronizer.core.mapping.MappingTestSides.writing;

/**
 * One value's path through a mapping, per {@code kind} (D100), using the worked
 * values of {@code docs/sync-platform-mapping-examples.md} §1–§7 as fixtures.
 *
 * <p>Read and write are asserted separately because they are separate sections
 * (MAP-18): what a field produces for the canon and what it produces for an
 * external system are two questions, and several kinds answer only one of them.
 */
class FieldEvaluationTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final JsonNode NO_OTHER_FIELDS = MAPPER.createObjectNode();

    @Test
    void scalarPassesTheValueThrough() {
        SideMapping mapping = side("""
                {"canonFields": {"title": {"kind": "scalar"}},
                 "read": {"title": [{"nativeField": "summary", "expression": "fields.summary"}]}}
                """);

        MappingOutcome outcome = FieldEvaluation.read(
                reading(mapping, "title", json("""
                     {"fields": {"summary": "Fix date parser bug on import"}}
                     """), NO_REGISTRIES),
                json("""
                     {"fields": {"summary": "Fix date parser bug on import"}}
                     """), NO_REGISTRIES);

        assertThat(outcome).isInstanceOf(MappingOutcome.Resolved.class);
        assertThat(((MappingOutcome.Resolved) outcome).value().asText())
                .isEqualTo("Fix date parser bug on import");
    }

    @Test
    void aFieldTheSystemNoLongerReturnsIsAbsentRatherThanNull() {
        SideMapping mapping = side("""
                {"canonFields": {"story_points": {"kind": "scalar"}},
                 "read": {"story_points": [{"nativeField": "story_points",
                                            "expression": "fields.story_points"}]}}
                """);
        JsonNode record = json("""
                {"fields": {}}
                """);

        assertThat(FieldEvaluation.read(reading(mapping, "story_points", record, NO_REGISTRIES),
                record, NO_REGISTRIES))
                .as("a vanished field drops out of the canon for this cycle (D10); a null would be"
                        + " indistinguishable from the system explicitly clearing the value")
                .isInstanceOf(MappingOutcome.Absent.class);
    }

    @Test
    void enumTranslatesThroughItsSidesTable() {
        SideMapping mapping = side("""
                {"canonFields": {"status": {"kind": "enum",
                                  "onUnmapped": {"policy": "incident", "code": "VALUE_NOT_MAPPED"}}},
                 "read": {"status": [{"nativeField": "status_code",
                                      "expression": "$mapEnum(fields.status_code)"}]},
                 "write": {"status": [{"nativeField": "status_code",
                                       "expression": "$mapEnum($)"}]}}
                """);
        ResolutionContext ownTracker = context(EnumMappings.inline(Map.of(
                "status", Map.of("10", "backlog", "20", "in_progress", "40", "done"))));
        ResolutionContext otherSide = context(EnumMappings.inline(Map.of(
                "status", Map.of("backlog", "backlog", "doing", "in_progress", "done", "done"))));
        JsonNode record = json("""
                {"fields": {"status_code": 20}}
                """);

        MappingOutcome read = FieldEvaluation.read(
                reading(mapping, "status", record, ownTracker), record, ownTracker);
        MappingOutcome write = FieldEvaluation.write(
                writing(mapping, "status", NO_OTHER_FIELDS, otherSide),
                MAPPER.getNodeFactory().textNode("done"), NO_OTHER_FIELDS, otherSide);

        assertThat(((MappingOutcome.Resolved) read).value().asText()).isEqualTo("in_progress");
        assertThat(((MappingOutcome.Resolved) write).value().asText())
                .as("the other side's table produces that system's own spelling (§2)")
                .isEqualTo("done");
    }

    @Test
    void everyCallInsideAMapResolvesAgainstTheFieldBeingEvaluated() {
        // The pilot's `label`, transcribed: one canonical field, one expression,
        // and one $mapEnum() call per tag of the record. The address is a slot
        // filled before the field is evaluated (MAP-3), so this is the case
        // that would break if the slot were filled per call instead.
        SideMapping mapping = side("""
                {"canonFields": {"label": {"kind": "enum",
                                  "onUnmapped": {"policy": "incident", "code": "VALUE_NOT_MAPPED"}}},
                 "read": {"label": [{"nativeField": "Tags",
                                     "expression": "[$map($split(Tags, ';'), function($t) { $mapEnum($trim($t)) })]"}]}}
                """);
        ResolutionContext labels = context(EnumMappings.inline(Map.of(
                "label", Map.of("Release", "LBL-RELEASE", "Milestone", "LBL-MILESTONE"))));
        JsonNode record = json("""
                {"Tags": "Release; Milestone"}
                """);

        MappingOutcome outcome = FieldEvaluation.read(
                reading(mapping, "label", record, labels), record, labels);

        assertThat(((MappingOutcome.Resolved) outcome).value())
                .as("a field whose expression calls $mapEnum() several times resolves every call"
                        + " against its own correspondences, not against whatever was evaluated"
                        + " between them")
                .extracting(JsonNode::asText)
                .containsExactly("LBL-RELEASE", "LBL-MILESTONE");
    }

    @Test
    void anUnmappedEnumValueRaisesTheConfiguredIncident() {
        SideMapping mapping = side("""
                {"canonFields": {"status": {"kind": "enum",
                                  "onUnmapped": {"policy": "incident", "code": "VALUE_NOT_MAPPED"}}},
                 "read": {"status": [{"nativeField": "status_code",
                                      "expression": "$mapEnum(fields.status_code)"}]}}
                """);
        ResolutionContext tables = context(EnumMappings.inline(Map.of("status", Map.of("10", "backlog"))));
        JsonNode record = json("""
                {"fields": {"status_code": "blocked"}}
                """);

        assertThat(FieldEvaluation.read(reading(mapping, "status", record, tables), record, tables))
                .as("a new status on the external side is the analyst's to map; the entity waits"
                        + " rather than syncing a guess (D70, §8.2)")
                .isInstanceOfSatisfying(MappingOutcome.Incident.class, incident -> {
                    assertThat(incident.code()).isEqualTo("VALUE_NOT_MAPPED");
                    assertThat(incident.detail()).contains("blocked");
                });
    }

    @Test
    void userResolutionGoesThroughTheRegistry() {
        SideMapping mapping = side("""
                {"canonFields": {"assignee": {"kind": "user",
                                  "onUnmapped": {"policy": "incident", "code": "USER_NOT_MAPPED"}}},
                 "read": {"assignee": [{"nativeField": "assigneeEmail",
                                        "expression": "$resolveUser(fields.assigneeEmail, 'email')"}]}}
                """);
        ResolutionContext withUser = ResolutionContext.of(EnumMappings.empty(),
                MappingTestUsers.recording("email", "John.Doe@Example.com", "user-7"),
                CrossFlowValueSource.noSubscriptions());
        JsonNode record = json("""
                {"fields": {"assigneeEmail": "John.Doe@Example.com"}}
                """);

        MappingOutcome outcome = FieldEvaluation.read(
                reading(mapping, "assignee", record, withUser), record, withUser);

        assertThat(((MappingOutcome.Resolved) outcome).value().asText()).isEqualTo("user-7");
    }

    @Test
    void anUnmappedUserFiresTheFieldsPolicyRatherThanThrowing() {
        SideMapping incidentPolicy = side("""
                {"canonFields": {"assignee": {"kind": "user",
                                  "onUnmapped": {"policy": "incident", "code": "USER_NOT_MAPPED"}}},
                 "read": {"assignee": [{"nativeField": "assigneeEmail",
                                        "expression": "$resolveUser(fields.assigneeEmail, 'email')"}]}}
                """);
        SideMapping defaultPolicy = side("""
                {"canonFields": {"assignee": {"kind": "user",
                                  "onUnmapped": {"policy": "defaultValue", "value": "unassigned"}}},
                 "read": {"assignee": [{"nativeField": "assigneeLogin",
                                        "expression": "$resolveUser(fields.assigneeLogin, 'login')"}]}}
                """);
        JsonNode record = json("""
                {"fields": {"assigneeEmail": "ex@example.com", "assigneeLogin": "ex"}}
                """);

        assertThat(FieldEvaluation.read(
                reading(incidentPolicy, "assignee", record, NO_REGISTRIES), record, NO_REGISTRIES))
                .as("with an empty identity registry every user is unmapped, and that is exactly"
                        + " when the field's policy is supposed to fire (D26)")
                .isInstanceOfSatisfying(MappingOutcome.Incident.class,
                        incident -> assertThat(incident.code()).isEqualTo("USER_NOT_MAPPED"));
        assertThat(FieldEvaluation.read(
                reading(defaultPolicy, "assignee", record, NO_REGISTRIES), record, NO_REGISTRIES))
                .as("the same non-resolution, a different declared answer — quieter by the analyst's"
                        + " choice, not by the engine's (§8.3)")
                .isInstanceOfSatisfying(MappingOutcome.Resolved.class,
                        resolved -> assertThat(resolved.value().asText()).isEqualTo("unassigned"));
    }

    @Test
    void anEntryMayOverrideTheDeclarationsUnmappedPolicyForItsOwnDirection() {
        SideMapping mapping = side("""
                {"canonFields": {"assignee": {"kind": "user",
                                  "onUnmapped": {"policy": "incident", "code": "USER_NOT_MAPPED"}}},
                 "read": {"assignee": [{"nativeField": "assigneeEmail",
                                        "expression": "$resolveUser(fields.assigneeEmail, 'email')"}]},
                 "write": {"assignee": [{"nativeField": "assigneeEmail",
                                         "expression": "$resolveUser($, 'email', true)",
                                         "onUnmapped": {"policy": "defaultValue", "value": "nobody"}}]}}
                """);
        JsonNode record = json("""
                {"fields": {"assigneeEmail": "ex@example.com"}}
                """);

        assertThat(FieldEvaluation.read(
                reading(mapping, "assignee", record, NO_REGISTRIES), record, NO_REGISTRIES))
                .as("MAP-3.6: reading, a substituted default becomes a canonical value and reaches"
                        + " both systems, so this direction keeps the declared incident")
                .isInstanceOf(MappingOutcome.Incident.class);
        assertThat(FieldEvaluation.write(
                writing(mapping, "assignee", NO_OTHER_FIELDS, NO_REGISTRIES),
                MAPPER.getNodeFactory().textNode("user-7"), NO_OTHER_FIELDS, NO_REGISTRIES))
                .as("writing, it goes no further than the system being written to, so the entry's"
                        + " own quieter answer is a defensible different decision")
                .isInstanceOfSatisfying(MappingOutcome.Resolved.class,
                        resolved -> assertThat(resolved.value().asText()).isEqualTo("nobody"));
    }

    @Test
    void singleValuedLinkResolvesToOneValue() {
        SideMapping mapping = side("""
                {"canonFields": {"parent": {"kind": "link", "cardinality": "one"}},
                 "read": {"parent": [{"nativeField": "links", "expression": "links.parentId"}]}}
                """);
        JsonNode record = json("""
                {"links": {"parentId": "EXT-100"}}
                """);

        MappingOutcome outcome = FieldEvaluation.read(
                reading(mapping, "parent", record, NO_REGISTRIES), record, NO_REGISTRIES);

        JsonNode value = ((MappingOutcome.Resolved) outcome).value();
        assertThat(value.isArray()).isFalse();
        assertThat(value.asText()).isEqualTo("EXT-100");
    }

    @Test
    void multiValuedLinkResolvesToACollectionEvenWithOneElement() {
        SideMapping mapping = side("""
                {"canonFields": {"related_tasks": {"kind": "link", "cardinality": "many",
                                  "mergeStrategy": "elementwise"}},
                 "read": {"related_tasks": [{"nativeField": "links", "expression": "links.related.id"}]}}
                """);
        JsonNode one = json("""
                {"links": {"related": [{"id": "OWN-50"}]}}
                """);
        JsonNode several = json("""
                {"links": {"related": [{"id": "OWN-50"}, {"id": "OWN-51"}]}}
                """);

        assertThat(((MappingOutcome.Resolved) FieldEvaluation.read(
                reading(mapping, "related_tasks", one, NO_REGISTRIES), one, NO_REGISTRIES)).value().isArray())
                .as("a set of one is still a set — the elementwise merge (D107) would otherwise see a scalar"
                        + " whenever a task happened to have a single link")
                .isTrue();
        assertThat(((MappingOutcome.Resolved) FieldEvaluation.read(
                reading(mapping, "related_tasks", several, NO_REGISTRIES), several, NO_REGISTRIES)).value())
                .hasSize(2);
    }

    @Test
    void attachmentRefCarriesReferenceMetadataOnly() {
        SideMapping mapping = side("""
                {"canonFields": {"attachments": {"kind": "attachmentRef"}},
                 "read": {"attachments": [{"nativeField": "attachments",
                    "expression": "attachments.{'externalId': id, 'filename': name, 'contentType': mime}"}]}}
                """);
        JsonNode record = json("""
                {"attachments": [{"id": "att-9", "name": "log.txt", "mime": "text/plain"}]}
                """);

        MappingOutcome outcome = FieldEvaluation.read(
                reading(mapping, "attachments", record, NO_REGISTRIES), record, NO_REGISTRIES);

        JsonNode references = ((MappingOutcome.Resolved) outcome).value();
        assertThat(references.findValue("externalId").asText())
                .as("the bytes travel through the attachment channel and are deduplicated by their"
                        + " own hash (D16, D17) — the canonical field carries the reference")
                .isEqualTo("att-9");
        assertThat(references.findValue("filename").asText()).isEqualTo("log.txt");
    }

    @Test
    void anAttachmentMappingThatEmbedsContentIsRefused() {
        SideMapping mapping = side("""
                {"canonFields": {"attachments": {"kind": "attachmentRef"}},
                 "read": {"attachments": [{"nativeField": "attachments",
                    "expression": "attachments.{'externalId': id, 'payload': body}"}]}}
                """);
        JsonNode record = json("""
                {"attachments": [{"id": "att-9", "body": {"bytes": "…"}}]}
                """);

        assertThat(FieldEvaluation.read(
                reading(mapping, "attachments", record, NO_REGISTRIES), record, NO_REGISTRIES))
                .as("an attachment reference is flat metadata; a nested structure is content"
                        + " travelling on the wrong channel")
                .isInstanceOf(MappingOutcome.Incident.class);
    }

    @Test
    void crossFlowLookupReadsTheSourceFlowsSnapshot() {
        ResolutionContext withSource = ResolutionContext.of(EnumMappings.empty(), UserIdentityResolver.empty(),
                (sourceFlow, sourceSelection, sourcePath, joinValue) -> {
                    assertThat(sourceFlow).isEqualTo("crm_sync");
                    assertThat(sourceSelection).isEqualTo("customer");
                    assertThat(sourcePath).isEqualTo("fields.tier");
                    assertThat(joinValue.asText()).isEqualTo("CUST-1");
                    return Optional.of(MAPPER.getNodeFactory().textNode("gold"));
                });
        JsonNode record = json("""
                {"links": {"customer": "CUST-1"}}
                """);

        MappingOutcome outcome = FieldEvaluation.read(
                reading(lookupSide(), "customer_tier", record, withSource), record, withSource);

        assertThat(((MappingOutcome.Resolved) outcome).value().asText()).isEqualTo("gold");
    }

    @Test
    void aLookupsJoinIsEvaluatedAgainstNoAddressAtAll() {
        // The side declares an enum field before the lookup, so the enum field's
        // address is what the context holds when the lookup is reached. If the
        // join borrowed it, "40" would resolve to "done" through a field the
        // join has nothing to do with — silently, and differently depending on
        // which fields the record happened to carry.
        SideMapping mapping = side("""
                {"enumMap": {"status": {"40": "done"}},
                 "canonFields": {
                   "status": {"kind": "enum",
                              "onUnmapped": {"policy": "incident", "code": "VALUE_NOT_MAPPED"}},
                   "customer_tier": {"kind": "crossFlowLookup",
                              "sourceFlow": "crm_sync", "sourceSelection": "customer",
                              "sourcePath": "fields.tier", "joinBy": "$mapEnum(status_code)",
                              "onSourceMissing": {"policy": "defer"}}},
                 "read": {"status": [{"nativeField": "status_code",
                                      "expression": "$mapEnum(status_code)"}]}}
                """);
        JsonNode record = json("""
                {"status_code": "40"}
                """);
        ResolutionContext context = ResolutionContext.of(
                EnumMappings.inline(Map.of("status", Map.of("40", "done"))),
                UserIdentityResolver.empty(), CrossFlowValueSource.noSubscriptions());

        MappedField lookup = reading(mapping, "customer_tier", record, context);
        assertThat(FieldEvaluation.read(reading(mapping, "status", record, context), record, context))
                .as("the enum field resolves and leaves its address in the context")
                .isInstanceOf(MappingOutcome.Resolved.class);

        assertThatThrownBy(() -> FieldEvaluation.read(lookup, record, context))
                .as("a join produces the key the value is looked up by, not a value of this field,"
                        + " so there is no address for $mapEnum() — raised rather than resolved"
                        + " through whichever field came last (MAP-3, MAP-3.11)")
                .isInstanceOf(MappingExpressionException.class)
                .hasMessageContaining("joinBy");
    }

    @Test
    void crossFlowLookupDefersWhileItsSourceIsNotReady() {
        JsonNode record = json("""
                {"links": {"customer": "CUST-1"}}
                """);

        assertThat(FieldEvaluation.read(
                reading(lookupSide(), "customer_tier", record, NO_REGISTRIES), record, NO_REGISTRIES))
                .as("the source pair does not exist yet, so the operation waits on the dependency"
                        + " rather than failing or writing a null (D93, §8.6)")
                .isInstanceOfSatisfying(MappingOutcome.Deferred.class,
                        deferred -> assertThat(deferred.reason()).contains("crm_sync"));
    }

    @Test
    void aFieldTheSystemClearedIsAValueRatherThanAnAbsence() {
        SideMapping mapping = side("""
                {"canonFields": {"title": {"kind": "scalar"}},
                 "read": {"title": [{"nativeField": "summary", "expression": "fields.summary"}]}}
                """);
        JsonNode clearedRecord = json("""
                {"fields": {"summary": null}}
                """);
        JsonNode vanishedRecord = json("""
                {"fields": {}}
                """);

        assertThat(FieldEvaluation.read(
                reading(mapping, "title", clearedRecord, NO_REGISTRIES), clearedRecord, NO_REGISTRIES))
                .as("someone emptied the field in the external system; collapsing that into an"
                        + " absence would leave the old value in the canon and in the other system"
                        + " for good, because a vanished field is deliberately not propagated (D10)")
                .isInstanceOfSatisfying(MappingOutcome.Resolved.class,
                        resolved -> assertThat(resolved.value().isNull()).isTrue());
        assertThat(FieldEvaluation.read(
                reading(mapping, "title", vanishedRecord, NO_REGISTRIES), vanishedRecord, NO_REGISTRIES))
                .as("the same two cases the other way round: nothing was cleared, the field is"
                        + " simply not in this record (D10)")
                .isInstanceOf(MappingOutcome.Absent.class);
    }

    @Test
    void aClearedEnumFieldPropagatesTheClearingRatherThanReportingItUnmapped() {
        SideMapping mapping = side("""
                {"canonFields": {"status": {"kind": "enum",
                                  "onUnmapped": {"policy": "incident", "code": "VALUE_NOT_MAPPED"}}},
                 "read": {"status": [{"nativeField": "status_code",
                                      "expression": "$mapEnum(fields.status_code)"}]}}
                """);
        ResolutionContext tables = context(EnumMappings.inline(Map.of("status", Map.of("20", "in_progress"))));
        JsonNode record = json("""
                {"fields": {"status_code": null}}
                """);

        assertThat(FieldEvaluation.read(reading(mapping, "status", record, tables), record, tables))
                .as("an emptied status is a value to translate onward, not a value nobody mapped —"
                        + " no table entry could ever cover it, so an incident would never clear")
                .isInstanceOfSatisfying(MappingOutcome.Resolved.class,
                        resolved -> assertThat(resolved.value().isNull()).isTrue());
    }

    @Test
    void aUserFieldWritesThroughTheRegistryInTheOtherDirection() {
        SideMapping mapping = side("""
                {"canonFields": {"assignee": {"kind": "user",
                                  "onUnmapped": {"policy": "incident", "code": "USER_NOT_MAPPED"}}},
                 "read": {"assignee": [{"nativeField": "assigneeEmail",
                                        "expression": "$resolveUser(fields.assigneeEmail, 'email')"}]},
                 "write": {"assignee": [{"nativeField": "assigneeEmail",
                                         "expression": "$resolveUser($, 'email', true)"}]}}
                """);
        ResolutionContext withUser = ResolutionContext.of(EnumMappings.empty(),
                MappingTestUsers.recording("email", "john.doe@example.com", "user-7"),
                CrossFlowValueSource.noSubscriptions());

        MappingOutcome outcome = FieldEvaluation.write(
                writing(mapping, "assignee", NO_OTHER_FIELDS, withUser),
                MAPPER.getNodeFactory().textNode("user-7"), NO_OTHER_FIELDS, withUser);

        assertThat(outcome)
                .as("the write channel starts from the canonical identity, so it needs the registry"
                        + " read backwards; asking it to match an internal id as a native one would"
                        + " report every outgoing user as unmapped (D26, MAP-18)")
                .isInstanceOfSatisfying(MappingOutcome.Resolved.class,
                        resolved -> assertThat(resolved.value().asText()).isEqualTo("john.doe@example.com"));
    }

    @Test
    void aUserWithNoRecordedIdentifierFiresTheFieldsPolicyOnWriteToo() {
        SideMapping mapping = side("""
                {"canonFields": {"assignee": {"kind": "user",
                                  "onUnmapped": {"policy": "incident", "code": "USER_NOT_MAPPED"}}},
                 "read": {"assignee": [{"nativeField": "assigneeEmail",
                                        "expression": "$resolveUser(fields.assigneeEmail, 'email')"}]},
                 "write": {"assignee": [{"nativeField": "assigneeEmail",
                                         "expression": "$resolveUser($, 'email', true)"}]}}
                """);

        assertThat(FieldEvaluation.write(
                writing(mapping, "assignee", NO_OTHER_FIELDS, NO_REGISTRIES),
                MAPPER.getNodeFactory().textNode("user-7"), NO_OTHER_FIELDS, NO_REGISTRIES))
                .isInstanceOfSatisfying(MappingOutcome.Incident.class,
                        incident -> assertThat(incident.code()).isEqualTo("USER_NOT_MAPPED"));
    }

    @Test
    void aLookupFieldWithNothingToJoinOnFindsNoValueRatherThanWaitingForever() {
        JsonNode record = json("""
                {"links": {}}
                """);

        assertThat(FieldEvaluation.read(
                reading(lookupSide(), "customer_tier", record, NO_REGISTRIES), record, NO_REGISTRIES))
                .as("this entity references no customer at all, so there is no source pair on its"
                        + " way; deferring would wait on a dependency that does not exist (D93)")
                .isInstanceOf(MappingOutcome.Absent.class);
    }

    // ------------------------------------------------------ MAP-18.6 / MAP-8.4

    @Test
    void aFieldMappedByNameIsReadStraightOutOfTheRecord() {
        SideMapping mapping = side("""
                {"canonFields": {"due_date": {"kind": "scalar"}},
                 "read": {"due_date": "Microsoft.VSTS.Scheduling.FinishDate"}}
                """);
        JsonNode record = json("""
                {"Microsoft.VSTS.Scheduling.FinishDate": "2026-09-01"}
                """);

        assertThat(FieldEvaluation.read(
                reading(mapping, "due_date", record, NO_REGISTRIES), record, NO_REGISTRIES))
                .as("MAP-18.6: the dots are part of the name; compiled as JSONata this would be a"
                        + " path into an object and would evaluate to nothing at all")
                .isInstanceOfSatisfying(MappingOutcome.Resolved.class,
                        resolved -> assertThat(resolved.value().asText()).isEqualTo("2026-09-01"));
    }

    @Test
    void aFieldMappedByNameIsWrittenAsTheCanonicalValueItself() {
        SideMapping mapping = side("""
                {"canonFields": {"due_date": {"kind": "scalar"}},
                 "read": {"due_date": "DueDate"},
                 "write": {"due_date": "DueDate"}}
                """);

        MappedField field = writing(mapping, "due_date", NO_OTHER_FIELDS, NO_REGISTRIES);

        assertThat(field.nativeField()).isEqualTo("DueDate");
        assertThat(FieldEvaluation.write(field,
                MAPPER.getNodeFactory().textNode("2026-09-01"), NO_OTHER_FIELDS, NO_REGISTRIES))
                .as("writing, direct access means the value itself: the native name is the address"
                        + " and the canonical value is the payload, with nothing to dig into")
                .isInstanceOfSatisfying(MappingOutcome.Resolved.class,
                        resolved -> assertThat(resolved.value().asText()).isEqualTo("2026-09-01"));
    }

    @Test
    void aWriteExpressionCanReachAnotherFieldOfTheCanonicalRecord() {
        SideMapping mapping = side("""
                {"canonFields": {"title": {"kind": "scalar"}},
                 "read": {"title": "summary"},
                 "write": {"title": [{"nativeField": "summary",
                                      "expression": "$record.key & ': ' & $"}]}}
                """);
        JsonNode canonRecord = json("""
                {"key": "OPS-7", "title": "Fix the parser"}
                """);

        assertThat(FieldEvaluation.write(
                writing(mapping, "title", canonRecord, NO_REGISTRIES),
                MAPPER.getNodeFactory().textNode("Fix the parser"), canonRecord, NO_REGISTRIES))
                .as("MAP-8.4: the whole canonical record is reachable as $record, while $ stays the"
                        + " field's own value — so every write expression written before this"
                        + " existed keeps meaning what it meant")
                .isInstanceOfSatisfying(MappingOutcome.Resolved.class,
                        resolved -> assertThat(resolved.value().asText()).isEqualTo("OPS-7: Fix the parser"));
    }

    @Test
    void oneContextEvaluatingTwoRecordsKeepsThemApart() {
        SideMapping mapping = side("""
                {"canonFields": {"title": {"kind": "scalar"}, "status": {"kind": "scalar"}},
                 "read": {"title": [{"nativeField": "summary", "expression": "fields.summary"}],
                          "status": [{"nativeField": "status", "expression": "fields.status"}]}}
                """);
        JsonNode first = json("""
                {"fields": {"summary": "first", "status": "open"}}
                """);
        JsonNode second = json("""
                {"fields": {"summary": "second", "status": "closed"}}
                """);

        assertThat(readValue(mapping, "title", first)).isEqualTo("first");
        assertThat(readValue(mapping, "status", first)).isEqualTo("open");
        assertThat(readValue(mapping, "title", second)).isEqualTo("second");
        assertThat(readValue(mapping, "status", second))
                .as("a context serves every field of every record in a cycle; whatever it reuses"
                        + " between them must never let one record answer for another")
                .isEqualTo("closed");
        assertThat(readValue(mapping, "title", first))
                .as("and going back to an earlier record is the same question again")
                .isEqualTo("first");
    }

    private static String readValue(SideMapping mapping, String canonField, JsonNode record) {
        MappingOutcome outcome = FieldEvaluation.read(
                reading(mapping, canonField, record, NO_REGISTRIES), record, NO_REGISTRIES);
        return ((MappingOutcome.Resolved) outcome).value().asText();
    }

    private static SideMapping lookupSide() {
        return side("""
                {"canonFields": {"customer_tier": {"kind": "crossFlowLookup",
                                  "sourceFlow": "crm_sync", "sourceSelection": "customer",
                                  "sourcePath": "fields.tier", "joinBy": "links.customer",
                                  "recalcInterval": "PT15M", "onSourceMissing": {"policy": "defer"}}},
                 "write": {"customer_tier": [{"nativeField": "tier", "expression": "$"}]}}
                """);
    }

    private static ResolutionContext context(EnumMappings tables) {
        return ResolutionContext.of(tables, UserIdentityResolver.empty(), CrossFlowValueSource.noSubscriptions());
    }
}
