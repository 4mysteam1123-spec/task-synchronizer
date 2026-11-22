package org.tasksyncronizer.core.flowconfig;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * N10, D90, D91: credentials are each connector's own and never pass through
 * the core. The configuration document is the one artifact an analyst
 * hand-authors, so the prohibition needs a home in the format itself — a
 * document is stored in a table N8 exposes to operators as plain SQL, with no
 * access-control layer of its own.
 */
class ConfigurationCarriesNoSecretsTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void aSideDeclarationHasNoPlaceForAnythingButItsConnectorAndItsRole() {
        String withEndpointCredentials = """
                {
                  "sides": {
                    "A": {"connector": "own-system", "own": true},
                    "B": {"connector": "jira", "baseUrl": "https://jira.example", "user": "svc"}
                  },
                  "selections": {"task": {}}
                }
                """;

        assertThat(EnvelopeValidator.validate(document(withEndpointCredentials)))
                .as("a side names its connector; how that connector reaches its system is the connector's")
                .isNotEmpty();
    }

    @Test
    void aCredentialShapedKeyInASideDeclarationIsRejectedAsACredential() {
        String withToken = """
                {
                  "sides": {
                    "A": {"connector": "own-system", "own": true},
                    "B": {"connector": "jira", "apiToken": "s3cr3t"}
                  },
                  "selections": {"task": {}}
                }
                """;

        List<ConfigViolation> violations = EnvelopeValidator.validate(document(withToken));

        assertThat(violations)
                .as("the same guard connector-contract uses at the mapping boundary names it (D91)")
                .anySatisfy(violation -> {
                    assertThat(violation.message()).containsIgnoringCase("credential");
                    assertThat(violation.path()).isEqualTo("/sides/B/apiToken");
                });
    }

    @Test
    void aPasswordUnderAnyOfTheUsualNamesIsCaught() {
        for (String key : List.of("password", "clientSecret", "authorization", "privateKey")) {
            String withSecret = """
                    {
                      "sides": {
                        "A": {"connector": "own-system", "own": true},
                        "B": {"connector": "jira", "%s": "x"}
                      },
                      "selections": {"task": {}}
                    }
                    """.formatted(key);

            assertThat(EnvelopeValidator.validate(document(withSecret)))
                    .as("side declaration carrying '%s'", key)
                    .anySatisfy(violation -> assertThat(violation.message()).containsIgnoringCase("credential"));
        }
    }

    @Test
    void aWellFormedSideDeclarationIsNotSuspected() {
        String clean = """
                {
                  "sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jira"}},
                  "selections": {"task": {}}
                }
                """;

        assertThat(EnvelopeValidator.validate(document(clean))).isEmpty();
    }

    private static JsonNode document(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (Exception e) {
            throw new IllegalArgumentException(json, e);
        }
    }
}
