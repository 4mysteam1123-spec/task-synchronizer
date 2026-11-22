package org.tasksyncronizer.core.connector;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ScopeDescriptorTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void carriesTheFlowConfiguredFragmentThroughUnmodified() throws Exception {
        JsonNode configured = MAPPER.readTree("{\"project\":\"OPS\",\"jql\":\"labels = sync\"}");

        ScopeDescriptor scope = ScopeDescriptor.of(configured);

        assertThat(scope.asJson()).isEqualTo(configured);
    }

    @Test
    void isImmutableAgainstMutationOfTheSourceNode() throws Exception {
        ObjectNode configured = (ObjectNode) MAPPER.readTree("{\"project\":\"OPS\"}");
        ScopeDescriptor scope = ScopeDescriptor.of(configured);

        configured.put("project", "TAMPERED");

        assertThat(scope.asJson().get("project").asText()).isEqualTo("OPS");
    }

    @Test
    void isImmutableAgainstMutationOfWhatItHandsOut() {
        ScopeDescriptor scope = ScopeDescriptor.of(MAPPER.createObjectNode().put("project", "OPS"));

        ((ObjectNode) scope.asJson()).put("project", "TAMPERED");

        assertThat(scope.asJson().get("project").asText()).isEqualTo("OPS");
    }

    @Test
    void comparesByValueSoTheCoreCanKeyAWatermarkPerScope() {
        ScopeDescriptor one = ScopeDescriptor.of(MAPPER.createObjectNode().put("project", "OPS"));
        ScopeDescriptor same = ScopeDescriptor.of(MAPPER.createObjectNode().put("project", "OPS"));
        ScopeDescriptor other = ScopeDescriptor.of(MAPPER.createObjectNode().put("project", "DEV"));

        assertThat(one).isEqualTo(same).hasSameHashCodeAs(same);
        assertThat(one).isNotEqualTo(other);
    }

    @Test
    void mustBeAJsonObjectSoAConnectorHasSomethingToValidate() {
        assertThatThrownBy(() -> ScopeDescriptor.of(MAPPER.getNodeFactory().textNode("OPS")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("JSON object");
    }

    @Test
    void everythingIsTheEmptyDescriptorEveryFlowHasHandedItsConnectorsSoFar() {
        assertThat(ScopeDescriptor.everything().asJson())
                .as("a side that declares no scope must behave exactly as every flow did before "
                        + "the section existed, which is what makes it backward-compatible "
                        + "by construction rather than by migration")
                .isEqualTo(MAPPER.createObjectNode());
    }

    @Test
    void everythingCannotBeMutatedThroughWhatItHandsOut() {
        ((ObjectNode) ScopeDescriptor.everything().asJson()).put("project", "TAMPERED");

        assertThat(ScopeDescriptor.everything().asJson()).isEqualTo(MAPPER.createObjectNode());
    }

    @Test
    void fingerprintsTellOneScopeFromAnother() {
        ScopeDescriptor one = ScopeDescriptor.of(MAPPER.createObjectNode().put("project", "OPS"));
        ScopeDescriptor other = ScopeDescriptor.of(MAPPER.createObjectNode().put("project", "DEV"));

        assertThat(one.fingerprint())
                .as("a cursor persisted under one scope means nothing against another's listing, "
                        + "which is the one thing the core has to know about a scope it cannot read")
                .isNotEqualTo(other.fingerprint());
    }

    @Test
    void aFingerprintIsInsensitiveToTheOrderTheKeysWereWrittenIn() throws Exception {
        ScopeDescriptor one = ScopeDescriptor.of(MAPPER.readTree("{\"project\":\"OPS\",\"board\":7}"));
        ScopeDescriptor same = ScopeDescriptor.of(MAPPER.readTree("{\"board\":7,\"project\":\"OPS\"}"));

        assertThat(one.fingerprint())
                .as("a document whose keys came back reordered from storage is the same selection, "
                        + "and re-enumerating a whole side because of it is a cost nobody asked for")
                .isEqualTo(same.fingerprint());
    }

    @Test
    void isRequired() {
        assertThatThrownBy(() -> ScopeDescriptor.of(null)).isInstanceOf(NullPointerException.class);
    }
}
