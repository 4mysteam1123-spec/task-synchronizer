package org.tasksyncronizer.core.connector;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.TextNode;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * F2's promise — a new integration is a connector plus configuration, with no
 * core change — is only true if core code can drive an arbitrary connector
 * without knowing which one it has. This test is that claim, exercised: the
 * same driver runs against two connectors that differ in capabilities, page
 * size, and data, and contains no reference to either.
 */
class ConnectorAgnosticDrivingTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    /**
     * A scope both subjects serve, selecting everything they hold. What it says
     * is beside the point here — the driver passes it through without reading
     * it (D98) — but a connector that honours its scope has to be handed one it
     * can honour, and refusing one it cannot is the contract, not a quirk.
     */
    private static final ScopeDescriptor SCOPE =
            ScopeDescriptor.of(MAPPER.createObjectNode().set("match", MAPPER.createObjectNode()));

    /**
     * Stand-in for the sync engine's poll loop: drains every page a connector
     * offers, using nothing but the contract.
     */
    private static List<ExternalEntity> drainChanges(Connector connector, Instant since) {
        List<ExternalEntity> collected = new ArrayList<>();
        Optional<PageCursor> cursor = Optional.empty();
        do {
            Page<ExternalEntity> page = connector.listChanged(SCOPE, since, cursor);
            collected.addAll(page.items());
            cursor = page.nextCursor();
        } while (cursor.isPresent());
        return collected;
    }

    @Test
    void drivesTwoUnrelatedConnectorsThroughTheSameCode() {
        InMemoryConnector patching = InMemoryConnector.builder()
                .capabilities(ConnectorCapabilities.builder()
                        .partialUpdate(PartialUpdateSupport.supported())
                        .build())
                .pageSize(1)
                .build();
        InMemoryConnector overwriting = InMemoryConnector.builder()
                .capabilities(ConnectorCapabilities.builder()
                        .partialUpdate(PartialUpdateSupport.unsupported(OptimisticConcurrency.ETAG))
                        .build())
                .pageSize(50)
                .build();

        patching.seed("A-1", Instant.parse("2026-01-01T00:00:00Z"), MAPPER.createObjectNode().put("summary", "one"));
        patching.seed("A-2", Instant.parse("2026-01-02T00:00:00Z"), MAPPER.createObjectNode().put("summary", "two"));
        overwriting.seed("B-9", Instant.parse("2026-01-03T00:00:00Z"), MAPPER.createObjectNode().put("name", "nine"));

        assertThat(drainChanges(patching, Instant.EPOCH)).extracting(ExternalEntity::id)
                .containsExactly("A-1", "A-2");
        assertThat(drainChanges(overwriting, Instant.EPOCH)).extracting(ExternalEntity::id)
                .containsExactly("B-9");
    }

    @Test
    void appliesTheSamePatchToEitherConnectorWithoutBranchingOnCapabilities() {
        List<InMemoryConnector> connectors = List.of(
                InMemoryConnector.builder()
                        .capabilities(ConnectorCapabilities.builder()
                                .partialUpdate(PartialUpdateSupport.supported())
                                .build())
                        .build(),
                InMemoryConnector.builder()
                        .capabilities(ConnectorCapabilities.builder()
                                .partialUpdate(PartialUpdateSupport.unsupported(OptimisticConcurrency.NONE))
                                .build())
                        .build());

        EntityPatch patch = new EntityPatch(List.of(
                new CanonFieldChange.ResolvedValue("title", "summary", FieldKind.SCALAR, new TextNode("renamed"))));

        for (Connector connector : connectors) {
            ((InMemoryConnector) connector).seed(
                    "E-1", Instant.parse("2026-01-01T00:00:00Z"),
                    MAPPER.createObjectNode().put("summary", "original"));

            connector.update("E-1", patch);

            assertThat(connector.get("E-1")).get()
                    .as("both connectors write under the native name the change carried, not under"
                            + " the canonical one (CONN-10.3)")
                    .extracting(entity -> entity.nativePayload().get("summary").asText())
                    .isEqualTo("renamed");
        }
    }

    @Test
    void listIdsPagesThroughTheSameContract() {
        InMemoryConnector connector = InMemoryConnector.builder().pageSize(2).build();
        for (int i = 1; i <= 5; i++) {
            connector.seed("E-" + i, Instant.parse("2026-01-01T00:00:00Z"), MAPPER.createObjectNode());
        }

        List<String> ids = new ArrayList<>();
        Optional<PageCursor> cursor = Optional.empty();
        do {
            Page<String> page = connector.listIds(SCOPE, cursor);
            ids.addAll(page.items());
            cursor = page.nextCursor();
        } while (cursor.isPresent());

        assertThat(ids).containsExactly("E-1", "E-2", "E-3", "E-4", "E-5");
    }
}
