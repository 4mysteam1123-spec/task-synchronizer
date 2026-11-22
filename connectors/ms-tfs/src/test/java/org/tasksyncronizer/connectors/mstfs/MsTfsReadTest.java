package org.tasksyncronizer.connectors.mstfs;

import com.github.tomakehurst.wiremock.stubbing.ServeEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.ConnectorException;
import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.connector.Page;
import org.tasksyncronizer.core.connector.PageCursor;
import org.tasksyncronizer.core.connector.ScopeDescriptor;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tasks 5.4–5.10: reading work items — the ordering, the cursor, what a
 * resumption re-reads and what a payload carries (TFS-4, TFS-5, TFS-7).
 */
class MsTfsReadTest extends MsTfsTestBase {

    private static final Instant NOON = Instant.parse("2026-08-20T12:00:00Z");

    @Test
    @DisplayName("TFS-4.5: a load from the beginning of time returns every work item in scope, last page without a cursor")
    void loadsEverythingInScope() {
        for (int index = 0; index < 7; index++) {
            tfs.seed(PROJECT, "Bug", NOON.plusSeconds(index), Map.of("System.Title", "bug " + index));
        }
        MsTfsConnector connector = connector(3);

        List<ExternalEntity> collected = drain(connector, scope(PROJECT));

        assertThat(collected).hasSize(7);
        assertThat(collected).extracting(entity -> entity.nativePayload().path("System.Title").asText())
                .containsExactly("bug 0", "bug 1", "bug 2", "bug 3", "bug 4", "bug 5", "bug 6");
    }

