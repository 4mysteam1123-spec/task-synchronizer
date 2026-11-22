package org.tasksyncronizer.core.dryrun;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The feed of patches over a record's history (DRY-8, DRY-9, DRY-10).
 *
 * <p>Whole history in meaning and pages in delivery. A record with hundreds of
 * revisions answered synchronously would be hundreds of calls to somebody else's
 * system inside one request — a dry run hitting that system harder than the
 * transfer, which cuts a replay into batches precisely so that it does not.
 *
 * <p>Empty patches are counted rather than hidden, and that is not tidiness:
 * a replay built on a source that answers the current state for every revision
 * asked for computes empty patches all the way through and reports a completed
 * migration having moved nothing. The count is the only sign of that failure.
 */
class RevisionFeedTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final UUID FLOW = UUID.fromString("11111111-1111-1111-1111-111111111111");

    private static final String DOCUMENT = """
            {
              "sides": {"A": {"connector": "tfs"}, "B": {"connector": "sfera", "own": true}},
              "selections": {
                "milestone": {
                  "mappings": {
                    "A": {
                      "canonFields": {"title": {"kind": "scalar"},
                                      "parent": {"kind": "link", "cardinality": "one"}},
                      "read": {"title": "System.Title", "parent": "System.Parent"},
                      "write": {}
                    },
                    "B": {
                      "canonFields": {"title": {"kind": "scalar"},
                                      "parent": {"kind": "link", "cardinality": "one"}},
                      "read": {},
                      "write": {"title": "name", "parent": "parentId"}
                    }
                  }
                }
              }
            }
            """;

    /** Five revisions; only the second and the fifth change anything the mapping carries. */
    private static final List<String> HISTORY = List.of(
            "{\"System.Title\": \"a\", \"System.Parent\": \"42\"}",
            "{\"System.Title\": \"b\", \"System.Parent\": \"42\"}",
            "{\"System.Title\": \"b\", \"System.Parent\": \"42\"}",
            "{\"System.Title\": \"b\", \"System.Parent\": \"42\"}",
            "{\"System.Title\": \"c\", \"System.Parent\": \"99\"}");

    private static RevisionFeedRequest request(String anchor) {
        return new RevisionFeedRequest(
                FLOW, json(DOCUMENT), "milestone", SideLabel.A, "7", anchor);
    }

    @Test
    void thePlanNamesTheLengthOfTheHistoryAndWhatWalkingItWouldCost() {
        RevisionFeedOutcome outcome =
                DryRunFixture.withHistory(HISTORY).dryRun().planFeed(request(null));

        assertThat(outcome).isInstanceOfSatisfying(RevisionFeedOutcome.Planned.class, planned -> {
            assertThat(planned.plan().availability()).isEqualTo(RevisionAvailability.AVAILABLE);
            assertThat(planned.plan().revisions()).isEqualTo(5);
            assertThat(planned.plan().reads())
                    .as("one call per revision plus the enumeration already made — the number an"
                            + " operator agrees to before the feed is computed")
                    .isEqualTo(6);
        });
    }

    @Test
    void aSourceThatKeepsNoHistorySaysSoRatherThanSimplyOfferingNothing() {
        RevisionFeedOutcome outcome =
                DryRunFixture.serving(HISTORY.get(0)).dryRun().planFeed(request(null));

        assertThat(outcome).isInstanceOfSatisfying(RevisionFeedOutcome.Planned.class, planned ->
                assertThat(planned.plan().availability())
                        .as("an absent option is indistinguishable from 'this record has no history',"
                                + " and those are different pieces of news")
                        .isEqualTo(RevisionAvailability.SOURCE_KEEPS_NO_HISTORY));
    }

    @Test
    void aRecordWithNoHistoryOnASystemThatKeepsOneIsAThirdAnswer() {
        RevisionFeedOutcome outcome =
                DryRunFixture.withHistory(List.of()).dryRun().planFeed(request(null));

        assertThat(outcome).isInstanceOfSatisfying(RevisionFeedOutcome.Planned.class, planned ->
                assertThat(planned.plan().availability())
                        .as("the transfer creates such a record from its current state (D88)")
                        .isEqualTo(RevisionAvailability.RECORD_HAS_NO_HISTORY));
    }

    @Test
    void thePatchesAreBetweenNeighbouringRevisionsAndTheEmptyOnesAreCounted() {
        RevisionFeed feed = feedOf(DryRunFixture.withHistory(HISTORY).dryRun(), request(null), 10);

        assertThat(feed.patches()).extracting(RevisionPatchReport::revision)
                .as("the first revision is what creates the counterpart; the patches start after it")
                .containsExactly("r2", "r3", "r4", "r5");
        assertThat(feed.emptyPatches())
                .as("empty patches on most revisions are the signature of a source that answers the"
                        + " current state for every version asked for")
                .isEqualTo(2);
        assertThat(written(feed.patches().get(0)))
                .as("only the title changed between the first two revisions")
                .containsExactly("title");
    }

    @Test
    void theFeedSaysOnceThatLinksAreNotInReplayPatchesAtAll() {
        RevisionFeed feed = feedOf(DryRunFixture.withHistory(HISTORY).dryRun(), request(null), 10);

        assertThat(feed.linksAreAttachedSeparately())
                .as("the parent changed at r5 and appears in no patch; without this said once, a"
                        + " working link mapping reads as broken on every patch (D29)")
                .isTrue();
        assertThat(feed.patches()).allSatisfy(patch -> assertThat(written(patch))
                .doesNotContain("parent"));
        assertThat(feed.patches().get(0).fields())
                .filteredOn(field -> field.canonField().equals("parent"))
                .singleElement()
                .satisfies(field -> assertThat(field.status())
                        .as("said as what it is, not as a field that produced nothing")
                        .isEqualTo(FieldStatus.LINK_ATTACHED_BY_ITS_OWN_PHASE));
    }

    @Test
    void aHistoryLongerThanAPageComesBackWithAnAnchorToAskTheNextOneBy() {
        MappingDryRun dryRun = DryRunFixture.withHistory(HISTORY).dryRun();

        RevisionFeed first = feedOf(dryRun, request(null), 3);

        assertThat(first.patches()).extracting(RevisionPatchReport::revision)
                .as("a batch of three applies the creating revision and two updates, exactly as the"
                        + " transfer's own batch does")
                .containsExactly("r2", "r3");
        assertThat(first.totalRevisions()).isEqualTo(5);
        assertThat(first.nextAnchorIfAny()).contains("r3");
        assertThat(first.patches().get(1).batchBoundary())
                .as("where the replay would yield the flow's lock and let another entity through")
                .isTrue();

        RevisionFeed second = feedOf(dryRun, request("r3"), 3);

        assertThat(second.patches()).extracting(RevisionPatchReport::revision)
                .containsExactly("r4", "r5");
        assertThat(second.nextAnchorIfAny())
                .as("the history is exhausted, and an anchor would invite one more empty page")
                .isEmpty();
    }

    @Test
    void aPageThatWalkedNothingStillSaysWhereToCarryOnFrom() {
        RevisionFeed first = feedOf(DryRunFixture.withHistory(HISTORY).dryRun(), request(null), 1);

        assertThat(first.patches())
                .as("a page of one spends its whole budget on the revision that creates the"
                        + " counterpart, exactly as the transfer's first batch does")
                .isEmpty();
        assertThat(first.nextAnchorIfAny())
                .as("reported as exhausted here, the rest of the history would never be walked and"
                        + " nothing would say so")
                .contains("r1");
    }

    @Test
    void aRefusalPartWayThroughKeepsWhatWasComputedAndNamesTheRevisionItFailedOn() {
        RevisionFeed feed = feedOf(
                DryRunFixture.withHistory(HISTORY).refusingRevision("r4").dryRun(),
                request(null), 10);

        assertThat(feed.patches()).extracting(RevisionPatchReport::revision)
                .as("a run that lost three hundred patches over a refusal on the next one would be"
                        + " useless on exactly the record it was opened for")
                .containsExactly("r2", "r3");
        assertThat(feed.failedAtRevisionIfAny()).contains("r4");
        assertThat(feed.failureDetailIfAny()).isPresent();
    }

    @Test
    void aRefusalOnTheStateThePageIsComputedAgainstIsNamedOnThatStateAndNotOnTheNextRevision() {
        RevisionFeed feed = feedOf(
                DryRunFixture.withHistory(HISTORY).refusingRevision("r1").dryRun(),
                request(null), 10);

        assertThat(feed.patches()).isEmpty();
        assertThat(feed.failedAtRevisionIfAny())
                .as("the read that refused is the baseline the whole page is a patch away from;"
                        + " named on the first revision of the walk, it sends the operator to look"
                        + " at a revision nothing was asked about")
                .contains("r1");
        assertThat(feed.nextAnchorIfAny())
                .as("nothing was walked, so the page is asked for again from where it started")
                .contains("r1");
    }

    @Test
    void aRefusalOnTheBaselineOfAPageWithNothingToWalkIsStillAnAnswerAndNotACrash() {
        RevisionFeed feed = feedOf(
                DryRunFixture.withHistory(List.of(HISTORY.get(0))).refusingRevision("r1").dryRun(),
                request(null), 10);

        assertThat(feed.totalRevisions())
                .as("a record with one revision: the walk after it is empty, which is ordinary")
                .isEqualTo(1);
        assertThat(feed.failedAtRevisionIfAny())
                .as("DRY-10 keeps what was computed and names the refusal; a page that threw would"
                        + " be a 500 in place of that answer")
                .contains("r1");
    }

    /** The fields one patch would actually write. */
    private static List<String> written(RevisionPatchReport patch) {
        return patch.fields().stream()
                .filter(field -> field.status() == FieldStatus.VALUE)
                .map(FieldReport::canonField)
                .toList();
    }

    private static RevisionFeed feedOf(MappingDryRun dryRun, RevisionFeedRequest request, int page) {
        RevisionFeedOutcome outcome = dryRun.feed(request, page);
        assertThat(outcome).isInstanceOf(RevisionFeedOutcome.Computed.class);
        return ((RevisionFeedOutcome.Computed) outcome).feed();
    }

    private static JsonNode json(String text) {
        try {
            return MAPPER.readTree(text);
        } catch (Exception e) {
            throw new IllegalArgumentException(text, e);
        }
    }
}
