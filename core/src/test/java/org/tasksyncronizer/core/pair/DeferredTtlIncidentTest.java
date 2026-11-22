package org.tasksyncronizer.core.pair;

import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.operatorconsole.IncidentClassifier;
import org.tasksyncronizer.core.operatorconsole.RaisedIncident;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Task 2.3: the D30 alert on a wait that outlived its flow's TTL stops being a
 * log line and becomes a stored incident (OPS-6.2).
 *
 * <p>Raised by the job that expires the pair rather than by whichever capability
 * recorded the wait: the expiry is where the fact becomes true, and a wait
 * recorded hours earlier was not yet news.
 */
class DeferredTtlIncidentTest extends AbstractPairPostgresTest {

    private final MutableClock clock = new MutableClock(Instant.parse("2026-09-05T10:00:00Z"));
    private final InMemoryDeferredOperations operations = new InMemoryDeferredOperations();
    private final PairLifecycle lifecycle = new PairLifecycle(clock, operations);
    private final List<RaisedIncident> raised = new ArrayList<>();

    private final DeferredTtlExpiryHandler handler = new DeferredTtlExpiryHandler(
            lifecycle, new FlowConfigRepository(), (ctx, incident) -> raised.add(incident));

    @Test
    void anExpiredWaitIsStoredAsAnIncidentAndNotOnlyLogged() {
        UUID flowId = newFlow();
        EntityPair pair = deferredSince(flowId);

        clock.advance(Duration.ofHours(25));
        handler.run(flowId, dsl());

        assertThat(raised).singleElement().satisfies(incident -> {
            assertThat(incident.classifier()).isEqualTo(IncidentClassifier.DEPENDENCY_TIMEOUT);
            assertThat(incident.pairId())
                    .as("the pair whose wait expired is what an operator goes and looks at")
                    .isEqualTo(pair.id());
            assertThat(incident.detail().fields())
                    .containsEntry("identifier", "parent")
                    .containsKey("message");
        });
    }

    /**
     * OPS-4.2 and OPS-11 together: the cause has to be the same value for every
     * pair the same thing happened to, because the threshold groups by
     * (classifier, fingerprint) and counts distinct pairs.
     *
     * <p>The detail is canonicalized and hashed into that fingerprint, so a
     * whole dependency list joined into one field gave every pair a cause of its
     * own — {@code unresolvedFor} returns rows in whatever order they come, so
     * even two pairs waiting on the same two targets differed — and a timestamp
     * in the message finished the job. One cause on a hundred pairs then read as
     * a hundred causes of one pair each: the threshold never fired, and
     * {@code v_incidents_by_cause} showed no spike.
     */
    @Test
    void twoPairsWaitingOnTheSameThingShareOneCause() {
        UUID flowId = newFlow();
        deferredOn(flowId, "parent:EXT-9");
        clock.advance(Duration.ofMinutes(5));
        deferredOn(flowId, "parent:EXT-9");

        clock.advance(Duration.ofHours(25));
        handler.run(flowId, dsl());

        assertThat(raised).hasSize(2);
        assertThat(raised).extracting(incident -> incident.detail().fingerprint())
                .as("two pairs, one cause — which is the only shape the threshold can count")
                .hasSize(2)
                .satisfies(prints -> assertThat(prints.get(0)).isEqualTo(prints.get(1)));
    }

    /** And a wait on several things is one incident each, not one field holding a list. */
    @Test
    void aWaitOnSeveralThingsIsOneIncidentPerThing() {
        UUID flowId = newFlow();
        EntityPair pending = lifecycle.createPending(dsl(),
                new EntityPairIdentity(flowId, "task", "EXT-" + UUID.randomUUID(), null));
        lifecycle.defer(dsl(), pending.id(), "parent:EXT-9");
        lifecycle.defer(dsl(), pending.id(), "blocks:EXT-4");

        clock.advance(Duration.ofHours(25));
        handler.run(flowId, dsl());

        assertThat(raised)
                .as("`identifier` names one thing, as DetailField defines it — never a list")
                .extracting(incident -> incident.detail().fields().get("identifier"))
                .containsExactlyInAnyOrder("blocks:EXT-4", "parent:EXT-9");
    }

    @Test
    void aWaitInsideItsTtlRaisesNothing() {
        UUID flowId = newFlow();
        deferredSince(flowId);

        clock.advance(Duration.ofHours(1));
        handler.run(flowId, dsl());

        assertThat(raised).isEmpty();
    }

    /**
     * Task 5.3a (OPS-11): this job raises incidents, so this job evaluates the
     * threshold — every job that can produce an explosion has to be able to stop
     * the flow, rather than waiting for whichever job happens to run next.
     */
    @Test
    void theTtlSweepEvaluatesTheThresholdOnItsOwnTick() {
        UUID flowId = newFlow();
        List<UUID> enforcedFor = new ArrayList<>();
        DeferredTtlExpiryHandler enforcing = new DeferredTtlExpiryHandler(
                lifecycle, new FlowConfigRepository(), (ctx, incident) -> raised.add(incident),
                (flow, document, context) -> enforcedFor.add(flow));

        new FlowConfigRepository().save(dsl(), flowId, document(), 0);
        enforcing.run(flowId, dsl());

        assertThat(enforcedFor).containsExactly(flowId);
    }

    private static com.fasterxml.jackson.databind.JsonNode document() {
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper().readTree("""
                    {"sides": {"A": {"connector": "own-system", "own": true},
                               "B": {"connector": "jira"}},
                     "selections": {"task": {}}}""");
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    /** A pair deferred on one dependency, at the clock's current instant. */
    private EntityPair deferredSince(UUID flowId) {
        return deferredOn(flowId, "parent");
    }

    private EntityPair deferredOn(UUID flowId, String dependency) {
        EntityPair pending = lifecycle.createPending(dsl(),
                new EntityPairIdentity(flowId, "task", "EXT-" + UUID.randomUUID(), null));
        return lifecycle.defer(dsl(), pending.id(), dependency);
    }
}
