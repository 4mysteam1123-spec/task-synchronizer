package org.tasksyncronizer.connectors.sferatasks;

import com.github.tomakehurst.wiremock.stubbing.ServeEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.tasksyncronizer.core.connector.ConnectorException;
import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.connector.Page;
import org.tasksyncronizer.core.connector.PageCursor;
import org.tasksyncronizer.core.connector.ScopeDescriptor;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tasks 3.1-3.14: what this connector reads from the real API, how it knows a
 * listing has ended, and what it refuses to assume about the order records come
 * back in.
 *
 * <p>Three of these tests fail against the connector this change replaced, and
 * each failure was a silent, total loss of data:
 *
 * <ul>
 *   <li>it read {@code last} out of an envelope that has no such field,
 *       defaulting to <em>true</em> — so every listing ended after one page
 *       (D-SF5);</li>
 *   <li>it sorted and filtered on {@code id}, which this API accepts, answers
 *       {@code 200} to, and matches nothing with (D-SF6);</li>
 *   <li>it discarded an already-read prefix by comparing ids, in a listing
 *       whose same-instant order cannot be requested at all.</li>
 * </ul>
 */
class SferaTasksReadTest extends SferaTasksTestBase {

    /** The same-instant group the recordings are anchored on (2026-08-21T11:17:31Z). */
    private static final Instant TIE = Instant.parse("2026-08-21T11:17:31Z");

    private static final Instant T1 = Instant.parse("2026-08-19T10:00:01Z");
    private static final Instant T2 = Instant.parse("2026-08-19T10:00:02Z");
    private static final Instant T3 = Instant.parse("2026-08-19T10:00:03Z");
    private static final Instant T4 = Instant.parse("2026-08-19T10:00:04Z");
    private static final Instant LATER = Instant.parse("2026-08-19T12:00:00Z");

    // ------------------------------------------------- paths and identity

    @Test
    void readsEntitiesFromTheEntitiesCollectionAndIdentifiesThemByNumber() {
        stub.seed("PPTS-1", T1, Map.of("name", "a task"));

        ExternalEntity entity = connector(10).get("PPTS-1").orElseThrow();

        assertThat(entity.id())
                .as("identity is the entity's number; the numeric `id` it also carries is unusable as a "
                        + "filter and is not what this API addresses an entity by (D-SF6)")
                .isEqualTo("PPTS-1");
        assertThat(entity.updatedAt())
                .as("the watermark is driven off sferaTasks' clock, never the connector's")
                .isEqualTo(T1);
        assertThat(entity.deleted())
                .as("a deleted entity is absent from every read here, so this flag is never true (D-SF11)")
                .isFalse();
        assertThat(requestPaths()).allSatisfy(path -> assertThat(path).startsWith("/api/v1/entities"));
    }

    @Test
    void aFieldNoMappingNamesSurvivesUnchangedInThePayloadIncludingTheInterfaceAffordances() {
        stub.seed("PPTS-1", T1, Map.of("name", "a task", "description", "kept"));

        ExternalEntity entity = connector(10).get("PPTS-1").orElseThrow();

        assertThat(entity.nativePayload().get("description").asText())
                .as("canonization is the core's (D100); a connector that dropped what this flow does not "
                        + "map would decide the canon's contents (D6, D104)")
                .isEqualTo("kept");
        assertThat(entity.nativePayload().has("cloneEntityAction"))
                .as("an interface affordance is not data and a flow must not map it (SFERA-14), but "
                        + "deciding what the core may look at is not the connector's (D104)")
                .isTrue();
    }

    @Test
    void anEntityThatIsGoneReadsAsAbsentRatherThanAsAFailure() {
        assertThat(connector(10).get("PPTS-does-not-exist"))
                .as("gone is a normal outcome the deletion path acts on, not an error to retry")
                .isEmpty();
    }

    // --------------------------------------------------------- exhaustion

