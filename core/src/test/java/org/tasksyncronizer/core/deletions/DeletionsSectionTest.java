package org.tasksyncronizer.core.deletions;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.ConfigViolation;
import org.tasksyncronizer.core.flowconfig.DeployedConnectors;
import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.flowconfig.FlowConfigValidator;
import org.tasksyncronizer.core.flowconfig.SectionLevel;
import org.tasksyncronizer.core.flowconfig.SectionSchemaRegistry;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tasks 6.1–6.3: the one thing this capability declares in a flow's document —
 * that this flow carries deletions (DEL-13) — and the two things it deliberately
 * does not (DEL-6.1).
 *
 * <p><b>Off unless declared, for the reason the platform has now chosen this
 * shape three times</b> ({@code replayUpdateRevisions},
 * a declared {@code restore}): the cost of being wrong is
 * unrecoverable. The four flows this repository configures say nothing about
 * deletions, so a capability that were on by default would start erasing
 * records in the receiving system on the first tick after a release.
 */
class DeletionsSectionTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final FlowConfigValidator validator = new FlowConfigValidator(
            SectionSchemaRegistry.of(DeletionsSections.DELETIONS), DeployedConnectors.unknown());

    @Test
    @DisplayName("DEL-13: the declaration is a flow-level section under this capability's own key")
    void theSectionIsRegisteredPerFlowUnderItsOwnReservedKey() {
        assertThat(DeletionsSections.DELETIONS.key()).isEqualTo(DeletionsSections.DELETIONS_KEY);
        assertThat(DeletionsSections.DELETIONS.level())
                .as("a flow carries deletions or does not; today every flow has one selection, so"
                        + " the difference is latent, and a flow whose selections disagree about"
                        + " the meaning of a deletion has to be split")
                .isEqualTo(SectionLevel.FLOW);
    }

    @Test
    @DisplayName("DEL-13.1: a flow that declares nothing carries no deletion")
    void aFlowThatDeclaresNothingIsOff() {
        assertThat(DeletionsSettings.of(envelopeOf(document(""))).transferDeletions()).isFalse();
    }

    @Test
    @DisplayName("DEL-13.2: a flow that declares it gets it")
    void aDeclaredFlagIsReadBack() {
        JsonNode document = document("""
                "deletions": {"transferDeletions": true},""");

        assertThat(validator.validate(document)).isEmpty();
        assertThat(DeletionsSettings.of(envelopeOf(document)).transferDeletions()).isTrue();
    }

    @Test
    @DisplayName("DEL-13.1: declared false explicitly is the same as not declared at all")
    void anExplicitFalseIsTheDefault() {
        JsonNode document = document("""
                "deletions": {"transferDeletions": false},""");

        assertThat(validator.validate(document)).isEmpty();
        assertThat(DeletionsSettings.of(envelopeOf(document)).transferDeletions()).isFalse();
    }

    @Test
    @DisplayName("the section says what it is for, so a section carrying nothing is refused")
    void aSectionWithoutTheFlagIsRefused() {
        // Presence and meaning are made to coincide. Left optional, a section
        // that says nothing would have to be read as one of the two, and either
        // reading is wrong somewhere: as "on" it turns an unrecoverable
        // capability on by accident, as "off" it accepts a declaration that
        // declares nothing and schedules no pass for a flow whose author
        // believes it does (DEL-13.2).
        assertThat(validator.validate(document("\"deletions\": {},"))).isNotEmpty();
    }

    @Test
    @DisplayName("DEL-6.1: the reconciliation interval is not a key of this section")
    void anIntervalDeclaredHereIsRefusedByName() {
        List<ConfigViolation> violations = validator.validate(document("""
                "deletions": {"transferDeletions": true, "reconciliationInterval": "PT24H"},"""));

        assertThat(violations).isNotEmpty();
        assertThat(violations.toString())
                .as("how often these nodes read an external system is the same question CD-13"
                        + " answers for the poll interval, and it has one answer")
                .contains("reconciliationInterval");
    }

    @Test
    @DisplayName("DEL-6.1: neither is its read budget")
    void aBudgetDeclaredHereIsRefusedByName() {
        assertThat(validator.validate(document("""
                "deletions": {"transferDeletions": true, "readBudget": 500},""")).toString())
                .contains("readBudget");
    }

    @Test
    @DisplayName("the flag is a boolean, and a string that reads like one is not one")
    void aNonBooleanFlagIsRefused() {
        assertThat(validator.validate(document("""
                "deletions": {"transferDeletions": "true"},"""))).isNotEmpty();
    }

    private static FlowConfigEnvelope envelopeOf(JsonNode document) {
        return FlowConfigEnvelope.of(document);
    }

    private static JsonNode document(String flowSections) {
        return read("""
                {"sides": {"A": {"connector": "own-system", "own": true},
                           "B": {"connector": "jira"}},
                 %s
                 "selections": {"task": {}}}"""
                .formatted(flowSections));
    }

    private static JsonNode read(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
