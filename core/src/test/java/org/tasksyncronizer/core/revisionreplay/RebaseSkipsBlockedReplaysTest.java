package org.tasksyncronizer.core.revisionreplay;

import com.fasterxml.jackson.databind.node.TextNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.canon.CanonEntity;
import org.tasksyncronizer.core.canon.RebaseDecision;
import org.tasksyncronizer.core.canon.RebaseHold;
import org.tasksyncronizer.core.canon.Rebaser;
import org.tasksyncronizer.core.canon.SnapshotLinks;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.operatorconsole.IncidentClassifier;
import org.tasksyncronizer.core.operatorconsole.IncidentDetail;
import org.tasksyncronizer.core.operatorconsole.RaisedIncident;
import org.tasksyncronizer.core.operatorconsole.Resolution;
import org.tasksyncronizer.core.operatorconsole.ResolutionRepository;
import org.tasksyncronizer.core.operatorconsole.SyncIncident;
import org.tasksyncronizer.core.operatorconsole.SyncIncidentRepository;
import org.tasksyncronizer.core.pair.EntityPairIdentity;
import org.tasksyncronizer.core.pair.EntityPairRepository;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A pair stopped in the middle of a replay is not a rebase candidate (RR-9,
 * D116).
 *
 * <p>Rebasing takes the current state of both sides for agreed by definition
 * (D48) — which is true exactly when there is nothing outstanding to lose. Such
 * a pair has an outstanding remainder by construction: the revisions after the
 * point it stopped at. Recomputed, its snapshot would say the partial history
 * is the whole of it, and the invariant D111 exists for would be lost by a
 * second route.
 */
class RebaseSkipsBlockedReplaysTest extends AbstractRevisionReplayPostgresTest {

    private static final Instant NOON = Instant.parse("2026-09-14T12:00:00Z");

    private final EntityPairRepository pairs = new EntityPairRepository();
    private final SyncIncidentRepository incidents = new SyncIncidentRepository();
    private final ResolutionRepository resolutions = new ResolutionRepository();
    private final BlockedReplays blocked = new BlockedReplays(incidents);

    @Test
    @DisplayName("RR-9.1: a pass over one blocked pair and two healthy ones recomputes the two")
    void aBlockedPairIsSkippedAndTheHealthyOnesAreNot() {
        UUID flowId = newFlow();
        UUID stopped = pairWithABlockedReplay(flowId, "EXT-1");
        UUID healthy = pair(flowId, "EXT-2");
        UUID alsoHealthy = pair(flowId, "EXT-3");

        Set<UUID> held = blocked.of(dsl(), flowId);

        assertThat(held).containsExactly(stopped);
        assertThat(decide(stopped, held)).isInstanceOf(RebaseDecision.Skipped.class);
        assertThat(decide(healthy, held)).isInstanceOf(RebaseDecision.Rebase.class);
        assertThat(decide(alsoHealthy, held)).isInstanceOf(RebaseDecision.Rebase.class);
        assertThat(held)
                .as("how many pairs of this flow a pass will not have covered — the operational"
                        + " signal D116 asks each pass to publish")
                .hasSize(1);
    }

    @Test
    @DisplayName("RR-9.2: once a decision has been applied, the pair is an ordinary candidate again")
    void anAppliedDecisionReleasesThePair() {
        UUID flowId = newFlow();
        UUID stopped = pairWithABlockedReplay(flowId, "EXT-1");
        SyncIncident incident = incidents.openForPair(dsl(), stopped).get(0);

        resolutions.accept(dsl(),
                Resolution.skipRevision(incident.id(), flowId, "operator", "r4"), NOON);
        resolutions.markApplied(dsl(), decisionOn(incident), NOON.plusSeconds(60));

        assertThat(blocked.of(dsl(), flowId)).isEmpty();
        assertThat(decide(stopped, blocked.of(dsl(), flowId)))
                .isInstanceOf(RebaseDecision.Rebase.class);
    }