    /**
     * Task 3.3. The envelope has no {@code last}, and the connector this change
     * replaced read {@code body.path("last").asBoolean(true)} — defaulting a
     * missing field to "done". Against the real API that ends every listing on
     * its first page, loads the first hundred records of each side and reports
     * the selection exhausted, with nothing raising.
     */
    @Test
    void aThreePageListingComesBackWholeThoughTheEnvelopeCarriesNoEndOfDataFlag() {
        for (int index = 1; index <= 6; index++) {
            stub.seed("PPTS-" + index, T1.plusSeconds(index), Map.of("name", "task " + index));
        }

        assertThat(drain(connector(2)))
                .as("exhaustion follows from the records returned, never from a field whose absence "
                        + "reads as 'finished' (D-SF5)")
                .containsExactly("PPTS-1", "PPTS-2", "PPTS-3", "PPTS-4", "PPTS-5", "PPTS-6");
    }

    /**
     * Task 3.13. Eighteen records at five per page end on a short page;
     * twenty end on a <em>full</em> one, and the only way to learn that is the
     * next request — which comes back with no {@code content} key at all
     * ({@code recorded/listing/states-size5-page4.json}).
     */
    @Test
    void aListingWhoseLastPageIsExactlyFullIsFinishedByOneMoreRequestNotByAssumption() {
        for (int index = 1; index <= 20; index++) {
            stub.seed("PPTS-" + index, T1.plusSeconds(index), Map.of("name", "task " + index));
        }

        assertThat(drain(connector(5)))
                .as("a full last page taken for the end loses every record after it, whenever the count "
                        + "happens to divide evenly (D-SF5)")
                .hasSize(20);
    }

    @Test
    void aListingEndingOnAShortPageIsFinishedWithoutAFurtherRequest() {
        for (int index = 1; index <= 18; index++) {
            stub.seed("PPTS-" + index, T1.plusSeconds(index), Map.of("name", "task " + index));
        }

        assertThat(drain(connector(5))).hasSize(18);
    }

    // ----------------------------------------------- the same-instant group

    /**
     * Task 3.7. The group the recordings are built on: three entities sharing
     * {@code 11:17:31Z}, returned in an order the connector cannot request.
     */
    @Test
    void aSameInstantGroupIsCrossedWithoutLossOrDuplicateAcrossAPageBoundary() {
        stub.seed("PPTS-17", TIE, Map.of("name", "first served"));
        stub.seed("PPTS-1", TIE, Map.of("name", "second served"));
        stub.seed("PPTS-18", TIE, Map.of("name", "third served"));
        stub.seed("PPTS-6", TIE.plusSeconds(158), Map.of("name", "after the group"));

        assertThat(drain(connector(2)))
                .containsExactlyInAnyOrder("PPTS-17", "PPTS-1", "PPTS-18", "PPTS-6");
    }

    @Test
    void aCursorCommittedInsideTheGroupResumesInAFreshConnectorAndSkipsNoMemberOfIt() {
        stub.seed("PPTS-17", TIE, Map.of("name", "a"));
        stub.seed("PPTS-1", TIE, Map.of("name", "b"));
        stub.seed("PPTS-18", TIE, Map.of("name", "c"));
        stub.seed("PPTS-6", TIE.plusSeconds(158), Map.of("name", "d"));

        Page<ExternalEntity> first = connector(2).listChanged(WHOLE_SELECTION, Instant.EPOCH, Optional.empty());
        PageCursor committed = first.nextCursor().orElseThrow();

        // A fresh connector, as the batch after a restart would have.
        List<String> rest = new ArrayList<>();
        Optional<PageCursor> cursor = Optional.of(committed);
        do {
            Page<ExternalEntity> page = connector(2).listChanged(WHOLE_SELECTION, Instant.EPOCH, cursor);
            page.items().forEach(entity -> rest.add(entity.id()));
            cursor = page.nextCursor();
        } while (cursor.isPresent());

        List<String> read = new ArrayList<>(first.items().stream().map(ExternalEntity::id).toList());
        read.addAll(rest);
        assertThat(read)
                .as("the cursor names an instant plus the identities already handed out at it, so a "
                        + "resumed read costs at most that one second and skips nothing")
                .containsExactlyInAnyOrder("PPTS-17", "PPTS-1", "PPTS-18", "PPTS-6");
    }

