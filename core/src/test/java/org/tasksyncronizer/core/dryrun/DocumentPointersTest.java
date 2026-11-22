package org.tasksyncronizer.core.dryrun;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.mapping.MappedField;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Where in the submitted document a result line came from (DRY-4).
 *
 * <p>Built from the position the computation returns, never by walking the
 * document again and re-deciding which entry applies: a second decision is a
 * second answer, and it would point at the wrong line exactly on the records
 * where the first one surprised the author — which is the only case anybody
 * follows the pointer for.
 *
 * <p>Pointed into the document that was <em>sent</em>, not the stored one. The
 * dry run computes over the text in the editor, and a pointer into anything
 * else would address a different document than the one on screen.
 */
class DocumentPointersTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final JsonNode DOCUMENT = json("""
            {
              "selections": {
                "milestone": {
                  "mappings": {
                    "A": {
                      "canonFields": {"title": {"kind": "scalar"}, "type": {"kind": "scalar"}},
                      "read": {
                        "title": [
                          {"when": "kind = 'epic'", "nativeField": "epicName"},
                          {"nativeField": "summary"}
                        ],
                        "type": "workItemType"
                      },
                      "write": {"title": "System.Title"}
                    }
                  },
                  "skipRules": [
                    {"condition": "status = 'draft'", "appliesTo": "toExternal"}
                  ]
                }
              }
            }
            """);

    @Test
    void anEntryOfAListIsPointedAtByItsPosition() {
        assertThat(DocumentPointers.mappingEntry(
                DOCUMENT, "milestone", SideLabel.A, MappingDirection.READ, "title", 1))
                .contains("/selections/milestone/mappings/A/read/title/1");
    }

    @Test
    void aFieldWrittenAsTheStringShortcutIsPointedAtWholeRatherThanAtAnIndexItHasNot() {
        assertThat(DocumentPointers.mappingEntry(
                DOCUMENT, "milestone", SideLabel.A, MappingDirection.READ, "type", 0))
                .as("MAP-18.6's shortcut is one entry written as a string; '/type/0' would address"
                        + " a character of it")
                .contains("/selections/milestone/mappings/A/read/type");
    }

    @Test
    void theWriteSectionIsPointedAtSeparatelyFromTheReadOne() {
        assertThat(DocumentPointers.mappingEntry(
                DOCUMENT, "milestone", SideLabel.A, MappingDirection.WRITE, "title", 0))
                .contains("/selections/milestone/mappings/A/write/title");
    }

    @Test
    void aFieldWithNoEntryOfThisDirectionIsPointedAtByNothing() {
        assertThat(DocumentPointers.mappingEntry(
                DOCUMENT, "milestone", SideLabel.A, MappingDirection.WRITE, "type", MappedField.NO_ENTRY))
                .as("a pointer to a place that is not in the document sends an analyst to a random"
                        + " line, which is worse than sending them nowhere")
                .isEmpty();
    }

    @Test
    void aSkipRuleIsPointedAtByItsPositionInTheList() {
        assertThat(DocumentPointers.skipRule(DOCUMENT, "milestone", 0))
                .contains("/selections/milestone/skipRules/0");
    }

    @Test
    void aSkipRulePositionTheDocumentDoesNotHaveIsPointedAtByNothing() {
        assertThat(DocumentPointers.skipRule(DOCUMENT, "milestone", 3)).isEmpty();
    }

    @Test
    void nameCharactersThatMeanSomethingInAPointerAreEscaped() {
        JsonNode awkward = json("""
                {"selections": {"a/b": {"mappings": {"A": {"read": {"x~y": "native"}}}}}}
                """);

        assertThat(DocumentPointers.mappingEntry(
                awkward, "a/b", SideLabel.A, MappingDirection.READ, "x~y", 0))
                .as("RFC 6901: '~' is '~0' and '/' is '~1', and unescaped they address another place"
                        + " entirely")
                .contains("/selections/a~1b/mappings/A/read/x~0y");
    }

    private static JsonNode json(String text) {
        try {
            return MAPPER.readTree(text);
        } catch (Exception e) {
            throw new IllegalArgumentException(text, e);
        }
    }
}
