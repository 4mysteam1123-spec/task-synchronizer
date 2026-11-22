package org.tasksyncronizer.core.attachments;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.mapping.EnumDictionaryFields;
import org.tasksyncronizer.core.flowconfig.OneWayFlows;
import org.tasksyncronizer.core.flowconfig.ConfigViolation;
import org.tasksyncronizer.core.flowconfig.DeployedConnectors;
import org.tasksyncronizer.core.flowconfig.FlowConfigValidator;
import org.tasksyncronizer.core.flowconfig.SectionSchemaRegistry;
import org.tasksyncronizer.core.mapping.MappingSections;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What a flow declares about carrying attachment bytes (LINK-31) — which is
 * exactly one thing, and off unless said.
 *
 * <p>The same form the transfer of deletions takes (DEL-13) and for the same
 * reason: on by default, the first release would push every attachment of four
 * configured flows across a deployment none of them asked for it in. A flow
 * that declares nothing gets no attachment job at all — no lock, no reads.
 */
class AttachmentSectionTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final FlowConfigValidator validator = new FlowConfigValidator(
            SectionSchemaRegistry.of(
                    MappingSections.mappings(EnumDictionaryFields.none()),
                    MappingSections.SKIP_RULES,
                    AttachmentSections.ATTACHMENTS),
            DeployedConnectors.named(Set.of("sferaTasks", "msTfs")));

    @Test
    @DisplayName("LINK-31.1: a document that declares nothing is accepted, and carries nothing")
    void aDocumentThatSaysNothingIsAccepted() {
        JsonNode document = document("""
                {
                  "sides": {"A": {"connector": "sferaTasks", "own": true}, "B": {"connector": "msTfs"}},
                  "selections": {"task": {}}
                }
                """);

        assertThat(validator.validate(document)).isEmpty();
        assertThat(AttachmentSettings.from(document).transferAttachments()).isFalse();
    }

    @Test
    @DisplayName("LINK-31.2: declaring the transfer with no attachment field to enumerate is refused")
    void declaringTheTransferWithNothingToCarryIsRefused() {
        List<ConfigViolation> violations = validator.validate(document("""
                {
                  "sides": {"A": {"connector": "sferaTasks", "own": true}, "B": {"connector": "msTfs"}},
                  "attachments": {"transferAttachments": true},
                  "selections": {"task": {"mappings": {"A": {
                    "canonFields": {"title": {"kind": "scalar"}},
                    "read": {"title": "name"}
                  }}}}
                }
                """));

        assertThat(violations)
                .as("a mechanism that is on and has nothing to enumerate looks like it is working"
                        + " and says nothing about it — the same ground a skip rule matching nothing"
                        + " is refused on")
                .isNotEmpty();
        assertThat(violations).anySatisfy(violation ->
                assertThat(violation.path()).isEqualTo("/attachments"));
    }

    @Test
    @DisplayName("LINK-31: a flow that declares the transfer and maps a reference is accepted")
    void declaringTheTransferOverAMappedReferenceIsAccepted() {
        JsonNode document = OneWayFlows.carryingOneWay(document("""
                {
                  "sides": {"A": {"connector": "sferaTasks", "own": true}, "B": {"connector": "msTfs"}},
                  "attachments": {"transferAttachments": true},
                  "selections": {"task": {"mappings": {"A": {
                    "canonFields": {"attachments": {"kind": "attachmentRef"}},
                    "read": {"attachments": [{"nativeField": "attachments",
                                              "expression": "attachments.{'id': storageId}"}]}
                  }}}}
                }
                """));

        assertThat(validator.validate(document)).isEmpty();
        assertThat(AttachmentSettings.from(document).transferAttachments()).isTrue();
    }

    @Test
    @DisplayName("LINK-31: the section declares no interval and no size limit, and refuses one by name")
    void theSectionCarriesNothingThatBelongsToTheNodes() {
        List<ConfigViolation> violations = validator.validate(document("""
                {
                  "sides": {"A": {"connector": "sferaTasks", "own": true}, "B": {"connector": "msTfs"}},
                  "attachments": {"transferAttachments": true, "maxAttachmentSize": "100MB"},
                  "selections": {"task": {"mappings": {"A": {
                    "canonFields": {"attachments": {"kind": "attachmentRef"}},
                    "read": {"attachments": [{"nativeField": "attachments",
                                              "expression": "attachments.{'id': storageId}"}]}
                  }}}}
                }
                """));

        assertThat(violations)
                .as("how much a node may spill onto its own disk is the deployment's question, and a"
                        + " second answer declared by the flow would be two numbers about one fact")
                .isNotEmpty();
    }

    private static JsonNode document(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (Exception e) {
            throw new IllegalArgumentException(e);
        }
    }
}