    /**
     * Task 3.5, and the reason the cursor carries a set rather than a last id:
     * this API promises no order inside one change time, so a fixture is free to
     * return the group differently on every request. A connector discarding by
     * id comparison loses whatever now sorts below the last id it read.
     */
    @Test
    void aGroupReturnedInADifferentOrderEachRequestStillComesBackWhole() {
        stub.rotateTiesEachListing();
        stub.seed("PPTS-17", TIE, Map.of("name", "a"));
        stub.seed("PPTS-1", TIE, Map.of("name", "b"));
        stub.seed("PPTS-18", TIE, Map.of("name", "c"));
        stub.seed("PPTS-13", TIE, Map.of("name", "d"));
        stub.seed("PPTS-6", TIE.plusSeconds(158), Map.of("name", "e"));

        assertThat(drain(connector(2)))
                .as("discarding by ordered comparison assumes an order nothing promised (D-SF6)")
                .containsExactlyInAnyOrder("PPTS-17", "PPTS-1", "PPTS-18", "PPTS-13", "PPTS-6");
    }

    /**
     * The same claim as above, at the shapes that expose an offset walk. Each
     * API page inside one enumeration is a separate request, so a group
     * straddling a page boundary can come back rotated between them: a record
     * in neither slice the walk read is then locked out for good once the
     * anchor moves past its second, and the side is reported exhausted.
     *
     * <p>Parameterized because the loss depends on how the group's width, the
     * page size and the rotation line up — four records at two per page happen
     * to survive an offset walk, which is why one example is not evidence.
     */
    @ParameterizedTest(name = "{0} records sharing one second, {1} per page")
    @CsvSource({"2,1", "6,1", "6,3", "8,3", "8,4", "5,2", "9,4", "12,5"})
    void aGroupWiderThanAPageComesBackWholeAtEveryShapeOfGroupAndPageSize(int group, int pageSize) {
        stub.rotateTiesEachListing();
        List<String> expected = new ArrayList<>();
        for (int index = 0; index < group; index++) {
            stub.seed("PPTS-G" + index, TIE, Map.of("name", "member " + index));
            expected.add("PPTS-G" + index);
        }
        stub.seed("PPTS-AFTER", TIE.plusSeconds(158), Map.of("name", "after the group"));
        expected.add("PPTS-AFTER");

        assertThat(drain(connector(pageSize)))
                .as("a record absent from every slice an offset walk happened to read is lost silently, "
                        + "and the side is reported exhausted")
                .containsExactlyInAnyOrderElementsOf(expected);
    }

    @Test
    void anEntityUpdatedBetweenTwoPageReadsCausesAReReadNeverASkippedNeighbour() {
        stub.seed("PPTS-1", T1, Map.of("name", "a"));
        stub.seed("PPTS-2", T2, Map.of("name", "b"));
        stub.seed("PPTS-3", T3, Map.of("name", "c"));
        stub.seed("PPTS-4", T4, Map.of("name", "d"));

        SferaTasksConnector connector = connector(2);
        Page<ExternalEntity> first = connector.listChanged(WHOLE_SELECTION, Instant.EPOCH, Optional.empty());
        // PPTS-1 moves to the end of the ordering. Under a page-number cursor
        // the next page would start at index 2 of a list that has shifted left,
        // and PPTS-3 would never be read at all.
        stub.touch("PPTS-1", LATER);

        List<String> rest = new ArrayList<>();
        Optional<PageCursor> cursor = first.nextCursor();
        while (cursor.isPresent()) {
            Page<ExternalEntity> page = connector.listChanged(WHOLE_SELECTION, Instant.EPOCH, cursor);
            page.items().forEach(entity -> rest.add(entity.id()));
            cursor = page.nextCursor();
        }

        assertThat(rest)
                .as("a duplicate is harmless (D4); a skipped record is the failure D119 names")
                .contains("PPTS-3", "PPTS-4");
    }

