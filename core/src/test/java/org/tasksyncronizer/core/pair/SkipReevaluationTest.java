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
 * Tasks 2.6, 2.6a and tests 6.3, 6.11: a {@code SKIPPED} pair is a resting
 * state, left as soon as the rule that suppressed it stops matching — either
 * because the record changed, or because the flow is now running a different
 * configuration version (D69).
 */
class SkipReevaluationTest extends AbstractPairPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final ResolutionContext NO_REGISTRIES = ResolutionContext.of(
            EnumMappings.empty(), UserIdentityResolver.empty(), CrossFlowValueSource.noSubscriptions());

    private static final SkipRules DRAFT_NOT_CREATED_EXTERNALLY = SkipRules.of(json("""
            [{"condition": "fields.status = 'draft'", "appliesTo": "toExternal"}]
            """));

    private static final JsonNode DRAFT = json("""
            {"fields": {"status": "draft"}}
            """);
    private static final JsonNode BACKLOG = json("""
            {"fields": {"status": "backlog"}}
            """);

    private final PairLifecycle lifecycle = new PairLifecycle(
            Clock.fixed(Instant.parse("2026-08-19T10:00:00Z"), ZoneOffset.UTC),
            new InMemoryDeferredOperations());
    private final SkipGate gate = new SkipGate(lifecycle);
    private final EntityPairRepository pairs = new EntityPairRepository();

    @Test
    void aSkippedPairWhoseRuleStoppedMatchingReturnsToPendingWithNoOperatorAction() {
        EntityPair pair = skipped(newFlow(), 1L);

        SkipReevaluationOutcome after = gate.reevaluate(dsl(), pair,
                DRAFT_NOT_CREATED_EXTERNALLY.decide(BACKLOG, Direction.TO_EXTERNAL, NO_REGISTRIES), 1L);

        assertThat(after.stillSuppressed()).isFalse();
        assertThat(after.pair().state()).isEqualTo(PairState.PENDING);
        assertThat(after.pair().skipConfigVersion()).isNull();
    }

    @Test
    void aSkippedPairWhoseRuleStillMatchesStaysSkipped() {
        EntityPair pair = skipped(newFlow(), 1L);

        SkipReevaluationOutcome after = gate.reevaluate(dsl(), pair,
                DRAFT_NOT_CREATED_EXTERNALLY.decide(DRAFT, Direction.TO_EXTERNAL, NO_REGISTRIES), 1L);

        assertThat(after.stillSuppressed()).isTrue();
        assertThat(after.pair().state()).isEqualTo(PairState.SKIPPED);
    }

    @Test
    void aPairSuppressedUnderAnEarlierConfigurationVersionIsOfferedForReevaluation() {
        UUID flowId = newFlow();
        EntityPair stale = skipped(flowId, 1L);
        EntityPair current = skipped(flowId, 2L);

        assertThat(lifecycle.skippedPairsToReevaluate(dsl(), flowId, 2L, 100))
                .extracting(EntityPair::id)
                .as("a pair whose record never changed still leaves SKIPPED after a rule edit (D69),"
                        + " while one already evaluated under this version is not re-offered")
                .containsExactly(stale.id())
                .doesNotContain(current.id());
    }

    @Test
    void aRuleEditReleasesAPairWhoseRecordNeverChanged() {
        UUID flowId = newFlow();
        EntityPair pair = skipped(flowId, 1L);
        // The analyst removed the rule; the deployment restarted and the flow's
        // tick now runs under version 2.
        SkipRules edited = SkipRules.none();

        for (EntityPair stale : lifecycle.skippedPairsToReevaluate(dsl(), flowId, 2L, 100)) {
            gate.reevaluate(dsl(), stale,
                    edited.decide(DRAFT, Direction.TO_EXTERNAL, NO_REGISTRIES), 2L);
        }

        assertThat(pairs.find(dsl(), pair.id()).orElseThrow().state()).isEqualTo(PairState.PENDING);
    }

    @Test
    void aPairStillSuppressedUnderTheNewVersionRecordsItAndIsNotReofferedForever() {
        UUID flowId = newFlow();
        EntityPair pair = skipped(flowId, 1L);

        gate.reevaluate(dsl(), pair,
                DRAFT_NOT_CREATED_EXTERNALLY.decide(DRAFT, Direction.TO_EXTERNAL, NO_REGISTRIES), 2L);

        assertThat(pairs.find(dsl(), pair.id()).orElseThrow().skipConfigVersion()).isEqualTo(2L);
        assertThat(lifecycle.skippedPairsToReevaluate(dsl(), flowId, 2L, 100)).isEmpty();
    }

    @Test
    void aRuleThatCouldNotBeEvaluatedReleasesThePairAndSaysSoOnTheOutcome() {
        UUID flowId = newFlow();
        EntityPair pair = skipped(flowId, 1L);
        // A rule that cannot be evaluated at all — a number comparison against
        // a text field — so it suppresses nothing.
        SkipRules broken = SkipRules.of(json("""
                [{"condition": "$number(fields.status) > 1", "appliesTo": "toExternal"}]
                """));

        SkipReevaluationOutcome outcome = gate.reevaluate(dsl(), pair,
                broken.decide(DRAFT, Direction.TO_EXTERNAL, NO_REGISTRIES), 2L);

        assertThat(outcome.pair().state())
                .as("a rule nobody could evaluate must not keep filtering pairs out")
                .isEqualTo(PairState.PENDING);
        assertThat(outcome.incidents())
                .as("and the release reaches the caller rather than only the log,"
                        + " so operator-console can surface why the whole flow was released")
                .isNotEmpty();
    }

    private EntityPair skipped(UUID flowId, long configVersion) {
        EntityPair pair = lifecycle.createPending(dsl(),
                new EntityPairIdentity(flowId, "task", UUID.randomUUID().toString(), null));
        return lifecycle.skip(dsl(), pair.id(), configVersion);
    }

    private static JsonNode json(String text) {
        try {
            return MAPPER.readTree(text);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
