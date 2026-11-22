package org.tasksyncronizer.app;

import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * The fixture of the flow over the {@code ALM-Support} team project: one work
 * item type of its selection, and there is one (TSA-7).
 *
 * <p>The scenario itself is {@link TypeReadinessTest}'s and shared with every
 * flow of this pair. <b>The smallness of the selection is not a reason to count
 * the flow ready sooner</b> (TSA-7): one type still means one green run, and the
 * composition check and the replacement list are as binding here as in the flow
 * over 455 fields.
 *
 * <p><b>The fixture pins three things a green run would otherwise not touch.</b>
 * {@code status} is asserted because the composite key is this flow's most
 * questionable inheritance — with one type in the selection there is nothing for
 * the type half to tell apart <em>inside</em> this flow, and a fixture that left
 * the field out would run green while proving nothing: a key assembled from a
 * missing part resolves an address no dictionary has, the field is dropped from
 * the draft, the record is still created and the pair still reaches
 * {@code SYNCED}. {@code estimation} is asserted because two registry rows name
 * it for this one card and the document had to choose between them outright,
 * which no composition check can see. And {@code storyPoints} is asserted beside
 * it, carrying the field {@code estimation} did <em>not</em> take — the whole
 * claim of that narrowing being that the value is not lost.
 */
class AlmTypeReadinessTest extends TypeReadinessTest {

    @Override
    Set<String> codesEveryFixtureMustProve() {
        return Set.of("status", "estimation", "storyPoints");
    }

    @Override
    Stream<TypeFixture> fixtures() {
        return Stream.of(
                new TypeFixture("5.1 ALM_ISS", "Issue", "issue",
                        Map.of("KL.IssueType", "Incident",
                                "KL.IncidentCategory", "Service degradation",
                                "System.State", "Active",
                                // Реестр называет `estimation` двумя полями у этой карточки;
                                // документ читает первое, а второе несёт `storyPoints`.
                                "Microsoft.VSTS.Scheduling.OriginalEstimate", "16",
                                "Microsoft.VSTS.Scheduling.StoryPoints", "3"),
                        Map.of("issueType", Map.of("Issue/Incident", "ISSUE-TYPE-INCIDENT"),
                                "incidentCategory",
                                Map.of("Service degradation", "CATEGORY-DEGRADATION"),
                                // Ключ статуса составной и у единственного типа выборки:
                                // форма принадлежит паре коннекторов, а не потоку (TSA-4).
                                "status", Map.of("Issue/Active", "issue.inProgress")),
                        Map.of("issueType", "ISSUE-TYPE-INCIDENT",
                                "incidentCategory", "CATEGORY-DEGRADATION",
                                "status", "issue.inProgress",
                                "estimation", "16",
                                "storyPoints", "3")));
    }

    @Override
    ObjectNode document() {
        return ShippedFlow.almDocument();
    }

    @Override
    String selectionLabel() {
        return ShippedFlow.ALM_SELECTION;
    }

    @Override
    String readme() {
        return ShippedFlow.almReadme();
    }

    @Override
    String teamProject() {
        return "ALM-Support";
    }

    @Override
    String areaPath() {
        return "ALM-Support\\Общая";
    }

    @Override
    String spaceCode() {
        return "SPACE-ALM-SUPPORT";
    }
}