    // ----------------------------------------------------- what is queried

    /**
     * Task 3.14. The wire value is the stored one truncated to the second, so
     * {@code updateDate = <a value this API served>} matches nothing. Every
     * branch of a classic keyset walk that rests on equality is dead here — and
     * dead quietly, since the request is accepted and answers {@code 200}.
     */
    @Test
    void noQueryThisConnectorIssuesRestsOnEqualityOfTheChangeTime() {
        stub.seed("PPTS-17", TIE.plusMillis(120), Map.of("name", "a"));
        stub.seed("PPTS-1", TIE.plusMillis(480), Map.of("name", "b"));
        stub.seed("PPTS-18", TIE.plusMillis(900), Map.of("name", "c"));

        List<String> read = drain(connector(2));

        assertThat(read).containsExactlyInAnyOrder("PPTS-17", "PPTS-1", "PPTS-18");
        assertThat(queriesIssued())
                .isNotEmpty()
                .allSatisfy(query -> assertThat(query)
                        .as("`updateDate = T` is accepted and matches nothing (D-SF14), and an anchor "
                                + "built on it would report an exhausted side after zero records")
                        .doesNotContain("updateDate =")
                        .contains("updateDate >="));
    }

    @Test
    void nothingIsEverFilteredOrOrderedByIdBecauseThatPredicateFindsNothing() {
        stub.seed("PPTS-1", T1, Map.of("name", "a"));
        stub.seed("PPTS-2", T2, Map.of("name", "b"));

        drain(connector(1));

        assertThat(requestUrls(SferaTasksStub.ENTITIES_PATH)).allSatisfy(url -> {
            assertThat(decoded(url))
                    .as("`id >= 127` against ids 127..144 returns zero rows with a 200 (D-SF6)")
                    .doesNotContain("id >")
                    .doesNotContain("id =");
            assertThat(decoded(url))
                    .as("a second sort key is silently ignored, so asking for one states a guarantee "
                            + "the connector does not have")
                    .doesNotContain("sort=id");
        });
    }

    @Test
    void theWatermarkIsAppliedBySferaTasksRatherThanByDiscardingFetchedPages() {
        stub.seed("PPTS-1", T1, Map.of("name", "old"));
        stub.seed("PPTS-2", T3, Map.of("name", "new"));

        Page<ExternalEntity> page = connector(10).listChanged(WHOLE_SELECTION, T3, Optional.empty());

        assertThat(page.items()).extracting(ExternalEntity::id).containsExactly("PPTS-2");
        assertThat(queriesIssued())
                .as("a steady-state poll that fetched everything and filtered locally would read the "
                        + "whole system on every tick")
                .allSatisfy(query -> assertThat(query).contains("updateDate >= \"" + T3 + "\""));
    }

    @Test
    void listIdsEnumeratesTheSameSelectionCarryingNumbersOnly() {
        stub.seed("PPTS-1", T1, Map.of("name", "a"));
        stub.seed("PPTS-2", T2, Map.of("name", "b"));
        stub.seed("PPTS-3", T3, Map.of("name", "c"));

        SferaTasksConnector connector = connector(2);
        List<String> ids = new ArrayList<>();
        Optional<PageCursor> cursor = Optional.empty();
        do {
            Page<String> page = connector.listIds(WHOLE_SELECTION, cursor);
            ids.addAll(page.items());
            cursor = page.nextCursor();
        } while (cursor.isPresent());

        assertThat(ids).containsExactlyInAnyOrder("PPTS-1", "PPTS-2", "PPTS-3");
    }

    // --------------------------------------------------------- entity states

