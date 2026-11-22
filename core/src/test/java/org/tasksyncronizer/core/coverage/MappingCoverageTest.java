package org.tasksyncronizer.core.coverage;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.CredentialRefusedException;
import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.connector.InMemoryConnector;
import org.tasksyncronizer.core.connector.TransientConnectorException;
import org.tasksyncronizer.core.flowconfig.AbstractFlowConfigPostgresTest;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.initialload.Connectors;
import org.tasksyncronizer.core.mapping.CrossFlowValueSource;
import org.tasksyncronizer.core.orchestration.FlowRepository;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What one page of a coverage enumeration accumulates, and what it refuses to
 * conclude (COV-2, COV-4, COV-6, COV-7, COV-9, COV-12).
 *
 * <p>The pass is an operator's action over a <b>stopped</b> flow: a job kind is
 * scheduled only for an active one (FA-1), and coverage is asked for above all
 * before a flow is ever started.
 */
class MappingCoverageTest extends AbstractFlowConfigPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String TASK = "task";
    private static final Instant NOON = Instant.parse("2026-09-15T12:00:00Z");

    private final FlowConfigRepository configs = new FlowConfigRepository();
    private final CoveragePassRepository passes = new CoveragePassRepository();

    @Test
    @DisplayName("COV-5: a page accumulates every native value it met, with a count and an example")
    void aPageAccumulatesEveryNativeValueItMet() {
        UUID flowId = flowReading(List.of(
                record("EXT-1", "frozen", "ivan@example.com"),
                record("EXT-2", "frozen", "olga@example.com"),
                record("EXT-3", "open", "ivan@example.com")));
        MappingCoverage coverage = coverage(flowId);
        CoverageUnit unit = unitOf(flowId);

        assertThat(coverage.start(unit)).isInstanceOf(CoverageOutcome.Paged.class);
        CoverageOutcome outcome = coverage.page(unit);

        assertThat(outcome).isInstanceOf(CoverageOutcome.Paged.class);
        CoveragePass pass = ((CoverageOutcome.Paged) outcome).pass();
        assertThat(pass.recordsEnumerated()).isEqualTo(3);
        assertThat(pass.enumerationComplete()).isTrue();

        List<CoverageRow> rows = passes.accumulated(dsl(), pass.id(), Integer.MAX_VALUE);
        assertThat(valueRows(rows, CoverageForm.ENUM_VALUE, "status"))
                .as("what is accumulated is the value, not a verdict about it (COV-5)")
                .containsEntry("frozen", 2L)
                .containsEntry("open", 1L);
        assertThat(valueRows(rows, CoverageForm.USER_IDENTIFIER, "assignee"))
                .containsEntry("ivan@example.com", 2L)
                .containsEntry("olga@example.com", 1L);
        assertThat(exampleOf(rows, CoverageForm.ENUM_VALUE, "status", "frozen"))
                .as("one record is named per row, so the next question — show me such a"
                        + " record — has an answer (COV-8)")
                .isEqualTo("EXT-1");
    }

    @Test
    @DisplayName("COV-6.1: a value met only in suppressed records is no coverage gap at all")
    void aValueMetOnlyInSuppressedRecordsIsNoGap() {
        UUID flowId = flowReading(List.of(
                record("EXT-1", "frozen", "ivan@example.com"),
                record("EXT-2", "open", "olga@example.com")),
                """
                , "skipRules": [{"condition": "state = 'frozen'"}]""");
        MappingCoverage coverage = coverage(flowId);
        CoverageUnit unit = unitOf(flowId);
        coverage.start(unit);

        CoveragePass pass = ((CoverageOutcome.Paged) coverage.page(unit)).pass();

        assertThat(pass.recordsEnumerated()).isEqualTo(2);
        assertThat(pass.recordsSkipped())
                .as("a suppressed record is counted and nothing of it is accumulated (COV-6)")
                .isEqualTo(1);
        List<CoverageRow> rows = passes.accumulated(dsl(), pass.id(), Integer.MAX_VALUE);
        assertThat(valueRows(rows, CoverageForm.ENUM_VALUE, "status"))
                .doesNotContainKey("frozen")
                .containsEntry("open", 1L);
    }

    @Test
    @DisplayName("COV-7: a field the records do not carry is counted, not silently absent")
    void aFieldTheRecordsDoNotCarryIsCounted() {
        UUID flowId = flowReading(List.of(
                withoutOwner("EXT-1", "open"), withoutOwner("EXT-2", "open"),
                record("EXT-3", "open", "ivan@example.com")));
        MappingCoverage coverage = coverage(flowId);
        CoverageUnit unit = unitOf(flowId);
        coverage.start(unit);

        CoveragePass pass = ((CoverageOutcome.Paged) coverage.page(unit)).pass();

        assertThat(passes.accumulated(dsl(), pass.id(), Integer.MAX_VALUE).stream()
                .filter(row -> row.form() == CoverageForm.FIELD_ABSENT)
                .filter(row -> row.canonField().equals("assignee"))
                .findFirst().orElseThrow().records())
                .as("a field empty on almost the whole selection almost always means a"
                        + " declared read of the wrong native field, and nothing else catches it")
                .isEqualTo(2);
    }

    @Test
    @DisplayName("COV-9: a skip rule's hits are counted, and a conditional entry that never fires is a row")
    void documentSitesAreCountedIncludingTheOnesThatNeverFire() {
        UUID flowId = flowReading(List.of(
                record("EXT-1", "frozen", "ivan@example.com"),
                record("EXT-2", "frozen", "olga@example.com"),
                record("EXT-3", "open", "ivan@example.com")),
                """
                , "skipRules": [{"condition": "state = 'frozen'"}]""");
        MappingCoverage coverage = coverage(flowId);
        CoverageUnit unit = unitOf(flowId);
        coverage.start(unit);

        CoveragePass pass = ((CoverageOutcome.Paged) coverage.page(unit)).pass();

        Map<String, Long> sites = passes.accumulated(dsl(), pass.id(), Integer.MAX_VALUE).stream()
                .filter(row -> row.form() == CoverageForm.DOCUMENT_SITE)
                .collect(java.util.stream.Collectors.toMap(
                        CoverageRow::pointer, CoverageRow::records, Long::sum));
        assertThat(sites).containsEntry("/selections/task/skipRules/0", 2L);
        assertThat(sites)
                .as("a conditional entry that fired on nothing is a fact about the document"
                        + " that is visible from nowhere else (COV-9.1)")
                .containsEntry("/selections/task/mappings/B/read/status/0", 0L);
    }

    @Test
    @DisplayName("COV-12.1: a refusal is a property of the page — the cursor stays and nothing completes")
    void aRefusalLeavesTheCursorWhereItWas() {
        UUID flowId = flowReading(List.of(
                record("EXT-1", "open", "ivan@example.com"),
                record("EXT-2", "open", "olga@example.com")));
        InMemoryConnector jira = connectorOf(flowId);
        MappingCoverage coverage = coverage(flowId, jira);
        CoverageUnit unit = unitOf(flowId);
        coverage.start(unit);
        jira.refuseListings(new CredentialRefusedException("the project refused this credential"));

        CoverageOutcome outcome = coverage.page(unit);

        assertThat(outcome).isInstanceOf(CoverageOutcome.AccessDenied.class);
        CoveragePass pass = passes.find(dsl(), unit).orElseThrow();
        assertThat(pass.enumerationComplete())
                .as("read as an exhausted listing, a refusal would answer 'everything is"
                        + " covered' exactly where a credential was revoked mid-way (CONN-21)")
                .isFalse();
        assertThat(pass.nextCursor()).isEmpty();
        assertThat(pass.recordsEnumerated()).isZero();
    }

    @Test
    @DisplayName("COV-12: a system that did not answer is told apart from one that refused")
    void aSystemThatDidNotAnswerIsToldApartFromOneThatRefused() {
        UUID flowId = flowReading(List.of(record("EXT-1", "open", "ivan@example.com")));
        InMemoryConnector jira = connectorOf(flowId);
        MappingCoverage coverage = coverage(flowId, jira);
        CoverageUnit unit = unitOf(flowId);
        coverage.start(unit);
        jira.refuseListings(new TransientConnectorException("the project did not answer in time"));

        assertThat(coverage.page(unit)).isInstanceOf(CoverageOutcome.SystemUnavailable.class);
    }

    @Test
    @DisplayName("COV-3.1/COV-18.1: an enumeration does not begin for a flow that is running")
    void anEnumerationDoesNotBeginForARunningFlow() {
        UUID flowId = flowReading(List.of(record("EXT-1", "open", "ivan@example.com")));
        MappingCoverage coverage = coverage(flowId, connectorOf(flowId), Set.of(flowId));

        CoverageOutcome outcome = coverage.start(unitOf(flowId));

        assertThat(outcome).isInstanceOf(CoverageOutcome.FlowIsActive.class);
        assertThat(passes.find(dsl(), unitOf(flowId)))
                .as("a refused start leaves no pass behind")
                .isEmpty();
    }

    @Test
    @DisplayName("COV-11: an enumeration writes nothing but its own accumulation")
    void anEnumerationWritesNothingButItsOwnAccumulation() {
        UUID flowId = flowReading(List.of(record("EXT-1", "frozen", "nobody@example.com")));
        MappingCoverage coverage = coverage(flowId);
        CoverageUnit unit = unitOf(flowId);
        coverage.start(unit);

        coverage.page(unit);

        assertThat(dsl().fetchCount(org.tasksyncronizer.core.jooq.tables.EntityPair.ENTITY_PAIR,
                org.tasksyncronizer.core.jooq.tables.EntityPair.ENTITY_PAIR.FLOW_ID.eq(flowId)))
                .as("a value nobody mapped is a fact about a value, not an incident about a"
                        + " record, and no pair is created to hold one (COV-11)")
                .isZero();
        assertThat(dsl().fetchCount(org.tasksyncronizer.core.jooq.tables.SyncIncident.SYNC_INCIDENT,
                org.tasksyncronizer.core.jooq.tables.SyncIncident.SYNC_INCIDENT.FLOW_ID.eq(flowId)))
                .isZero();
    }

    @Test
    @DisplayName("COV-14.2: starting again on the same unit replaces the previous result")
    void startingAgainReplacesThePreviousResult() {
        UUID flowId = flowReading(List.of(record("EXT-1", "frozen", "ivan@example.com")));
        MappingCoverage coverage = coverage(flowId);
        CoverageUnit unit = unitOf(flowId);
        coverage.start(unit);
        CoveragePass first = ((CoverageOutcome.Paged) coverage.page(unit)).pass();

        CoveragePass second = ((CoverageOutcome.Paged) coverage.start(unit)).pass();

        assertThat(second.id()).isNotEqualTo(first.id());
        assertThat(passes.accumulated(dsl(), first.id(), Integer.MAX_VALUE)).isEmpty();
        assertThat(passes.passesOf(dsl(), flowId))
                .as("one result per unit, never two (COV-14.2)")
                .hasSize(1);
    }

    @Test
    @DisplayName("COV-13.2: a cancelled enumeration releases the document and its accumulation")
    void aCancelledEnumerationReleasesEverything() {
        UUID flowId = flowReading(List.of(record("EXT-1", "frozen", "ivan@example.com")));
        MappingCoverage coverage = coverage(flowId);
        CoverageUnit unit = unitOf(flowId);
        coverage.start(unit);

        assertThat(coverage.cancel(unit)).isInstanceOf(CoverageOutcome.Cancelled.class);

        assertThat(passes.find(dsl(), unit)).isEmpty();
        assertThat(passes.runningPassesOf(dsl(), flowId)).isEmpty();
    }

    @Test
    @DisplayName("COV-19: a record the mapping throws on is counted and the enumeration goes on")
    void aRecordTheMappingThrowsOnDoesNotStopTheEnumeration() {
        // `rank + 1` over a record whose rank is text: JSONata raises, and
        // FieldEvaluation lets everything but an unresolved value out.
        UUID flowId = flowWithArithmeticOverRank(List.of(
                ranked("EXT-1", 1),
                unreadable("EXT-2"),
                ranked("EXT-3", 3)));
        MappingCoverage coverage = coverage(flowId);
        CoverageUnit unit = unitOf(flowId);
        coverage.start(unit);

        CoveragePass pass = ((CoverageOutcome.Paged) coverage.page(unit)).pass();

        assertThat(pass.enumerationComplete())
                .as("without a barrier per record the throw leaves the loop before the page is"
                        + " recorded: the cursor never moves, every further request re-reads the"
                        + " same records, and the flow's document stays locked until the TTL")
                .isTrue();
        assertThat(pass.recordsEnumerated()).isEqualTo(3);
        assertThat(pass.recordsUnmappable())
                .as("it contributed nothing, so silence about it would let a completed"
                        + " enumeration answer for records nothing could read (COV-19)")
                .isEqualTo(1);
        assertThat(valueRows(passes.accumulated(dsl(), pass.id(), Integer.MAX_VALUE),
                CoverageForm.ENUM_VALUE, "status"))
                .as("the records around it are accumulated as usual")
                .containsEntry("open", 2L);
    }

    @Test
    @DisplayName("COV-3/D146: a document saved under the pass makes it start again")
    void aDocumentSavedUnderThePassMakesItStartAgain() {
        UUID flowId = flowReading(List.of(record("EXT-1", "open", "ivan@example.com")));
        MappingCoverage coverage = coverage(flowId);
        CoverageUnit unit = unitOf(flowId);
        CoveragePass begun = ((CoverageOutcome.Paged) coverage.start(unit)).pass();
        // The save path refuses while a pass runs, but the pass is begun in a
        // transaction of its own after the document was read — a save
        // committing in that window is stored with this pass none the wiser.
        configs.save(dsl(), flowId, configs.find(dsl(), flowId).orElseThrow().document(), 1);

        CoveragePass after = ((CoverageOutcome.Paged) coverage.page(unit)).pass();

        assertThat(after.id())
                .as("what was accumulated belongs to the document it was accumulated against,"
                        + " and the seeded pointers belong to its text (COV-3)")
                .isNotEqualTo(begun.id());
        assertThat(after.configVersion()).isEqualTo(2L);
        assertThat(passes.passesOf(dsl(), flowId))
                .as("one result per unit, never two (COV-14.2)")
                .hasSize(1);
    }

    @Test
    @DisplayName("COV-9: a crossFlowLookup's conditional write entry is not reported as never firing")
    void aCrossFlowLookupsConditionalWriteEntryIsNotSeeded() {
        UUID flowId = flowWithACrossFlowLookup();
        MappingCoverage coverage = coverage(flowId);
        CoverageUnit unit = unitOf(flowId);

        CoveragePass pass = ((CoverageOutcome.Paged) coverage.start(unit)).pass();

        assertThat(passes.accumulated(dsl(), pass.id(), Integer.MAX_VALUE).stream()
                .filter(row -> row.form() == CoverageForm.DOCUMENT_SITE)
                .map(CoverageRow::pointer))
                .as("a creation carries no lookup (D118), so no computation of such a field"
                        + " ever fires: seeded at zero it would be indistinguishable from the"
                        + " dead entry COV-9 exists to find, and an analyst would go and delete"
                        + " a declaration that works")
                .doesNotContain("/selections/task/mappings/A/write/customer_tier/0");
    }

    // --- fixture -------------------------------------------------------

    private MappingCoverage coverage(UUID flowId) {
        return coverage(flowId, connectorOf(flowId));
    }

    private MappingCoverage coverage(UUID flowId, InMemoryConnector jira) {
        return coverage(flowId, jira, Set.of());
    }

    private MappingCoverage coverage(UUID flowId, InMemoryConnector jira, Set<UUID> active) {
        return new MappingCoverage(
                dsl(),
                configs,
                passes,
                Connectors.of(Map.of("jira", jira, "own-system",
                        InMemoryConnector.builder().build())),
                active::contains,
                CoverageUsers.empty(),
                CoverageDictionaries.none(),
                CrossFlowValueSource.noSubscriptions(),
                new CoverageBudget(500, Duration.ofSeconds(30)),
                Clock.fixed(NOON, ZoneOffset.UTC));
    }

    private final Map<UUID, InMemoryConnector> connectors = new java.util.HashMap<>();

    private InMemoryConnector connectorOf(UUID flowId) {
        return connectors.get(flowId);
    }

    private CoverageUnit unitOf(UUID flowId) {
        return new CoverageUnit(flowId, TASK, SideLabel.B, MappingCoverage.DEFAULT_SCOPE);
    }

    private UUID flowReading(List<ExternalEntity> records) {
        return flowReading(records, "");
    }

    /** Side B (jira) is read; side A (the own system) is what would be written. */
    private UUID flowReading(List<ExternalEntity> records, String extraSelectionKeys) {
        UUID flowId = UUID.randomUUID();
        new FlowRepository(dsl()).create(flowId);
        configs.save(dsl(), flowId, read("""
                {"sides": {"A": {"connector": "own-system", "own": true},
                           "B": {"connector": "jira"}},
                 "selections": {"task": {"mappings": {
                    "A": {"enumMap": {"status": {"todo": "OPEN"}},
                          "canonFields": {
                            "title": {"kind": "scalar"},
                            "status": {"kind": "enum", "onUnmapped": {"policy": "incident"}},
                            "assignee": {"kind": "user", "onUnmapped": {"policy": "incident"}}
                          },
                          "read": {},
                          "write": {
                            "title": [{"nativeField": "name", "expression": "$"}],
                            "status": [{"nativeField": "phase", "expression": "$mapEnum($)"}],
                            "assignee": [{"nativeField": "owner",
                                          "expression": "$resolveUser($, 'email')"}]
                          }},
                    "B": {"enumMap": {},
                          "canonFields": {
                            "title": {"kind": "scalar"},
                            "status": {"kind": "enum", "onUnmapped": {"policy": "incident"}},
                            "assignee": {"kind": "user", "onUnmapped": {"policy": "incident"}}
                          },
                          "read": {
                            "title": [{"nativeField": "summary", "expression": "summary"}],
                            "status": [{"when": "state = 'never'", "nativeField": "state",
                                        "expression": "$mapEnum('never')"},
                                       {"nativeField": "state", "expression": "$mapEnum(state)"}],
                            "assignee": [{"nativeField": "owner",
                                          "expression": "$resolveUser(owner, 'email')"}]
                          },
                          "write": {}}}%s}}}""".formatted(extraSelectionKeys)), 0);
        InMemoryConnector jira = InMemoryConnector.builder().pageSize(2).build();
        records.forEach(entity -> jira.seed(entity.id(), entity.updatedAt(), entity.nativePayload()));
        connectors.put(flowId, jira);
        return flowId;
    }

    private static ExternalEntity record(String id, String state, String owner) {
        return new ExternalEntity(id, NOON, false, read("""
                {"summary": "Milestone", "state": "%s", "owner": "%s"}"""
                .formatted(state, owner)));
    }

    /**
     * A record the flow's own mapping cannot be computed for at all: its rank is
     * text, and the read entry adds one to it.
     */
    private static ExternalEntity unreadable(String id) {
        return new ExternalEntity(id, NOON, false, read("""
                {"state": "open", "rank": "not a number"}"""));
    }

    private static ExternalEntity ranked(String id, int rank) {
        return new ExternalEntity(id, NOON, false, read("""
                {"state": "open", "rank": %d}""".formatted(rank)));
    }

    /** A flow whose read of one field raises on some records and not on others. */
    private UUID flowWithArithmeticOverRank(List<ExternalEntity> records) {
        UUID flowId = UUID.randomUUID();
        new FlowRepository(dsl()).create(flowId);
        configs.save(dsl(), flowId, read("""
                {"sides": {"A": {"connector": "own-system", "own": true},
                           "B": {"connector": "jira"}},
                 "selections": {"task": {"mappings": {
                    "A": {"enumMap": {}, "canonFields": {"rank": {"kind": "scalar"}},
                          "read": {}, "write": {}},
                    "B": {"enumMap": {},
                          "canonFields": {
                            "rank": {"kind": "scalar"},
                            "status": {"kind": "enum", "onUnmapped": {"policy": "incident"}}
                          },
                          "read": {
                            "rank": [{"nativeField": "rank", "expression": "rank + 1"}],
                            "status": [{"nativeField": "state", "expression": "$mapEnum(state)"}]
                          },
                          "write": {}}}}}}"""), 0);
        InMemoryConnector jira = InMemoryConnector.builder().pageSize(10).build();
        records.forEach(entity -> jira.seed(entity.id(), entity.updatedAt(), entity.nativePayload()));
        connectors.put(flowId, jira);
        return flowId;
    }

    private UUID flowWithACrossFlowLookup() {
        UUID flowId = UUID.randomUUID();
        new FlowRepository(dsl()).create(flowId);
        configs.save(dsl(), flowId, read("""
                {"sides": {"A": {"connector": "own-system", "own": true},
                           "B": {"connector": "jira"}},
                 "selections": {"task": {"mappings": {
                    "A": {"enumMap": {},
                          "canonFields": {
                            "title": {"kind": "scalar"},
                            "customer_tier": {"kind": "crossFlowLookup", "sourceFlow": "crm",
                                              "sourceSelection": "customer",
                                              "sourcePath": "fields.tier",
                                              "joinBy": "fields.title",
                                              "recalcInterval": "PT15M",
                                              "onSourceMissing": {"policy": "defer"}}
                          },
                          "read": {},
                          "write": {
                            "title": [{"nativeField": "name", "expression": "$"}],
                            "customer_tier": [{"when": "true", "nativeField": "tier",
                                               "expression": "$"}]
                          }},
                    "B": {"enumMap": {},
                          "canonFields": {"title": {"kind": "scalar"}},
                          "read": {"title": [{"nativeField": "summary", "expression": "summary"}]},
                          "write": {}}}}}}"""), 0);
        InMemoryConnector jira = InMemoryConnector.builder().pageSize(2).build();
        connectors.put(flowId, jira);
        return flowId;
    }

    private static ExternalEntity withoutOwner(String id, String state) {
        return new ExternalEntity(id, NOON, false, read("""
                {"summary": "Milestone", "state": "%s"}""".formatted(state)));
    }

    private static Map<String, Long> valueRows(
            List<CoverageRow> rows, CoverageForm form, String canonField) {
        return rows.stream()
                .filter(row -> row.form() == form && row.canonField().equals(canonField))
                .collect(java.util.stream.Collectors.toMap(
                        CoverageRow::nativeValue, CoverageRow::records, Long::sum));
    }

    private static String exampleOf(
            List<CoverageRow> rows, CoverageForm form, String canonField, String value) {
        return rows.stream()
                .filter(row -> row.form() == form && row.canonField().equals(canonField)
                        && row.nativeValue().equals(value))
                .findFirst().orElseThrow().exampleExternalId();
    }

    private static JsonNode read(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (Exception e) {
            throw new IllegalArgumentException(json, e);
        }
    }

    private static DSLContext dsl() {
        return DSL.using(dataSource(), SQLDialect.POSTGRES);
    }
}
