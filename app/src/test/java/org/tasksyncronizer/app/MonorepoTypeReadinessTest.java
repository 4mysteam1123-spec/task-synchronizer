package org.tasksyncronizer.app;

import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.pair.PairState;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * TSMR-5 for the seven types of the {@code Monorepo} team project: the scenario
 * lives in {@link TypeReadinessTest}, and this class supplies the fixtures and
 * the two statements that are this project's own.
 *
 * <p><b>Each fixture drives the conditional entry of its own type.</b> Three
 * canonical codes — {@code estimation}, {@code dueDate}, {@code requirementType}
 * — are answered by a different TFS field per type (MAP-19), and the fixtures
 * are picked so that every one of those fields is the one that fires for some
 * type: a mis-wired condition then fails on that type rather than passing
 * everywhere because the fields happen to be empty.
 */
class MonorepoTypeReadinessTest extends TypeReadinessTest {

    @Override
    ObjectNode document() {
        return ShippedFlow.monorepoDocument();
    }

    @Override
    String readme() {
        return ShippedFlow.monorepoReadme();
    }

    @Override
    String selectionLabel() {
        return ShippedFlow.MONOREPO_SELECTION;
    }

    @Override
    String teamProject() {
        return "Monorepo";
    }

    @Override
    String areaPath() {
        return "Monorepo\\Общая";
    }

    @Override
    String spaceCode() {
        return "SPACE-MONOREPO";
    }

    /**
     * {@code status} and nothing else: the three status models are what this
     * flow's own requirement is about (TSMR-3), so a fixture that leaves
     * {@code System.State} out proves nothing about the mechanism while
     * running green.
     */
    @Override
    Set<String> codesEveryFixtureMustProve() {
        return Set.of("status");
    }