    /**
     * Task 3.8. An unfiltered listing omits archived entities altogether, so
     * without the state predicate archiving silently removes an entity from
     * {@code listChanged} — indistinguishable from a deletion and reported as
     * neither (D-SF3).
     */
    @Test
    void anArchivedEntityIsListedAndReadAsAliveBecauseEveryListingNamesItsStates() {
        stub.seed("PPTS-1", T1, Map.of("name", "a live task"));
        stub.seed("PPTS-6", T2, SferaTasksStub.ARCHIVED, Map.of("name", "an archived task"));

        List<ExternalEntity> read = drainEntities(connector(10));

        assertThat(read).extracting(ExternalEntity::id).contains("PPTS-6");
        assertThat(read).allSatisfy(entity -> assertThat(entity.deleted())
                .as("archiving is a stage an entity comes back from; reporting it as a deletion would "
                        + "propagate it to the other side as one (D14)")
                .isFalse());
        assertThat(read)
                .filteredOn(entity -> entity.id().equals("PPTS-6"))
                .singleElement()
                .satisfies(archived -> assertThat(archived.nativePayload().path("state").asText())
                        .as("a flow for which archiving means something maps `state` like any other field")
                        .isEqualTo(SferaTasksStub.ARCHIVED));
        assertThat(queriesIssued()).allSatisfy(query ->
                assertThat(query).contains("state in (\"Normal\",\"Archived\",\"Draft\")"));
    }

    // ------------------------------------------------------------ selection

    /**
     * Task 3.11 and 3.9. The selection reaches a connector as a JSON object —
     * the section schema allows nothing else — so this connector reads its QL
     * from the one key it serves.
     */
    @Test
    void aDeclaredSelectionIsPushedDownAndARecordOutsideItIsNeverReturned() {
        stub.seed("PPTS-1", T1, Map.of("name", "selected", "type", "task"));
        stub.seed("PPTS-2", T2, Map.of("name", "not selected", "type", "epic"));

        List<String> read = drain(connector(10), selection("type in (\"task\",\"defect\")"));

        assertThat(read).containsExactly("PPTS-1");
        assertThat(queriesIssued()).allSatisfy(query -> assertThat(query)
                .as("the selection composes with this connector's own predicates through `and`, which "
                        + "sfera-dsl does support — grouped, so an operator inside it cannot reach out")
                .startsWith("(type in (\"task\",\"defect\")) and state in (")
                .contains("updateDate >="));
    }

    /**
     * {@code or} is a real {@code sfera-dsl} operator
     * ({@code watermark/naive-keyset-or-branch-adds-nothing.json} issues one and
     * is answered {@code 200}), and it binds looser than {@code and}. A
     * selection concatenated raw would therefore emit
     * {@code type = "task" or type = "defect" and state in (…) and updateDate >= T},
     * which means {@code task OR (defect AND … AND updateDate >= T)}: the
     * watermark bound dropped for the whole {@code task} branch, every task in
     * the system re-read on every poll, and the walk running over a listing
     * nothing narrowed.
     */
    @Test
    void aSelectionCarryingATopLevelOrKeepsTheConnectorsOwnPredicatesBindingToAllOfIt() {
        stub.seed("PPTS-1", T1, Map.of("name", "a task", "type", "task"));
        stub.seed("PPTS-2", T2, Map.of("name", "a defect", "type", "defect"));
        stub.seed("PPTS-3", T3, Map.of("name", "an epic", "type", "epic"));
        // Outside the watermark's reach only if the bound still applies to it.
        stub.seed("PPTS-4", T1.minusSeconds(3600), Map.of("name", "an old task", "type", "task"));

        List<String> read = drain(connector(10), selection("type = \"task\" or type = \"defect\""),
                T1);

        assertThat(read)
                .as("the watermark has to bind to every disjunct of the selection, or the flow re-reads "
                        + "one branch of it in full on every poll")
                .containsExactlyInAnyOrder("PPTS-1", "PPTS-2");
        assertThat(queriesIssued()).allSatisfy(query -> assertThat(query)
                .startsWith("(type = \"task\" or type = \"defect\") and state in ("));
    }

    // -------------------------------------------- a server that serves less

