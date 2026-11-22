package org.tasksyncronizer.core.connector;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * What the shared fake understands a selection to mean, and what it refuses.
 *
 * <p>Worth pinning on a fixture, because the failure mode it guards against is
 * one no test driving it would report: a fake that quietly lists everything
 * answers every assertion about the records it returned, and the core code
 * under test looks correct while it synchronizes records the flow never
 * selected (D98). That is exactly how the duplicate-pair defect survived seven
 * capabilities.
 */
class InMemoryConnectorScopeTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Instant SEEDED_AT = Instant.parse("2026-01-01T00:00:00Z");

    private final InMemoryConnector connector = InMemoryConnector.builder().pageSize(10).build()
            .seed("A-1", SEEDED_AT, MAPPER.createObjectNode().put("state", "open").put("board", 7L))
            .seed("A-2", SEEDED_AT, MAPPER.createObjectNode().put("state", "done").put("board", 9L));

    @Test
    void theEmptyScopeIsTheWholeStore() {
        assertThat(listedUnder(ScopeDescriptor.everything())).containsExactly("A-1", "A-2");
    }

    @Test
    void matchNarrowsByNativeFieldValue() {
        assertThat(listedUnder(scope("""
                {"match": {"state": "open"}}"""))).containsExactly("A-1");
    }

    @Test
    void matchOnANumberComparesTheNumberRatherThanItsNodeType() {
        assertThat(listedUnder(scope("""
                {"match": {"board": 7}}""")))
                .as("a scope parsed from configuration JSON holds an IntNode where a stored value "
                        + "holds a LongNode; compared strictly, a selection on a number matches "
                        + "nothing and the pass reports the side drained")
                .containsExactly("A-1");
    }

    @Test
    void aSettingItDoesNotKnowIsRefusedRatherThanIgnored() {
        assertThatThrownBy(() -> listedUnder(scope("""
                {"jql": "project = OPS"}""")))
                .isInstanceOf(ConnectorException.class)
                .hasMessageContaining("jql");
    }

    @Test
    void aMalformedMatchIsRefusedRatherThanMatchingEverything() {
        assertThatThrownBy(() -> listedUnder(scope("""
                {"match": "open"}""")))
                .as("the one key it knows, with a value it does not: iterating the properties of a "
                        + "non-object yields none, so the predicate would admit every entity — the "
                        + "silent widening this fake exists to refuse, reached through its own grammar")
                .isInstanceOf(ConnectorException.class);
    }

    private java.util.List<String> listedUnder(ScopeDescriptor scope) {
        return connector.listChanged(scope, Instant.EPOCH, Optional.empty()).items().stream()
                .map(ExternalEntity::id)
                .toList();
    }

    private static ScopeDescriptor scope(String json) {
        try {
            return ScopeDescriptor.of(MAPPER.readTree(json));
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }
}
