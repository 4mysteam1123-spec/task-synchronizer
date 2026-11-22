package org.tasksyncronizer.connectors.mstfs;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.ConnectorException;
import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.connector.RevisionRef;

import com.github.tomakehurst.wiremock.verification.LoggedRequest;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Task 6: revision history — the capability this connector exists to prove
 * (D83–D85, D-T9, TFS-11).
 */
class MsTfsRevisionTest extends MsTfsTestBase {

    private static final Instant NOON = Instant.parse("2026-08-20T12:00:00Z");

    /** A work item that went New → Active → Resolved, as TFS records it. */
    private int seedWithHistory() {
        int id = tfs.seed(PROJECT, "Bug", NOON, Map.of(
                "System.Title", "a bug", "System.State", "New",
                "System.ChangedBy", "Ada Lovelace <ada@example.org>"));
        tfs.revise(id, NOON.plusSeconds(3600), Map.of(
                "System.State", "Active", "System.ChangedBy", "Grace Hopper <grace@example.org>"));
        tfs.revise(id, NOON.plusSeconds(7200), Map.of(
                "System.State", "Resolved", "System.ChangedBy", "Alan Turing <alan@example.org>"));
        return id;
    }

    @Test
    @DisplayName("D83: this is the first connector to declare revision support")
    void declaresRevisionSupport() {
        assertThat(connector(10).capabilities().supportsRevisions()).isTrue();
    }

    @Test
    @DisplayName("TFS-11.1: three revisions come back oldest first, each with TFS's own change time")
    void historyIsChronological() {
        int id = seedWithHistory();

        List<RevisionRef> history = connector(10).listRevisions(String.valueOf(id), Optional.empty());

        assertThat(history).hasSize(3);
        assertThat(history).isSortedAccordingTo(Comparator.comparing(RevisionRef::changedAt));
        assertThat(history).extracting(RevisionRef::changedAt)
                .containsExactly(NOON, NOON.plusSeconds(3600), NOON.plusSeconds(7200));
    }

    @Test
    @DisplayName("TFS-11.2: the identifiers are the same on a second enumeration")
    void identifiersAreStable() {
        int id = seedWithHistory();
        var connector = connector(10);

        List<RevisionRef> first = connector.listRevisions(String.valueOf(id), Optional.empty());
        List<RevisionRef> again = connector.listRevisions(String.valueOf(id), Optional.empty());

        assertThat(again).extracting(RevisionRef::revision)
                .as("a resumed replay looks up the persisted last_applied_revision in this list (D86)")
                .isEqualTo(first.stream().map(RevisionRef::revision).toList());
    }

    @Test
    @DisplayName("6.2: sinceRevision is narrowed in the connector, because the endpoint takes no such filter")
    void sinceRevisionNarrows() {
        int id = seedWithHistory();
        var connector = connector(10);
        List<RevisionRef> full = connector.listRevisions(String.valueOf(id), Optional.empty());

        List<RevisionRef> after = connector.listRevisions(
                String.valueOf(id), Optional.of(full.get(0).revision()));

        assertThat(after).isEqualTo(full.subList(1, full.size()));
    }

    @Test
    @DisplayName("TFS-11.3: an anchor this work item does not carry raises, never full history and never empty")
    void anUnknownAnchorRaises() {
        int id = seedWithHistory();
        var connector = connector(10);

        assertThatThrownBy(() ->
                connector.listRevisions(String.valueOf(id), Optional.of("no-such-revision")))
                .as("full history reads at the core as 'this connector does not filter' and replays"
                        + " applied history again; an empty list reads as 'nothing new since'")
                .isInstanceOf(ConnectorException.class)
                .hasMessageContaining("no-such-revision");
    }

    @Test
    @DisplayName("TFS-11.4: a revision is the full state as it stood, with its own author and change date")
    void aRevisionIsFullState() {
        int id = seedWithHistory();
        var connector = connector(10);
        List<RevisionRef> history = connector.listRevisions(String.valueOf(id), Optional.empty());

        ExternalEntity atFirst = connector.getAtRevision(String.valueOf(id), history.get(0).revision());

        assertThat(atFirst.nativePayload().path("System.State").asText())
                .as("a state, not a diff and not the current value")
                .isEqualTo("New");
        assertThat(atFirst.nativePayload().path("System.ChangedBy").asText())
                .as("that revision's own author, as an ordinary native field for the flow to map (D85, D104)")
                .isEqualTo("Ada Lovelace <ada@example.org>");
        assertThat(atFirst.updatedAt()).isEqualTo(NOON);
        assertThat(atFirst.id()).isEqualTo(String.valueOf(id));
    }

