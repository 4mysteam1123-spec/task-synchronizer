package org.tasksyncronizer.core.mapping;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.DeployedConnectors;
import org.tasksyncronizer.core.flowconfig.ConfigViolation;
import org.tasksyncronizer.core.flowconfig.Direction;
import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.flowconfig.FlowConfigValidator;
import org.tasksyncronizer.core.flowconfig.SectionSchemaRegistry;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Reading one selection's mapping out of a validated configuration document.
 *
 * <p>The entry point the rest of the platform uses, which is why it resolves a
 * direction the one permitted way — through
 * {@link FlowConfigEnvelope#sideFor(Direction)}. A second derivation of "which
 * side is the external one" would disagree with the first flow that designates
 * side {@code B} as its own system.
 */
class SelectionMappingTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** Own system on B, external on A — the reversed assignment, so nothing can assume A. */
    private static final String DOCUMENT = """
            {
              "sides": {"A": {"connector": "jira"}, "B": {"connector": "own-system", "own": true}},
              "selections": {"task": {
                "mappings": {
                  "A": {"canonFields": {"title": {"kind": "scalar"}},
                        "read": {"title": [{"nativeField": "summary", "expression": "fields.summary"}]},
                        "write": {"title": [{"nativeField": "summary", "expression": "$"}]}},
                  "B": {"canonFields": {"title": {"kind": "scalar"}},
                        "read": {"title": [{"nativeField": "title", "expression": "fields.title"}]},
                        "write": {"title": [{"nativeField": "title", "expression": "$"}]}}
                },
                "skipRules": [{"condition": "fields.status = 'draft'", "appliesTo": "toExternal"}]
              }}
            }
            """;

    @Test
    void aDirectionResolvesToTheSideTheEnvelopeDesignates() {
        SelectionMapping mapping = SelectionMapping.of(envelope(), "task");

        assertThat(mapping.sideFor(Direction.TO_EXTERNAL).side())
                .as("the external side is whichever one is not declared own (D79, D106)")
                .isEqualTo(SideLabel.A);
        assertThat(mapping.sideFor(Direction.TO_OWN).side()).isEqualTo(SideLabel.B);
    }

    @Test
    void eachSideCarriesItsOwnFieldsAndTables() {
        SelectionMapping mapping = SelectionMapping.of(envelope(), "task");
        JsonNode canonRecord = document("""
                {"title": "Fix the parser"}
                """);

        assertThat(nativeNameOfTitle(mapping.side(SideLabel.A), canonRecord)).isEqualTo("summary");
        assertThat(nativeNameOfTitle(mapping.side(SideLabel.B), canonRecord))
                .as("two systems spell one canonical field differently; that is the whole job (D6)")
                .isEqualTo("title");
    }

    private static String nativeNameOfTitle(SideMapping side, JsonNode canonRecord) {
        return side.fieldsToWrite(canonRecord,
                        side.resolutionContext(UserIdentityResolver.empty(),
                                CrossFlowValueSource.noSubscriptions(), EnumDictionary.empty())).stream()
                .filter(field -> field.canonField().equals("title"))
                .findFirst()
                .orElseThrow()
                .nativeField();
    }

    @Test
    void aSelectionWithNoMappingsSectionYieldsEmptySides() {
        JsonNode bare = document("""
                {
                  "sides": {"A": {"connector": "jira"}, "B": {"connector": "own-system", "own": true}},
                  "selections": {"task": {}}
                }
                """);
        SelectionMapping mapping = SelectionMapping.of(FlowConfigEnvelope.of(bare), "task");

        assertThat(mapping.side(SideLabel.A).declarations()).isEmpty();
        assertThat(mapping.skipRules().rules())
                .as("no rules configured means nothing is skipped, not that everything is")
                .isEmpty();
    }

    @Test
    void theSkipRulesOfTheSelectionAreCarriedAlong() {
        SelectionMapping mapping = SelectionMapping.of(envelope(), "task");

        assertThat(mapping.skipRules().decide(document("""
                {"fields": {"status": "draft"}}
                """), Direction.TO_EXTERNAL, mapping.sideFor(Direction.TO_EXTERNAL)
                .resolutionContext(UserIdentityResolver.empty(), CrossFlowValueSource.noSubscriptions(),
                        EnumDictionary.empty()))
                .suppressed())
                .isTrue();
    }

    @Test
    @DisplayName("FC-10, D139: направление открыто, когда источник опрашивается и приёмник пишет")
    void aDirectionIsOpenWhenItsSourceIsPolledAndItsReceiverWrites() {
        SelectionMapping mapping = SelectionMapping.of(envelope(), "task");

        assertThat(mapping.carriesFrom(SideLabel.A)).isTrue();
        assertThat(mapping.carriesFrom(SideLabel.B)).isTrue();
        assertThat(mapping.carries(SideLabel.A, "title")).isTrue();
        assertThat(mapping.carries(SideLabel.B, "title")).isTrue();
    }

    @Test
    @DisplayName("FC-10, D139: признак закрывает направление из стороны целиком, а не один вызов")
    void anUnpolledSourceClosesItsDirectionWhateverTheReceiverWrites() {
        SelectionMapping mapping = SelectionMapping.of(FlowConfigEnvelope.of(document(
                DOCUMENT.replace("\"own\": true}", "\"own\": true, \"polled\": false}"))), "task");

        assertThat(mapping.carriesFrom(SideLabel.B))
                .as("сторона A объявляет write, и направление B→A всё равно закрыто")
                .isFalse();
        assertThat(mapping.carries(SideLabel.B, "title")).isFalse();
        assertThat(mapping.carriesFrom(SideLabel.A))
                .as("противоположное направление признак не трогает")
                .isTrue();
    }

    @Test
    @DisplayName("FC-10, D139: приёмник без записи закрывает направление, пустая секция равна отсутствующей")
    void aReceiverThatWritesNothingClosesTheDirectionIntoIt() {
        SelectionMapping noWriteOnA = SelectionMapping.of(FlowConfigEnvelope.of(document("""
                {
                  "sides": {"A": {"connector": "jira"}, "B": {"connector": "own-system", "own": true}},
                  "selections": {"task": {"mappings": {
                    "A": {"canonFields": {"title": {"kind": "scalar"}},
                          "read": {"title": [{"nativeField": "summary", "expression": "fields.summary"}]},
                          "write": {}},
                    "B": {"canonFields": {"title": {"kind": "scalar"}},
                          "read": {"title": [{"nativeField": "title", "expression": "fields.title"}]},
                          "write": {"title": [{"nativeField": "title", "expression": "$"}]}}
                  }}}
                }
                """)), "task");

        assertThat(noWriteOnA.carriesFrom(SideLabel.B)).isFalse();
        assertThat(noWriteOnA.carriesFrom(SideLabel.A)).isTrue();
    }

    @Test
    @DisplayName("FC-10: запись только с условием — объявление, условие предикат не вычисляет")
    void aConditionalWriteEntryCountsAsADeclaredWrite() {
        SelectionMapping mapping = SelectionMapping.of(FlowConfigEnvelope.of(document(
                DOCUMENT.replace(
                        "\"write\": {\"title\": [{\"nativeField\": \"summary\", \"expression\": \"$\"}]}",
                        "\"write\": {\"title\": [{\"nativeField\": \"summary\", \"expression\": \"$\","
                                + " \"when\": \"false\"}]}"))), "task");

        assertThat(mapping.carriesFrom(SideLabel.B)).isTrue();
    }

    @Test
    @DisplayName("FC-10: поле едет по направлению, только если источник его читает, а приёмник пишет")
    void aFieldTravelsOnlyWhereItsSourceReadsItAndItsReceiverWritesIt() {
        SelectionMapping mapping = SelectionMapping.of(envelope(), "task");

        assertThat(mapping.carries(SideLabel.A, "undeclared"))
                .as("поле, которого ни одна сторона не объявляет, не едет ни по какому направлению")
                .isFalse();
    }

    @Test
    void theDocumentItReadsIsOneTheSavePathAccepts() {
        List<ConfigViolation> violations = new FlowConfigValidator(
                SectionSchemaRegistry.of(MappingSections.mappings(EnumDictionaryFields.none()), MappingSections.SKIP_RULES),
                DeployedConnectors.named(Set.of("own-system", "jira")))
                .validate(document(DOCUMENT));

        assertThat(violations)
                .as("the fixture above is not a shape only this test understands")
                .isEmpty();
    }

    private static FlowConfigEnvelope envelope() {
        return FlowConfigEnvelope.of(document(DOCUMENT));
    }

    private static JsonNode document(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (Exception e) {
            throw new IllegalArgumentException(json, e);
        }
    }
}
