package org.tasksyncronizer.core.dryrun;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.Direction;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.mapping.Resolution;
import org.tasksyncronizer.core.mapping.SkipDecision;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What a record would become, computed without writing anything (DRY-1 —
 * DRY-7, DRY-11).
 *
 * <p>The document arrives in the request rather than being read from the flow,
 * so the answer is about the text an analyst is editing; the flow's id is still
 * needed, because resolving a link and a cross-flow lookup reads <em>that
 * flow's</em> pairs.
 */
class MappingDryRunTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final UUID FLOW = UUID.fromString("11111111-1111-1111-1111-111111111111");

    /**
     * The own system is {@code B} on purpose. Direction is derived from the
     * side through the envelope and nowhere else (D79, DRY-2): written out at a
     * call site the derivation reads as a tautology, is wrong silently, and —
     * being what a skip rule is evaluated against — lets a suppressed record
     * through or suppresses one that should travel.
     */
    private static final String DOCUMENT = """
            {
              "sides": {
                "A": {"connector": "tfs"},
                "B": {"connector": "sfera", "own": true}
              },
              "selections": {
                "milestone": {
                  "mappings": {
                    "A": {
                      "canonFields": {
                        "title": {"kind": "scalar"},
                        "status": {"kind": "enum"},
                        "kind": {"kind": "scalar"},
                        "parent": {"kind": "link", "cardinality": "one"}
                      },
                      "enumMap": {"status": {"Active": "OPEN", "Done": "CLOSED"}},
                      "read": {
                        "title": [
                          {"when": "`System.WorkItemType` = 'Epic'", "nativeField": "EpicName"},
                          {"nativeField": "System.Title"}
                        ],
                        "status": [{"nativeField": "System.State",
                                    "expression": "$mapEnum(`System.State`)"}],
                        "kind": "System.WorkItemType",
                        "parent": "System.Parent"
                      },
                      "write": {}
                    },
                    "B": {
                      "canonFields": {
                        "title": {"kind": "scalar"},
                        "status": {"kind": "enum"},
                        "parent": {"kind": "link", "cardinality": "one"}
                      },
                      "enumMap": {"status": {"open": "OPEN", "closed": "CLOSED"}},
                      "read": {},
                      "write": {
                        "title": "name",
                        "status": [{"nativeField": "state",
                                    "expression": "$mapEnum($)"}],
                        "parent": "parentId"
                      }
                    }
                  },
                  "skipRules": [
                    {"condition": "`System.WorkItemType` = 'Bug'", "appliesTo": "toOwn"}
                  ]
                }
              }
            }
            """;

    /**
     * Both directions declared, own system on B; {@code %s} is spliced after
     * B's {@code own} so a case can declare it unpolled.
     */
    private static final String TWO_WAY = """
            {
              "sides": {"A": {"connector": "tfs"}, "B": {"connector": "sfera", "own": true%s}},
              "selections": {"milestone": {"mappings": {
                "A": {"canonFields": {"title": {"kind": "scalar"}},
                      "read": {"title": "System.Title"}, "write": {"title": "System.Title"}},
                "B": {"canonFields": {"title": {"kind": "scalar"}},
                      "read": {"title": "name"}, "write": {"title": "name"}}}}}
            }
            """;

    private static final String EPIC = """
            {"System.WorkItemType": "Epic", "EpicName": "Milestone 1",
             "System.Title": "unused", "System.State": "Active", "System.Parent": "42"}
            """;

    private static DryRunReport reportOf(DryRunOutcome outcome) {
        assertThat(outcome).isInstanceOf(DryRunOutcome.Computed.class);
        return ((DryRunOutcome.Computed) outcome).report();
    }

    private static DryRunOutcome run(DryRunFixture fixture, RecordUnderTest record) {
        return fixture.dryRun().run(new DryRunRequest(
                FLOW, json(DOCUMENT), "milestone", SideLabel.A, record));
    }

    @Test
    void theDirectionIsTheOneTheEnvelopeDerivesFromTheSide() {
        DryRunReport report = reportOf(run(DryRunFixture.serving(EPIC), RecordUnderTest.byId("7")));

        assertThat(report.direction())
                .as("A is the external side here, so a record read from it travels towards the own"
                        + " system")
                .isEqualTo(Direction.TO_OWN);
        assertThat(report.side()).isEqualTo(SideLabel.A);
    }

    @Test
    void everyFieldIsExplainedAndTheEntryThatFiredIsPointedAt() {
        DryRunReport report = reportOf(run(DryRunFixture.serving(EPIC), RecordUnderTest.byId("7")));

        FieldReport title = fieldOf(report.canon(), "title");
        assertThat(title.value().asText()).isEqualTo("Milestone 1");
        assertThat(title.nativeFields()).containsExactly("EpicName");
        assertThat(title.pointerIfKnown())
                .as("MAP-19 takes the first entry whose condition holds, and which one that was is"
                        + " invisible in the document")
                .contains("/selections/milestone/mappings/A/read/title/0");
    }

    @Test
    void aValueResolvedThroughATableNamesTheRowItCameFrom() {
        DryRunReport report = reportOf(run(DryRunFixture.serving(EPIC), RecordUnderTest.byId("7")));

        assertThat(fieldOf(report.canon(), "status").provenance())
                .containsExactly(new Resolution.EnumRow("status", "Active", "OPEN", false));
        assertThat(fieldOf(report.create(), "status").provenance())
                .as("the write direction reads the receiving side's own table, backwards (D45)")
                .containsExactly(new Resolution.EnumRow("status", "OPEN", "open", true));
    }

    @Test
    void bothPatchesAreShownAndTheCreationDraftCarriesNoLink() {
        DryRunReport report = reportOf(run(DryRunFixture.serving(EPIC), RecordUnderTest.byId("7")));

        assertThat(report.create()).extracting(FieldReport::canonField)
                .containsExactly("title", "status", "parent");
        assertThat(fieldOf(report.create(), "parent").status())
                .as("an entity is created without its links, and a later phase attaches them (D29)")
                .isEqualTo(FieldStatus.LINK_ATTACHED_BY_ITS_OWN_PHASE);
        assertThat(fieldOf(report.update(), "title").value().asText()).isEqualTo("Milestone 1");
    }

    @Test
    void aSourceWithNoHistorySaysSoAndComputesBothPatchesFromTheCurrentState() {
        DryRunReport report = reportOf(run(DryRunFixture.serving(EPIC), RecordUnderTest.byId("7")));

        assertThat(report.revisions().availability())
                .isEqualTo(RevisionAvailability.SOURCE_KEEPS_NO_HISTORY);
        assertThat(report.createdFromRevisionIfKnown()).isEmpty();
    }

    @Test
    void aSourceWithHistoryComputesTheCreationDraftFromTheFirstRevision() {
        DryRunFixture fixture = DryRunFixture.withHistory(
                List.of("""
                        {"System.WorkItemType": "Epic", "EpicName": "Draft name",
                         "System.State": "Active"}
                        """,
                        EPIC));

        DryRunReport report = reportOf(run(fixture, RecordUnderTest.byId("7")));

        assertThat(report.createdFromRevisionIfKnown())
                .as("this is how the transfer builds it, and a draft computed from the current state"
                        + " would be a patch that never happens")
                .contains("r1");
        assertThat(fieldOf(report.create(), "title").value().asText()).isEqualTo("Draft name");
        assertThat(fieldOf(report.update(), "title").value().asText())
                .as("the update patch is still the current state")
                .isEqualTo("Milestone 1");
        assertThat(report.revisions().availability()).isEqualTo(RevisionAvailability.AVAILABLE);
        assertThat(report.revisions().count()).isEqualTo(2);
    }

    @Test
    void aPastedRecordTakesTheSamePathAndAsksTheSystemForNothing() {
        DryRunFixture fixture = DryRunFixture.refusingEveryRead();

        DryRunReport report = reportOf(run(fixture, RecordUnderTest.asJson(json(EPIC))));

        assertThat(fieldOf(report.canon(), "title").value().asText()).isEqualTo("Milestone 1");
        assertThat(report.revisions().availability())
                .as("the pasted body may differ from what the system stores, so asking that system"
                        + " for this record's history would be mixing two records")
                .isEqualTo(RevisionAvailability.NOT_ASKED_FOR_A_PASTED_RECORD);
    }

    @Test
    @org.junit.jupiter.api.DisplayName("DRY-16.1: прогон по записи неопрашиваемой стороны посчитан полностью и помечен")
    void aRunOverARecordOfAnUnpolledSideIsComputedInFullAndMarked() {
        DryRunReport report = reportOf(DryRunFixture.refusingEveryRead().dryRun().run(new DryRunRequest(
                FLOW, json(TWO_WAY.formatted(", \"polled\": false")), "milestone", SideLabel.B,
                RecordUnderTest.asJson(json("{\"name\": \"Веха\"}")))));

        assertThat(fieldOf(report.update(), "title").value().asText())
                .as("закрытое направление — свойство потока, а не маппинга: прогон, показавший"
                        + " пустоту, отвечал бы не на тот вопрос, который задан")
                .isEqualTo("Веха");
        assertThat(report.sourceUnpolled())
                .as("и один раз на прогон сказано, что поток эту сторону не опрашивает, а показанное"
                        + " поедет после возврата опроса")
                .isTrue();
    }

    @Test
    @org.junit.jupiter.api.DisplayName("DRY-16.3: признак читается из представленного документа, а не из сохранённого")
    void theFlagIsReadFromTheSubmittedDocument() {
        DryRunRequest polled = new DryRunRequest(FLOW, json(TWO_WAY.formatted("")), "milestone",
                SideLabel.B, RecordUnderTest.asJson(json("{\"name\": \"Веха\"}")));
        DryRunRequest unpolled = new DryRunRequest(FLOW, json(TWO_WAY.formatted(", \"polled\": false")),
                "milestone", SideLabel.B, RecordUnderTest.asJson(json("{\"name\": \"Веха\"}")));

        assertThat(reportOf(DryRunFixture.refusingEveryRead().dryRun().run(polled)).sourceUnpolled())
                .isFalse();
        assertThat(reportOf(DryRunFixture.refusingEveryRead().dryRun().run(unpolled)).sourceUnpolled())
                .as("прогон отвечает про документ, который держит редактор, и признак в нём мог"
                        + " быть только что переключён")
                .isTrue();
    }

    @Test
    void aRuleThatSuppressesTheRecordStillLeavesThePatchComputedAndMarked() {
        String bug = """
                {"System.WorkItemType": "Bug", "System.Title": "Crash", "System.State": "Active"}
                """;

        DryRunReport report = reportOf(run(DryRunFixture.serving(bug), RecordUnderTest.byId("7")));

        assertThat(report.skip().suppressed())
                .as("the rule applies toOwn, and a record read from the external side travels toOwn")
                .isTrue();
        assertThat(report.skip().rules())
                .singleElement()
                .satisfies(rule -> {
                    assertThat(rule.rule()).isZero();
                    assertThat(rule.verdict()).isEqualTo(SkipDecision.Verdict.MATCHED);
                    assertThat(rule.pointerIfKnown()).contains("/selections/milestone/skipRules/0");
                });
        assertThat(fieldOf(report.update(), "title").value().asText())
                .as("stopping at the verdict shows silence where silence is the symptom: an inverted"
                        + " rule raises nothing and is indistinguishable from a working one")
                .isEqualTo("Crash");
    }

    @Test
    void everyLinkOfAFlowWithNoPairsIsAwaitingItsCounterpartRatherThanFailing() {
        DryRunReport report = reportOf(run(DryRunFixture.serving(EPIC), RecordUnderTest.byId("7")));

        assertThat(report.links())
                .singleElement()
                .satisfies(link -> {
                    assertThat(link.canonField()).isEqualTo("parent");
                    assertThat(link.target()).isEqualTo("42");
                    assertThat(link.status()).isEqualTo(LinkStatus.AWAITING_COUNTERPART);
                });
    }

    @Test
    void aRuleNobodyCouldEvaluateIsSaidSoSeparatelyFromOneThatDidNotMatch() {
        String withABrokenRule = DOCUMENT.replace(
                "{\"condition\": \"`System.WorkItemType` = 'Bug'\", \"appliesTo\": \"toOwn\"}",
                // $mapEnum() in a rule has no address at all — a rule belongs to no
                // canonical field and to no direction of one (MAP-3.10) — so it
                // raises on every record. Which is what this test needs: a rule
                // nobody can evaluate, for a reason that survived the withdrawal
                // of named tables.
                "{\"condition\": \"$mapEnum(`System.State`) = 'x'\"}");

        DryRunOutcome outcome = DryRunFixture.serving(EPIC).dryRun().run(new DryRunRequest(
                FLOW, json(withABrokenRule), "milestone", SideLabel.A, RecordUnderTest.byId("7")));

        DryRunReport report = reportOf(outcome);
        assertThat(report.skip().suppressed())
                .as("a rule nobody could evaluate must not filter out what it was pointed at")
                .isFalse();
        assertThat(report.skip().rules()).singleElement().satisfies(rule -> {
            assertThat(rule.verdict())
                    .as("read as 'did not match', nobody ever learns the rule is not in force")
                    .isEqualTo(SkipDecision.Verdict.UNDECIDED);
            assertThat(rule.detail()).isNotNull();
        });
    }

    @Test
    void anIdentifierThatSelectsSeveralPairsIsAmbiguousRatherThanWaiting() {
        DryRunReport report = reportOf(DryRunFixture.serving(EPIC)
                .withAmbiguousLinkTargets(List.of("milestone", "epic"))
                .dryRun()
                .run(new DryRunRequest(
                        FLOW, json(DOCUMENT), "milestone", SideLabel.A, RecordUnderTest.byId("7"))));

        assertThat(report.links()).singleElement().satisfies(link -> {
            assertThat(link.status())
                    .as("the first ends when a counterpart is created; this one never resolves")
                    .isEqualTo(LinkStatus.MATCH_AMBIGUOUS);
            assertThat(link.target()).isEqualTo("42");
            assertThat(link.selections()).containsExactly("milestone", "epic");
        });
    }

    @Test
    void aRecordTheSystemDoesNotHaveIsSaidToBeAbsentAndNoPatchIsInvented() {
        assertThat(run(DryRunFixture.servingNothing(), RecordUnderTest.byId("7")))
                .isInstanceOfSatisfying(DryRunOutcome.RecordNotFound.class,
                        absent -> assertThat(absent.id()).isEqualTo("7"));
    }

    @Test
    void aRefusalOnCredentialsIsNeverReadAsAnAbsentRecord() {
        assertThat(run(DryRunFixture.refusingEveryRead(), RecordUnderTest.byId("7")))
                .as("CONN-21: the one wrong answer that reaches the platform as a coherent"
                        + " 'the record is gone'")
                .isInstanceOf(DryRunOutcome.AccessDenied.class);
    }

    @Test
    void aRefusalOnReadingTheHistoryIsClassifiedLikeARefusalOnReadingTheRecord() {
        assertThat(run(DryRunFixture.servingButRefusingHistory(EPIC), RecordUnderTest.byId("7")))
                .as("the creation draft is built from the first revision, so the run reads the"
                        + " history too; unclassified, that refusal loses the shape in which an"
                        + " operator could tell rights from a system that is down (CONN-21)")
                .isInstanceOf(DryRunOutcome.AccessDenied.class);
    }

    @Test
    void aSystemThatDidNotAnswerIsTheThirdOutcomeAndNotOneOfTheOtherTwo() {
        assertThat(run(DryRunFixture.notAnswering(), RecordUnderTest.byId("7")))
                .as("«записи нет», «в доступе отказано» и «система не ответила» ведут оператора в"
                        + " три разных места; слитые в один отказ, они отправляют его не туда")
                .isInstanceOf(DryRunOutcome.SystemUnavailable.class);
    }

    @Test
    void aSelectionTheFlowDoesNotSynchronizeIsRefusedByName() {
        DryRunOutcome outcome = DryRunFixture.serving(EPIC).dryRun().run(new DryRunRequest(
                FLOW, json(DOCUMENT), "epic", SideLabel.A, RecordUnderTest.byId("7")));

        assertThat(outcome).isInstanceOfSatisfying(DryRunOutcome.UnknownSelection.class,
                unknown -> assertThat(unknown.selection()).isEqualTo("epic"));
    }

    @Test
    void aSideNamingAConnectorThisDeploymentDoesNotServeIsRefusedByName() {
        DryRunOutcome outcome = DryRunFixture.servingNoConnectorAtAll().dryRun().run(new DryRunRequest(
                FLOW, json(DOCUMENT), "milestone", SideLabel.A, RecordUnderTest.byId("7")));

        assertThat(outcome).isInstanceOfSatisfying(DryRunOutcome.UnservedConnector.class,
                unserved -> assertThat(unserved.connector()).isEqualTo("tfs"));
    }

    @Test
    void theRecordComesBackExactlyAsTheSystemAnsweredIt() {
        String withASuspiciousName = """
                {"System.WorkItemType": "Task", "System.Title": "x", "apiToken": "s3cr3t"}
                """;

        DryRunReport report = reportOf(
                run(DryRunFixture.serving(withASuspiciousName), RecordUnderTest.byId("7")));

        assertThat(report.nativeRecord().path("apiToken").asText())
                .as("the heuristic is addressed to storage, where a refusal body outlives the cycle"
                        + " (D91); a run that hid a field would show a patch that is not the real one")
                .isEqualTo("s3cr3t");
    }

    private static FieldReport fieldOf(List<FieldReport> fields, String canonField) {
        return fields.stream()
                .filter(field -> field.canonField().equals(canonField))
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                        "no field '" + canonField + "' among " + fields.stream()
                                .map(FieldReport::canonField).toList()));
    }

    private static JsonNode json(String text) {
        try {
            return MAPPER.readTree(text);
        } catch (Exception e) {
            throw new IllegalArgumentException(text, e);
        }
    }
}
