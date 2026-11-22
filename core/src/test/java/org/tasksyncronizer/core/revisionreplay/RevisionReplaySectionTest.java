package org.tasksyncronizer.core.revisionreplay;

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
 * Task 1.1: the one setting this capability declares in a flow's document
 * (RR-1, D109).
 *
 * <p><b>A section of its own rather than a key inside {@code changeDetection}.</b>
 * Δ answers how far back a poll reaches; this answers whether the history
 * between two polls is carried revision by revision. They sit at the same level
 * and belong to different capabilities, and a key added to somebody else's
 * section is a key whose owner cannot be read off the document.
 */
class RevisionReplaySectionTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final FlowConfigValidator validator = new FlowConfigValidator(
            SectionSchemaRegistry.of(RevisionReplaySections.REVISION_REPLAY),
            DeployedConnectors.unknown());

    @Test
    @DisplayName("RR-1: the flag is declared per selection, under this capability's own key")
    void theFlagIsRegisteredPerSelectionUnderItsOwnReservedKey() {
        assertThat(RevisionReplaySections.REVISION_REPLAY.key())
                .isEqualTo(RevisionReplaySections.REVISION_REPLAY_KEY);
        assertThat(RevisionReplaySections.REVISION_REPLAY.level())
                .as("a flow enables the replay for one selection at a time (D109)")
                .isEqualTo(SectionLevel.SELECTION);
    }

    @Test
    @DisplayName("RR-1.1: a flow that declares nothing replays nothing")
    void theFlagIsFalseWhereNothingDeclaresIt() {
        FlowConfigEnvelope envelope = envelopeOf(document(""));

        assertThat(RevisionReplaySettings.of(envelope, "task").replayUpdateRevisions()).isFalse();
    }

    @Test
    @DisplayName("RR-1: a flow that declares it true gets it")
    void aDeclaredFlagIsReadBack() {
        JsonNode document = document("""
                "revisionReplay": {"replayUpdateRevisions": true}""");

        assertThat(validator.validate(document)).isEmpty();
        assertThat(RevisionReplaySettings.of(envelopeOf(document), "task").replayUpdateRevisions())
                .isTrue();
    }

    @Test
    @DisplayName("RR-1.1: declared false explicitly is the same as not declared at all")
    void anExplicitFalseIsTheDefault() {
        JsonNode document = document("""
                "revisionReplay": {"replayUpdateRevisions": false}""");

        assertThat(validator.validate(document)).isEmpty();
        assertThat(RevisionReplaySettings.of(envelopeOf(document), "task").replayUpdateRevisions())
                .isFalse();
    }

    @Test
    @DisplayName("a key this section does not declare is refused by name, never ignored")
    void anUndeclaredKeyInsideTheSectionIsRefused() {
        List<ConfigViolation> violations = validator.validate(document("""
                "revisionReplay": {"replayUpdateRevisions": true, "revisionsPerBatch": 10}"""));

        assertThat(violations).isNotEmpty();
        assertThat(violations.toString()).contains("revisionsPerBatch");
    }

    @Test
    @DisplayName("the flag is a boolean, and a string that reads like one is not one")
    void aNonBooleanFlagIsRefused() {
        assertThat(validator.validate(document("""
                "revisionReplay": {"replayUpdateRevisions": "true"}""")))
                .isNotEmpty();
    }

    private static FlowConfigEnvelope envelopeOf(JsonNode document) {
        return FlowConfigEnvelope.of(document);
    }

    private static JsonNode document(String selectionSections) {
        return read("""
                {"sides": {"A": {"connector": "own-system", "own": true},
                           "B": {"connector": "jira"}},
                 "selections": {"task": {%s}}}"""
                .formatted(selectionSections));
    }

    private static JsonNode read(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
