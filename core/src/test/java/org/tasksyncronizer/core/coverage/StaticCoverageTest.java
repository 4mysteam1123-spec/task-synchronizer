package org.tasksyncronizer.core.coverage;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The half of coverage that follows from the document alone, at the cost of no
 * reads at all (COV-10).
 *
 * <p>Answered separately from what an enumeration accumulates, by the same
 * argument that kept a selection-wide summary out of the dry run (DRY-15): an
 * action costing nothing and an action costing a whole selection's worth of
 * reads are not offered as one, or nobody can tell which one they are about to
 * spend.
 */
class StaticCoverageTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    @DisplayName("COV-10.1: a field no direction can carry is named, and costs no read to find")
    void aFieldNoDirectionCanCarryIsNamed() {
        StaticCoverage coverage = StaticCoverage.of(envelope("""
                {"sides": {"A": {"connector": "own-system", "own": true},
                           "B": {"connector": "jira"}},
                 "selections": {"task": {"mappings": {
                    "A": {"enumMap": {},
                          "canonFields": {"title": {"kind": "scalar"}},
                          "read": {"title": "name"},
                          "write": {"title": "name"}},
                    "B": {"enumMap": {},
                          "canonFields": {"title": {"kind": "scalar"},
                                          "watchers": {"kind": "scalar"}},
                          "read": {"title": "summary", "watchers": "watcherList"},
                          "write": {"title": "summary"}}}}}}"""));

        assertThat(coverage.selections()).singleElement().satisfies(selection -> {
            assertThat(selection.selection()).isEqualTo("task");
            assertThat(selection.carriedByNoDirection())
                    .as("B reads it and A declares nothing for it, so no direction of the"
                            + " flow can carry it — the only outcome it can produce is"
                            + " 'nothing was done', repeated every cycle for ever")
                    .containsExactly("watchers");
            assertThat(selection.carriedByNoDirection()).doesNotContain("title");
        });
    }

    @Test
    @DisplayName("APL-13.4: поле, которое несло только закрытое признаком направление, названо так же, как сравнение его читает")
    void aFieldOnlyAClosedDirectionCouldCarryIsCarriedByNoDirection() {
        StaticCoverage coverage = StaticCoverage.of(envelope("""
                {"sides": {"A": {"connector": "own-system", "own": true, "polled": false},
                           "B": {"connector": "jira"}},
                 "selections": {"task": {"mappings": {
                    "A": {"enumMap": {},
                          "canonFields": {"title": {"kind": "scalar"}, "label": {"kind": "scalar"}},
                          "read": {"title": "name", "label": "tag"},
                          "write": {"title": "name"}},
                    "B": {"enumMap": {},
                          "canonFields": {"title": {"kind": "scalar"}, "label": {"kind": "scalar"}},
                          "read": {"title": "summary"},
                          "write": {"title": "summary", "label": "tag"}}}}}}"""));

        assertThat(coverage.selections()).singleElement().satisfies(selection ->
                assertThat(selection.carriedByNoDirection())
                        .as("`label` едет только из неопрашиваемой стороны, и сравнение его не читает"
                                + " (APL-13.4); ответ документа об этом поле обязан быть тем же, а"
                                + " не вторым правилом, которое признака не знает")
                        .containsExactly("label"));
    }

    @Test
    @DisplayName("COV-10.1: a field a side declares but never writes is named against that side")
    void aFieldASideDeclaresButNeverWritesIsNamed() {
        StaticCoverage coverage = StaticCoverage.of(envelope("""
                {"sides": {"A": {"connector": "own-system", "own": true},
                           "B": {"connector": "jira"}},
                 "selections": {"task": {"mappings": {
                    "A": {"enumMap": {},
                          "canonFields": {"title": {"kind": "scalar"},
                                          "createdAt": {"kind": "scalar"}},
                          "read": {"title": "name", "createdAt": "created"},
                          "write": {"title": "name"}},
                    "B": {"enumMap": {},
                          "canonFields": {"title": {"kind": "scalar"},
                                          "createdAt": {"kind": "scalar"}},
                          "read": {"title": "summary", "createdAt": "created"},
                          "write": {"title": "summary"}}}}}}"""));

        assertThat(coverage.selections()).singleElement().satisfies(selection ->
                assertThat(selection.notWritten())
                        .as("declared on both sides and writable on neither: read, canonized,"
                                + " compared, and carried nowhere")
                        .containsExactlyInAnyOrder(
                                new StaticCoverage.UnwrittenField(SideLabel.A, "createdAt"),
                                new StaticCoverage.UnwrittenField(SideLabel.B, "createdAt")));
    }

    @Test
    @DisplayName("COV-10: a document whose every field travels both ways names nothing")
    void aDocumentWhoseEveryFieldTravelsNamesNothing() {
        StaticCoverage coverage = StaticCoverage.of(envelope("""
                {"sides": {"A": {"connector": "own-system", "own": true},
                           "B": {"connector": "jira"}},
                 "selections": {"task": {"mappings": {
                    "A": {"enumMap": {}, "canonFields": {"title": {"kind": "scalar"}},
                          "read": {"title": "name"}, "write": {"title": "name"}},
                    "B": {"enumMap": {}, "canonFields": {"title": {"kind": "scalar"}},
                          "read": {"title": "summary"}, "write": {"title": "summary"}}}}}}"""));

        assertThat(coverage.selections()).singleElement().satisfies(selection -> {
            assertThat(selection.carriedByNoDirection()).isEmpty();
            assertThat(selection.notWritten()).isEmpty();
        });
    }

    private static FlowConfigEnvelope envelope(String json) {
        return FlowConfigEnvelope.of(read(json));
    }

    private static JsonNode read(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (Exception e) {
            throw new IllegalArgumentException(json, e);
        }
    }
}