    @Test
    @DisplayName("TFS-11.4: a revision TFS no longer holds raises rather than substituting a surviving one")
    void anUnknownRevisionRaises() {
        int id = seedWithHistory();
        var connector = connector(10);

        assertThatThrownBy(() -> connector.getAtRevision(String.valueOf(id), "99"))
                .as("the nearest surviving revision, or the current state, would be applied as if it"
                        + " were the one asked for")
                .isInstanceOf(ConnectorException.class)
                .hasMessageContaining("99");
    }

    @Test
    @DisplayName("6.6: a history longer than one page is read whole, not truncated at the first")
    void aLongHistoryIsReadWhole() {
        int id = tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "a bug", "System.State", "New"));
        // Past the connector's own request size, so the walk has to continue.
        for (int index = 1; index <= 250; index++) {
            tfs.revise(id, NOON.plusSeconds(index), Map.of("System.Title", "revision " + index));
        }

        List<RevisionRef> history = connector(10).listRevisions(String.valueOf(id), Optional.empty());

        assertThat(history)
                .as("an enumeration that stopped at the first page looks to the core like a complete"
                        + " history and loses its tail in silence")
                .hasSize(251);
        assertThat(history).isSortedAccordingTo(Comparator.comparing(RevisionRef::changedAt));
    }

    @Test
    @DisplayName("6.2: a narrowed enumeration reads the tail, not the whole history to throw most of it away")
    void sinceRevisionReadsOnlyTheTail() {
        int id = tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "a bug"));
        for (int index = 1; index <= 250; index++) {
            tfs.revise(id, NOON.plusSeconds(index), Map.of("System.Title", "revision " + index));
        }
        var connector = connector(10);
        wireMock.resetRequests();

        List<RevisionRef> after = connector.listRevisions(String.valueOf(id), Optional.of("200"));

        assertThat(after).extracting(RevisionRef::revision)
                .as("everything after the anchor, and the anchor itself excluded")
                .containsExactlyElementsOf(
                        java.util.stream.IntStream.rangeClosed(201, 251).mapToObj(String::valueOf).toList());
        assertThat(revisionSkipsRequested())
                .as("a batched replay calls this once per batch; reading two thousand revisions to"
                        + " discard the first nineteen hundred costs ten requests each time, under the"
                        + " flow's advisory lock and against the same request budget")
                .containsExactly(199);
    }

    @Test
    @DisplayName("TFS-11.3: a numeric anchor past the end of the history raises rather than answering empty")
    void anAnchorPastTheEndRaises() {
        int id = seedWithHistory();
        var connector = connector(10);

        assertThatThrownBy(() -> connector.listRevisions(String.valueOf(id), Optional.of("99")))
                .as("the tail read comes back empty here for the same reason it does when the anchor is"
                        + " the newest revision, and those two mean opposite things to a replay")
                .isInstanceOf(ConnectorException.class)
                .hasMessageContaining("99");
    }

    @Test
    @DisplayName("6.2: an anchor that is the newest revision answers empty, and does not raise")
    void anAnchorAtTheHeadAnswersEmpty() {
        int id = seedWithHistory();
        var connector = connector(10);
        List<RevisionRef> full = connector.listRevisions(String.valueOf(id), Optional.empty());

        assertThat(connector.listRevisions(
                String.valueOf(id), Optional.of(full.get(full.size() - 1).revision())))
                .as("'nothing new since' is the honest answer when the anchor is the last revision")
                .isEmpty();
    }

    @Test
    @DisplayName("D84: the replay a load performs sees creation state first, then each change in order")
    void theStatesAReplayWouldApply() {
        int id = seedWithHistory();
        var connector = connector(10);

        List<String> states = connector.listRevisions(String.valueOf(id), Optional.empty()).stream()
                .map(revision -> connector.getAtRevision(String.valueOf(id), revision.revision()))
                .map(entity -> entity.nativePayload().path("System.State").asText())
                .toList();

        assertThat(states)
                .as("the other side sees a creation in the first state and then two updates, not one"
                        + " record in the final state (D84)")
                .containsExactly("New", "Active", "Resolved");
    }

    /** The {@code $skip} of every revision listing this connector issued. */
    private List<Integer> revisionSkipsRequested() {
        return wireMock.getAllServeEvents().stream()
                .map(event -> (LoggedRequest) event.getRequest())
                .map(LoggedRequest::getUrl)
                .filter(url -> url.contains("/revisions?"))
                // The library percent-encodes the '$' of an OData parameter.
                .map(url -> Integer.parseInt(
                        url.replaceAll(".*[?&](?:\\$|%24)skip=(\\d+).*", "$1")))
                .toList();
    }
}
