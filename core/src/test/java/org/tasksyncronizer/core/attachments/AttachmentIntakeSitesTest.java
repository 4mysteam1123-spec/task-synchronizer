package org.tasksyncronizer.core.attachments;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.InMemoryConnector;
import org.tasksyncronizer.core.enumdictionary.EnumDictionaries;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.initialload.Connectors;
import org.tasksyncronizer.core.initialload.InitialLoadBatchBudget;
import org.tasksyncronizer.core.initialload.InitialLoadBatchHandler;
import org.tasksyncronizer.core.initialload.LoadCounterpartCreator;
import org.tasksyncronizer.core.initialload.LoadMatcher;
import org.tasksyncronizer.core.initialload.LoadProgressRepository;
import org.tasksyncronizer.core.initialload.LoadedLinks;
import org.tasksyncronizer.core.initialload.ReplayResumer;
import org.tasksyncronizer.core.initialload.RevisionReplayProgressRepository;
import org.tasksyncronizer.core.mapping.CrossFlowValueSource;
import org.tasksyncronizer.core.operatorconsole.IncidentIntake;
import org.tasksyncronizer.core.pair.DeferredOperations;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.PairLifecycle;
import org.tasksyncronizer.core.usermapping.UserIdentityResolvers;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Where attachment references are taken in (LINK-32, IL-20) — and the hole that
 * taking them in from the poll tick alone would leave.
 *
 * <p>Polling delivers what changed after the watermark (CD-2). A record created
 * by the backfill and never edited since is therefore never delivered, so its
 * attachments would never travel — <b>and nothing could be shown for it</b>,
 * because no carrier row would exist to report as uncarried. That is the defect
 * this class is about, and it is invisible to every other test in the tree.
 */
