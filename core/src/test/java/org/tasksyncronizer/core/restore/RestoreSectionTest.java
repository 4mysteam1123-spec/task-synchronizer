package org.tasksyncronizer.core.restore;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.conflictresolution.DeclaredMasterFacts;
import org.tasksyncronizer.core.conflictresolution.MasterSections;
import org.tasksyncronizer.core.deletions.DeletionsSections;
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
 * Tasks 1.1–1.3: the one thing this capability declares in a flow's document —
 * whether the platform re-creates a record under a new number (RST-1).
 *
 * <p><b>Off unless declared, with the flag required inside the section</b>, the
 * form {@code deletions} chose for the same reason: a restore cannot be undone,
 * and a section present and saying nothing would have to be read as one of the
 * two readings, both wrong somewhere.
 */
class RestoreSectionTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * {@code master} and {@code deletions} are registered beside this one
     * because RST-1.3 is a rule about them: a registry holding only
     * {@code restore} would refuse every document this rule is about for
     * declaring a section nothing owns.
     */
    private final FlowConfigValidator validator = new FlowConfigValidator(
            SectionSchemaRegistry.of(
                    RestoreSections.RESTORE,
                    DeletionsSections.DELETIONS,
                    MasterSections.master(DeclaredMasterFacts.none())),
            DeployedConnectors.unknown());

    @Test
    @DisplayName("RST-1: the declaration is a flow-level section under this capability's own key")
    void theSectionIsRegisteredPerFlowUnderItsOwnReservedKey() {
        assertThat(RestoreSections.RESTORE.key()).isEqualTo(RestoreSections.RESTORE_KEY);
        assertThat(RestoreSections.RESTORE_KEY).isEqualTo("restore");
        assertThat(RestoreSections.RESTORE.level()).isEqualTo(SectionLevel.FLOW);
    }

    @Test
    @DisplayName("RST-1.1: a flow that declares nothing restores nothing")
    void aFlowThatDeclaresNothingIsOff() {
        assertThat(RestoreSettings.of(FlowConfigEnvelope.of(document(""))).enabled()).isFalse();
        assertThat(RestoreSettings.from(document("")).enabled()).isFalse();
    }

    @Test
    @DisplayName("RST-1: a flow that declares it, beside a master, gets it")
    void aDeclaredFlagIsReadBack() {
        JsonNode document = document("""
                "master": {"side": "B"},
                "restore": {"enabled": true},""");

        assertThat(ofRestore(validator.validate(document))).isEmpty();
        assertThat(RestoreSettings.of(FlowConfigEnvelope.of(document)).enabled()).isTrue();
        assertThat(RestoreSettings.from(document).enabled()).isTrue();
    }

    @Test
    @DisplayName("RST-1: declared false is the same as not declared at all")
    void anExplicitFalseIsTheDefault() {
        JsonNode document = document("""
                "deletions": {"transferDeletions": true},
                "restore": {"enabled": false},""");

        assertThat(validator.validate(document)).isEmpty();
        assertThat(RestoreSettings.of(FlowConfigEnvelope.of(document)).enabled()).isFalse();
    }

    @Test
    @DisplayName("RST-1.2: a section without the flag is refused by its schema")
    void aSectionWithoutTheFlagIsRefused() {
        assertThat(ofRestore(validator.validate(document("""
                "deletions": {"transferDeletions": true},
                "restore": {},""")))).isNotEmpty();
    }

    @Test
    @DisplayName("RST-1: the flag is a boolean, and a string that reads like one is not one")
    void aNonBooleanFlagIsRefused() {
        assertThat(ofRestore(validator.validate(document("""
                "deletions": {"transferDeletions": true},
                "restore": {"enabled": "true"},""")))).isNotEmpty();
    }

    @Test
    @DisplayName("RST-1.3: a section with nothing to do — no master, no transfer of deletions — is refused")
    void aSectionWithNothingToDoIsRefusedAtItsOwnPlace() {
        List<ConfigViolation> violations = ofRestore(validator.validate(document("""
                "restore": {"enabled": true},""")));

        assertThat(violations).hasSize(1);
        assertThat(violations.get(0).path()).isEqualTo("/restore");
    }

    @Test
    @DisplayName("RST-1.3: a transfer of deletions declared off gives the section nothing to do either")
    void aDeclaredButDisabledTransferIsNothingToDo() {
        assertThat(ofRestore(validator.validate(document("""
                "deletions": {"transferDeletions": false},
                "restore": {"enabled": true},""")))).hasSize(1);
    }

    @Test
    @DisplayName("RST-1.3: the transfer of deletions alone is enough — a tombstone can come back")
    void theTransferAloneIsSomethingToDo() {
        assertThat(validator.validate(document("""
                "deletions": {"transferDeletions": true},
                "restore": {"enabled": true},"""))).isEmpty();
    }

    @Test
    @DisplayName("RST-1.3: the check runs over a section declared off as well — it is still a section that does nothing")
    void aDisabledSectionWithNothingToDoIsRefusedToo() {
        assertThat(ofRestore(validator.validate(document("""
                "restore": {"enabled": false},""")))).hasSize(1);
    }

    private static List<ConfigViolation> ofRestore(List<ConfigViolation> violations) {
        return violations.stream()
                .filter(violation -> RestoreSections.RESTORE_KEY.equals(violation.source()))
                .toList();
    }

    private static JsonNode document(String flowSections) {
        try {
            return MAPPER.readTree("""
                    {"sides": {"A": {"connector": "own-system", "own": true},
                               "B": {"connector": "jira"}},
                     %s
                     "selections": {"task": {}}}"""
                    .formatted(flowSections));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
