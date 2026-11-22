package org.tasksyncronizer.core.flowconfig;

import org.tasksyncronizer.core.mapping.EnumDictionaryFields;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.mapping.MappingSections;
import org.tasksyncronizer.core.selection.ScopeSections;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * FC-3.4: a document written with the names this change retired is rejected by
 * the name it used, and neither spelling is accepted as a synonym.
 *
 * <p>No table of retired names produces that rejection, and none is wanted: the
 * level key falls to the envelope's own {@code required}, and both retired keys
 * fall to the general rule that a key matching no registered section is refused
 * rather than ignored. What this test pins is that the general rule really does
 * reach them — an old document silently read as a flow with no selections would
 * activate, schedule, and synchronize nothing, which is the one outcome a
 * rename must not produce.
 *
 * <p>The retired spellings are written out here on purpose. This is the one
 * file in the tree where {@code entityTypes}, a {@code selection} section and
 * a {@code sourceEntityType} declaration are meant to appear.
 *
 * <p>Three names, three unrelated mechanisms: the level key falls to the
 * envelope's own {@code required}, the section key to the rule that an
 * unregistered section is refused rather than ignored, and
 * {@code sourceEntityType} to {@code additionalProperties: false} on a
 * {@code mappings} declaration. Not one of the three is named after the word it
 * happens to refuse, so any of them can be relaxed — a {@code crossFlowLookup}
 * branch gaining a property, a section registered under the old key — without a
 * single test going red. That is what these three cases exist to prevent.
 */
class LegacyDocumentKeysTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final String LEVEL_KEY_BEFORE_THIS_CHANGE = "entityTypes";
    private static final String SECTION_KEY_BEFORE_THIS_CHANGE = "selection";

    private static final String LOOKUP_SOURCE_KEY_BEFORE_THIS_CHANGE = "sourceEntityType";

    private final FlowConfigValidator validator = new FlowConfigValidator(
            SectionSchemaRegistry.of(ScopeSections.SCOPE, MappingSections.mappings(EnumDictionaryFields.none())),
            DeployedConnectors.unknown());

    @Test
    void aDocumentDeclaringTheLevelByItsRetiredKeyIsRejectedNamingThatKey() {
        JsonNode document = document("""
                {
                  "sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jira"}},
                  "%s": {"task": {"scope": {"A": {"jql": "project = OPS"}}}}
                }
                """.formatted(LEVEL_KEY_BEFORE_THIS_CHANGE));

        List<ConfigViolation> violations = validator.validate(document);

        assertThat(violations)
                .as("a document whose level key nothing recognizes must not read as a flow that"
                        + " synchronizes nothing")
                .isNotEmpty();
        assertThat(violations)
                .extracting(ConfigViolation::message)
                .anySatisfy(message ->
                        assertThat(message).contains(LEVEL_KEY_BEFORE_THIS_CHANGE));
    }

    @Test
    void aDocumentDeclaringThePerSideQueryByItsRetiredKeyIsRejectedNamingThatKey() {
        JsonNode document = document("""
                {
                  "sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jira"}},
                  "selections": {"task": {"%s": {"A": {"jql": "project = OPS"}}}}
                }
                """.formatted(SECTION_KEY_BEFORE_THIS_CHANGE));

        List<ConfigViolation> violations = validator.validate(document);

        assertThat(violations)
                .extracting(ConfigViolation::path)
                .contains("/selections/task/" + SECTION_KEY_BEFORE_THIS_CHANGE);
        assertThat(violations)
                .extracting(ConfigViolation::message)
                .anySatisfy(message ->
                        assertThat(message).contains(SECTION_KEY_BEFORE_THIS_CHANGE));
    }

    @Test
    void theNewSpellingIsTheOnlyOneAccepted() {
        JsonNode document = document("""
                {
                  "sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jira"}},
                  "selections": {"task": {"scope": {"A": {"jql": "project = OPS"}}}}
                }
                """);

        assertThat(validator.validate(document))
                .as("two ways to write one thing are two ways to read a document, and the save path"
                        + " has exactly one")
                .isEmpty();
    }

    @Test
    void aCrossFlowLookupNamingItsSourceByTheRetiredKeyIsRejectedNamingThatKey() {
        JsonNode document = document("""
                {
                  "sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jira"}},
                  "selections": {"task": {"mappings": {"A": {"canonFields": {
                    "customer_tier": {"kind": "crossFlowLookup", "sourceFlow": "crm_sync",
                                      "%s": "customer", "sourcePath": "fields.tier",
                                      "joinBy": "links.customer",
                                      "onSourceMissing": {"policy": "defer"}}}}}}}
                }
                """.formatted(LOOKUP_SOURCE_KEY_BEFORE_THIS_CHANGE));

        List<ConfigViolation> violations = validator.validate(document);

        assertThat(violations)
                .as("a lookup whose source selection nothing recognizes must not read as a lookup"
                        + " declaring no source at all")
                .isNotEmpty();
        assertThat(violations)
                .extracting(ConfigViolation::message)
                .anySatisfy(message ->
                        assertThat(message).contains(LOOKUP_SOURCE_KEY_BEFORE_THIS_CHANGE));
    }

    @Test
    void theNewSpellingOfTheLookupSourceIsAccepted() {
        JsonNode document = OneWayFlows.carryingOneWay(document("""
                {
                  "sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jira"}},
                  "selections": {"task": {"mappings": {"A": {"canonFields": {
                    "customer_tier": {"kind": "crossFlowLookup", "sourceFlow": "crm_sync",
                                      "sourceSelection": "customer", "sourcePath": "fields.tier",
                                      "joinBy": "links.customer",
                                      "onSourceMissing": {"policy": "defer"}}}}}}}
                }
                """));

        assertThat(validator.validate(document))
                .as("the rejection above must be the retired name's, not something else in the"
                        + " document the validator dislikes")
                .isEmpty();
    }

    private static JsonNode document(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
