package org.tasksyncronizer.core.pair;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.Direction;
import org.tasksyncronizer.core.mapping.CrossFlowValueSource;
import org.tasksyncronizer.core.mapping.EnumMappings;
import org.tasksyncronizer.core.mapping.ResolutionContext;
import org.tasksyncronizer.core.mapping.SkipRules;
import org.tasksyncronizer.core.mapping.UserIdentityResolver;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tasks 2.5, 2.7 and 2.7a: acting on mapping-config's directional skip decision
 * (D106) at the moment an entity would be created or written, driven by the
 * worked example of {@code docs/sync-platform-mapping-examples.md} §9.7.
 *
 * <p>The rules are the real ones, compiled from the JSON an analyst writes:
 * what is under test is the coupling between a decision and a pair, and a
 * stubbed decision would leave the direction qualifier — the whole subject of
 * §9.7 — untested.
 */
class SkipGateTest extends AbstractPairPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final ResolutionContext NO_REGISTRIES = ResolutionContext.of(
            EnumMappings.empty(), UserIdentityResolver.empty(), CrossFlowValueSource.noSubscriptions());

    /** §9.7: do not create a task in the external system while it is a draft. */
    private static final SkipRules DRAFT_NOT_CREATED_EXTERNALLY = SkipRules.of(json("""
            [{"condition": "fields.status = 'draft'", "appliesTo": "toExternal"}]
            """));

    private static final JsonNode DRAFT = json("""
            {"fields": {"status": "draft"}}
            """);
    private static final JsonNode BACKLOG = json("""
            {"fields": {"status": "backlog"}}
            """);

    private static final long CONFIG_VERSION = 3L;

    private final PairLifecycle lifecycle = new PairLifecycle(
            Clock.fixed(Instant.parse("2026-08-19T10:00:00Z"), ZoneOffset.UTC),
            new InMemoryDeferredOperations());
    private final SkipGate gate = new SkipGate(lifecycle);
    private final EntityPairRepository pairs = new EntityPairRepository();

    @Test
    void anOutboundCreationIsSuppressedWhileAnInboundChangeOnAnExistingPairIsStillApplied() {
        UUID flowId = newFlow();
        EntityPair draft = pending(flowId, "own-draft");
        EntityPair existing = synced(flowId, "own-existing");

        SkipGateOutcome creation = gate.act(dsl(), draft, Direction.TO_EXTERNAL,
                DRAFT_NOT_CREATED_EXTERNALLY.decide(DRAFT, Direction.TO_EXTERNAL, NO_REGISTRIES),
                CONFIG_VERSION);
        SkipGateOutcome inbound = gate.act(dsl(), existing, Direction.TO_OWN,
                DRAFT_NOT_CREATED_EXTERNALLY.decide(DRAFT, Direction.TO_OWN, NO_REGISTRIES),
                CONFIG_VERSION);

        assertThat(creation.suppressed()).isTrue();
        assertThat(pairs.find(dsl(), draft.id()).orElseThrow().state())
                .isEqualTo(PairState.SKIPPED);
        assertThat(inbound.suppressed())
                .as("only the operation in the direction the rule names is suppressed")
                .isFalse();
        assertThat(pairs.find(dsl(), existing.id()).orElseThrow().state())
                .isEqualTo(PairState.SYNCED);
    }

    @Test
    void aSuppressedCreationRecordsTheConfigurationVersionItWasSuppressedUnder() {
        EntityPair draft = pending(newFlow(), "own-1");

        gate.act(dsl(), draft, Direction.TO_EXTERNAL,
                DRAFT_NOT_CREATED_EXTERNALLY.decide(DRAFT, Direction.TO_EXTERNAL, NO_REGISTRIES),
                CONFIG_VERSION);

        assertThat(pairs.find(dsl(), draft.id()).orElseThrow().skipConfigVersion())
                .isEqualTo(CONFIG_VERSION);
    }

    @Test
    void anOutboundUpdateIsSuppressedOnAPairThatIsAlreadySyncedWithoutMovingIt() {
        // §9.7, second half: the record was moved back to `draft` after its
        // pair had been created. No SYNCED -> SKIPPED transition exists, so the
        // pair stays where it is and the snapshot is what holds the change.
        EntityPair pair = synced(newFlow(), "own-1");

        SkipGateOutcome outcome = gate.act(dsl(), pair, Direction.TO_EXTERNAL,
                DRAFT_NOT_CREATED_EXTERNALLY.decide(DRAFT, Direction.TO_EXTERNAL, NO_REGISTRIES),
                CONFIG_VERSION);

        assertThat(outcome.suppressed()).isTrue();
        assertThat(outcome.mayAdvanceSnapshot())
                .as("the unpropagated change stays outstanding, so it lands on the first cycle"
                        + " the rule stops matching")
                .isFalse();
        assertThat(pairs.find(dsl(), pair.id()).orElseThrow())
                .isEqualTo(pair);
    }

    @Test
    void onceTheRuleStopsMatchingTheOperationProceedsAndTheSnapshotMayAdvance() {
        EntityPair pair = synced(newFlow(), "own-1");

        SkipGateOutcome outcome = gate.act(dsl(), pair, Direction.TO_EXTERNAL,
                DRAFT_NOT_CREATED_EXTERNALLY.decide(BACKLOG, Direction.TO_EXTERNAL, NO_REGISTRIES),
                CONFIG_VERSION);

        assertThat(outcome.suppressed()).isFalse();
        assertThat(outcome.mayAdvanceSnapshot()).isTrue();
    }

    @Test
    void aRuleThatCouldNotBeEvaluatedDoesNotSuppressAndItsIncidentsAreCarriedOn() {
        EntityPair pair = synced(newFlow(), "own-1");
        SkipRules broken = SkipRules.of(json("""
                [{"condition": "$number(fields.status) > 1", "appliesTo": "toExternal"}]
                """));

        SkipGateOutcome outcome = gate.act(dsl(), pair, Direction.TO_EXTERNAL,
                broken.decide(DRAFT, Direction.TO_EXTERNAL, NO_REGISTRIES), CONFIG_VERSION);

        assertThat(outcome.suppressed()).isFalse();
        assertThat(outcome.incidents())
                .as("the rule is not in force and somebody has to learn that")
                .isNotEmpty();
        assertThat(pairs.find(dsl(), pair.id()).orElseThrow().state()).isEqualTo(PairState.SYNCED);
    }

    @Test
    void theWholeArcOfTheWorkedExample() {
        // §9.7 end to end: a draft is not created externally, the pair rests in
        // SKIPPED, the status leaves `draft`, and creation proceeds on the next
        // cycle with no manual intervention.
        UUID flowId = newFlow();
        EntityPair pair = pending(flowId, "own-1");

        gate.act(dsl(), pair, Direction.TO_EXTERNAL,
                DRAFT_NOT_CREATED_EXTERNALLY.decide(DRAFT, Direction.TO_EXTERNAL, NO_REGISTRIES),
                CONFIG_VERSION);
        assertThat(pairs.find(dsl(), pair.id()).orElseThrow().state()).isEqualTo(PairState.SKIPPED);

        EntityPair suppressed = pairs.find(dsl(), pair.id()).orElseThrow();
        EntityPair released = gate.reevaluate(dsl(), suppressed,
                DRAFT_NOT_CREATED_EXTERNALLY.decide(BACKLOG, Direction.TO_EXTERNAL, NO_REGISTRIES),
                CONFIG_VERSION).pair();
        assertThat(released.state()).isEqualTo(PairState.PENDING);

        SkipGateOutcome creation = gate.act(dsl(), released, Direction.TO_EXTERNAL,
                DRAFT_NOT_CREATED_EXTERNALLY.decide(BACKLOG, Direction.TO_EXTERNAL, NO_REGISTRIES),
                CONFIG_VERSION);
        assertThat(creation.suppressed()).isFalse();
        assertThat(lifecycle.transition(dsl(), released.id(), PairState.SYNCED).state())
                .isEqualTo(PairState.SYNCED);
    }

    private EntityPair pending(UUID flowId, String ownId) {
        return lifecycle.createPending(dsl(), new EntityPairIdentity(flowId, "task", ownId, null));
    }

    private EntityPair synced(UUID flowId, String ownId) {
        EntityPair pair = pending(flowId, ownId);
        return lifecycle.transition(dsl(), pair.id(), PairState.SYNCED);
    }

    private static JsonNode json(String text) {
        try {
            return MAPPER.readTree(text);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
