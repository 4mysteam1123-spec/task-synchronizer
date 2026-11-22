package org.tasksyncronizer.core.selection;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.ConfigViolation;
import org.tasksyncronizer.core.flowconfig.DeployedConnectors;
import org.tasksyncronizer.core.flowconfig.FlowConfigValidator;
import org.tasksyncronizer.core.flowconfig.SectionLevel;
import org.tasksyncronizer.core.flowconfig.SectionSchemaRegistry;

import java.io.IOException;
import java.io.UncheckedIOException;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tasks 1.1, 1.3, 1.4 and 1.5: the {@code scope} section an analyst addresses a
 * selection with, and what the save path does with it.
 *
 * <p>The section carries one subtree per side and the core reads nothing inside
 * one (D98): a scope is written in the external system's own query
 * language, and only the connector serving that side can parse it. What the
 * core does check is the one thing it knows about — which sides this flow has.
 */
class ScopeSectionTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final FlowConfigValidator validator = new FlowConfigValidator(
            SectionSchemaRegistry.of(ScopeSections.SCOPE),
            DeployedConnectors.unknown());

    @Test
    void theSectionIsRegisteredPerSelectionUnderItsOwnReservedKey() {
        assertThat(ScopeSections.SCOPE.key()).isEqualTo(ScopeSections.SCOPE_KEY);
        assertThat(ScopeSections.SCOPE.level())
                .as("a flow's selections each select different records, which is the whole point "
                        + "of declaring more than one (D78)")
                .isEqualTo(SectionLevel.SELECTION);
    }

    @Test
    void aScopeDeclaredForEachSideIsAccepted() {
        JsonNode document = flowWith("""
                {"A": {"jql": "project = OPS"}, "B": {"filter": {"board": 7}}}""");

        assertThat(validator.validate(document)).isEmpty();
    }

    @Test
    void aScopeNamingASideTheFlowDoesNotDeclareIsRefusedByName() {
        JsonNode document = flowWith("""
                {"A": {"jql": "project = OPS"}, "C": {"jql": "project = DEV"}}""");

        assertThat(validator.validate(document))
                .as("a scope silently attached to no side is a flow that reads everything while "
                        + "its author believes it reads one project")
                .extracting(ConfigViolation::message)
                .anySatisfy(message -> assertThat(message).contains("C"));
    }

    @Test
    @org.junit.jupiter.api.DisplayName("SEL-4.1: скоуп стороны polled: false принимается наравне с любым другим")
    void aScopeDeclaredForAnUnpolledSideIsAccepted() {
        FlowConfigValidator withMappings = new FlowConfigValidator(
                SectionSchemaRegistry.of(ScopeSections.SCOPE,
                        org.tasksyncronizer.core.mapping.MappingSections.mappings(
                                org.tasksyncronizer.core.mapping.EnumDictionaryFields.none())),
                DeployedConnectors.unknown());
        JsonNode document = document("""
                {"sides": {"A": {"connector": "own-system", "own": true, "polled": false},
                           "B": {"connector": "jira"}},
                 "selections": {"task": {
                   "scope": {"A": {"jql": "project = OPS"}, "B": {"filter": {"board": 7}}},
                   "mappings": {
                     "A": {"canonFields": {"title": {"kind": "scalar"}},
                           "read": {"title": "name"}, "write": {"title": "name"}},
                     "B": {"canonFields": {"title": {"kind": "scalar"}},
                           "read": {"title": "summary"}}}}}}""");

        assertThat(withMappings.validate(document))
                .as("скоуп — проработанная часть конфигурации в языке своей системы; требовать его"
                        + " удалить при выключении опроса значило бы терять работу ровно там, где"
                        + " признак существует, чтобы её сохранить")
                .isEmpty();
    }

    @Test
    void aSideDeclaringNoScopeIsAccepted() {
        JsonNode document = flowWith("""
                {"B": {"filter": {"board": 7}}}""");

        assertThat(validator.validate(document))
                .as("a side that declares no scope means that side in full, which is what every "
                        + "flow does today")
                .isEmpty();
    }

    @Test
    void aSelectionThatDeclaresNoScopeIsAccepted() {
        JsonNode document = document("""
                {"sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jira"}},
                 "selections": {"task": {}}}""");

        assertThat(validator.validate(document)).isEmpty();
    }

    @Test
    void aSideSubtreeThatIsNotAnObjectIsRefused() {
        JsonNode document = flowWith("""
                {"A": "project = OPS"}""");

        assertThat(validator.validate(document))
                .as("a scope is a JSON object, so a connector has named settings to validate rather "
                        + "than a bare scalar whose meaning it would have to guess (D98)")
                .isNotEmpty();
    }

    @Test
    void aSubtreeIsPreservedVerbatimBecauseTheCoreParsesNothingInsideIt() {
        JsonNode document = flowWith("""
                {"A": {"jql": "project = OPS AND type in (task, defect)",
                       "expand": ["changelog"],
                       "nested": {"depth": {"and": [1, 2, 3]}}}}""");

        assertThat(validator.validate(document)).isEmpty();
        assertThat(FlowSelection.of(envelope(document), "task").scopeFor(
                        org.tasksyncronizer.core.flowconfig.SideLabel.A).asJson())
                .as("a scope is the external system's language, not the core's; anything the core "
                        + "normalized here would reach the connector as something else (D98)")
                .isEqualTo(document.at("/selections/task/scope/A"));
    }

    private static org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope envelope(JsonNode document) {
        return org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope.of(document);
    }

    private static JsonNode flowWith(String section) {
        return document("""
                {"sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jira"}},
                 "selections": {"task": {"scope": %s}}}""".formatted(section));
    }

    private static JsonNode document(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