    @Test
    @DisplayName("TFS-4: pages run in ascending change time, then id")
    void pagesAreOrdered() {
        int later = tfs.seed(PROJECT, "Bug", NOON.plusSeconds(60), Map.of("System.Title", "later"));
        int earlier = tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "earlier"));

        Page<ExternalEntity> page = connector(10)
                .listChanged(scope(PROJECT), Instant.EPOCH, Optional.empty());

        assertThat(page.items()).extracting(ExternalEntity::id)
                .containsExactly(String.valueOf(earlier), String.valueOf(later));
    }

    @Test
    @DisplayName("TFS-4.1: two work items sharing a change time across a page boundary are both returned")
    void aSharedChangeTimeAcrossAPageBoundaryLosesNothing() {
        List<Integer> ids = new ArrayList<>();
        for (int index = 0; index < 5; index++) {
            ids.add(tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "tied " + index)));
        }
        // A page size of two puts a boundary inside the tie group twice over.
        List<ExternalEntity> collected = drain(connector(2), scope(PROJECT));

        assertThat(collected).extracting(ExternalEntity::id)
                .containsExactlyElementsOf(ids.stream().map(String::valueOf).toList());
    }

    @Test
    @DisplayName("TFS-4.3: a listing resumes from a committed cursor on a connector that never saw the first page")
    void resumesOnAFreshConnector() {
        List<Integer> ids = new ArrayList<>();
        for (int index = 0; index < 5; index++) {
            ids.add(tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "tied " + index)));
        }
        Page<ExternalEntity> first = connector(2)
                .listChanged(scope(PROJECT), Instant.EPOCH, Optional.empty());
        assertThat(first.nextCursor()).isPresent();

        // A different instance, as a restarted node would be: the cursor is all
        // that survives.
        List<ExternalEntity> rest = drain(connector(2), scope(PROJECT), first.nextCursor());

        assertThat(concat(first.items(), rest)).extracting(ExternalEntity::id)
                .containsExactlyElementsOf(ids.stream().map(String::valueOf).toList());
    }

    @Test
    @DisplayName("TFS-4.2: a work item updated between two page reads costs a re-read, never a skipped neighbour")
    void anUpdateDuringPaginationSkipsNothing() {
        List<Integer> ids = new ArrayList<>();
        for (int index = 0; index < 6; index++) {
            ids.add(tfs.seed(PROJECT, "Bug", NOON.plusSeconds(index), Map.of("System.Title", "bug " + index)));
        }
        MsTfsConnector connector = connector(2);
        Page<ExternalEntity> first = connector.listChanged(scope(PROJECT), Instant.EPOCH, Optional.empty());

        // The third work item moves to the end of the ordering just before the
        // next page is asked for — the move that an offset would turn into a
        // skipped fourth.
        int moved = ids.get(2);
        tfs.beforeNextQuery(() -> tfs.revise(moved, NOON.plusSeconds(600), Map.of("System.Title", "moved")));

        List<ExternalEntity> rest = drain(connector, scope(PROJECT), first.nextCursor());

        assertThat(concat(first.items(), rest)).extracting(ExternalEntity::id)
                .as("every work item is seen; the moved one may be seen twice (D4)")
                .contains(ids.stream().map(String::valueOf).toArray(String[]::new));
    }

    @Test
    @DisplayName("TFS-4.4: a server evaluating change times at second precision loses nothing")
    void aCoarseServerLosesNothing() {
        tfs.truncateChangedDateToSeconds();
        List<Integer> ids = new ArrayList<>();
        for (int index = 0; index < 5; index++) {
            // Distinct sub-second change times that the server flattens into one.
            ids.add(tfs.seed(PROJECT, "Bug", NOON.plusMillis(index * 100L),
                    Map.of("System.Title", "sub-second " + index)));
        }

        List<ExternalEntity> collected = drain(connector(2), scope(PROJECT));

        assertThat(collected).extracting(ExternalEntity::id)
                .containsExactlyElementsOf(ids.stream().map(String::valueOf).toList());
    }

    @Test
    @DisplayName("TFS-4.4: a collection refusing the composite keyset predicate falls back and loses nothing")
    void aCollectionRefusingTheExactPredicateFallsBack() {
        tfs.refuseCompositeKeysetPredicate();
        List<Integer> ids = new ArrayList<>();
        for (int index = 0; index < 5; index++) {
            ids.add(tfs.seed(PROJECT, "Bug", NOON.plusSeconds(index), Map.of("System.Title", "bug " + index)));
        }

        List<ExternalEntity> collected = drain(connector(2), scope(PROJECT));

        assertThat(collected).extracting(ExternalEntity::id)
                .containsExactlyElementsOf(ids.stream().map(String::valueOf).toList());
    }

    @Test
    @DisplayName("the exact keyset predicate is what a collection that accepts it is asked")
    void theExactPredicateIsTriedFirst() {
        for (int index = 0; index < 4; index++) {
            tfs.seed(PROJECT, "Bug", NOON.plusSeconds(index), Map.of("System.Title", "bug " + index));
        }
        MsTfsConnector connector = connector(2);
        Page<ExternalEntity> first = connector.listChanged(scope(PROJECT), Instant.EPOCH, Optional.empty());
        wireMock.resetRequests();

        connector.listChanged(scope(PROJECT), Instant.EPOCH, first.nextCursor());

        assertThat(queriesIssued())
                .as("a composite keyset bound is one request and no discarding")
                .anySatisfy(query -> assertThat(query)
                        .contains("[System.ChangedDate] > ")
                        .contains("[System.Id] > "));
    }

    @Test
    @DisplayName("TFS-6.3: a selection naming two work item types returns work items of both")
    void aSelectionSpanningTwoTypes() {
        tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "a bug"));
        tfs.seed(PROJECT, "Task", NOON.plusSeconds(1), Map.of("System.Title", "a task"));
        tfs.seed(PROJECT, "Epic", NOON.plusSeconds(2), Map.of("System.Title", "an epic"));

        List<ExternalEntity> collected = drain(connector(10), scope(PROJECT, "Bug", "Task"));

        assertThat(collected).extracting(entity -> entity.nativePayload().path("System.Title").asText())
                .containsExactly("a bug", "a task");
    }

    @Test
    @DisplayName("TFS-6.2: a side that declared no selection is refused before a single request goes out")
    void anEmptyScopeIssuesNothing() {
        MsTfsConnector connector = connector(10);
        wireMock.resetRequests();

        assertThatThrownBy(() ->
                connector.listChanged(ScopeDescriptor.everything(), Instant.EPOCH, Optional.empty()))
                .isInstanceOf(ConnectorException.class)
                .hasMessageContaining("teamProject");

        assertThat(wireMock.getAllServeEvents()).isEmpty();
    }

    @Test
    @DisplayName("5.4a: a page never exceeds what the batch read accepts")
    void aPageNeverExceedsTheBatchLimit() {
        assertThatThrownBy(() -> connector(MsTfsConnector.MAX_BATCH_IDS + 1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("batch");
    }

    @Test
    @DisplayName("5.8: listIds stops at the identifiers and hydrates none of them")
    void listIdsHydratesNothing() {
        List<Integer> ids = new ArrayList<>();
        for (int index = 0; index < 5; index++) {
            ids.add(tfs.seed(PROJECT, "Bug", NOON.plusSeconds(index), Map.of("System.Title", "bug " + index)));
        }
        MsTfsConnector connector = connector(2);
        wireMock.resetRequests();

        List<String> collected = new ArrayList<>();
        Optional<PageCursor> cursor = Optional.empty();
        do {
            Page<String> page = connector.listIds(scope(PROJECT), cursor);
            collected.addAll(page.items());
            cursor = page.nextCursor();
        } while (cursor.isPresent());

        assertThat(collected).containsExactlyElementsOf(ids.stream().map(String::valueOf).toList());
        assertThat(pathsRequested())
                .as("hydrating a page it will not read is the cost this listing exists to avoid")
                .doesNotContain("/_apis/wit/workitemsbatch");
    }

    @Test
    @DisplayName("a cursor from the other listing is refused rather than resuming an ordering it never had")
    void aCursorOfTheWrongKindIsRefused() {
        tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "one"));
        tfs.seed(PROJECT, "Bug", NOON.plusSeconds(1), Map.of("System.Title", "two"));
        MsTfsConnector connector = connector(1);

        Optional<PageCursor> changedCursor =
                connector.listChanged(scope(PROJECT), Instant.EPOCH, Optional.empty()).nextCursor();

        assertThatThrownBy(() -> connector.listIds(scope(PROJECT), changedCursor))
                .isInstanceOf(ConnectorException.class)
                .hasMessageContaining("ordering");
    }

    @Test
    @DisplayName("TFS-5.1/5.2: a field no mapping names survives, and nothing is resolved")
    void thePayloadIsWhatTfsHolds() {
        int id = tfs.seed(PROJECT, "Bug", NOON, Map.of(
                "System.Title", "a bug",
                "System.State", "Active",
                "System.AssignedTo", "Ada Lovelace <ada@example.org>",
                "Microsoft.VSTS.Common.Priority", 2,
                "KL.CertificateStartDate", "2026-01-01T00:00:00Z"));

        ExternalEntity entity = connector(10).get(String.valueOf(id)).orElseThrow();

        assertThat(entity.nativePayload().path("System.State").asText())
                .as("a state value is TFS's own; mapping it into a canonical value is the core's (D104)")
                .isEqualTo("Active");
        assertThat(entity.nativePayload().path("System.AssignedTo").asText())
                .as("an identity is returned as TFS represents it, unresolved (D104)")
                .isEqualTo("Ada Lovelace <ada@example.org>");
        assertThat(entity.nativePayload().path("KL.CertificateStartDate").asText())
                .as("a field no flow maps reaches the core untouched")
                .isEqualTo("2026-01-01T00:00:00Z");
        assertThat(entity.updatedAt()).isEqualTo(NOON);
        assertThat(entity.deleted()).isFalse();
    }

    @Test
    @DisplayName("TFS-5.3: a field the work item does not carry is absent, not defaulted")
    void anAbsentFieldStaysAbsent() {
        int id = tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "a bug"));

        ExternalEntity entity = connector(10).get(String.valueOf(id)).orElseThrow();

        assertThat(entity.nativePayload().has("Microsoft.VSTS.Common.Priority"))
                .as("the library's typed model would render an absent int as 0; canonization and hashing"
                        + " must not see a value TFS does not hold")
                .isFalse();
    }

    @Test
    @DisplayName("TFS-5: the payload carries the work item's links, keyed by link type")
    void thePayloadCarriesLinksByType() {
        int parent = tfs.seed(PROJECT, "Epic", NOON, Map.of("System.Title", "the epic"));
        int child = tfs.seed(PROJECT, "Bug", NOON.plusSeconds(1), Map.of("System.Title", "the bug"));
        int other = tfs.seed(PROJECT, "Bug", NOON.plusSeconds(2), Map.of("System.Title", "another"));
        tfs.link(child, "System.LinkTypes.Hierarchy-Reverse", parent);
        tfs.link(child, "System.LinkTypes.Related", other);

        ExternalEntity entity = connector(10).get(String.valueOf(child)).orElseThrow();

        assertThat(entity.nativePayload().path("System.LinkTypes.Hierarchy-Reverse").toString())
                .as("a link's value is the target's work item id, which is what entity_pair resolves")
                .isEqualTo("[\"" + parent + "\"]");
        assertThat(entity.nativePayload().path("System.LinkTypes.Related").toString())
                .isEqualTo("[\"" + other + "\"]");
    }

    @Test
    @DisplayName("TFS-7.1: a work item TFS no longer serves reads as absent, not as a failure")
    void anAbsentWorkItemIsEmpty() {
        assertThat(connector(10).get("999999")).isEmpty();
    }

    @Test
    @DisplayName("TFS-13.3: a work item removed in TFS simply stops appearing, and a later get is empty")
    void aRemovedWorkItemDisappears() {
        int kept = tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "kept"));
        int removed = tfs.seed(PROJECT, "Bug", NOON.plusSeconds(1), Map.of("System.Title", "removed"));
        MsTfsConnector connector = connector(10);

        connector.delete(String.valueOf(removed));

        assertThat(drain(connector, scope(PROJECT)))
                .extracting(ExternalEntity::id)
                .as("the deleted work item is absent rather than flagged, so listChanged never reports one")
                .containsExactly(String.valueOf(kept));
        assertThat(connector.get(String.valueOf(removed))).isEmpty();
    }

    @Test
    @DisplayName("TFS-6: the second page of a listing carries no work item outside the selection")
    void aResumedPageStaysInsideTheSelection() {
        // One change time shared across two team projects is what makes the
        // difference observable: the keyset bound's second disjunct is the only
        // branch that can match here, and it is the branch that carries the
        // selection or does not.
        List<Integer> selected = new ArrayList<>();
        for (int index = 0; index < 4; index++) {
            selected.add(tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "ours " + index)));
        }
        int foreign = tfs.seed("Fabrikam", "Bug", NOON, Map.of("System.Title", "not ours"));

        List<ExternalEntity> collected = drain(connector(2), scope(PROJECT));

        assertThat(collected).extracting(ExternalEntity::id)
                .as("the core creates a counterpart for every record a listing hands back, and that"
                        + " cannot be undone — so a page may not leak past the flow's selection")
                .doesNotContain(String.valueOf(foreign))
                .containsExactlyElementsOf(selected.stream().map(String::valueOf).toList());
    }

    @Test
    @DisplayName("TFS-4.4: a tie group wider than one batch read keeps its tail on the fallback path")
    void aTieGroupWiderThanOneBatchReadLosesNothing() {
        tfs.refuseCompositeKeysetPredicate();
        List<Integer> ids = new ArrayList<>();
        // Wider than MAX_BATCH_IDS, so the already-handed-out prefix outgrows
        // one hydration and the discard cannot decide from the head alone.
        for (int index = 0; index < MsTfsConnector.MAX_BATCH_IDS + 50; index++) {
            ids.add(tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "tied " + index)));
        }
        for (int index = 0; index < 50; index++) {
            ids.add(tfs.seed(PROJECT, "Bug", NOON.plusSeconds(60), Map.of("System.Title", "later " + index)));
        }

        List<ExternalEntity> collected = drain(connector(100), scope(PROJECT));

        assertThat(collected).extracting(ExternalEntity::id)
                .as("a walk that read only the head of the response would report the listing finished"
                        + " here and lose everything behind the tie group in silence")
                .containsExactlyElementsOf(ids.stream().map(String::valueOf).toList());
    }

    @Test
    @DisplayName("TFS-13.3: a page whose work items were all deleted before it was read advances the listing")
    void aPageDeletedBeforeItsHydrationDoesNotFail() {
        List<Integer> ids = new ArrayList<>();
        for (int index = 0; index < 6; index++) {
            ids.add(tfs.seed(PROJECT, "Bug", NOON.plusSeconds(index), Map.of("System.Title", "bug " + index)));
        }
        MsTfsConnector connector = connector(2);
        Page<ExternalEntity> first = connector.listChanged(scope(PROJECT), Instant.EPOCH, Optional.empty());
        // Everything the second page names goes to the recycle bin between the
        // query that listed it and the batch read that hydrates it, which
        // errorPolicy: omit turns into an answer with nothing in it.
        tfs.beforeNextBatch(() -> tfs.recycle(ids.get(2), ids.get(3)));

        List<ExternalEntity> rest = drain(connector, scope(PROJECT), first.nextCursor());

        assertThat(concat(first.items(), rest)).extracting(ExternalEntity::id)
                .as("the listing walks past the hole rather than failing on it, and the work items"
                        + " after it are still read")
                .containsExactly(String.valueOf(ids.get(0)), String.valueOf(ids.get(1)),
                        String.valueOf(ids.get(4)), String.valueOf(ids.get(5)));
    }

    @Test
    @DisplayName("a resumed page is hydrated once, not once for the discard and once for the page")
    void aResumedPageIsReadOnce() {
        tfs.refuseCompositeKeysetPredicate();
        for (int index = 0; index < 5; index++) {
            tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "tied " + index));
        }
        MsTfsConnector connector = connector(2);
        Page<ExternalEntity> first = connector.listChanged(scope(PROJECT), Instant.EPOCH, Optional.empty());
        wireMock.resetRequests();

        connector.listChanged(scope(PROJECT), Instant.EPOCH, first.nextCursor());

        assertThat(pathsRequested().stream().filter("/_apis/wit/workitemsbatch"::equals).toList())
                .as("the discard already read these work items; reading them again is a second batch"
                        + " read per page of every backfill, under the flow's advisory lock")
                .hasSize(1);
    }

    // ------------------------------------------------------------------ tools

    private List<ExternalEntity> drain(MsTfsConnector connector, ScopeDescriptor scope) {
        return drain(connector, scope, Optional.empty());
    }

    private List<ExternalEntity> drain(
            MsTfsConnector connector, ScopeDescriptor scope, Optional<PageCursor> from) {
        List<ExternalEntity> collected = new ArrayList<>();
        Optional<PageCursor> cursor = from;
        int guard = 0;
        do {
            Page<ExternalEntity> page = connector.listChanged(scope, Instant.EPOCH, cursor);
            collected.addAll(page.items());
            cursor = page.nextCursor();
            if (++guard > 200) {
                throw new AssertionError("listChanged did not terminate");
            }
        } while (cursor.isPresent());
        return collected;
    }

    private static List<ExternalEntity> concat(List<ExternalEntity> first, List<ExternalEntity> second) {
        List<ExternalEntity> all = new ArrayList<>(first);
        all.addAll(second);
        return all;
    }

    private List<String> queriesIssued() {
        return wireMock.getAllServeEvents().stream()
                .map(ServeEvent::getRequest)
                .filter(request -> request.getUrl().contains("/wiql"))
                .map(request -> request.getBodyAsString())
                .toList();
    }

    private List<String> pathsRequested() {
        return wireMock.getAllServeEvents().stream()
                .map(event -> event.getRequest().getUrl().split("\\?", 2)[0])
                .toList();
    }
}