    @Test
    @DisplayName("RR-9.3: a decision accepted and not yet applied holds the pair exactly as before")
    void anAcceptedButUnappliedDecisionStillHoldsThePair() {
        UUID flowId = newFlow();
        UUID stopped = pairWithABlockedReplay(flowId, "EXT-1");
        SyncIncident incident = incidents.openForPair(dsl(), stopped).get(0);

        resolutions.accept(dsl(),
                Resolution.skipRevision(incident.id(), flowId, "operator", "r4"), NOON);

        assertThat(blocked.of(dsl(), flowId))
                .as("an accepted decision is an intention: `last_applied_revision` has not moved,"
                        + " the remainder is still unplayed, and a stopped flow has no tick to"
                        + " apply it at all (OPS-8)")
                .containsExactly(stopped);
        assertThat(decide(stopped, blocked.of(dsl(), flowId)))
                .isInstanceOf(RebaseDecision.Skipped.class);
    }

    @Test
    @DisplayName("RR-9.3: the replay blocking again after the decision holds the pair once more")
    void aCauseThatFiresAgainAfterADecisionHoldsThePairAgain() {
        UUID flowId = newFlow();
        UUID stopped = pairWithABlockedReplay(flowId, "EXT-1");
        SyncIncident incident = incidents.openForPair(dsl(), stopped).get(0);
        resolutions.accept(dsl(),
                Resolution.retryCause(incident.id(), flowId, "operator"), NOON);
        resolutions.markApplied(dsl(), decisionOn(incident), NOON.plusSeconds(60));

        // The retried replay stops at the same revision for the same reason:
        // `raise` reuses the one open row, so the pair's only trace of it is a
        // bumped `last_seen_at` on a row that already carries a decision.
        blockedReplayOf(flowId, stopped, "EXT-1", NOON.plusSeconds(120));

        assertThat(blocked.of(dsl(), flowId))
                .as("a decision answers the firing it was written for; read as an answer to every"
                        + " later one, a pair blocked again would be invisible to the hold for ever")
                .containsExactly(stopped);
    }

    @Test
    @DisplayName("an incident of another cause holds nothing — this is about the unplayed remainder")
    void anIncidentOfAnotherCauseDoesNotHoldThePair() {
        UUID flowId = newFlow();
        UUID pairId = pair(flowId, "EXT-1");
        incidents.raise(dsl(), RaisedIncident.onPair(flowId, "task", pairId, SideLabel.B,
                "EXT-1", "own-1", IncidentDetail.of(IncidentClassifier.USER_NOT_MAPPED, Map.of(
                        "identifier", "ivan", "canonField", "assignee"))), NOON);

        assertThat(blocked.of(dsl(), flowId)).isEmpty();
    }

    // --- wiring -----------------------------------------------------------

    private static RebaseDecision decide(UUID pairId, Set<UUID> held) {
        return Rebaser.plan(pairId, Optional.empty(),
                new CanonEntity("EXT-1", "task", NOON, false, Map.of(),
                        Map.of("title", TextNode.valueOf("an issue")), 1),
                SnapshotLinks.of(Map.of()),
                RebaseHold.of(held));
    }

    private UUID pair(UUID flowId, String externalId) {
        return pairs.createPending(dsl(),
                new EntityPairIdentity(flowId, "task", null, externalId), NOON).id();
    }

    private UUID pairWithABlockedReplay(UUID flowId, String externalId) {
        UUID pairId = pair(flowId, externalId);
        blockedReplayOf(flowId, pairId, externalId, NOON);
        return pairId;
    }

    /** One firing of the same cause on the same pair, which reuses the open row (OPS-4). */
    private void blockedReplayOf(UUID flowId, UUID pairId, String externalId, Instant at) {
        incidents.raise(dsl(), RaisedIncident.onPair(flowId, "task", pairId, SideLabel.B,
                externalId, "own-1", IncidentDetail.of(
                        IncidentClassifier.REVISION_REPLAY_BLOCKED, Map.of(
                                "revision", "r4", "errorType", "TargetDiverged"))), at);
    }

    private UUID decisionOn(SyncIncident incident) {
        return resolutions.forIncident(dsl(), incident.id()).get(0).id();
    }

}
