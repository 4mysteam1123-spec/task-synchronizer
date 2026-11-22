package org.tasksyncronizer.core.flowconfig;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The envelope is the only structure the core itself interprets: the flow
 * level, its two sides (D79's `A`/`B`, the same labels {@code entity_pair}
 * identifies sides by), and the selections beneath it (D78). Everything else
 * in the document is a registered section, and the envelope has no opinion on
 * it.
 */
class FlowConfigEnvelopeTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final String TWO_SIDED = """
            {
              "sides": {
                "A": {"connector": "own-system", "own": true},
                "B": {"connector": "jira"}
              },
              "selections": {"task": {}}
            }
            """;

    @Test
    void twoSidedDocumentWithExactlyOneOwnSystemIsValid() {
        assertThat(violations(TWO_SIDED)).isEmpty();
    }

    @Test
    void oneSideIsRejected() {
        String oneSide = """
                {"sides": {"A": {"connector": "own-system", "own": true}}, "selections": {"task": {}}}
                """;

        assertThat(messagesOf(oneSide))
                .as("a flow synchronizes exactly one pair of systems (D6, F13)")
                .isNotEmpty();
        assertThat(pathsOf(oneSide)).anyMatch(path -> path.contains("sides"));
    }

    @Test
    void threeSidesAreRejected() {
        String threeSides = """
                {
                  "sides": {
                    "A": {"connector": "own-system", "own": true},
                    "B": {"connector": "jira"},
                    "C": {"connector": "trello"}
                  },
                  "selections": {"task": {}}
                }
                """;

        assertThat(messagesOf(threeSides)).isNotEmpty();
        assertThat(String.join(" ", messagesOf(threeSides)))
                .as("the rejected label is named, so the author sees which side is the extra one")
                .contains("C");
    }

    @Test
    void aDocumentWithNoOwnSystemIsRejected() {
        String noOwn = """
                {
                  "sides": {"A": {"connector": "own-system"}, "B": {"connector": "jira"}},
                  "selections": {"task": {}}
                }
                """;

        assertThat(String.join(" ", messagesOf(noOwn)))
                .as("F14's master choice, D106's toOwn/toExternal and D104's write side all need the own system named")
                .containsIgnoringCase("own");
    }

    @Test
    void aDocumentWithTwoOwnSystemsIsRejected() {
        String twoOwn = """
                {
                  "sides": {
                    "A": {"connector": "own-system", "own": true},
                    "B": {"connector": "other-own", "own": true}
                  },
                  "selections": {"task": {}}
                }
                """;

        assertThat(String.join(" ", messagesOf(twoOwn))).containsIgnoringCase("own");
    }

    @Test
    void aSideWithoutAConnectorIsRejected() {
        String noConnector = """
                {
                  "sides": {"A": {"own": true}, "B": {"connector": "jira"}},
                  "selections": {"task": {}}
                }
                """;

        assertThat(pathsOf(noConnector)).anyMatch(path -> path.contains("A"));
    }

    @Test
    void aDocumentWithoutSelectionsIsRejected() {
        String noSelections = """
                {"sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jira"}}}
                """;

        assertThat(messagesOf(noSelections))
                .as("watermark and load_progress are keyed by (flow_id, selection, scope) — D78")
                .isNotEmpty();
    }

    @Test
    void envelopeReadsBackItsSidesAndTheirConnectors() {
        FlowConfigEnvelope envelope = FlowConfigEnvelope.of(document(TWO_SIDED));

        assertThat(envelope.ownSide()).isEqualTo(SideLabel.A);
        assertThat(envelope.externalSide()).isEqualTo(SideLabel.B);
        assertThat(envelope.connectorOf(SideLabel.A)).isEqualTo("own-system");
        assertThat(envelope.connectorOf(SideLabel.B)).isEqualTo("jira");
    }

    @Test
    void ownSideIsWhicheverSideDeclaredItRegardlessOfLabel() {
        String ownIsB = """
                {
                  "sides": {"A": {"connector": "jira"}, "B": {"connector": "own-system", "own": true}},
                  "selections": {"task": {}}
                }
                """;

        FlowConfigEnvelope envelope = FlowConfigEnvelope.of(document(ownIsB));

        assertThat(envelope.ownSide()).isEqualTo(SideLabel.B);
        assertThat(envelope.externalSide()).isEqualTo(SideLabel.A);
    }

    @Test
    void directionResolvesToASideFromTheOwnDesignationAlone() {
        FlowConfigEnvelope envelope = FlowConfigEnvelope.of(document(TWO_SIDED));

        assertThat(envelope.sideFor(Direction.TO_OWN))
                .as("D106's appliesTo is resolved here, and nowhere else derives a direction from a label")
                .isEqualTo(SideLabel.A);
        assertThat(envelope.sideFor(Direction.TO_EXTERNAL)).isEqualTo(SideLabel.B);
    }

    @Test
    void selectionsAreIndependentlyAddressable() {
        String twoTypes = """
                {
                  "sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jira"}},
                  "selections": {"task": {}, "bug": {}}
                }
                """;

        FlowConfigEnvelope envelope = FlowConfigEnvelope.of(document(twoTypes));

        assertThat(envelope.selections()).containsExactlyInAnyOrder("task", "bug");
        assertThat(envelope.selection("task")).isNotNull();
        assertThat(envelope.selection("bug")).isNotNull();
    }

    @Test
    @DisplayName("FC-10.1: документ без признака принят, обе стороны опрашиваемые")
    void aDocumentThatDeclaresNoPollingFlagPollsBothSides() {
        assertThat(violations(TWO_SIDED)).isEmpty();

        FlowConfigEnvelope envelope = FlowConfigEnvelope.of(document(TWO_SIDED));

        assertThat(envelope.polled(SideLabel.A))
                .as("молчание документа ничего не значит в другую сторону: чтобы сторону не"
                        + " опрашивали, это должно быть написано")
                .isTrue();
        assertThat(envelope.polled(SideLabel.B)).isTrue();
    }

    @Test
    @DisplayName("FC-10.2: признак строкой отвергается схемой с путём до ключа")
    void aPollingFlagThatIsNotABooleanIsRejected() {
        String asText = """
                {
                  "sides": {
                    "A": {"connector": "own-system", "own": true, "polled": "false"},
                    "B": {"connector": "jira"}
                  },
                  "selections": {"task": {}}
                }
                """;

        assertThat(pathsOf(asText)).contains("/sides/A/polled");
    }

    @Test
    @DisplayName("FC-11.1: внешняя сторона, объявленная не опрашиваемой, отвергается")
    void theExternalSideCannotBeDeclaredUnpolled() {
        String externalUnpolled = """
                {
                  "sides": {
                    "A": {"connector": "own-system", "own": true},
                    "B": {"connector": "jira", "polled": false}
                  },
                  "selections": {"task": {}}
                }
                """;

        assertThat(violations(externalUnpolled))
                .singleElement()
                .satisfies(violation -> {
                    assertThat(violation.path()).isEqualTo("/sides/B/polled");
                    assertThat(violation.message())
                            .as("нарушение называет сторону и говорит, что у потока не остаётся"
                                    + " источника")
                            .contains("B")
                            .containsIgnoringCase("source");
                });
    }

    @Test
    @DisplayName("FC-11.2: своя сторона, объявленная не опрашиваемой, принимается")
    void theOwnSideMayBeDeclaredUnpolled() {
        String ownUnpolled = """
                {
                  "sides": {
                    "A": {"connector": "own-system", "own": true, "polled": false},
                    "B": {"connector": "jira"}
                  },
                  "selections": {"task": {}}
                }
                """;

        assertThat(violations(ownUnpolled)).isEmpty();
        FlowConfigEnvelope envelope = FlowConfigEnvelope.of(document(ownUnpolled));
        assertThat(envelope.polled(SideLabel.A)).isFalse();
        assertThat(envelope.polled(SideLabel.B)).isTrue();
    }

    @Test
    @DisplayName("FC-11.1: правило читает, какая сторона своя, а не метку стороны")
    void theExternalSideIsWhicheverSideIsNotOwnRegardlessOfLabel() {
        String ownIsBAndAUnpolled = """
                {
                  "sides": {
                    "A": {"connector": "jira", "polled": false},
                    "B": {"connector": "own-system", "own": true}
                  },
                  "selections": {"task": {}}
                }
                """;

        assertThat(pathsOf(ownIsBAndAUnpolled)).containsExactly("/sides/A/polled");
    }

    @Test
    void parsingAStructurallyInvalidDocumentIsAProgrammingError() {
        assertThatThrownBy(() -> FlowConfigEnvelope.of(document("{\"selections\": {}}")))
                .as("of() is reached only after validation cleared the document")
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static List<ConfigViolation> violations(String json) {
        return EnvelopeValidator.validate(document(json));
    }

    private static List<String> messagesOf(String json) {
        return violations(json).stream().map(ConfigViolation::message).toList();
    }

    private static List<String> pathsOf(String json) {
        return violations(json).stream().map(ConfigViolation::path).toList();
    }

    private static JsonNode document(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (Exception e) {
            throw new IllegalArgumentException(json, e);
        }
    }
}
