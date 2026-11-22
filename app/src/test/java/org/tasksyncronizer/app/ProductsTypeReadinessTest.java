package org.tasksyncronizer.app;

import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.Map;
import java.util.stream.Stream;

/**
 * TSP-12 for the seven types of the {@code Products} team project: the scenario
 * lives in {@link TypeReadinessTest}, and this class supplies the fixtures.
 */
class ProductsTypeReadinessTest extends TypeReadinessTest {

    @Override
    ObjectNode document() {
        return ShippedFlow.productsDocument();
    }

    @Override
    String readme() {
        return ShippedFlow.flowReadme();
    }

    @Override
    String selectionLabel() {
        return ShippedFlow.SELECTION;
    }

    @Override
    String teamProject() {
        return "Products";
    }

    @Override
    String areaPath() {
        return "Products\\Общая";
    }

    @Override
    String spaceCode() {
        return "SPACE-PRODUCTS";
    }

    @Override
    Stream<TypeFixture> fixtures() {
        return Stream.of(
                new TypeFixture("7.2 PRD", "Product or Program", "productOrProgram",
                        Map.of("KL.TFS_Project", "PRODUCTS-CORE",
                                "KL.DeferBugGroup", "core-triage",
                                "KL.DaysForReleaseDecision", "5"),
                        Map.of("daysForReleaseDecision", Map.of("5", "FIVE_DAYS")),
                        Map.of("tfsProject", "PRODUCTS-CORE",
                                "deferBugGroup", "core-triage",
                                "daysForReleaseDecision", "FIVE_DAYS")),

                new TypeFixture("7.3 MAJ", "Major Version", "majorVersion",
                        Map.of("KL.Version", "12.4",
                                "KL.DevMajorVersion", "12.4.0-dev",
                                "Microsoft.VSTS.Scheduling.TargetDate", "2026-12-01T00:00:00Z",
                                "Microsoft.VSTS.Common.Risk", "2 - Medium"),
                        Map.of("risk", Map.of("2 - Medium", "RISK-MEDIUM")),
                        Map.of("version", "12.4",
                                "devMajorVersion", "12.4.0-dev",
                                // A code answered by different TFS fields in
                                // different types: `Major Version` is the one of
                                // the seven that answers it with TargetDate.
                                "dueDate", "2026-12-01T00:00:00Z",
                                "risk", "RISK-MEDIUM")),

                new TypeFixture("7.4 PRL", "Product Release", "productRelease",
                        Map.of("KL.ActiveBugsQuery", "Shared Queries/Active bugs",
                                "KL.ActiveCertificatesTill", "2027-03-31T00:00:00Z",
                                "KL.BetaWasReleased", "Yes",
                                "Microsoft.VSTS.Scheduling.FinishDate", "2026-11-15T00:00:00Z"),
                        Map.of("betaWasReleased", Map.of("Yes", "YES")),
                        Map.of("activeBugsQuery", "Shared Queries/Active bugs",
                                "activeCertificatesTill", "2027-03-31T00:00:00Z",
                                "betaWasReleased", "YES",
                                "dueDate", "2026-11-15T00:00:00Z")),

                new TypeFixture("7.5 APP", "Application", "application",
                        Map.of("KL.Application_platform", "Android",
                                "KL.ApplicationBacklog", "APP-BACKLOG-1",
                                "KL.ApplicationLifecycle", "Active"),
                        Map.of("applicationLifecycle", Map.of("Active", "LIFECYCLE-ACTIVE")),
                        Map.of("applicationPlatform", "Android",
                                "applicationBacklog", "APP-BACKLOG-1",
                                "applicationLifecycle", "LIFECYCLE-ACTIVE")),

                new TypeFixture("7.1 MST", "Milestone", "milestone",
                        Map.of("KL.BuildsNumber", "5.2.0.417",
                                "KL.App", "KIS",
                                "KL.MilestonesType", "Technical Preview"),
                        Map.of("milestonesType", Map.of("Technical Preview", "technicalPreview")),
                        Map.of("buildsNumber", "5.2.0.417",
                                "app", "KIS",
                                "milestonesType", "technicalPreview")),

                new TypeFixture("7.6 CRT", "Certificate of Compatibility",
                        "certificateOfCompatibility",
                        Map.of("KL.CertificateStartDate", "2026-09-01T00:00:00Z",
                                "KL.RequestedProducts", "KIS, KES",
                                "KL.TechnicalPartners", "Contoso",
                                "Microsoft.VSTS.Common.Discipline", "Test"),
                        Map.of("discipline", Map.of("Test", "DISCIPLINE-TEST")),
                        Map.of("certificateStartDate", "2026-09-01T00:00:00Z",
                                "requestedProducts", "KIS, KES",
                                "technicalPartners", "Contoso",
                                "discipline", "DISCIPLINE-TEST")),

                new TypeFixture("7.7 SRV", "Service", "service",
                        Map.of("KL.BasicPlannedDate", "2026-10-01T00:00:00Z",
                                "KL.AreaPathForISYRisks", "Products\\Risks",
                                "KL.Applicability", "Global"),
                        Map.of("applicability", Map.of("Global", "APPLICABILITY-GLOBAL")),
                        Map.of("basicPlannedDate", "2026-10-01T00:00:00Z",
                                "areaPathForISYRisks", "Products\\Risks",
                                "applicability", "APPLICABILITY-GLOBAL")));
    }
}