    @Override
    Stream<TypeFixture> fixtures() {
        return Stream.of(
                new TypeFixture("5.1 USR", "User Story", "userStory",
                        Map.of("Microsoft.VSTS.Common.AcceptanceCriteria",
                                        "<p>Критерии приёмки</p>",
                                "Microsoft.VSTS.Scheduling.Size", "8",
                                "Microsoft.VSTS.CMMI.RequirementType", "Scenario",
                                "Microsoft.VSTS.Scheduling.FinishDate", "2026-11-02T00:00:00Z",
                                // The five-valued model with `Removed`; `Active`
                                // is drawn from it and from `MONO_TSK`'s
                                // four-valued one, which is what makes the key
                                // composite (TSMR-3).
                                "System.State", "Active"),
                        Map.of("requirementType", Map.of("Scenario", "REQ-SCENARIO"),
                                "status", Map.of("User Story/Active", "ST-US-ACTIVE")),
                        Map.of("acceptanceCriteria", "<p>Критерии приёмки</p>",
                                "status", "ST-US-ACTIVE",
                                // `User Story` is the one type of the seven whose
                                // `estimation` comes from `Size`, and `size`
                                // carries the same field under its own code.
                                "estimation", "8",
                                "size", "8",
                                "requirementType", "REQ-SCENARIO",
                                "dueDate", "2026-11-02T00:00:00Z")),

                new TypeFixture("5.2 EPC", "Epic", "epic",
                        Map.of("Microsoft.VSTS.Scheduling.Effort", "13",
                                "Microsoft.VSTS.Scheduling.TargetDate", "2026-12-15T00:00:00Z",
                                "Microsoft.VSTS.Common.BusinessValue", "100",
                                "Microsoft.VSTS.Common.TimeCriticality", "3",
                                "System.State", "Resolved"),
                        Map.of("status", Map.of("Epic/Resolved", "ST-EPIC-RESOLVED")),
                        Map.of("status", "ST-EPIC-RESOLVED",
                                "estimation", "13",
                                "dueDate", "2026-12-15T00:00:00Z",
                                "businessValue", "100",
                                "timeCriticality", "3")),

                new TypeFixture("5.3 MONO_FTR", "Feature", "monoFeature",
                        Map.of("KL.External_Automation", "<p>Автоматизация</p>",
                                "KL.HLE_days", "12",
                                "KL.FTE_profit", "0.5",
                                // One native field answering two canonical codes:
                                // `requestType` always, `requirementType` because
                                // this is the type whose condition names it.
                                "KL.RequestType", "Business request",
                                "Microsoft.VSTS.Scheduling.Effort", "21",
                                "Microsoft.VSTS.Scheduling.TargetDate", "2027-01-20T00:00:00Z",
                                "System.State", "New"),
                        Map.of("requestType", Map.of("Business request", "RT-BUSINESS"),
                                "requirementType", Map.of("Business request", "REQ-BUSINESS"),
                                "status", Map.of("Feature/New", "ST-FEATURE-NEW")),
                        Map.of("externalAutomation", "<p>Автоматизация</p>",
                                "status", "ST-FEATURE-NEW",
                                "hleDays", "12",
                                "fteProfit", "0.5",
                                "requestType", "RT-BUSINESS",
                                "requirementType", "REQ-BUSINESS",
                                "estimation", "21",
                                "dueDate", "2027-01-20T00:00:00Z")),

                new TypeFixture("5.4 SUP", "Service Desk Request", "serviceDeskRequest",
                        Map.of("KL.ConversationID", "CONV-7781",
                                "KL.CommentsMarking", "внутренний",
                                "KL.AffectedUsers", "ivanov;petrov",
                                "KL.IssueType", "Question",
                                "Microsoft.VSTS.Scheduling.OriginalEstimate", "4",
                                "Microsoft.VSTS.Scheduling.DueDate", "2026-09-30T00:00:00Z",
                                // The four-valued model, and `Proposed` is its
                                // creation state.
                                "System.State", "Proposed"),
                        // `Issue Type` is the card's own list here and the global
                        // list at `MONO_ISS`, so the key names the type (TSMR-6).
                        Map.of("issueType",
                                        Map.of("Service Desk Request/Question", "ISSUE-QUESTION"),
                                "status", Map.of("Service Desk Request/Proposed",
                                        "ST-SDR-PROPOSED")),
                        Map.of("conversationId", "CONV-7781",
                                "status", "ST-SDR-PROPOSED",
                                "commentsMarking", "внутренний",
                                "affectedUsers", "ivanov;petrov",
                                "issueType", "ISSUE-QUESTION",
                                "estimation", "4",
                                "originalEstimate", "4",
                                "dueDate", "2026-09-30T00:00:00Z")),

                new TypeFixture("5.5 MONO_TSK", "Task", "monoTask",
                        Map.of("KL.CurrentEffort", "6.5",
                                "KL.EffortDate", "2026-09-01T00:00:00Z",
                                "Microsoft.VSTS.Common.Discipline", "Development",
                                "Microsoft.VSTS.Scheduling.StoryPoints", "5",
                                "Microsoft.VSTS.Scheduling.FinishDate", "2026-10-05T00:00:00Z",
                                "System.State", "Active"),
                        Map.of("discipline", Map.of("Development", "DISC-DEV"),
                                "status", Map.of("Task/Active", "ST-TASK-ACTIVE")),
                        Map.of("currentEffort", "6.5",
                                "status", "ST-TASK-ACTIVE",
                                "effortDate", "2026-09-01T00:00:00Z",
                                "discipline", "DISC-DEV",
                                "estimation", "5",
                                "storyPoints", "5",
                                "dueDate", "2026-10-05T00:00:00Z")),

                new TypeFixture("5.6 MONO_BUG", "Bug", "monoBug",
                        Map.of("KL.BC.ChildProject", "KAVKIS",
                                // `enum ⚠`: no card declares its values, so it is
                                // carried as a `scalar` and arrives unchanged
                                // (D-P8) — an invented table over an invented
                                // dictionary is what that decision refuses.
                                "KL.BC.ChildBugState", "Active - Approved",
                                "Microsoft.VSTS.Common.Severity", "2 - High",
                                "Microsoft.VSTS.CMMI.HowFound", "Manual testing",
                                "Microsoft.VSTS.Scheduling.StoryPoints", "3",
                                "KL.RND.ExpectedResolveDate", "2026-10-20T00:00:00Z",
                                "System.State", "Resolved"),
                        Map.of("childProject", Map.of("KAVKIS", "PROJ-KAVKIS"),
                                "severity", Map.of("2 - High", "SEV-HIGH"),
                                "howFound", Map.of("Manual testing", "FOUND-MANUAL"),
                                "status", Map.of("Bug/Resolved", "ST-BUG-RESOLVED")),
                        Map.of("childProject", "PROJ-KAVKIS",
                                "status", "ST-BUG-RESOLVED",
                                "childBugState", "Active - Approved",
                                "severity", "SEV-HIGH",
                                "howFound", "FOUND-MANUAL",
                                "estimation", "3",
                                // `Bug` is the only type of the seven whose due
                                // date is a `KL.*` field rather than a scheduling
                                // one.
                                "dueDate", "2026-10-20T00:00:00Z")),

                new TypeFixture("5.7 MONO_ISS", "Issue", "monoIssue",
                        Map.of("KL.SubState", "Analysis",
                                "KL.KL_Resolution", "Fixed",
                                "KL.IncidentCategory", "Question",
                                "KL.SRFID", "SRF-9912",
                                // The two-valued status model: this type declares
                                // `Active` and `Closed` and nothing else.
                                "System.State", "Active",
                                "Microsoft.VSTS.Scheduling.DueDate", "2026-11-11T00:00:00Z"),
                        Map.of("subState", Map.of("Analysis", "SUB-ANALYSIS"),
                                "klResolution", Map.of("Fixed", "RES-FIXED"),
                                "incidentCategory", Map.of("Question", "CAT-QUESTION"),
                                "status", Map.of("Issue/Active", "ST-ISSUE-ACTIVE")),
                        Map.of("subState", "SUB-ANALYSIS",
                                "klResolution", "RES-FIXED",
                                "incidentCategory", "CAT-QUESTION",
                                "srfId", "SRF-9912",
                                "status", "ST-ISSUE-ACTIVE",
                                "dueDate", "2026-11-11T00:00:00Z")));
    }

