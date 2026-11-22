package org.tasksyncronizer.core.canon;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.BooleanNode;
import com.fasterxml.jackson.databind.node.DoubleNode;
import com.fasterxml.jackson.databind.node.TextNode;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Combinators;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * CI-enforced reversibility invariant (D44): {@code fromCanon(toCanon(x))}
 * must hash-equal {@code x}. At the canon-model level, "toCanon"/"fromCanon"
 * are {@link CanonCodec#canonicalize} / {@link CanonCodec#fromCanonicalJson}
 * — the structural round trip every connector's own {@code kind}-specific
 * round trip builds on. The generator here is a placeholder covering the
 * scalar JSON value shapes the canon can carry; once mapping-config's
 * {@code kind} enum exists, a generator SHOULD be added per {@code kind} so
 * this property covers every field kind as D44 requires, not just scalars.
 */
class CanonEntityReversibilityProperties {

    @Property
    void fromCanonicalJsonOfCanonicalizeHashEqualsOriginal(@ForAll("canonEntities") CanonEntity entity) {
        byte[] canonicalBytes = CanonCodec.canonicalize(entity);
        CanonEntity roundTripped = CanonCodec.fromCanonicalJson(canonicalBytes);

        assertThat(CanonCodec.hash(roundTripped)).isEqualTo(CanonCodec.hash(entity));
    }

    @Provide
    Arbitrary<CanonEntity> canonEntities() {
        Arbitrary<String> id = Arbitraries.strings().alpha().numeric().ofMinLength(1).ofMaxLength(20);
        Arbitrary<String> type = Arbitraries.of("issue", "task", "bug", "epic");
        Arbitrary<Instant> updatedAt = Arbitraries.longs()
                .between(0L, 4_102_444_800L) // 1970-01-01 .. 2100-01-01
                .map(Instant::ofEpochSecond);
        Arbitrary<Boolean> deleted = Arbitraries.of(true, false);
        Arbitrary<Integer> canonVersion = Arbitraries.integers().between(1, 5);

        Arbitrary<Map<String, List<String>>> links = links();
        Arbitrary<Map<String, JsonNode>> fields = fields();

        return Combinators.combine(id, type, updatedAt, deleted, links, fields, canonVersion)
                .as(CanonEntity::new);
    }

    private static Arbitrary<Map<String, List<String>>> links() {
        Arbitrary<String> linkName = Arbitraries.of("parent", "related", "blocks");
        Arbitrary<List<String>> targets = Arbitraries.strings().alpha().ofMinLength(1).ofMaxLength(10)
                .list().ofMinSize(0).ofMaxSize(3);
        return Arbitraries.maps(linkName, targets).ofMinSize(0).ofMaxSize(3);
    }

    private static Arbitrary<Map<String, JsonNode>> fields() {
        Arbitrary<String> fieldName = Arbitraries.of("summary", "priority", "storyPoints", "flagged");
        Arbitrary<JsonNode> scalarValue = Arbitraries.oneOf(
                Arbitraries.strings().alpha().ofMaxLength(30).map(TextNode::valueOf),
                Arbitraries.doubles().between(-1000, 1000).map(DoubleNode::valueOf),
                Arbitraries.of(true, false).map(BooleanNode::valueOf));
        return Arbitraries.maps(fieldName, scalarValue).ofMinSize(0).ofMaxSize(4);
    }
}