class AttachmentIntakeSitesTest extends AbstractAttachmentPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-09-15T10:00:00Z"), ZoneOffset.UTC);
    private static final String TASK = "task";

    private final FlowConfigRepository configs = new FlowConfigRepository();
    private final EntityPairRepository pairs = new EntityPairRepository();
    private final AttachmentRefRepository carrier = new AttachmentRefRepository();
    private final LoadProgressRepository progress = new LoadProgressRepository();

    @Test
    @DisplayName("IL-20.1/LINK-32.1: a record the load created has its references on the books at once")
    void theLoadRecordsTheReferencesOfWhatItRead() {
        UUID flow = newFlow();
        InMemoryConnector source = InMemoryConnector.builder().build();
        InMemoryConnector target = InMemoryConnector.builder().build();
        source.seed("EXT-1", Instant.parse("2026-09-15T09:00:00Z"), MAPPER.createObjectNode());
        source.withAttachment("EXT-1", "evidence.log", "the bytes".getBytes(StandardCharsets.UTF_8));
        configs.save(dsl(), flow, document(), 0);

        load(flow, source, target).run(flow, dsl());

        UUID pair = pairs.findBySideId(dsl(), flow, TASK, SideLabel.B, "EXT-1").orElseThrow().id();
        assertThat(carrier.ofPair(dsl(), pair))
                .as("committed with the snapshot and the pair's move to SYNCED: separately, the pair"
                        + " is synchronized while its attachments are on nobody's books, and the"
                        + " attachment job reports that there is nothing to carry")
                .singleElement()
                .satisfies(row -> {
                    assertThat(row.side()).isEqualTo(SideLabel.B);
                    assertThat(row.fileName()).isEqualTo("evidence.log");
                    assertThat(row.hashed())
                            .as("the reference is known to the tick that read the record; the hash"
                                    + " comes later, from the attachment job")
                            .isFalse();
                });
    }

    @Test
    @DisplayName("IL-20.2: the load moves no bytes and has no attachment phase of its own")
    void theLoadMovesNoBytes() {
        UUID flow = newFlow();
        InMemoryConnector source = InMemoryConnector.builder().build();
        InMemoryConnector target = InMemoryConnector.builder().build();
        source.seed("EXT-1", Instant.parse("2026-09-15T09:00:00Z"), MAPPER.createObjectNode());
        source.withAttachment("EXT-1", "evidence.log", "the bytes".getBytes(StandardCharsets.UTF_8));
        int seeded = source.attachmentCalls();
        configs.save(dsl(), flow, document(), 0);

        load(flow, source, target).run(flow, dsl());

        assertThat(source.attachmentCalls() - seeded)
                .as("a link phase exists because a link cannot be written before its target has a"
                        + " counterpart; an attachment has no such dependency, so a phase for it"
                        + " here would be a phase waiting for nothing in particular")
                .isZero();
        assertThat(target.attachmentCalls()).isZero();
    }

    @Test
    @DisplayName("LINK-27.1: the poll tick fixes the reference and moves not one byte")
    void thePollTickRecordsTheReferenceAndCallsNoAttachmentMethod() {
        UUID flow = newFlow();
        InMemoryConnector a = InMemoryConnector.builder().build();
        InMemoryConnector b = InMemoryConnector.builder().build();
        a.seed("EXT-1", Instant.parse("2026-09-15T09:00:00Z"), MAPPER.createObjectNode());
        b.seed("OWN-1", Instant.parse("2026-09-15T09:00:00Z"), MAPPER.createObjectNode());
        UUID pair = pairedRecord(flow, "EXT-1", "OWN-1");
        new org.tasksyncronizer.core.canon.EntityPairSnapshotRepository(dsl()).save(
                new org.tasksyncronizer.core.canon.EntityPairSnapshot(
                        pair, Map.of(), Map.of(),
                        org.tasksyncronizer.core.canon.SnapshotLinks.of(Map.of()), 1));
        new PairLifecycle(CLOCK, DeferredOperations.unavailable())
                .transition(dsl(), pair, org.tasksyncronizer.core.pair.PairState.SYNCED);
        a.withAttachment("EXT-1", "evidence.log", "the bytes".getBytes(StandardCharsets.UTF_8));
        int seeded = a.attachmentCalls();
        configs.save(dsl(), flow, pollDocument(), 0);

        applier(flow, a, b).apply(
                new org.tasksyncronizer.core.initialload.LoadedRecord(
                        flow, TASK, SideLabel.A, a.get("EXT-1").orElseThrow()),
                org.tasksyncronizer.core.changeapplication.ConfiguredSelection.of(
                        configs.find(dsl(), flow).orElseThrow(), TASK),
                dsl());

        assertThat(carrier.ofPair(dsl(), pair))
                .as("the reference arrives in the ordinary paged read the tick performs anyway; the"
                        + " bytes are somebody else's job")
                .singleElement()
                .satisfies(row -> assertThat(row.side()).isEqualTo(SideLabel.A));
        assertThat(a.attachmentCalls() - seeded)
                .as("not one attachment method is called by the poll path (LINK-27.1)")
                .isZero();
        assertThat(b.attachmentCalls()).isZero();
    }

    @Test
    @DisplayName("APL-12.1: one attachment under two identifiers is no divergence")
    void twoIdentifiersForOneAttachmentAreNotADivergence() {
        UUID flow = newFlow();
        InMemoryConnector a = InMemoryConnector.builder().build();
        InMemoryConnector b = InMemoryConnector.builder().build();
        a.seed("EXT-1", Instant.parse("2026-09-15T09:00:00Z"), MAPPER.createObjectNode());
        b.seed("OWN-1", Instant.parse("2026-09-15T09:00:00Z"), MAPPER.createObjectNode());
        UUID pair = pairedRecord(flow, "EXT-1", "OWN-1");
        new org.tasksyncronizer.core.canon.EntityPairSnapshotRepository(dsl()).save(
                new org.tasksyncronizer.core.canon.EntityPairSnapshot(
                        pair, Map.of(), Map.of(),
                        org.tasksyncronizer.core.canon.SnapshotLinks.of(Map.of()), 1));
        new PairLifecycle(CLOCK, DeferredOperations.unavailable())
                .transition(dsl(), pair, org.tasksyncronizer.core.pair.PairState.SYNCED);
        // The same file on both sides, under the identifiers each system issued.
        a.withAttachment("EXT-1", "evidence.log", "the bytes".getBytes(StandardCharsets.UTF_8));
        b.withAttachment("OWN-1", "evidence.log", "the bytes".getBytes(StandardCharsets.UTF_8));
        configs.save(dsl(), flow, pollDocument(), 0);

        applier(flow, a, b).apply(
                new org.tasksyncronizer.core.initialload.LoadedRecord(
                        flow, TASK, SideLabel.A, a.get("EXT-1").orElseThrow()),
                org.tasksyncronizer.core.changeapplication.ConfiguredSelection.of(
                        configs.find(dsl(), flow).orElseThrow(), TASK),
                dsl());

        assertThat(dsl().fetchValue(dsl()
                .resultQuery("select state from entity_pair where id = ?", pair)
                .coerce(org.jooq.impl.DSL.field("state", String.class))))
                .as("an attachment identifier differs between the two sides by construction, so"
                        + " compared as a value every such record would read as diverged on every"
                        + " tick and, at a declared threshold, stop the flow (APL-12.1)")
                .isEqualTo("SYNCED");
        assertThat(b.patchesReceived())
                .as("and nothing is written to the other side over it")
                .isEmpty();
    }

    private org.tasksyncronizer.core.changeapplication.DetectedChangeApplier applier(
            UUID flow, InMemoryConnector a, InMemoryConnector b) {

        return new org.tasksyncronizer.core.changeapplication.DetectedChangeApplier(
                Connectors.of(Map.of("sferaTasks", a, "msTfs", b)),
                pairs,
                new PairLifecycle(CLOCK, DeferredOperations.unavailable()),
                UserIdentityResolvers.empty(),
                EnumDictionaries.empty(),
                CrossFlowValueSource.noSubscriptions(),
                IncidentIntake.logging(),
                new org.tasksyncronizer.core.links.LinkAttachmentRepository(),
                new org.tasksyncronizer.core.links.LinkResolver(pairs),
                new org.tasksyncronizer.core.links.PendingOperations(),
                org.tasksyncronizer.core.changeapplication.DeletionTransfer.none(),
                new StoredAttachmentIntake(carrier, CLOCK),
                CLOCK);
    }

    private static JsonNode pollDocument() {
        try {
            return MAPPER.readTree("""
                    {
                      "sides": {"A": {"connector": "sferaTasks", "own": false},
                                "B": {"connector": "msTfs", "own": true}},
                      "attachments": {"transferAttachments": true},
                      "selections": {"task": {"mappings": {
                        "A": {"canonFields": {"attachments": {"kind": "attachmentRef"}},
                              "read": {"attachments": [{"nativeField": "attachments",
                                        "expression": "attachments.{'id': id, 'fileName': name}"}]}},
                        "B": {"canonFields": {"attachments": {"kind": "attachmentRef"}},
                              "read": {"attachments": [{"nativeField": "attachments",
                                        "expression": "attachments.{'id': id, 'fileName': name}"}]}}
                      }}}
                    }
                    """);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private InitialLoadBatchHandler load(
            UUID flow, InMemoryConnector source, InMemoryConnector target) {

        Connectors connectors = Connectors.of(Map.of("own-system", target, "jira", source));
        PairLifecycle lifecycle = new PairLifecycle(CLOCK, DeferredOperations.unavailable());
        LoadCounterpartCreator creator = new LoadCounterpartCreator(
                configs, connectors, UserIdentityResolvers.empty(), EnumDictionaries.empty(),
                CrossFlowValueSource.noSubscriptions(), new RevisionReplayProgressRepository(),
                IncidentIntake.logging());
        LoadMatcher matcher = new LoadMatcher(configs, lifecycle, pairs, creator,
                IncidentIntake.logging(), LoadedLinks.none(),
                new StoredAttachmentIntake(carrier, CLOCK));
        return new InitialLoadBatchHandler(
                configs, connectors, progress, matcher,
                InitialLoadBatchBudget.of(50, Duration.ofHours(1)), CLOCK, ReplayResumer.none());
    }

    private static JsonNode document() {
        try {
            return MAPPER.readTree("""
                    {
                      "sides": {"A": {"connector": "own-system", "own": true},
                                "B": {"connector": "jira"}},
                      "attachments": {"transferAttachments": true},
                      "selections": {"task": {"mappings": {
                        "A": {"canonFields": {"attachments": {"kind": "attachmentRef"}},
                              "read": {"attachments": [{"nativeField": "attachments",
                                        "expression": "attachments.{'id': id, 'fileName': name}"}]}},
                        "B": {"canonFields": {"attachments": {"kind": "attachmentRef"}},
                              "read": {"attachments": [{"nativeField": "attachments",
                                        "expression": "attachments.{'id': id, 'fileName': name}"}]}}
                      }}}
                    }
                    """);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
