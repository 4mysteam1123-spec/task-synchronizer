package org.tasksyncronizer.core.comments;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.ConfigViolation;
import org.tasksyncronizer.core.flowconfig.DeployedConnectors;
import org.tasksyncronizer.core.flowconfig.FlowConfigValidator;
import org.tasksyncronizer.core.flowconfig.SectionSchemaRegistry;
import org.tasksyncronizer.core.mapping.EnumDictionaryFields;
import org.tasksyncronizer.core.mapping.MappingSections;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What a flow declares about carrying comments (CMT-4) — the transfer itself,
 * and the choice of attribution, which has no default.
 *
 * <p>A section rather than a seventh {@code kind} (D100). The argument that
 * justifies {@code kind: attachmentRef} is that the references arrive as a
 * field in the ordinary paged read (LINK-27); it holds for neither system here,
 * measured — TFS does not serve comments as a field at all, and sferaTasks'
 * paged projection carries no {@code comments} key.
 */
class CommentSectionTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final FlowConfigValidator validator = new FlowConfigValidator(
            SectionSchemaRegistry.of(
                    MappingSections.mappings(EnumDictionaryFields.none()),
                    MappingSections.SKIP_RULES,
                    CommentSections.COMMENTS),
            DeployedConnectors.named(Set.of("sferaTasks", "msTfs")));

    @Test
    @DisplayName("CMT-4.1: a document that declares nothing is accepted, and carries nothing")
    void aDocumentThatSaysNothingIsAccepted() {
        JsonNode document = document("""
                {
                  "sides": {"A": {"connector": "sferaTasks", "own": true}, "B": {"connector": "msTfs"}},
                  "selections": {"task": {}}
                }
                """);

        assertThat(validator.validate(document)).isEmpty();
        assertThat(CommentSettings.from(document).transferComments()).isFalse();
    }

    @Test
    @DisplayName("CMT-4.2: the transfer turned on without a choice of attribution is refused")
    void turningTheTransferOnWithoutAttributionIsRefused() {
        List<ConfigViolation> violations = validator.validate(document("""
                {
                  "sides": {"A": {"connector": "sferaTasks", "own": true}, "B": {"connector": "msTfs"}},
                  "comments": {"transferComments": true},
                  "selections": {"task": {}}
                }
                """));

        assertThat(violations)
                .as("both outcomes lose something — the first the cleanliness of the text, the second"
                        + " authorship — and the platform is not entitled to choose between them for"
                        + " a flow (CMT-5)")
                .isNotEmpty();
        assertThat(violations).anySatisfy(violation ->
                assertThat(violation.path()).contains("comments"));
    }

    @Test
    @DisplayName("CMT-5: both choices are accepted, and read back as the flow declared them")
    void bothChoicesAreAccepted() {
        JsonNode header = document("""
                {
                  "sides": {"A": {"connector": "sferaTasks", "own": true}, "B": {"connector": "msTfs"}},
                  "comments": {"transferComments": true, "attribution": "header"},
                  "selections": {"task": {}}
                }
                """);
        JsonNode none = document("""
                {
                  "sides": {"A": {"connector": "sferaTasks", "own": true}, "B": {"connector": "msTfs"}},
                  "comments": {"transferComments": true, "attribution": "none"},
                  "selections": {"task": {}}
                }
                """);

        assertThat(validator.validate(header)).isEmpty();
        assertThat(validator.validate(none)).isEmpty();
        assertThat(CommentSettings.from(header).attribution()).isEqualTo(CommentAttribution.HEADER);
        assertThat(CommentSettings.from(none).attribution()).isEqualTo(CommentAttribution.NONE);
        assertThat(CommentSettings.from(header).transferComments()).isTrue();
    }

    @Test
    @DisplayName("CMT-4: an attribution nobody implements is refused by name")
    void anUnknownAttributionIsRefused() {
        assertThat(validator.validate(document("""
                {
                  "sides": {"A": {"connector": "sferaTasks", "own": true}, "B": {"connector": "msTfs"}},
                  "comments": {"transferComments": true, "attribution": "footer"},
                  "selections": {"task": {}}
                }
                """)))
                .as("a value no writer knows is a declaration that is silently never applied")
                .isNotEmpty();
    }

    @Test
    @DisplayName("CMT-4: the section carries the declaration and nothing else")
    void theSectionRefusesAKeyOfItsOwnInvention() {
        assertThat(validator.validate(document("""
                {
                  "sides": {"A": {"connector": "sferaTasks", "own": true}, "B": {"connector": "msTfs"}},
                  "comments": {"transferComments": true, "attribution": "none", "interval": "PT1M"},
                  "selections": {"task": {}}
                }
                """)))
                .as("the job's interval, its budget and the time zone of a header are properties of"
                        + " these nodes rather than of the document (CD-13)")
                .isNotEmpty();
    }

    /**
     * The declaration is accepted whatever the deployed connectors happen to
     * serve, and the reason is the one {@code revision-replay-steady-state}
     * states for its own flag: which connectors are deployed and what they can
     * do is a property of the <b>nodes</b>, not of the document. A save-time
     * refusal here would be a verdict one node reached about what another node
     * happens to serve.
     */
    @Test
    @DisplayName("CMT-4: the save path reaches no verdict about what a system carries")
    void theSavePathAsksNothingOfTheConnectors() {
        assertThat(validator.validate(document("""
                {
                  "sides": {"A": {"connector": "sferaTasks", "own": true}, "B": {"connector": "msTfs"}},
                  "comments": {"transferComments": true, "attribution": "header"},
                  "selections": {"task": {}}
                }
                """)))
                .isEmpty();
    }

    private static JsonNode document(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }
}
