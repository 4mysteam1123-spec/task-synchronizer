package org.tasksyncronizer.core.coverage;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.connector.InMemoryConnector;
import org.tasksyncronizer.core.flowconfig.AbstractFlowConfigPostgresTest;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.initialload.Connectors;
import org.tasksyncronizer.core.mapping.CrossFlowValueSource;
import org.tasksyncronizer.core.mapping.EnumDictionary;
import org.tasksyncronizer.core.mapping.EnumTranslation;
import org.tasksyncronizer.core.orchestration.FlowRepository;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What reading a coverage report answers — and what it refuses to answer until
 * the enumeration has been carried through (COV-4, COV-5, COV-14, COV-17).
 *
 * <p>The verdict is taken here and not by the pass. That is what makes a
 * correction to the dictionary visible without enumerating the selection again,
 * which is the cycle the capability exists for (ENM-7) — and what keeps one
 * report from being several dictionaries' answers stitched together (ENM-9).
 */
class CoverageReportTest extends AbstractFlowConfigPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String TASK = "task";
    private static final Instant NOON = Instant.parse("2026-09-15T12:00:00Z");

    private final FlowConfigRepository configs = new FlowConfigRepository();
    private final CoveragePassRepository passes = new CoveragePassRepository();
    private InMemoryConnector jira;

    @Test
    @DisplayName("COV-4.2: only a carried-through enumeration may say there is nothing uncovered")
    void onlyACarriedThroughEnumerationMaySayThereIsNothingUncovered() {
        // No owner, so the only value met is the status — and the dictionary
        // carries it. An identity nobody has mapped would be uncovered too, and
        // uncovered for a different reason.
        UUID flowId = flowReading(List.of(withoutOwner("EXT-1", "open")));
        CoverageUnit unit = unitOf(flowId);
        MappingCoverage coverage = coverage(flowId, dictionaryOf(Map.of("open", "OPEN")));
        coverage.start(unit);

        CoverageReport midway = readingOf(reports(dictionaryOf(Map.of("open", "OPEN"))).of(unit));
        assertThat(midway.enumerationComplete()).isFalse();
        assertThat(midway.noUncoveredValuesFound())
                .as("nothing found is not the same claim as nothing there (COV-4)")
                .isFalse();

        coverage.page(unit);

        CoverageReport after = readingOf(reports(dictionaryOf(Map.of("open", "OPEN"))).of(unit));
        assertThat(after.enumerationComplete()).isTrue();
        assertThat(after.noUncoveredValuesFound()).isTrue();
    }

    @Test
    @DisplayName("COV-5.1: a dictionary corrected after the pass changes the report, with no new pass")
    void aDictionaryCorrectedAfterThePassChangesTheReport() {
        UUID flowId = flowReading(List.of(
                record("EXT-1", "frozen", "ivan@example.com"),
                record("EXT-2", "open", "olga@example.com")));
        CoverageUnit unit = unitOf(flowId);
        MappingCoverage coverage = coverage(flowId, EnumDictionary.empty());
        coverage.start(unit);
        coverage.page(unit);

        CoverageReport before = readingOf(reports(EnumDictionary.empty()).of(unit));
        assertThat(nativeValues(before, CoverageForm.ENUM_VALUE))
                .containsExactlyInAnyOrder("frozen", "open");

        CoverageReport after = readingOf(reports(dictionaryOf(Map.of("open", "OPEN"))).of(unit));

        assertThat(nativeValues(after, CoverageForm.ENUM_VALUE))
                .as("the pass accumulated values; the verdict is taken now, so the correction"
                        + " shows without enumerating the selection again (COV-5.1)")
                .containsExactly("frozen");
        assertThat(after.enumeratedAt())
                .as("and the report still says when the data it is about was read (COV-14)")
                .isEqualTo(NOON);
        assertThat(after.configVersion()).isEqualTo(1L);
    }

    @Test
    @DisplayName("COV-6.2: the report names how many were enumerated and how many were suppressed")
    void theReportNamesWhatWasEnumeratedAndWhatWasSuppressed() {
        UUID flowId = flowReading(List.of(
                record("EXT-1", "frozen", "ivan@example.com"),
                record("EXT-2", "open", "olga@example.com")),
                """
                , "skipRules": [{"condition": "state = 'frozen'"}]""");
        CoverageUnit unit = unitOf(flowId);
        MappingCoverage coverage = coverage(flowId, EnumDictionary.empty());
        coverage.start(unit);
        coverage.page(unit);

        CoverageReport report = readingOf(reports(EnumDictionary.empty()).of(unit));

        assertThat(report.recordsEnumerated()).isEqualTo(2);
        assertThat(report.recordsSkipped()).isEqualTo(1);
        assertThat(report.documentSites())
                .extracting(CoverageRow::pointer)
                .contains("/selections/task/skipRules/0");
    }

    @Test
    @DisplayName("COV-7: an absence is named against the number of records enumerated")
    void anAbsenceIsNamedAgainstTheNumberEnumerated() {
        UUID flowId = flowReading(List.of(
                withoutOwner("EXT-1", "open"), withoutOwner("EXT-2", "open")));
        CoverageUnit unit = unitOf(flowId);
        MappingCoverage coverage = coverage(flowId, EnumDictionary.empty());
        coverage.start(unit);
        coverage.page(unit);

        CoverageReport report = readingOf(reports(EnumDictionary.empty()).of(unit));

        assertThat(report.absences())
                .filteredOn(row -> row.canonField().equals("assignee"))
                .singleElement()
                .satisfies(row -> assertThat(row.records()).isEqualTo(2));
        assertThat(report.recordsEnumerated()).isEqualTo(2);
    }

    @Test
    @DisplayName("COV-17: every report says all four of the things its numbers are silent about")
    void everyReportSaysAllFourCaveats() {
        UUID flowId = flowReading(List.of(record("EXT-1", "open", "ivan@example.com")));
        CoverageUnit unit = unitOf(flowId);
        MappingCoverage coverage = coverage(flowId, EnumDictionary.empty());
        coverage.start(unit);

        CoverageReport report = readingOf(reports(EnumDictionary.empty()).of(unit));

        assertThat(report.caveats())
                .as("each of the four names something the numbers are silent about, and"
                        + " silence there reads as the opposite (COV-17)")
                .containsExactlyInAnyOrder(
                        CoverageCaveat.SAYS_NOTHING_ABOUT_WHETHER_THE_PATCH_IS_ACCEPTED,
                        CoverageCaveat.SPEAKS_OF_THE_DATA_AT_THE_TIME_OF_THE_PASS,
                        CoverageCaveat.COVERS_ONLY_THE_DECLARED_SCOPE,
                        CoverageCaveat.COVERAGE_IS_NOT_CORRECTNESS);
        assertThat(report.caveats()).allSatisfy(caveat ->
                assertThat(caveat.text()).isNotBlank());
    }

    @Test
    @DisplayName("COV-20.1: отчёт по неопрашиваемой стороне посчитан как обычно и помечен, со стороной в тексте")
    void aReportOverAnUnpolledSideIsComputedAsUsualAndMarked() {
        UUID flowId = flowWithTheOwnSideUnpolled(true);
        CoverageUnit unit = ownUnitOf(flowId);
        MappingCoverage coverage = ownCoverage(flowId);
        coverage.start(unit);
        coverage.page(unit);

        CoverageReport report = readingOf(reports(EnumDictionary.empty()).of(unit));

        assertThat(report.recordsEnumerated())
                .as("в перечислении не отказывается: покрытие стороны нужнее всего перед тем, как"
                        + " вернуть ей опрос")
                .isEqualTo(1);
        assertThat(report.caveats())
                .as("молчание читалось бы как «поток эту сторону читает»")
                .contains(CoverageCaveat.SIDE_IS_NOT_POLLED);
        assertThat(CoverageCaveat.SIDE_IS_NOT_POLLED.textFor(unit.side()))
                .contains("A")
                .as("о документе прохода, а не о потоке сегодня: вернуть опрос после прохода —"
                        + " обычная следующая правка, и отчёт тогда говорил бы неправду")
                .contains("против которого посчитан проход")
                .contains("не опрашивалась")
                .doesNotContain("сегодня");
    }

    @Test
    @DisplayName("COV-20.2: отметка одна на отчёт, и у опрашиваемой стороны её нет")
    void theMarkIsSaidOnceAndOnlyForAnUnpolledSide() {
        UUID unpolled = flowWithTheOwnSideUnpolled(true);
        ownCoverage(unpolled).start(ownUnitOf(unpolled));
        UUID polled = flowWithTheOwnSideUnpolled(false);
        ownCoverage(polled).start(ownUnitOf(polled));

        assertThat(readingOf(reports(EnumDictionary.empty()).of(ownUnitOf(unpolled))).caveats())
                .filteredOn(caveat -> caveat == CoverageCaveat.SIDE_IS_NOT_POLLED)
                .hasSize(1);
        assertThat(readingOf(reports(EnumDictionary.empty()).of(ownUnitOf(polled))).caveats())
                .doesNotContain(CoverageCaveat.SIDE_IS_NOT_POLLED);
    }

    @Test
    @DisplayName("COV-20: признак читается из документа, против которого отчёт посчитан, а не из текущего")
    void theFlagIsReadFromTheDocumentThePassRanAgainst() {
        UUID flowId = flowWithTheOwnSideUnpolled(true);
        CoverageUnit unit = ownUnitOf(flowId);
        ownCoverage(flowId).start(unit);
        // A finished pass releases the document (COV-13.3), and the ordinary
        // next move is to turn polling back on; the saved history keeps the
        // version the report is about.
        new org.tasksyncronizer.core.flowadmin.FlowConfigRevisionRepository(Clock.fixed(NOON, ZoneOffset.UTC))
                .record(dsl(), flowId, 1, ownSideDocument(true));
        configs.save(dsl(), flowId, ownSideDocument(false), 1);

        assertThat(readingOf(reports(EnumDictionary.empty()).of(unit)).caveats())
                .as("это единственный документ, о котором отчёт что-либо утверждает (COV-3)")
                .contains(CoverageCaveat.SIDE_IS_NOT_POLLED);
    }

    @Test
    @DisplayName("COV-18.2: a field with a default-value policy is named as invisible everywhere else")
    void aFieldWithADefaultValuePolicyIsNamed() {
        UUID flowId = flowReading(List.of(record("EXT-1", "open", "ivan@example.com")), "",
                """
                {"policy": "defaultValue", "value": "UNKNOWN"}""");
        CoverageUnit unit = unitOf(flowId);
        MappingCoverage coverage = coverage(flowId, EnumDictionary.empty());
        coverage.start(unit);

        CoverageReport report = readingOf(reports(EnumDictionary.empty()).of(unit));

        assertThat(report.fieldsSubstitutingADefault())
                .as("such a field raises no incident at a running flow, so coverage is the"
                        + " only place it could be seen — and it is not seen here either"
                        + " unless the report says so (COV-18.2)")
                .contains("status");
    }

    @Test
    @DisplayName("COV-14: there is no report where no enumeration has run")
    void thereIsNoReportWhereNoEnumerationHasRun() {
        UUID flowId = flowReading(List.of(record("EXT-1", "open", "ivan@example.com")));

        assertThat(reports(EnumDictionary.empty()).of(unitOf(flowId)))
                .as("«не выполнялось» и «непокрытого нет» — разные ответы, и второй здесь"
                        + " не произносится ни в каком виде (COV-4, COV-14)")
                .isInstanceOfSatisfying(CoverageReading.Refused.class, refused ->
                        assertThat(refused.refusal().reason()).isEqualTo("NO_COVERAGE_RESULT"));
    }

    @Test
    @DisplayName("COV-13.3: a selection renamed after the pass is refused by name, not as an error")
    void aSelectionRenamedAfterThePassIsRefusedByName() {
        UUID flowId = flowReading(List.of(record("EXT-1", "open", "ivan@example.com")));
        CoverageUnit unit = unitOf(flowId);
        MappingCoverage coverage = coverage(flowId, EnumDictionary.empty());
        coverage.start(unit);
        coverage.page(unit);
        // A finished enumeration releases the document (COV-13.3), so this is
        // the ordinary next thing an analyst does — not a corner.
        configs.save(dsl(), flowId,
                read(configs.find(dsl(), flowId).orElseThrow().document().toString()
                        .replace("\"task\"", "\"tasks\"")), 1);

        assertThat(reports(EnumDictionary.empty()).of(unit))
                .as("built without the check the mapping raises, and the operator gets an"
                        + " internal error about a rename the platform allows")
                .isInstanceOfSatisfying(CoverageReading.Refused.class, refused ->
                        assertThat(refused.refusal().reason()).isEqualTo("UNKNOWN_SELECTION"));
    }

    @Test
    @DisplayName("COV-5: a cross-flow key that will not parse back costs the row, never the report")
    void aCrossFlowKeyThatWillNotParseCostsTheRowAndNotTheReport() {
        UUID flowId = flowReading(List.of(record("EXT-1", "open", "ivan@example.com")));
        CoverageUnit unit = unitOf(flowId);
        MappingCoverage coverage = coverage(flowId, EnumDictionary.empty());
        coverage.start(unit);
        coverage.page(unit);
        // What a truncating accumulation used to leave behind: JSON cut in half.
        passes.accumulate(dsl(), passes.find(dsl(), unit).orElseThrow().id(),
                List.of(CoverageRow.encounteredValue(CoverageForm.LOOKUP_KEY, SideLabel.B, "",
                        false, "crm/customer/fields.tier", "\"abc", 1, "EXT-1")));

        CoverageReport report = readingOf(reports(EnumDictionary.empty()).of(unit));

        assertThat(report.uncoveredValues())
                .as("raised, it answered 500 on every read for the life of the pass, and"
                        + " cancelling the whole enumeration was the only way out")
                .noneMatch(row -> row.form() == CoverageForm.LOOKUP_KEY);
    }

    @Test
    @DisplayName("COV-4: an answer carrying some of the accumulated values says so and claims nothing")
    void anAnswerCarryingSomeOfTheValuesSaysSo() {
        UUID flowId = flowReading(List.of(
                record("EXT-1", "frozen", "ivan@example.com"),
                record("EXT-2", "open", "olga@example.com"),
                withoutOwner("EXT-3", "closed")));
        CoverageUnit unit = unitOf(flowId);
        MappingCoverage coverage = coverage(flowId, EnumDictionary.empty());
        coverage.start(unit);
        coverage.page(unit);

        CoverageReport report = readingOf(reports(EnumDictionary.empty(), 2).of(unit));

        assertThat(report.valuesRead()).isEqualTo(2);
        assertThat(report.valuesAccumulated())
                .as("a free-text field declared as an enum gives one row per distinct value of"
                        + " the whole selection, and that is one of the mistakes this report"
                        + " exists to find — read whole, the answer naming it is the answer too"
                        + " large to render")
                .isEqualTo(5);
        assertThat(report.everyAccumulatedValueRead()).isFalse();
        assertThat(report.absences())
                .as("what the document bounds is not cut: absences and sites are counted by the"
                        + " document, never by the data")
                .isNotEmpty();
    }

    @Test
    @DisplayName("COV-4.2: an answer that read some of the values may not say there is nothing uncovered")
    void anAnswerThatReadSomeOfTheValuesMayNotGiveTheAllClear() {
        UUID flowId = flowReading(List.of(
                withoutOwner("EXT-1", "open"), withoutOwner("EXT-2", "frozen")));
        CoverageUnit unit = unitOf(flowId);
        EnumDictionary everything = dictionaryOf(Map.of("open", "OPEN", "frozen", "FROZEN"));
        MappingCoverage coverage = coverage(flowId, everything);
        coverage.start(unit);
        coverage.page(unit);

        assertThat(readingOf(reports(everything).of(unit)).noUncoveredValuesFound())
                .as("every accumulated value read, every one covered — the claim stands")
                .isTrue();
        assertThat(readingOf(reports(everything, 1).of(unit)).noUncoveredValuesFound())
                .as("the verdict is taken over what was read, and an all-clear over the values"
                        + " that were not read is the lie COV-4 is built to refuse")
                .isFalse();
    }

    // --- fixture -------------------------------------------------------

    private static List<String> nativeValues(CoverageReport report, CoverageForm form) {
        return report.uncoveredValues().stream()
                .filter(row -> row.form() == form)
                .map(CoverageRow::nativeValue)
                .toList();
    }

    private static EnumDictionary dictionaryOf(Map<String, String> nativeToCanon) {
        return canonField -> "status".equals(canonField)
                ? EnumTranslation.of(nativeToCanon)
                : EnumTranslation.empty();
    }

    private CoverageReports reports(EnumDictionary dictionary) {
        return reports(dictionary, 1000);
    }

    private CoverageReports reports(EnumDictionary dictionary, int valueRows) {
        return new CoverageReports(dsl(), configs, passes,
                CoverageUsers.empty(), (envelope, side) -> dictionary,
                CrossFlowValueSource.noSubscriptions(), valueRows);
    }

    /** The report, or a failure naming the refusal that came instead. */
    private static CoverageReport readingOf(CoverageReading reading) {
        if (reading instanceof CoverageReading.Read read) {
            return read.report();
        }
        throw new AssertionError("expected a report, got "
                + ((CoverageReading.Refused) reading).refusal().reason());
    }

    private MappingCoverage coverage(UUID flowId, EnumDictionary dictionary) {
        return new MappingCoverage(
                dsl(), configs, passes,
                Connectors.of(Map.of("jira", jira, "own-system",
                        InMemoryConnector.builder().build())),
                RunningFlows.none(),
                CoverageUsers.empty(),
                (envelope, side) -> dictionary,
                CrossFlowValueSource.noSubscriptions(),
                new CoverageBudget(500, Duration.ofSeconds(30)),
                Clock.fixed(NOON, ZoneOffset.UTC));
    }

    /** The own side's unit, over a flow whose own side holds one record. */
    private CoverageUnit ownUnitOf(UUID flowId) {
        return new CoverageUnit(flowId, TASK, SideLabel.A, MappingCoverage.DEFAULT_SCOPE);
    }

    private MappingCoverage ownCoverage(UUID flowId) {
        InMemoryConnector own = InMemoryConnector.builder().build()
                .seed("OWN-1", NOON, read("{\"name\": \"Веха\"}"));
        return new MappingCoverage(
                dsl(), configs, passes,
                Connectors.of(Map.of("jira", InMemoryConnector.builder().build(), "own-system", own)),
                RunningFlows.none(),
                CoverageUsers.empty(),
                (envelope, side) -> EnumDictionary.empty(),
                CrossFlowValueSource.noSubscriptions(),
                new CoverageBudget(500, Duration.ofSeconds(30)),
                Clock.fixed(NOON, ZoneOffset.UTC));
    }

    private UUID flowWithTheOwnSideUnpolled(boolean unpolled) {
        UUID flowId = UUID.randomUUID();
        new FlowRepository(dsl()).create(flowId);
        configs.save(dsl(), flowId, ownSideDocument(unpolled), 0);
        return flowId;
    }

    private static JsonNode ownSideDocument(boolean ownUnpolled) {
        return read("""
                {"sides": {"A": {"connector": "own-system", "own": true%s},
                           "B": {"connector": "jira"}},
                 "selections": {"task": {"mappings": {
                    "A": {"canonFields": {"title": {"kind": "scalar"}},
                          "read": {"title": "name"}, "write": {"title": "name"}},
                    "B": {"canonFields": {"title": {"kind": "scalar"}},
                          "read": {"title": "summary"}}}}}}"""
                .formatted(ownUnpolled ? ", \"polled\": false" : ""));
    }

    private CoverageUnit unitOf(UUID flowId) {
        return new CoverageUnit(flowId, TASK, SideLabel.B, MappingCoverage.DEFAULT_SCOPE);
    }

    private UUID flowReading(List<ExternalEntity> records) {
        return flowReading(records, "");
    }

    private UUID flowReading(List<ExternalEntity> records, String extraSelectionKeys) {
        return flowReading(records, extraSelectionKeys, "{\"policy\": \"incident\"}");
    }

    private UUID flowReading(
            List<ExternalEntity> records, String extraSelectionKeys, String statusPolicy) {

        UUID flowId = UUID.randomUUID();
        new FlowRepository(dsl()).create(flowId);
        configs.save(dsl(), flowId, read("""
                {"sides": {"A": {"connector": "own-system", "own": true},
                           "B": {"connector": "jira"}},
                 "selections": {"task": {"mappings": {
                    "A": {"enumMap": {}, "canonFields": {"title": {"kind": "scalar"}},
                          "read": {}, "write": {}},
                    "B": {"enumMap": {},
                          "canonFields": {
                            "title": {"kind": "scalar"},
                            "status": {"kind": "enum", "onUnmapped": %s},
                            "assignee": {"kind": "user", "onUnmapped": {"policy": "incident"}}
                          },
                          "read": {
                            "title": [{"nativeField": "summary", "expression": "summary"}],
                            "status": [{"nativeField": "state", "expression": "$mapEnum(state)"}],
                            "assignee": [{"nativeField": "owner",
                                          "expression": "$resolveUser(owner, 'email')"}]
                          },
                          "write": {}}}%s}}}"""
                .formatted(statusPolicy, extraSelectionKeys)), 0);
        jira = InMemoryConnector.builder().pageSize(10).build();
        records.forEach(entity -> jira.seed(entity.id(), entity.updatedAt(), entity.nativePayload()));
        return flowId;
    }

    private static ExternalEntity record(String id, String state, String owner) {
        return new ExternalEntity(id, NOON, false, read("""
                {"summary": "Milestone", "state": "%s", "owner": "%s"}"""
                .formatted(state, owner)));
    }

    private static ExternalEntity withoutOwner(String id, String state) {
        return new ExternalEntity(id, NOON, false, read("""
                {"summary": "Milestone", "state": "%s"}""".formatted(state)));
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
