package org.tasksyncronizer.core.selection;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.ScopeDescriptor;
import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.io.IOException;
import java.io.UncheckedIOException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tasks 2.1-2.4: the one place a declared selection becomes the
 * {@link ScopeDescriptor} the D8 surface already takes.
 *
 * <p>Resolved from {@code (document, selection, side)} and from nothing else.
 * A pass that picked the scope up anywhere but here — a constant at the call
 * site, the other side's subtree — reads records the flow never selected, and
 * nothing about the result says so.
 */
class FlowSelectionTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final ScopeDescriptor WHOLE_SIDE = ScopeDescriptor.everything();

    @Test
    void eachSideOfOneSelectionGetsItsOwnExpressionAndNeverTheOthers() {
        FlowSelection selection = selectionOf("""
                {"task": {"scope": {"A": {"jql": "project = OPS"},
                                        "B": {"filter": {"board": 7}}}}}""", "task");

        assertThat(selection.scopeFor(SideLabel.A).asJson().at("/jql").asText())
                .isEqualTo("project = OPS");
        assertThat(selection.scopeFor(SideLabel.B).asJson().at("/filter/board").asInt())
                .as("a flow reads both of its systems, and each speaks its own query language")
                .isEqualTo(7);
        assertThat(selection.scopeFor(SideLabel.B).asJson().has("jql"))
                .as("handing one side the other's expression is a filter no connector can honour, "
                        + "and the honest ones refuse the whole pass over it")
                .isFalse();
    }

    @Test
    void twoSelectionsOfOneFlowEachGetTheirOwnAndNeverTheOthers() {
        String selections = """
                {"task":   {"scope": {"B": {"type": "task"}}},
                 "defect": {"scope": {"B": {"type": "defect"}}}}""";

        assertThat(selectionOf(selections, "task").scopeFor(SideLabel.B).asJson().at("/type").asText())
                .isEqualTo("task");
        assertThat(selectionOf(selections, "defect").scopeFor(SideLabel.B).asJson().at("/type").asText())
                .as("two selections sharing one scope is exactly the duplicate-pair defect: "
                        + "every record loaded once per selection the flow declares")
                .isEqualTo("defect");
    }

    @Test
    void aSideThatDeclaresNoScopeMeansThatSideInFull() {
        FlowSelection selection = selectionOf("""
                {"task": {"scope": {"A": {"jql": "project = OPS"}}}}""", "task");

        assertThat(selection.scopeFor(SideLabel.B))
                .as("the empty descriptor is what every flow hands its connectors today, so a "
                        + "document with no scope at all behaves exactly as it does now")
                .isEqualTo(WHOLE_SIDE);
    }

    @Test
    void aSelectionThatDeclaresNoSectionMeansBothSidesInFull() {
        FlowSelection selection = selectionOf("""
                {"task": {}}""", "task");

        assertThat(selection.scopeFor(SideLabel.A)).isEqualTo(WHOLE_SIDE);
        assertThat(selection.scopeFor(SideLabel.B)).isEqualTo(WHOLE_SIDE);
    }

    @Test
    void aSelectionTheFlowDoesNotSynchronizeIsNotASelectionAtAll() {
        JsonNode document = flowWith("""
                {"task": {}}""");

        assertThatThrownBy(() -> FlowSelection.of(FlowConfigEnvelope.of(document), "defect"))
                .as("answering 'that side in full' for a selection nobody declared would load a "
                        + "whole external system under a key no configuration mentions")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("defect");
    }

    private static FlowSelection selectionOf(String selections, String selection) {
        return FlowSelection.of(FlowConfigEnvelope.of(flowWith(selections)), selection);
    }

    private static JsonNode flowWith(String selections) {
        return document("""
                {"sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jira"}},
                 "selections": %s}""".formatted(selections));
    }

    private static JsonNode document(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
