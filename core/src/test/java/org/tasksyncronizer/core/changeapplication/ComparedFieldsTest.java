package org.tasksyncronizer.core.changeapplication;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.mapping.SelectionMapping;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Which canonical fields the three-way comparison covers, and — the point of
 * this class — <b>why</b> each excluded one is excluded (APL-1.3, APL-1.5,
 * APL-12).
 *
 * <p>Two of the exclusions look alike from the outside and are not: a link and
 * an attachment reference are out <b>by their {@code kind}</b>, permanently,
 * because their identifier differs between the two sides by construction; a
 * scalar no direction can carry is out because the comparison could only ever
 * answer "nothing was done" about it. The second is a property of one document
 * and stops holding when the document changes — which is exactly why the first
 * must not be derived from it.
 */
class ComparedFieldsTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    @DisplayName("APL-12.2: an attachment reference is out by kind, not by the absence of a write")
    void attachmentReferencesAreExcludedByKind() {
        // Both sides read it and both sides *also* declare a write, which
        // MAP-23 refuses at the save path — the document is built here anyway,
        // because a rule that only holds for documents the save path admits is
        // a rule that disappears the day the save path changes.
        SelectionMapping mapping = mapping("attachments", "attachmentRef");

        assertThat(ComparedFields.outsideTheComparison(mapping))
                .as("compared as a value, the two sides' identifiers differ on every tick, every"
                        + " such record goes to NEEDS_ATTENTION and a declared threshold stops the"
                        + " flow")
                .contains("attachments");
    }

    @Test
    @DisplayName("APL-1.5: a scalar both sides carry stays in the comparison")
    void anOrdinaryScalarStaysIn() {
        SelectionMapping mapping = mapping("summary", "scalar");

        assertThat(ComparedFields.outsideTheComparison(mapping)).doesNotContain("summary");
    }

    @Test
    @DisplayName("APL-13.4: поле, которое несло только закрытое признаком направление, выходит из сравнения")
    void aFieldOnlyTheClosedDirectionCouldCarryLeavesTheComparison() {
        // The own side reads `summary` and the external side writes it, and
        // nothing else carries it; the own side is then declared unpolled.
        JsonNode document = document("""
                {
                  "sides": {"A": {"connector": "sferaTasks", "own": true, "polled": false},
                            "B": {"connector": "msTfs"}},
                  "selections": {"task": {"mappings": {
                    "A": {"canonFields": {"summary": {"kind": "scalar"}, "title": {"kind": "scalar"}},
                          "read": {"summary": [{"nativeField": "summary", "expression": "summary"}]},
                          "write": {"title": [{"nativeField": "title", "expression": "$"}]}},
                    "B": {"canonFields": {"summary": {"kind": "scalar"}, "title": {"kind": "scalar"}},
                          "read": {"title": [{"nativeField": "title", "expression": "title"}]},
                          "write": {"summary": [{"nativeField": "summary", "expression": "$"}]}}
                  }}}
                }
                """);
        SelectionMapping mapping = SelectionMapping.of(FlowConfigEnvelope.of(document), "task");

        assertThat(ComparedFields.outsideTheComparison(mapping))
                .as("left in, it makes APL-2.1 unreachable for every record carrying it — the"
                        + " argument APL-1.5 excludes a field with no receiving write by")
                .contains("summary")
                .doesNotContain("title");
    }

    @Test
    @DisplayName("DEL-7, D139: оценка удаления смотрит и на поле, которое несёт только закрытое направление")
    void theDeletionCheckIsNotNarrowedByThePollingFlag() {
        JsonNode document = document("""
                {
                  "sides": {"A": {"connector": "sferaTasks", "own": true, "polled": false},
                            "B": {"connector": "msTfs"}},
                  "selections": {"task": {"mappings": {
                    "A": {"canonFields": {"summary": {"kind": "scalar"}, "title": {"kind": "scalar"},
                                          "stamp": {"kind": "scalar"},
                                          "parent": {"kind": "link", "cardinality": "one"}},
                          "read": {"summary": [{"nativeField": "summary", "expression": "summary"}],
                                   "stamp": [{"nativeField": "stamp", "expression": "stamp"}],
                                   "parent": [{"nativeField": "parent", "expression": "parent"}]},
                          "write": {"title": [{"nativeField": "title", "expression": "$"}]}},
                    "B": {"canonFields": {"summary": {"kind": "scalar"}, "title": {"kind": "scalar"},
                                          "parent": {"kind": "link", "cardinality": "one"}},
                          "read": {"title": [{"nativeField": "title", "expression": "title"}]},
                          "write": {"summary": [{"nativeField": "summary", "expression": "$"}],
                                    "parent": [{"nativeField": "parent", "expression": "$"}]}}
                  }}}
                }
                """);
        SelectionMapping mapping = SelectionMapping.of(FlowConfigEnvelope.of(document), "task");

        assertThat(ComparedFields.outsideTheDeletionCheck(mapping))
                .as("правка поля, которое везёт только закрытое направление, — работа, которую"
                        + " признак держит непереносённой, и удаление поверх неё не переносится;"
                        + " поле, которого не несёт ни одно объявленное направление, и связь"
                        + " остаются вне оценки по прежним причинам")
                .doesNotContain("summary", "title")
                .contains("stamp", "parent");
        assertThat(ComparedFields.outsideTheComparison(mapping))
                .as("сравнение этим не задето: для него поле по-прежнему вне (APL-13.4)")
                .contains("summary");
    }

    @Test
    @DisplayName("APL-13.4: связь, которую несло только закрытое направление, не сравнивается")
    void aLinkOnlyTheClosedDirectionCouldCarryIsNotCompared() {
        JsonNode document = document("""
                {
                  "sides": {"A": {"connector": "sferaTasks", "own": true, "polled": false},
                            "B": {"connector": "msTfs"}},
                  "selections": {"task": {"mappings": {
                    "A": {"canonFields": {"parent": {"kind": "link", "cardinality": "one"},
                                          "title": {"kind": "scalar"}},
                          "read": {"parent": [{"nativeField": "parent", "expression": "parent"}]},
                          "write": {"title": [{"nativeField": "title", "expression": "$"}]}},
                    "B": {"canonFields": {"parent": {"kind": "link", "cardinality": "one"},
                                          "title": {"kind": "scalar"}},
                          "read": {"title": [{"nativeField": "title", "expression": "title"}]},
                          "write": {"parent": [{"nativeField": "parent", "expression": "$"}]}}
                  }}}
                }
                """);
        SelectionMapping mapping = SelectionMapping.of(FlowConfigEnvelope.of(document), "task");

        assertThat(ComparedFields.linkFieldsInTheComparison(mapping)).doesNotContain("parent");
    }

    /** The same declaration on both sides, which is how a flow carries a field. */
    private static SelectionMapping mapping(String field, String kind) {
        String side = """
                {
                  "canonFields": {"%s": {"kind": "%s"}},
                  "read": {"%s": [{"nativeField": "native_%s", "expression": "native_%s"}]},
                  "write": {"%s": [{"nativeField": "native_%s", "expression": "$"}]}
                }
                """.formatted(field, kind, field, field, field, field, field);
        JsonNode document = document("""
                {
                  "sides": {"A": {"connector": "sferaTasks", "own": true}, "B": {"connector": "msTfs"}},
                  "selections": {"task": {"mappings": {"A": %s, "B": %s}}}
                }
                """.formatted(side, side));
        return SelectionMapping.of(FlowConfigEnvelope.of(document), "task");
    }

    private static JsonNode document(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (Exception e) {
            throw new IllegalArgumentException(e);
        }
    }
}
