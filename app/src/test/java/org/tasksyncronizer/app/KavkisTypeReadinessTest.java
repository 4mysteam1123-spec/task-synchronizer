package org.tasksyncronizer.app;

import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.Map;
import java.util.stream.Stream;

/**
 * The fixtures of the flow over the {@code KAVKIS} team project: one work item
 * type of its selection each (TSK-5), with fields belonging to that type's card
 * and to none of the other five.
 *
 * <p>The scenario itself is {@link TypeReadinessTest}'s and shared with every
 * flow of this pair.
 *
 * <p><b>Four of the six fixtures also pin a branch of a conditional entry.</b>
 * The registry answers {@code dueDate} with four different TFS fields across
 * these six cards and {@code estimation} with two, so a fixture that did not
 * carry them would leave the branching proved by the composition check alone —
 * and that check reads the document, not what a record becomes. A branch taken
 * by the wrong type loses a date silently, which is exactly the failure a green
 * composition check cannot see.
 */
class KavkisTypeReadinessTest extends TypeReadinessTest {

    @Override
    Stream<TypeFixture> fixtures() {
        return Stream.of(
                new TypeFixture("5.1 REQ", "Requirement", "requirement",
                        Map.of("KL.Analysis_HLE", "12.5",
                                "KL.Applicability", "Global",
                                // `Requirement` — единственный из шести типов, у кого
                                // оценка читается из `Size`, а не из `OriginalEstimate`.
                                "Microsoft.VSTS.Scheduling.Size", "8"),
                        Map.of("applicability", Map.of("Global", "APPLICABILITY-GLOBAL")),
                        Map.of("analysisHLE", "12.5",
                                "applicability", "APPLICABILITY-GLOBAL",
                                "estimation", "8")),

                new TypeFixture("5.2 CHR", "Change Request", "changeRequest",
                        Map.of("KL.AMRRobotTag", "amr-42",
                                // `HTML` переносится как есть, без правила нормализации.
                                "Microsoft.VSTS.CMMI.ImpactOnTest", "<p>Регресс по API</p>",
                                "Microsoft.VSTS.Scheduling.OriginalEstimate", "16"),
                        Map.of(),
                        Map.of("amrRobotTag", "amr-42",
                                "impactOnTest", "<p>Регресс по API</p>",
                                "estimation", "16")),

                new TypeFixture("5.3 KAV_TSK", "Task", "task",
                        Map.of("Microsoft.VSTS.CMMI.TaskType", "Development",
                                "KL.ImpactOnAMDR", "Yes",
                                // У `Task` карточка объявляет и `FinishDate`, и
                                // `ExpectedResolveDate`; под `dueDate` читается первое.
                                "Microsoft.VSTS.Scheduling.FinishDate", "2026-11-20T00:00:00Z"),
                        Map.of("taskType", Map.of("Development", "TASK-TYPE-DEV"),
                                "impactOnAMDR", Map.of("Yes", "IMPACT-YES")),
                        Map.of("taskType", "TASK-TYPE-DEV",
                                "impactOnAMDR", "IMPACT-YES",
                                "dueDate", "2026-11-20T00:00:00Z")),

                new TypeFixture("5.4 KAV_BUG", "Bug", "bug",
                        Map.of("KL.BC.ParentProject", "KAVKIS-CORE",
                                "KL.AnalysisDone", "Yes",
                                "KL.RND.ExpectedResolveDate", "2026-10-05T00:00:00Z"),
                        Map.of("analysisDone", Map.of("Yes", "ANALYSIS-DONE-YES")),
                        Map.of("parentProject", "KAVKIS-CORE",
                                "analysisDone", "ANALYSIS-DONE-YES",
                                "dueDate", "2026-10-05T00:00:00Z")),

                new TypeFixture("5.5 KAV_ISS", "Issue", "issue",
                        Map.of("KL.CustomerName", "Contoso",
                                "KL.EscalationLevel", "L2",
                                "Microsoft.VSTS.Scheduling.DueDate", "2026-09-30T00:00:00Z"),
                        Map.of("escalationLevel", Map.of("L2", "ESCALATION-L2")),
                        Map.of("customerName", "Contoso",
                                "escalationLevel", "ESCALATION-L2",
                                "dueDate", "2026-09-30T00:00:00Z")),

                new TypeFixture("5.6 KAV_FTR", "Feature", "feature",
                        Map.of("Microsoft.VSTS.Common.BusinessValue", "100",
                                "Microsoft.VSTS.Common.Triage", "Triaged",
                                "Microsoft.VSTS.Scheduling.TargetDate", "2027-01-15T00:00:00Z"),
                        Map.of("triage", Map.of("Triaged", "TRIAGE-DONE")),
                        Map.of("businessValue", "100",
                                "triage", "TRIAGE-DONE",
                                "dueDate", "2027-01-15T00:00:00Z")));
    }

    @Override
    ObjectNode document() {
        return ShippedFlow.kavkisDocument();
    }

    @Override
    String selectionLabel() {
        return ShippedFlow.KAVKIS_SELECTION;
    }

    @Override
    String readme() {
        return ShippedFlow.kavkisReadme();
    }

    @Override
    String teamProject() {
        return "KAVKIS";
    }

    @Override
    String areaPath() {
        return "KAVKIS\\Общая";
    }

    @Override
    String spaceCode() {
        return "SPACE-KAVKIS";
    }
}
