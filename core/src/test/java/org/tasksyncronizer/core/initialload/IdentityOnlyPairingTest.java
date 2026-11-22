package org.tasksyncronizer.core.initialload;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.canon.CanonEntity;
import org.tasksyncronizer.core.connector.Connector;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.pair.DeferredOperations;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.PairLifecycle;
import org.tasksyncronizer.core.operatorconsole.IncidentIntake;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * IL-18: a source record's counterpart is the one an {@code entity_pair} row
 * names, and nothing else — so the receiving system is never read to look for
 * one.
 *
 * <p>The claim is made by <b>what the counterpart side is allowed to answer</b>
 * rather than by counting calls: {@link CreateOnlyConnector} raises from every
 * read method of the contract, so an enumeration, a read by id or any other
 * attempt to find a counterpart over there fails this test loudly instead of
 * being asserted about afterwards. The one thing it serves is {@code create},
 * which is a write and is what IL-8 does with an unmatched record.
 */
class IdentityOnlyPairingTest extends AbstractInitialLoadPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String TASK = "task";

    private final LoadProgressRepository progress = new LoadProgressRepository();
    private final FlowConfigRepository configs = new FlowConfigRepository();
    private final EntityPairRepository pairs = new EntityPairRepository();
    private final PairLifecycle lifecycle = new PairLifecycle(
            Clock.fixed(Instant.parse("2026-08-19T10:00:00Z"), ZoneOffset.UTC),
            DeferredOperations.unavailable());
    private final List<String> created = new ArrayList<>();

    @Test
    void aSourceRecordWithNoPairRowHasACounterpartCreatedAndTheReceivingSystemIsNeverRead() {
        UUID flowId = flow("""
                {"sides": {"A": {"connector": "own-system", "own": true},
                           "B": {"connector": "jira"}},
                 "selections": {"task": {}}}""");

        batch(PagedFakeConnector.holding(2, 2)).run(flowId, dsl());

        assertThat(created)
                .as("IL-18.2: no pair row names the record, so it is unmatched and a counterpart is "
                        + "created for it")
                .containsExactly("EXT-1", "EXT-2");
        assertThat(pairs.findBySideId(dsl(), flowId, TASK, SideLabel.B, "EXT-1"))
                .hasValueSatisfying(pair -> assertThat(pair.identity().externalIdA()).isEqualTo("OWN-1"));
    }

    @Test
    void aStoredDocumentStillDeclaringTheRemovedMatchingSectionReadsOnlyTheSourceSide() {
        // The save path rejects this document by the name of the key (IL-18.3);
        // what is pinned here is the other half — a document that reached the
        // table before that rule existed must not resurrect the pass either.
        UUID flowId = flow("""
                {"sides": {"A": {"connector": "own-system", "own": true},
                           "B": {"connector": "jira"}},
                 "selections": {"task": {"initialLoad": {
                    "matchBy": [{"A": {"nativeField": "summary"}, "B": {"nativeField": "summary"}}]}}}}""");

        batch(PagedFakeConnector.holding(2, 2)).run(flowId, dsl());

        assertThat(created)
                .as("enumerating the receiving system to match by a field value is the mechanism this "
                        + "capability no longer has, whatever a stored document says")
                .containsExactly("EXT-1", "EXT-2");
    }

    @Test
    void aSourceRecordWhosePairRowExistsIsNotCreatedASecondTime() {
        UUID flowId = flow("""
                {"sides": {"A": {"connector": "own-system", "own": true},
                           "B": {"connector": "jira"}},
                 "selections": {"task": {}}}""");
        PagedFakeConnector source = PagedFakeConnector.holding(1, 1);
        batch(source).run(flowId, dsl());
        created.clear();
        progress.forget(dsl(), flowId, TASK, SideLabel.B, InitialLoadBatchHandler.DEFAULT_SCOPE);

        batch(PagedFakeConnector.holding(1, 1)).run(flowId, dsl());

        assertThat(created)
                .as("IL-18.1: the pair row names the counterpart, so the record is not unmatched and "
                        + "the receiving system is not asked about it either")
                .isEmpty();
    }

    /**
     * A batch whose source side is {@code source} and whose counterpart side
     * answers nothing but {@code create}.
     */
    private InitialLoadBatchHandler batch(Connector source) {
        LoadMatcher matcher = new LoadMatcher(
                configs,
                lifecycle,
                pairs,
                (record, pairId, recorder, context) -> {
                    String id = "OWN-" + record.entity().id().substring("EXT-".length());
                    created.add(record.entity().id());
                    recorder.created(id);
                    return CreatedCounterpart.complete(id, canonOf(record, id));
                },
                IncidentIntake.logging());
        return new InitialLoadBatchHandler(
                configs,
                Connectors.of(Map.of("own-system", new CreateOnlyConnector(), "jira", source)),
                progress,
                matcher,
                InitialLoadBatchBudget.of(10, Duration.ofHours(1)),
                Clock.fixed(Instant.parse("2026-08-19T10:00:00Z"), ZoneOffset.UTC));
    }

    private static CanonEntity canonOf(LoadedRecord record, String id) {
        return new CanonEntity(id, record.selection(), record.entity().updatedAt(), false,
                Map.of(), Map.of("summary", MAPPER.getNodeFactory().textNode("a record")), 1);
    }

    private UUID flow(String json) {
        UUID flowId = newFlow();
        configs.save(dsl(), flowId, document(json), 0);
        return flowId;
    }

    private static JsonNode document(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * The receiving system, as this capability is entitled to use it: a
     * counterpart may be written to it, and nothing may be read from it to find
     * one. Every read method is {@link FakeConnectorBase}'s, which raises.
     */
    private static final class CreateOnlyConnector extends FakeConnectorBase {

        @Override
        public String create(org.tasksyncronizer.core.connector.EntityDraft draft) {
            return "OWN-created";
        }
    }
}
