package org.tasksyncronizer.core.operatorconsole;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Which pairs an open incident still holds, once decisions are in (OPS-10.4).
 *
 * <p>A cause is one row <b>per pair</b> (OPS-4.2), because the threshold counts
 * distinct pairs; a decision is written against <b>one</b> of those rows. So
 * «retry this cause» has to be read as the cause and not as the row — an
 * operator whose account has just been granted the right to comment must not
 * press a button per record for the eight hundred records the refusal held.
 *
 * <p>The poll tick's fan-out ({@code StoredIncidentReview}) cannot supply this
 * for a job that moves no pair state: it puts back to work only pairs stuck in
 * {@code ERROR} or {@code NEEDS_ATTENTION}, and the attachment and comment jobs
 * hold a pair in {@code SYNCED}. The hold is where they read their release, so
 * the hold is where the cause has to be read.
 */
class UndecidedIncidentsTest extends AbstractOperatorConsolePostgresTest {

    private static final Instant NOON = Instant.parse("2026-09-16T12:00:00Z");

    private final SyncIncidentRepository incidents = new SyncIncidentRepository();
    private final ResolutionRepository resolutions = new ResolutionRepository();

    @Test
    @DisplayName("OPS-10.4: one applied RETRY_CAUSE releases every pair the same cause holds")
    void oneRetryReleasesTheWholeCause() {
        UUID flowId = newFlow();
        UUID first = refusedWrite(flowId, "PPTS-1", "PermissionDeniedException", NOON);
        UUID second = refusedWrite(flowId, "PPTS-2", "PermissionDeniedException", NOON);
        UUID third = refusedWrite(flowId, "PPTS-3", "PermissionDeniedException", NOON);
        assertThat(held(flowId)).containsExactlyInAnyOrder(first, second, third);

        retry(flowId, first, NOON.plusSeconds(60));

        assertThat(held(flowId))
                .as("the right was granted once, and the operator said so once")
                .isEmpty();
        assertThat(incidents.pairsWithAnUndecidedIncident(
                dsl(), flowId, IncidentClassifier.COMMENT_TRANSFER_REFUSED))
                .as("both readings of «what is undecided» give one answer")
                .isEmpty();
    }

    @Test
    @DisplayName("OPS-10.4: a pair of the cause that fires again after the retry is held again")
    void aSiblingThatFiresAgainIsHeldAgain() {
        UUID flowId = newFlow();
        UUID first = refusedWrite(flowId, "PPTS-1", "PermissionDeniedException", NOON);
        UUID second = refusedWrite(flowId, "PPTS-2", "PermissionDeniedException", NOON);
        retry(flowId, first, NOON.plusSeconds(60));

        refusedWrite(flowId, second, "PermissionDeniedException", NOON.plusSeconds(120));

        assertThat(held(flowId))
                .as("the decision answers the firings before it; a repeat after it is evidence the"
                        + " right is still missing on that record")
                .containsExactly(second);
    }

    @Test
    @DisplayName("OPS-10.4: a retry of one cause releases nothing held by another")
    void aRetryOfAnotherCauseReleasesNothing() {
        UUID flowId = newFlow();
        UUID refusedOnRights = refusedWrite(flowId, "PPTS-1", "PermissionDeniedException", NOON);
        UUID refusedOnMerits = refusedWrite(flowId, "PPTS-2", "ConnectorException", NOON);

        retry(flowId, refusedOnRights, NOON.plusSeconds(60));

        assertThat(held(flowId)).containsExactly(refusedOnMerits);
    }

    @Test
    @DisplayName("D115: skipping one revision is about that pair's history and releases no other pair")
    void aSkipIsAboutItsOwnIncidentOnly() {
        UUID flowId = newFlow();
        UUID skipped = blockedReplay(flowId, "EXT-1");
        UUID alike = blockedReplay(flowId, "EXT-2");
        SyncIncident incident = incidents.openForPair(dsl(), skipped).get(0);
        UUID decision = resolutions.accept(dsl(),
                Resolution.skipRevision(incident.id(), flowId, "operator", "r4"), NOON);
        resolutions.markApplied(dsl(), decision, NOON.plusSeconds(60));

        assertThat(incidents.pairsWithAnUndecidedIncident(
                dsl(), flowId, IncidentClassifier.REVISION_REPLAY_BLOCKED))
                .as("a skip names one revision of one record; read cause-wide it would give up"
                        + " revisions of another record nobody looked at")
                .containsExactly(alike);
    }

    @Test
    @DisplayName("CMT-10: the undecided incidents come with the side they are about")
    void undecidedIncidentsNameTheirSide() {
        UUID flowId = newFlow();
        UUID pairId = newPair(flowId, "PPTS-1");
        incidents.raise(dsl(), RaisedIncident.onPair(flowId, TASK, pairId, SideLabel.A, "PPTS-1", null,
                IncidentDetail.of(IncidentClassifier.COMMENT_READ_REFUSED, Map.of(
                        "errorType", "ConnectorException", "message", "no comment resource"))), NOON);

        List<SyncIncident> undecided = incidents.undecided(
                dsl(), flowId, Set.of(IncidentClassifier.COMMENT_READ_REFUSED));

        assertThat(undecided).singleElement().satisfies(incident -> {
            assertThat(incident.pairId()).isEqualTo(pairId);
            assertThat(incident.side()).isEqualTo(SideLabel.A);
        });
    }

    private Set<UUID> held(UUID flowId) {
        return incidents.pairsWithAnUndecidedIncident(
                dsl(), flowId, Set.of(IncidentClassifier.COMMENT_TRANSFER_REFUSED));
    }

    /** The comment job's refusal of one write, as it raises it: one row per pair, one detail for all. */
    private UUID refusedWrite(UUID flowId, String idOnA, String errorType, Instant at) {
        return refusedWrite(flowId, newPair(flowId, idOnA), errorType, at);
    }

    private UUID refusedWrite(UUID flowId, UUID pairId, String errorType, Instant at) {
        incidents.raise(dsl(), RaisedIncident.onPair(flowId, TASK, pairId, SideLabel.B, null, null,
                IncidentDetail.of(IncidentClassifier.COMMENT_TRANSFER_REFUSED, Map.of(
                        "errorType", errorType,
                        "message", "the receiving system refused, permanently, to take a comment"))), at);
        return pairId;
    }

    private UUID blockedReplay(UUID flowId, String externalId) {
        UUID pairId = newPair(flowId, externalId);
        incidents.raise(dsl(), RaisedIncident.onPair(flowId, TASK, pairId, SideLabel.A, externalId, null,
                IncidentDetail.of(IncidentClassifier.REVISION_REPLAY_BLOCKED, Map.of(
                        "revision", "r4", "errorType", "TargetDiverged"))), NOON);
        return pairId;
    }

    private void retry(UUID flowId, UUID pairId, Instant appliedAt) {
        SyncIncident incident = incidents.openForPair(dsl(), pairId).get(0);
        UUID decision = resolutions.accept(dsl(),
                Resolution.retryCause(incident.id(), flowId, "operator"), appliedAt.minusSeconds(30));
        resolutions.markApplied(dsl(), decision, appliedAt);
    }
}