    @Test
    @DisplayName("TSMR-3.1: one status string in two types gives two canonical values")
    void thesameStatusStringInTwoTypesIsNotOneCanonicalValue() {
        int issue = tfs.seed(teamProject(), "Issue", NOON, Map.of(
                "System.Title", "Проблема в работе",
                "System.State", "Active",
                "System.AreaPath", areaPath()));
        int task = tfs.seed(teamProject(), "Task", NOON, Map.of(
                "System.Title", "Задача в работе",
                "System.State", "Active",
                "System.AreaPath", areaPath()));

        start();
        seedPairDictionary(Map.of("status", Map.of(
                "Issue/Active", "ST-ISSUE-ACTIVE",
                "Task/Active", "ST-TASK-ACTIVE")));
        UUID flowId = Flows.started(context, document());

        await().atMost(Duration.ofSeconds(90)).untilAsserted(() ->
                assertThat(syncedPairs(flowId)).hasSize(2));

        Map<String, String> statusByType = new java.util.LinkedHashMap<>();
        sfera.creationBodies().forEach(created ->
                statusByType.put(created.path("type").asText(), created.path("status").asText()));

        assertThat(statusByType)
                .as("`Active` объявляют все семь типов проекта, но перечни, из которых эта строка"
                        + " взята, разные — двузначный у `Issue`, четырёхзначный у `Task`."
                        + " Простой ключ свёл бы их в одно каноническое значение, и обратный"
                        + " перевод разворачивать было бы не во что (D44, TSMR-3)")
                .containsEntry("monoIssue", "ST-ISSUE-ACTIVE")
                .containsEntry("monoTask", "ST-TASK-ACTIVE");
        assertThat(issue).isNotEqualTo(task);
    }

    @Test
    @DisplayName("TSMR-4: `Removed` is suppressed for the three types that declare it")
    void aRemovedWorkItemOfTheThreeTypesThatDeclareItIsSuppressed() {
        List<String> declaringRemoved = List.of("User Story", "Epic", "Feature");
        declaringRemoved.forEach(type -> tfs.seed(teamProject(), type, NOON, Map.of(
                "System.Title", "Заведено по ошибке: " + type,
                "System.State", "Removed",
                "System.AreaPath", areaPath())));
        int live = tfs.seed(teamProject(), "Task", NOON, Map.of(
                "System.Title", "Настоящая задача",
                "System.AreaPath", areaPath()));

        start();
        seedPairDictionary(Map.of());
        UUID flowId = Flows.started(context, document());

        await().atMost(Duration.ofSeconds(90)).untilAsserted(() ->
                assertThat(pairsInState(flowId, PairState.SKIPPED))
                        .as("`Removed` в TFS означает «заведено по ошибке», а не рабочий статус,"
                                + " и убрать перенесённую запись потом нечем: способности удаления"
                                + " нет. Правило называет три типа, которые этот статус объявляют"
                                + " (TSMR-4)")
                        .hasSize(declaringRemoved.size()));

        await().atMost(Duration.ofSeconds(90)).untilAsserted(() ->
                assertThat(syncedPairs(flowId).stream()
                        .map(pair -> pair.identity().externalIdB()).toList())
                        .as("и подавление не мешает соседней записи: правило — сито,"
                                + " а не остановка загрузки")
                        .containsExactly(String.valueOf(live)));
        assertThat(sfera.creationBodies())
                .as("пары подавлены, а не ошибочны, и записей «Сферы» по ним не создано")
                .hasSize(1);
    }
}