    /**
     * Nothing recorded from the running instance ever asked it for more than
     * {@code size=30}, while a deployed connector asks for
     * {@code DEFAULT_PAGE_SIZE = 100}. "Fewer came back than I asked for" is
     * therefore not on its own evidence that a listing has ended: a deployment
     * capping the parameter answers every request short, and reading that as
     * the end reports each side fully read after one capped page — the same
     * silent one-page-and-stop the missing {@code last} flag caused, reached by
     * a different route.
     */
    @Test
    void aDeploymentCappingThePageSizeBelowTheOneAskedForStillYieldsEveryRecord() {
        stub.capPageSizeAt(4);
        for (int index = 1; index <= 18; index++) {
            stub.seed("PPTS-" + index, T1.plusSeconds(index), Map.of("name", "task " + index));
        }

        assertThat(drain(connector(10)))
                .as("`totalElements` is sferaTasks' own count of what matches, so it sees a cap that "
                        + "the returned count alone cannot")
                .hasSize(18);
    }

    @Test
    void aCappedListingThatHasGenuinelyEndedIsNotWalkedForever() {
        stub.capPageSizeAt(4);
        stub.seed("PPTS-1", T1, Map.of("name", "a"));
        stub.seed("PPTS-2", T2, Map.of("name", "b"));

        assertThat(drain(connector(10))).containsExactlyInAnyOrder("PPTS-1", "PPTS-2");
    }

    /**
     * The one case this API leaves genuinely unreadable, and the connector says
     * so rather than handing out part of it. With no requestable tiebreak
     * (D-SF6) a change-time group can only be read whole, in one response; a
     * deployment whose cap sits below the group's width makes that impossible,
     * and the records not in the capped slice could never be found again.
     */
    @Test
    void aChangeTimeGroupWiderThanTheServersLargestPageIsRefusedRatherThanPartlyHandedOut() {
        stub.capPageSizeAt(3);
        for (int index = 1; index <= 6; index++) {
            stub.seed("PPTS-" + index, TIE, Map.of("name", "task " + index));
        }

        assertThatThrownBy(() -> connector(2).listChanged(WHOLE_SELECTION, Instant.EPOCH, Optional.empty()))
                .as("handing out three of six and advancing past the second loses the other three with "
                        + "nothing afterwards able to tell")
                .isInstanceOf(ConnectorException.class)
                .hasMessageContaining("caps the page size");
    }

    @Test
    void anEmptySelectionListsTheWholeSideAndStillCarriesTheStateAndWatermarkPredicates() {
        stub.seed("PPTS-1", T1, Map.of("name", "a"));
        stub.seed("PPTS-2", T2, Map.of("name", "b"));

        assertThat(drain(connector(10))).containsExactlyInAnyOrder("PPTS-1", "PPTS-2");
        assertThat(queriesIssued()).singleElement().satisfies(query -> {
            assertThat(query)
                    .as("an empty selection is what a side declaring none is handed, and what every flow "
                            + "handed this connector before selections could be written (D-SF13)")
                    .startsWith("state in (")
                    .contains("updateDate >=");
        });
    }

    @Test
    void aSelectionSettingThisConnectorDoesNotServeIsRejectedByNameRatherThanIgnored() {
        ScopeDescriptor unknown = ScopeDescriptor.of(MAPPER.createObjectNode().put("match", "anything"));

        assertThatThrownBy(() -> connector(10).listChanged(unknown, Instant.EPOCH, Optional.empty()))
                .as("an ignored setting is a selection whose author believes it is in force while the "
                        + "whole side is read (D98)")
                .isInstanceOf(ConnectorException.class)
                .hasMessageContaining("match");
    }

    /**
     * Task 3.9's second half. The selection is opaque to the core by
     * construction (D98), so nothing can check it when the document is saved;
     * sferaTasks rejects an identifier it does not know on the first request,
     * which is the one place a wrong query here does not fail silently.
     */
    @Test
    void aSelectionNamingAFieldSferaTasksDoesNotHaveFailsOnTheFirstRequestRatherThanFindingNothing() {
        stub.seed("PPTS-1", T1, Map.of("name", "a"));

        assertThatThrownBy(() -> connector(10)
                .listChanged(selection("garbageField = \"x\""), Instant.EPOCH, Optional.empty()))
                .isInstanceOf(ConnectorException.class)
                .hasMessageContaining("garbageField");
    }

