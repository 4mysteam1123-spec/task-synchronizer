package org.tasksyncronizer.core.canon;

import com.fasterxml.jackson.databind.node.TextNode;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class CanonCodecTest {

    @Test
    void structurallyEqualEntitiesHashEqualRegardlessOfPropertyOrder() {
        Instant updatedAt = Instant.parse("2026-08-17T10:00:00Z");

        Map<String, com.fasterxml.jackson.databind.JsonNode> fieldsInOrder = new LinkedHashMap<>();
        fieldsInOrder.put("summary", TextNode.valueOf("Fix the bug"));
        fieldsInOrder.put("priority", TextNode.valueOf("high"));

        Map<String, com.fasterxml.jackson.databind.JsonNode> fieldsReversed = new LinkedHashMap<>();
        fieldsReversed.put("priority", TextNode.valueOf("high"));
        fieldsReversed.put("summary", TextNode.valueOf("Fix the bug"));

        Map<String, List<String>> linksInOrder = new LinkedHashMap<>();
        linksInOrder.put("parent", List.of("OWN-1"));
        linksInOrder.put("related", List.of("OWN-2", "OWN-3"));

        Map<String, List<String>> linksReversed = new LinkedHashMap<>();
        linksReversed.put("related", List.of("OWN-2", "OWN-3"));
        linksReversed.put("parent", List.of("OWN-1"));

        CanonEntity a = new CanonEntity("EXT-1", "issue", updatedAt, false, linksInOrder, fieldsInOrder, 1);
        CanonEntity b = new CanonEntity("EXT-1", "issue", updatedAt, false, linksReversed, fieldsReversed, 1);

        assertThat(CanonCodec.hash(a)).isEqualTo(CanonCodec.hash(b));
    }

    @Test
    void differingFieldValueChangesHash() {
        Instant updatedAt = Instant.parse("2026-08-17T10:00:00Z");

        CanonEntity a = new CanonEntity("EXT-1", "issue", updatedAt, false, Map.of(), Map.of(
                "summary", TextNode.valueOf("Fix the bug")), 1);
        CanonEntity b = new CanonEntity("EXT-1", "issue", updatedAt, false, Map.of(), Map.of(
                "summary", TextNode.valueOf("Fix a different bug")), 1);

        assertThat(CanonCodec.hash(a)).isNotEqualTo(CanonCodec.hash(b));
    }

    @Test
    void theCanonicalFormOfAnEntityWithLinksIsUnchanged() {
        // The pair's snapshot gained a links part (CANON-10), and this pins
        // that the *canonical form* did not move with it. The links part is
        // derived — resolved through `entity_pair` when the snapshot is written
        // — so `CanonEntity.links` stays the source side's identifiers and
        // `CanonCodec` keeps writing them as it did. Were that form to change,
        // every stored snapshot's hash in every deployment would be invalid and
        // the change would belong to a canon version bump (D47, D48).
        //
        // A literal rather than a recomputation: a golden value compared with
        // itself proves nothing, and this number is what a deployed snapshot
        // was hashed under.
        CanonEntity entity = new CanonEntity("EXT-1", "issue",
                Instant.parse("2026-08-17T10:00:00Z"), false,
                Map.of("parent", List.of("OWN-1")),
                Map.of("summary", TextNode.valueOf("Fix the bug")), 1);

        assertThat(CanonCodec.hash(entity)).isEqualTo("47dbeadc9d7c8360043c49ecd1e966880faf01d09c292eae75ae40c954029d64");
    }
}
