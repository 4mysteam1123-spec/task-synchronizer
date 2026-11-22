package org.tasksyncronizer.connectors.mstfs;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.ConnectorException;
import org.tasksyncronizer.core.connector.ScopeDescriptor;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Task 5.3: the selection a flow declares for its TFS side, as this connector
 * reads it (D-T7, TFS-6).
 *
 * <p>The whole of this is client-side: nothing here issues a request, which is
 * itself the point of TFS-6.2 — a side that declared no selection is refused
 * before a single call goes out.
 */
class MsTfsScopeTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static ScopeDescriptor scope(String teamProject) {
        return ScopeDescriptor.of(JSON.createObjectNode().put("teamProject", teamProject));
    }

    @Test
    @DisplayName("TFS-6.1: a scope naming a team project compiles to a predicate on it")
    void aTeamProjectCompilesToAPredicate() {
        MsTfsScope parsed = MsTfsScope.of(scope("Contoso"));

        assertThat(parsed.whereClause()).isEqualTo("[System.TeamProject] = 'Contoso'");
    }

    @Test
    @DisplayName("TFS-6.3: a selection may span several work item types")
    void severalWorkItemTypesAreOneSelection() {
        ObjectNode declared = JSON.createObjectNode().put("teamProject", "Contoso");
        declared.putArray("workItemTypes").add("Bug").add("Task");

        assertThat(MsTfsScope.of(ScopeDescriptor.of(declared)).whereClause())
                .isEqualTo("[System.TeamProject] = 'Contoso'"
                        + " AND [System.WorkItemType] IN ('Bug', 'Task')");
    }

    @Test
    @DisplayName("a scope naming no work item type reads every type in its team project")
    void noWorkItemTypeReadsThemAll() {
        assertThat(MsTfsScope.of(scope("Contoso")).whereClause()).doesNotContain("System.WorkItemType");
    }

    @Test
    @DisplayName("area and iteration narrow by subtree, which is what UNDER means to WIQL")
    void areaAndIterationNarrowBySubtree() {
        ObjectNode declared = JSON.createObjectNode()
                .put("teamProject", "Contoso")
                .put("areaPath", "Contoso\\Payments")
                .put("iterationPath", "Contoso\\2026\\Q3");

        assertThat(MsTfsScope.of(ScopeDescriptor.of(declared)).whereClause())
                .isEqualTo("[System.TeamProject] = 'Contoso'"
                        + " AND [System.AreaPath] UNDER 'Contoso\\Payments'"
                        + " AND [System.IterationPath] UNDER 'Contoso\\2026\\Q3'");
    }

    @Test
    @DisplayName("the flow's own fragment is parenthesized, because OR is a real WIQL operator")
    void theFlowsFragmentIsParenthesized() {
        ObjectNode declared = JSON.createObjectNode()
                .put("teamProject", "Contoso")
                .put("filter", "[System.State] = 'Active' OR [System.State] = 'New'");

        assertThat(MsTfsScope.of(ScopeDescriptor.of(declared)).whereClause())
                .isEqualTo("[System.TeamProject] = 'Contoso'"
                        + " AND ([System.State] = 'Active' OR [System.State] = 'New')");
    }

    @Test
    @DisplayName("a quote inside a declared value is escaped rather than ending the literal")
    void aQuoteInAValueIsEscaped() {
        assertThat(MsTfsScope.of(scope("O'Brien")).whereClause())
                .isEqualTo("[System.TeamProject] = 'O''Brien'");
    }

    @Test
    @DisplayName("TFS-6.2: the empty descriptor a side without a selection produces is refused, naming what it needs")
    void theEmptyDescriptorIsRefused() {
        assertThatThrownBy(() -> MsTfsScope.of(ScopeDescriptor.everything()))
                .isInstanceOf(ConnectorException.class)
                .hasMessageContaining("teamProject");
    }

    @Test
    @DisplayName("TFS-6.1: a scope with no team project is refused rather than widened to the collection")
    void aScopeWithoutATeamProjectIsRefused() {
        ObjectNode declared = JSON.createObjectNode();
        declared.putArray("workItemTypes").add("Bug");

        assertThatThrownBy(() -> MsTfsScope.of(ScopeDescriptor.of(declared)))
                .isInstanceOf(ConnectorException.class)
                .hasMessageContaining("teamProject");
    }

    @Test
    @DisplayName("a setting this connector does not serve is rejected by name, never ignored")
    void anUnknownSettingIsRejectedByName() {
        ObjectNode declared = JSON.createObjectNode()
                .put("teamProject", "Contoso")
                .put("nothing-it-knows", true);

        assertThatThrownBy(() -> MsTfsScope.of(ScopeDescriptor.of(declared)))
                .isInstanceOf(ConnectorException.class)
                .hasMessageContaining("nothing-it-knows");
    }

    @Test
    @DisplayName("TFS-6.4: a fragment that would change what the query selects or how it is ordered is refused")
    void aFragmentTouchingSelectionOrOrderingIsRefused() {
        for (String fragment : new String[]{
                "[System.State] = 'Active' ORDER BY [System.Id] DESC",
                "1 = 1 ASOF '2026-01-01'",
                "[System.State] = 'Active' UNION SELECT [System.Id] FROM WorkItems",
                "[System.State] = 'Active' -- and the rest is a comment"}) {
            ObjectNode declared = JSON.createObjectNode()
                    .put("teamProject", "Contoso")
                    .put("filter", fragment);

            assertThatThrownBy(() -> MsTfsScope.of(ScopeDescriptor.of(declared)))
                    .as("fragment: %s", fragment)
                    .isInstanceOf(ConnectorException.class)
                    .hasMessageContaining("filter");
        }
    }

    @Test
    @DisplayName("a blank or wrongly typed value is refused rather than compiled into an empty literal")
    void aBlankValueIsRefused() {
        assertThatThrownBy(() -> MsTfsScope.of(scope("  ")))
                .isInstanceOf(ConnectorException.class)
                .hasMessageContaining("teamProject");

        assertThatThrownBy(() -> MsTfsScope.of(
                ScopeDescriptor.of(JSON.createObjectNode().put("teamProject", 7))))
                .isInstanceOf(ConnectorException.class)
                .hasMessageContaining("teamProject");
    }

    @Test
    @DisplayName("workItemTypes must be a non-empty array of names: an empty one matches nothing at all")
    void anEmptyWorkItemTypeListIsRefused() {
        ObjectNode declared = JSON.createObjectNode().put("teamProject", "Contoso");
        declared.putArray("workItemTypes");

        assertThatThrownBy(() -> MsTfsScope.of(ScopeDescriptor.of(declared)))
                .isInstanceOf(ConnectorException.class)
                .hasMessageContaining("workItemTypes");
    }

    @Test
    @DisplayName("the team project addresses the request path as well as the predicate")
    void theTeamProjectIsAlsoThePathSegment() {
        assertThat(MsTfsScope.of(scope("Contoso Payments")).teamProject()).isEqualTo("Contoso Payments");
    }

    @Test
    @DisplayName("TFS-20.2: the team project predicate is present whatever else the selection declares")
    void theTeamProjectPredicateIsNeverOmitted() {
        ObjectNode everything = JSON.createObjectNode()
                .put("teamProject", "Contoso")
                .put("areaPath", "Contoso\\Payments")
                .put("iterationPath", "Contoso\\Sprint 4")
                .put("filter", "[System.State] <> 'Removed'");
        everything.putArray("workItemTypes").add("Bug");

        assertThat(MsTfsScope.of(ScopeDescriptor.of(everything)).whereClause())
                .as("it looks like a duplicate of the request path, and removing it as one is invisible:"
                        + " the queries keep answering 200 and simply start returning other projects'"
                        + " work items, which the initial load then pairs")
                .startsWith("[System.TeamProject] = 'Contoso' AND ");
        assertThat(MsTfsScope.of(scope("Contoso")).whereClause())
                .isEqualTo("[System.TeamProject] = 'Contoso'");
    }

    @Test
    @DisplayName("TFS-20.1: and the reason it is not a duplicate, as the collection answered it")
    void theRequestPathDoesNotNarrowTheQuery() {
        // The premise the counts below mean nothing without: both queries went
        // to the SAME `/{team project}/_apis/wit/wiql` path and differ only in
        // the predicate. Left as a comment, a re-record that sent the
        // predicate-less query to the collection root instead would produce the
        // same two counts, pass this test, and prove only that a query with no
        // project in its path returns several projects — which is unsurprising
        // and says nothing about TFS-20. The manifest carries both URLs.
        JsonNode withPredicate = recording("listing/wiql-with-project-predicate.json");
        JsonNode withoutPredicate = recording("listing/wiql-without-project-predicate.json");

        assertThat(withoutPredicate.path("url").asText())
                .as("the two recorded queries were sent to one and the same request path")
                .isEqualTo(withPredicate.path("url").asText());
        assertThat(withPredicate.path("url").asText())
                .as("and that path names the team project, so the path had every chance to narrow it")
                .contains("/_apis/wit/wiql")
                .matches("\\{collectionUrl}/[^/]+/_apis/wit/wiql.*");
        assertThat(withPredicate.path("requestBody").path("query").asText())
                .as("the one that carried the predicate")
                .contains("[System.TeamProject] =");
        assertThat(withoutPredicate.path("requestBody").path("query").asText())
                .as("and the one that did not — the only difference between the two requests")
                .doesNotContain("[System.TeamProject]");

        assertThat(teamProjectsOf("recorded/listing/batch-team-projects-with-predicate.json"))
                .as("with the predicate: one project")
                .hasSize(1);
        assertThat(teamProjectsOf("recorded/listing/batch-team-projects-without-predicate.json"))
                .as("without it, sent to that same project's path: work items of another project too —"
                        + " so the path narrows nothing, and the predicate is the only thing that does")
                .hasSizeGreaterThan(1);
    }

    /** The manifest line for one recorded file — the request that produced it. */
    private static JsonNode recording(String file) {
        try (InputStream stream = MsTfsScopeTest.class.getClassLoader()
                .getResourceAsStream("recorded/manifest.jsonl")) {
            if (stream == null) {
                throw new IllegalStateException("missing recorded manifest");
            }
            for (String line : new String(stream.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)
                    .split("\n")) {
                if (line.isBlank()) {
                    continue;
                }
                JsonNode entry = JSON.readTree(line);
                if (entry.path("file").asText().equals(file)) {
                    return entry;
                }
            }
            throw new IllegalStateException("no manifest entry for " + file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The distinct team projects a recorded batch read came back with. */
    private static List<String> teamProjectsOf(String recorded) {
        try (InputStream stream = MsTfsScopeTest.class.getClassLoader().getResourceAsStream(recorded)) {
            if (stream == null) {
                throw new IllegalStateException("missing recorded response: " + recorded);
            }
            List<String> projects = new ArrayList<>();
            for (JsonNode item : JSON.readTree(stream).path("value")) {
                String project = item.path("fields").path("System.TeamProject").asText();
                if (!project.isBlank() && !projects.contains(project)) {
                    projects.add(project);
                }
            }
            return projects;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