    // -------------------------------------------------------------- cursors

    /**
     * Task 3.12. {@code load_progress.page_cursor} keeps the encoded value
     * opaquely and V11 restarts a side only when its selection changes, so a
     * cursor minted in the previous shape outlives this deploy. It degrades to
     * its anchor rather than stopping the flow.
     */
    @Test
    void aCursorInThePreviousShapeResumesFromItsInstantAndLosesNoRecord() {
        stub.seed("PPTS-1", T1, Map.of("name", "a"));
        stub.seed("PPTS-2", T2, Map.of("name", "b"));
        stub.seed("PPTS-3", T3, Map.of("name", "c"));

        PageCursor previousShape = new PageCursor(java.util.Base64.getUrlEncoder().withoutPadding()
                .encodeToString((T2 + " PPTS-2").getBytes(StandardCharsets.UTF_8)));

        Page<ExternalEntity> page =
                connector(10).listChanged(WHOLE_SELECTION, Instant.EPOCH, Optional.of(previousShape));

        assertThat(page.items()).extracting(ExternalEntity::id)
                .as("the old shape names one identity where the new one needs the whole second, so the "
                        + "second is re-read; a re-read record is idempotent (D4) and a stopped flow is not")
                .containsExactlyInAnyOrder("PPTS-2", "PPTS-3");
    }

    // ---------------------------------------------------------------- utils

    private ScopeDescriptor selection(String query) {
        return ScopeDescriptor.of(MAPPER.createObjectNode().put("query", query));
    }

    private List<String> drain(SferaTasksConnector connector) {
        return drain(connector, WHOLE_SELECTION);
    }

    private List<String> drain(SferaTasksConnector connector, ScopeDescriptor scope) {
        return drain(connector, scope, Instant.EPOCH);
    }

    private List<String> drain(SferaTasksConnector connector, ScopeDescriptor scope, Instant since) {
        List<String> read = new ArrayList<>();
        Optional<PageCursor> cursor = Optional.empty();
        do {
            Page<ExternalEntity> page = connector.listChanged(scope, since, cursor);
            page.items().forEach(entity -> read.add(entity.id()));
            cursor = page.nextCursor();
        } while (cursor.isPresent());
        return read;
    }

    private List<ExternalEntity> drainEntities(SferaTasksConnector connector) {
        return drainEntities(connector, WHOLE_SELECTION);
    }

    private List<ExternalEntity> drainEntities(SferaTasksConnector connector, ScopeDescriptor scope) {
        List<ExternalEntity> read = new ArrayList<>();
        Optional<PageCursor> cursor = Optional.empty();
        do {
            Page<ExternalEntity> page = connector.listChanged(scope, Instant.EPOCH, cursor);
            read.addAll(page.items());
            cursor = page.nextCursor();
        } while (cursor.isPresent());
        return read;
    }

    /** The decoded {@code query} of every listing request issued. */
    private List<String> queriesIssued() {
        return requestUrls(SferaTasksStub.ENTITIES_PATH).stream()
                .map(SferaTasksReadTest::queryParameterOf)
                .filter(java.util.Objects::nonNull)
                .toList();
    }

    private static String queryParameterOf(String url) {
        for (String parameter : url.split("\\?", 2)[1].split("&")) {
            if (parameter.startsWith("query=")) {
                return decoded(parameter.substring("query=".length()));
            }
        }
        return null;
    }

    private static String decoded(String value) {
        return URLDecoder.decode(value, StandardCharsets.UTF_8);
    }

    private List<String> requestUrls(String pathPrefix) {
        return wireMock.getAllServeEvents().stream()
                .map(ServeEvent::getRequest)
                .map(request -> request.getUrl())
                .filter(url -> url.startsWith(pathPrefix + "?"))
                .toList();
    }

    private List<String> requestPaths() {
        return wireMock.getAllServeEvents().stream()
                .map(ServeEvent::getRequest)
                .map(request -> request.getUrl().split("\\?", 2)[0])
                .toList();
    }
}
