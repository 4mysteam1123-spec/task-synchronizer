package org.tasksyncronizer.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.http.RequestMethod;
import org.jooq.DSLContext;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowadmin.FlowAdminOutcome;
import org.tasksyncronizer.core.canon.EntityPairSnapshot;
import org.tasksyncronizer.core.canon.EntityPairSnapshotRepository;
import org.tasksyncronizer.core.operatorconsole.IncidentClassifier;
import org.tasksyncronizer.core.operatorconsole.SyncIncident;
import org.tasksyncronizer.core.operatorconsole.SyncIncidentRepository;
import org.tasksyncronizer.core.pair.EntityPair;
import org.tasksyncronizer.core.pair.PairState;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * TSP-12: the pilot is ready when a work item of type {@code Milestone} becomes
 * a created, paired, synchronized record of «Сфера» — and by nothing else.
 *
 * <p><b>Both sides are the real connectors</b>, behind WireMock: TFS as the
 * external side the backfill reads, «Сфера» as the own side it creates on
 * (D36). No stub connector stands in for either, because the one thing this
 * test exists to establish is that the envelope between <em>these two</em>
 * assembles.
 *
 * <p><b>The fixture carries three revisions, not one</b> (D-M25). {@code ms-tfs}
 * declares {@code supportsRevisions(true)}, so the core creates the counterpart
 * from the <em>first</em> revision and applies each later one as its own update.
 * An assertion about final values alone would stay green with zero updates
 * applied — it would not test that branch at all — so what is asserted here is
 * the state the record was <em>created</em> in and the number of updates that
 * followed.
 *
 * <p><b>Three of this class's scenarios are not written here</b>: the composite
 * status key, a type taken out of the inline table and the empty pair
 * dictionary are statements every flow of this pair makes, so they live in
 * {@link FlowRunCheck} and this class supplies the values they run on. What
 * stays is what is {@code Products}'s alone.
 */
class ProductsFlowEndToEndTest extends FlowRunCheck {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final String PROJECT = "Products";
    private static final String AREA = "Products\\Вехи";

    @Override
    ObjectNode document() {
        return ShippedFlow.productsDocument();
    }

    @Override
    String selectionLabel() {
        return ShippedFlow.SELECTION;
    }

    @Override
    String teamProject() {
        return PROJECT;
    }

    @Override
    String areaPath() {
        return AREA;
    }

    @Override
    String spaceCode() {
        return "SPACE-PRODUCTS";
    }

    /**
     * {@code Milestone} and {@code Product Release} in {@code New} — two of the
     * seven types of this selection, sharing a state the registry records for
     * both.
     */
    @Override
    OneStateInTwoTypes oneStateInTwoTypes() {
        return new OneStateInTwoTypes("Milestone", "Product Release", "New",
                "milestone.created", "productRelease.created");
    }

    @Override
    String typeOutsideTheTypeTable() {
        return "Certificate of Compatibility";
    }

    /**
     * The fields no write section of either side names: they enter the canon and
     * are sent nowhere (TSP-5, MAP-10, D118).
     *
     * <p>Nineteen — the dates and the people of creation, change, authorization,
     * activation, closing and resolution, the team project, and the three board
     * fields — split into the twelve that carry a value and the seven that carry
     * a person. Written out rather than derived, and checked against the document
     * in the test below: a derived list would be a tautology (it would agree with
     * whatever the document happened to say), and a list of nine — which is what
     * this used to be — left ten read-only fields asserted by nothing.
     * {@code workItemId} is deliberately absent: it is read-only in TFS and
     * written in «Сфера».
     */
    private static final List<String> READ_ONLY_VALUES = List.of(
            "createDate", "updateDate", "workItemChangedDate", "authorizedDate", "teamProject",
            "activatedDate", "closedDate", "resolvedDate", "stateChangeDate",
            "boardColumn", "boardColumnDone", "boardLane");

    /**
     * The seven of the nineteen that hold a person. They reach the canon only
     * once the identity registry has an entry, so with an empty one they go to
     * their declared policy — which is where the number twelve came from: the
     * twelve above are the ones observable in a snapshot today.
     */
    private static final List<String> READ_ONLY_PEOPLE = List.of(
            "createdBy", "updatedBy", "workItemChangedBy", "authorizedAs",
            "activatedBy", "closedBy", "resolvedBy");

    private static final List<String> READ_ONLY_FIELDS =
            Stream.concat(READ_ONLY_VALUES.stream(), READ_ONLY_PEOPLE.stream()).toList();

    @Test
    @DisplayName("TSP-12.1: a Milestone becomes a created, paired, SYNCED record of «Сфера»")
    void aMilestoneIsCarriedThroughToASynchronizedPair() {
        int workItem = seedMilestoneWithThreeRevisions();
        start();
        UUID flowId = activate();

        await().atMost(Duration.ofSeconds(60)).untilAsserted(() ->
                assertThat(syncedPairs(flowId)).hasSize(1));

        ObjectNode created = onlyCreation();
        assertThat(created.path("workItemId").asText())
                .as("the identifier of the work item is written on the «Сфера» side, and not because"
                        + " anything pairs by it — a re-run finds the pair row (IL-18). It is there to"
                        + " be visible to a person looking the item up in TFS, and to be the input a"
                        + " later seeding of entity_pair would work from (TSP-5)")
                .isEqualTo(String.valueOf(workItem));
        assertThat(values(created)).containsAllEntriesOf(Map.of(
                "name", "Технический предпросмотр 5.2",
                "description", "<div>Веха выпуска</div>",
                "type", "milestone",
                "area", "SPACE-PRODUCTS",
                "priority", "average",
                "milestonesDate", "2026-09-30T00:00:00Z",
                "milestonesType", "technicalPreview",
                "releaseState", "projectPlanned",
                "releaseCompletenessState", "notStarted",
                "jiraId", "JIRA-4711"));
        assertThat(values(created)).containsAllEntriesOf(Map.of(
                "releaseNotes", "Первый публичный сборочный поток",
                "actualSprint", "SPR-2026-Q3",
                "reason", "created"));
        assertThat(created.path("label"))
                .as("`System.Tags` is one string holding every tag, and each is translated on its own:"
                        + " a whole-string lookup finds no entry for «Release; Milestone» and loses the"
                        + " label of every multi-tag record (TSP-7.4, D-M21). Always a list, never a"
                        + " bare value on a one-tag record — a field whose shape depends on how many"
                        + " tags an item happens to carry cannot be compared against a snapshot")
                .isEqualTo(MAPPER.createArrayNode().add("LBL-RELEASE").add("LBL-MILESTONE"));

        assertThat(tfs.item(workItem).orElseThrow().path("System.AssignedTo").path("uniqueName").asText())
                .as("the work item does carry a person, so the absence asserted next is the policy"
                        + " firing rather than a field that was never there")
                .isEqualTo("TFSSRV\\User956");
        assertThat(created.has("assignee"))
                .as("the identity registry is empty, so `assignee` goes to its declared policy — the"
                        + " field is dropped and a line is logged (TSP-6.1, D-M17). This is the"
                        + " specified behaviour, and the pilot's job is to exercise it")
                .isFalse();

        assertThat(created.path("status").asText())
                .as("the record is created in the state of the FIRST revision, which is the whole of"
                        + " D84 and the one fact no later value can recover")
                .isEqualTo("milestone.created");
        assertThat(sfera.patchBodies())
                .as("one update per revision after the first, applied in order")
                .hasSize(2);
        assertThat(sfera.patchBodies().stream().map(patch -> patch.path("status").asText()).toList())
                .containsExactly("milestone.inProgress", "milestone.done");
    }

    @Test
    @DisplayName("TSP-5.1: a read-only field enters the canon and is sent to neither system")
    void readOnlyFieldsEnterTheCanonAndAreSentNowhere() {
        int workItem = seedMilestoneWithThreeRevisions();
        start();
        UUID flowId = activate();

        await().atMost(Duration.ofSeconds(60)).untilAsserted(() ->
                assertThat(syncedPairs(flowId)).hasSize(1));

        Map<String, JsonNode> canon = snapshotOf(syncedPairs(flowId).get(0));
        assertThat(READ_ONLY_FIELDS)
                .as("nineteen, not twelve: the read-only set is exactly the codes side B declares"
                        + " and side A does not, so it is derived from the document rather than"
                        + " counted by hand — and a field added to one side alone lands here")
                .containsExactlyInAnyOrderElementsOf(codesDeclaredOnlyOnTheTfsSide());
        assertThat(canon)
                .as("every one of the twelve value-carrying read-only fields belongs to the"
                        + " canonical record (MAP-10, D118) — all twelve, because a `containsKeys`"
                        + " naming eight of them left the other four asserted by nothing, and the"
                        + " fixture seeds every one of their native fields for exactly this")
                .containsKeys(READ_ONLY_VALUES.toArray(String[]::new));
        assertThat(READ_ONLY_PEOPLE)
                .as("the other seven hold a person, and the identity registry is empty, so each"
                        + " goes to its declared policy and never reaches the canon — the state"
                        + " the flow ships in (TSP-6), not an absent field")
                .allSatisfy(code -> assertThat(canon).doesNotContainKey(code));
        assertThat(canon)
                .as("`workItemId` is deliberately NOT one of them — it is written on the «Сфера»"
                        + " side on purpose (TSP-5), and counting it among the read-only fields is"
                        + " what made the number twelve in the first place")
                .containsKey("workItemId");
        assertThat(canon.get("teamProject").asText()).isEqualTo(PROJECT);
        assertThat(canon.get("boardColumn").asText()).isEqualTo("Готово к проверке");

        ObjectNode created = onlyCreation();
        assertThat(created.fieldNames())
                .toIterable()
                .as("and none of the nineteen is sent to «Сфера»; the identity ones did not even"
                        + " reach the canon, because an empty registry sends them to their policy"
                        + " first")
                .doesNotContainAnyElementsOf(READ_ONLY_FIELDS);

        assertThat(tfs.item(workItem)).isPresent();
        assertThat(tfs.revisionCount(workItem))
                .as("TSP-9.1: nothing is written to TFS at all — the document declares no write section"
                        + " for that side, so a fourth revision would mean the flow wrote one")
                .isEqualTo(3);
    }

    @Test
    @DisplayName("TSP-12.2: a second backfill pass pairs the existing counterpart instead of duplicating")
    void asecondPassDoesNotDuplicate() {
        seedMilestoneWithThreeRevisions();
        start();
        UUID flowId = activate();

        await().atMost(Duration.ofSeconds(60)).untilAsserted(() ->
                assertThat(syncedPairs(flowId)).hasSize(1));
        int afterFirstPass = sfera.created();

        // Re-activating restarts the backfill against a side that already holds
        // the counterpart — the shape of an operator re-running a load.
        activate(flowId);
        await().during(Duration.ofSeconds(5)).atMost(Duration.ofSeconds(60)).untilAsserted(() ->
                assertThat(syncedPairs(flowId)).hasSize(1));

        assertThat(sfera.created())
                .as("the most expensive failure this flow admits: a repeated load that creates a second"
                        + " «Веха» for the same work item")
                .isEqualTo(afterFirstPass);
        // IL-18.1's claim is that what stops the duplicate is the pair row, not a
        // counterpart found over there, and "«Сфера» is never enumerated" is an
        // honest check of it again: the flow declares side A unpolled (TSP-9,
        // FC-10), so nothing lists «Сфера» at all — not the backfill, which
        // reads TFS, and not steady-state polling, which reads only the side
        // it polls. Asserted once steady state has provably run, which is what
        // makes it falsifiable: without the wait, an empty list would pass on a
        // flow that had simply not got as far as polling anything yet.
        await().atMost(Duration.ofSeconds(60)).until(() -> watermarkRowsOn(flowId, "B") > 0);
        await().during(Duration.ofSeconds(3)).atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(sferaListingsIssued())
                        .as("сторона «Сферы» объявлена неопрашиваемой, и перечислять её некому")
                        .isEmpty());
    }

    @Test
    @DisplayName("TSP-8.1: a parent of another type of the same selection is written by the receiver's id")
    void aParentInsideTheSelectionIsWrittenByTheCounterpartsIdentifier() {
        int workItem = seedMilestoneWithThreeRevisions();
        int parent = tfs.seed(PROJECT, "Product Release", NOON, Map.of(
                "System.Title", "выпуск 5.2",
                "System.State", "Active",
                "System.AreaPath", AREA));
        tfs.link(workItem, "System.LinkTypes.Hierarchy-Reverse", parent);

        start();
        UUID flowId = activate();

        await().atMost(Duration.ofSeconds(90)).untilAsserted(() ->
                assertThat(syncedPairs(flowId))
                        .as("после слияния иерархия `PRD → MAJ → PRL → MST` лежит в одной выборке,"
                                + " поэтому родитель «Вехи» — не запись за её пределами, а вторая"
                                + " пара этого же потока (D-P13)")
                        .hasSize(2));

        assertThat(pairsInState(flowId, PairState.DEFERRED))
                .as("цель связи нашлась среди пар потока, поэтому ждать паре нечего — и это"
                        + " ровно то, ради чего типы проекта сведены в одну выборку")
                .isEmpty();

        // Waited for rather than asserted straight away: links are attached in a
        // phase of their own, after the selection has been read through (D29,
        // D31), so both pairs reach SYNCED before the link is written. An
        // assertion here would be racing that phase and would pass or fail by
        // scheduling.
        String counterpart = ownCounterpartOf(flowId, parent);
        await().atMost(Duration.ofSeconds(60)).untilAsserted(() ->
                assertThat(sfera.patchBodies())
                        .as("связь записана идентификатором, которым цель известна приёмнику"
                                + " (D31), а не номером рабочего элемента TFS")
                        // A one-cardinality link travels as a resolved value
                        // rather than as an add/remove set: there is nothing to
                        // merge into, so the connector is handed the target.
                        .anySatisfy(patch -> assertThat(patch.path("parent").asText())
                                .isEqualTo(counterpart)));
    }

    /**
     * The canonical codes the TFS side declares and the «Сфера» side does not —
     * which is the same set as "named by no write section", because side A's
     * write section names every code side A declares.
     */
    private static List<String> codesDeclaredOnlyOnTheTfsSide() {
        JsonNode mappings = ShippedFlow.productsDocument()
                .get("selections").get(ShippedFlow.SELECTION).get("mappings");
        List<String> own = new java.util.ArrayList<>();
        mappings.get("A").get("canonFields").fieldNames().forEachRemaining(own::add);
        List<String> external = new java.util.ArrayList<>();
        mappings.get("B").get("canonFields").fieldNames().forEachRemaining(external::add);
        List<String> writtenToOwn = new java.util.ArrayList<>();
        mappings.get("A").get("write").fieldNames().forEachRemaining(writtenToOwn::add);
        assertThat(writtenToOwn)
                .as("side A writes every code it declares, so «declared only on B» and «named by"
                        + " no write section» are the same set — the equality this derivation"
                        + " rests on, asserted rather than assumed")
                .containsExactlyInAnyOrderElementsOf(own);
        return external.stream().filter(code -> !own.contains(code)).toList();
    }

    /** The «Сфера» record a work item is paired with, by the pair row and nothing else. */
    private String ownCounterpartOf(UUID flowId, int workItem) {
        return syncedPairs(flowId).stream()
                .filter(pair -> String.valueOf(workItem).equals(pair.identity().externalIdB()))
                .map(pair -> pair.identity().externalIdA())
                .findFirst()
                .orElseThrow();
    }

    @Test
    @DisplayName("TSP-19.1: a work item in `Removed` creates no record and leaves a suppressed pair")
    void aRemovedWorkItemIsSuppressedRatherThanCarriedOver() {
        int removed = tfs.seed(PROJECT, "Milestone", NOON, Map.of(
                "System.Title", "Заведено по ошибке",
                "System.State", "Removed",
                "System.AreaPath", AREA));
        int live = seedMilestoneWithThreeRevisions();

        start();
        UUID flowId = activate();

        await().atMost(Duration.ofSeconds(60)).untilAsserted(() ->
                assertThat(pairsInState(flowId, PairState.SKIPPED))
                        .as("`Removed` в TFS означает «заведено по ошибке», а не рабочий статус —"
                                + " и убрать перенесённую запись потом нечем: способности удаления"
                                + " нет, а первичная загрузка единственная, что сегодня работает")
                        .hasSize(1));

        assertThat(externalIdsOf(pairsInState(flowId, PairState.SKIPPED)))
                .containsExactly(String.valueOf(removed));
        await().atMost(Duration.ofSeconds(60)).untilAsserted(() ->
                assertThat(externalIdsOf(syncedPairs(flowId)))
                        .as("и подавление одной записи не мешает соседней: правило — сито,"
                                + " а не остановка загрузки")
                        .containsExactly(String.valueOf(live)));
        assertThat(sfera.creationBodies())
                .as("пара подавлена, а не ошибочна, и записи «Сферы» по ней не создано")
                .hasSize(1);
    }

    @Test
    @DisplayName("TSP-9.4: a record created in «Сфера» is never read, so nothing is created in TFS")
    void anOwnSideRecordIsNeverReadAndNeverAttemptedAgainstTfs() {
        // A record that exists only in «Сфера» and matches the flow's declared
        // scope on that side — a person creating a product in the own system,
        // which is the ordinary case once the flow is running.
        sfera.seed("1000", NOON, Map.of(
                "type", "productOrProgram",
                "name", "Продукт, заведённый в «Сфере»"));
        // One work item, so the backfill has something to read and its source
        // side actually drains: steady-state polling does not begin until it
        // has (CD-18), and the wait below is on that polling having happened.
        int workItem = seedMilestoneWithThreeRevisions();

        start();
        UUID flowId = activate();

        await().atMost(Duration.ofSeconds(90)).untilAsserted(() ->
                assertThat(externalIdsOf(syncedPairs(flowId)))
                        .as("встречное направление работает как прежде — иначе проверки ниже"
                                + " проходили бы оттого, что поток не делает ничего вовсе")
                        .containsExactly(String.valueOf(workItem)));
        await().atMost(Duration.ofSeconds(60)).until(() -> watermarkRowsOn(flowId, "B") > 0);
        await().during(Duration.ofSeconds(3)).atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            assertThat(sferaListingsIssued())
                    .as("сторона «Сферы» объявлена неопрашиваемой (FC-10): перечисление для неё"
                            + " не вызывается ни разу, и запись, заведённая там, до пути создания"
                            + " двойника не доходит (CD-20.1)")
                    .isEmpty();
            assertThat(allPairs(flowId))
                    .as("ни одной пары по записи «Сферы» — ни подавленной, ни застрявшей в"
                            + " ожидании двойника, которого никто не создавал (F13)")
                    .extracting(pair -> pair.identity().externalIdA())
                    .doesNotContain("1000");
        });

        assertThat(pairsInState(flowId, PairState.PENDING)).isEmpty();
        assertThat(tfsWritesIssued())
                .as("в TFS не отправлено ничего — ни создания, ни правки: это то самое"
                        + " утверждение, которое отсутствие секции записи само по себе"
                        + " не обеспечивает")
                .isEmpty();
        assertThat(new SyncIncidentRepository().open(context.getBean(DSLContext.class), flowId))
                .as("инцидента `CREATE_UNCONFIRMED` по этой записи нет")
                .noneSatisfy(incident -> assertThat(incident.classifier())
                        .isEqualTo(IncidentClassifier.CREATE_UNCONFIRMED));
    }

    /** Every pair of the flow, whatever its state. */
    private List<EntityPair> allPairs(UUID flowId) {
        return java.util.Arrays.stream(PairState.values())
                .flatMap(state -> pairsInState(flowId, state).stream())
                .toList();
    }

    /**
     * How many watermark rows the flow has on one side — a row appears once a
     * steady-state poll of that side has observed something (CD-2), which is
     * what makes "nothing was listed" a statement about a flow that polled.
     */
    private int watermarkRowsOn(UUID flowId, String side) {
        return context.getBean(DSLContext.class).fetchCount(
                org.jooq.impl.DSL.table("watermark"),
                org.jooq.impl.DSL.field("flow_id").eq(flowId)
                        .and(org.jooq.impl.DSL.field("side").eq(side)));
    }

    /**
     * Every write TFS was asked to make — a creation or a patch of a work item.
     * Reads, listings and the two calls activation makes are deliberately not in
     * it: the claim is about writing, not about touching the system.
     */
    private List<String> tfsWritesIssued() {
        return tfsServer.getAllServeEvents().stream()
                .filter(event -> event.getRequest().getMethod()
                        .isOneOf(RequestMethod.POST, RequestMethod.PATCH))
                .map(event -> event.getRequest().getUrl())
                .filter(url -> url.contains("/_apis/wit/workitems/"))
                .toList();
    }

    @Test
    @DisplayName("TSP-18.1: an iteration path the pair dictionary does not carry is dropped from the record")
    void aPathTheDictionaryDoesNotCarryIsDroppedRatherThanGuessed() {
        // A path nobody has put in the dictionary — the ordinary way a
        // dictionary goes stale in service, an iteration created in TFS after
        // the last time anyone filled it in.
        int workItem = tfs.seed(PROJECT, "Milestone", NOON, Map.ofEntries(
                Map.entry("System.Title", "Веха следующего квартала"),
                Map.entry("System.State", "New"),
                Map.entry("System.AreaPath", AREA),
                Map.entry("System.IterationPath", "Products\\2027\\Q1"),
                Map.entry("KL.MilestonesType", "Demo")));

        start();
        UUID flowId = activate();

        await().atMost(Duration.ofSeconds(60)).untilAsserted(() ->
                assertThat(syncedPairs(flowId)).hasSize(1));

        ObjectNode created = onlyCreation();
        assertThat(created.has("actualSprint"))
                .as("значение, которого в справочнике пары нет, уходит в объявленную политику:"
                        + " поле выбрасывается из создаваемой записи и сообщается инцидент."
                        + " Умолчание не подставляется — спринт «Сферы» проставляется только"
                        + " идентификатором, и текстовый путь не назначает ничего")
                .isFalse();
        assertThat(created.path("area").asText())
                .as("а путь области, который справочник несёт, доезжает — иначе проверка выше"
                        + " проходила бы оттого, что не резолвится ничего")
                .isEqualTo("SPACE-PRODUCTS");
    }

    @Test
    @DisplayName("TSP-17.1: an unmapped person is dropped from the record and reported as an incident")
    void anUnmappedPersonIsDroppedAndReported() {
        seedMilestoneWithThreeRevisions();

        start();
        UUID flowId = activate();

        await().atMost(Duration.ofSeconds(60)).untilAsserted(() ->
                assertThat(syncedPairs(flowId)).hasSize(1));

        ObjectNode created = onlyCreation();
        assertThat(created.has("assignee"))
                .as("реестр удостоверений пуст, поэтому поле-человек уходит в объявленную"
                        + " политику — выбрасывается из создаваемой записи")
                .isFalse();

        List<SyncIncident> incidents = new SyncIncidentRepository()
                .open(context.getBean(DSLContext.class), flowId);
        assertThat(incidents)
                .as("и сообщается инцидентом, называющим поле: без него оператор видит запись,"
                        + " у которой поля просто нет, и никакого следа причины")
                .anySatisfy(incident -> {
                    assertThat(incident.classifier())
                            .isEqualTo(IncidentClassifier.USER_NOT_MAPPED);
                    assertThat(incident.detail().toString())
                            .as("инцидент называет каноническое поле, а не только код причины")
                            .contains("assignee");
                });
    }

    @Test
    @DisplayName("TSP-8.3: a related task in another team project defers the pair, then errors it")
    void aRelatedTaskOutsideTheSelectionDefersThePairAndThenErrorsIt() {
        int workItem = seedMilestoneWithThreeRevisions();
        // A work item of another team project: `relatedTasks` links travel
        // freely between projects in TFS, and this flow reads one project, so
        // the target has no counterpart and never will.
        int elsewhere = tfs.seed("KAVKIS", "Task", NOON,
                Map.of("System.Title", "Задача соседнего проекта"));
        tfs.link(workItem, "System.LinkTypes.Related", elsewhere);

        start();
        // The shipped TTL is P7D — chosen to outlive a first load — so the
        // expiry it governs cannot be observed in a test. Shortened here and
        // nowhere else: what is under test is what happens WHEN it expires,
        // not how long it is.
        ObjectNode document = ShippedFlow.productsDocument();
        ObjectNode deferredWork = (ObjectNode) document.get("deferredWork");
        deferredWork.put("ttl", "PT5S").put("sweepInterval", "PT1S");
        seedPairDictionary();
        UUID flowId = Flows.started(context, document);

        await().atMost(Duration.ofSeconds(60)).untilAsserted(() ->
                assertThat(pairsInState(flowId, PairState.DEFERRED))
                        .as("цель связи лежит за пределами выборки, поэтому пара ждёт — целиком,"
                                + " а не частью: наполовину прикреплённое поле связи читалось бы"
                                + " всякому позднему сравнению как удалённый другой стороной член")
                        .hasSize(1));

        await().atMost(Duration.ofSeconds(90)).untilAsserted(() ->
                assertThat(pairsInState(flowId, PairState.ERROR))
                        .as("а по истечении объявленного срока уходит в ошибочное состояние,"
                                + " а не в тревогу (D30): это принятое поведение и цена того,"
                                + " что связанные задачи объявлены (D-P13)")
                        .hasSize(1));
        assertThat(pairsInState(flowId, PairState.DEFERRED)).isEmpty();
        assertThat(externalIdsOf(pairsInState(flowId, PairState.ERROR)))
                .containsExactly(String.valueOf(workItem));
    }

    @Test
    @DisplayName("TSP-12.4: a receiver refusing one revision's patch parks that pair and the load goes on")
    void aRefusalPartwayThroughReplayParksThePairAndTheLoadContinues() {
        int blocked = seedMilestoneWithThreeRevisions();
        int other = tfs.seed(PROJECT, "Milestone", NOON.plusSeconds(10), Map.ofEntries(
                Map.entry("System.Title", "Коммерческий выпуск 5.2"),
                Map.entry("System.State", "New"),
                Map.entry("System.Reason", "New"),
                Map.entry("System.AreaPath", AREA),
                Map.entry("System.IterationPath", "Products\\2026\\Q4"),
                Map.entry("System.Tags", "Milestone"),
                Map.entry("KL.MilestonesDate", "2026-12-01T00:00:00Z"),
                Map.entry("KL.MilestonesType", "Commercial Release"),
                Map.entry("KL.ReleaseState", "Project Planned"),
                Map.entry("KL.Release_Completeness_State", "Not Started")));
        // The second revision of the work item above, refused every time it is
        // attempted — a value this installation will not accept, not a blip.
        sfera.refuseUpdatesSetting("status", "milestone.inProgress");

        start();
        UUID flowId = activate();

        await().atMost(Duration.ofSeconds(90)).untilAsserted(() -> {
            assertThat(pairsInState(flowId, PairState.ERROR))
                    .as("the refusal is on the merits — a 400 no retry tier mends — so the pair is"
                            + " parked where an operator can see it rather than retried forever (D114)")
                    .hasSize(1);
            assertThat(syncedPairs(flowId))
                    .as("and the load goes on: a blocked pair must not wedge the batch, or the first"
                            + " refusal on a stand looks like a hung backfill")
                    .hasSize(1);
        });

        assertThat(sfera.creationBodies())
                .as("the counterpart of the blocked pair stays created — the id was recorded the moment"
                        + " create returned, and nothing rolls that back")
                .hasSize(2);
        assertThat(externalIdsOf(pairsInState(flowId, PairState.ERROR)))
                .containsExactly(String.valueOf(blocked));
        assertThat(externalIdsOf(syncedPairs(flowId)))
                .containsExactly(String.valueOf(other));
    }

    @Test
    @DisplayName("TSP-4.2/7.3: a value outside its table goes to the declared policy, and the record is still created")
    void aValueOutsideItsTableGoesToTheDeclaredPolicy() {
        int workItem = seedMilestoneWithThreeRevisions();
        // A state the registry does not record for this type, and an iteration
        // the flow's table has never been told about: the two ways a table goes
        // stale in service.
        tfs.revise(workItem, NOON.plusSeconds(10800), Map.of(
                "System.State", "Resolved",
                "System.IterationPath", "Products\\2027\\Q1"));

        start();
        UUID flowId = activate();

        await().atMost(Duration.ofSeconds(60)).untilAsserted(() ->
                assertThat(syncedPairs(flowId)).hasSize(1));

        assertThat(sfera.patchBodies())
                .as("four revisions, and only two updates reach «Сфера»: the fourth changed exactly the"
                        + " two fields whose tables do not know its values, both went to the declared"
                        + " `incident` policy, and nothing was left to send. A default nobody declared"
                        + " must not be substituted (TSP-4.2, TSP-7.3)")
                .hasSize(2);
        assertThat(sfera.patchBodies().stream().map(patch -> patch.path("status").asText()).toList())
                .as("the unmapped state never reaches «Сфера» under any spelling")
                .containsExactly("milestone.inProgress", "milestone.done");
        assertThat(sfera.patchBodies())
                .allSatisfy(patch -> assertThat(patch.has("actualSprint")).isFalse());
        assertThat(sfera.creationBodies())
                .as("and the record is created regardless: neither field is required by «Сфера»")
                .hasSize(1);
    }

    // ----------------------------------------------------------------- setup

    /**
     * One work item of type {@code Milestone}, revised twice — {@code New →
     * Active → Closed}, the three states the registry records for this type.
     */
    private int seedMilestoneWithThreeRevisions() {
        int id = tfs.seed(PROJECT, "Milestone", NOON, Map.ofEntries(
                Map.entry("System.Title", "Технический предпросмотр 5.2"),
                Map.entry("System.Description", "<div>Веха выпуска</div>"),
                Map.entry("System.State", "New"),
                Map.entry("System.Reason", "New"),
                Map.entry("System.AreaPath", AREA),
                Map.entry("System.IterationPath", "Products\\2026\\Q3"),
                // Two tags, separated the way TFS separates them: a «Веха» whose
                // label is a single tag would never exercise the split, and a
                // whole-string translation would find no entry and drop the
                // label on every multi-tag record (row 39, D-M21).
                Map.entry("System.Tags", "Release; Milestone"),
                Map.entry("System.CreatedDate", NOON.toString()),
                Map.entry("System.CreatedBy", identity("User 956")),
                Map.entry("System.ChangedBy", identity("User 984")),
                Map.entry("System.AssignedTo", identity("User 956")),
                Map.entry("System.AuthorizedDate", NOON.toString()),
                Map.entry("System.AuthorizedAs", identity("User 984")),
                // The state-transition stamps, seeded for the same reason the
                // people are: a read-only field this record does not carry never
                // reaches the canon, and asserting it there would be asserting
                // the fixture rather than the rule (TSP-5.1).
                Map.entry("Microsoft.VSTS.Common.ActivatedDate", NOON.plusSeconds(3600).toString()),
                Map.entry("Microsoft.VSTS.Common.ActivatedBy", identity("User 984")),
                Map.entry("Microsoft.VSTS.Common.ResolvedDate", NOON.plusSeconds(5400).toString()),
                Map.entry("Microsoft.VSTS.Common.ResolvedBy", identity("User 984")),
                Map.entry("Microsoft.VSTS.Common.ClosedDate", NOON.plusSeconds(7200).toString()),
                Map.entry("Microsoft.VSTS.Common.ClosedBy", identity("User 984")),
                Map.entry("Microsoft.VSTS.Common.StateChangeDate", NOON.plusSeconds(7200).toString()),
                Map.entry("System.BoardColumn", "Готово к проверке"),
                Map.entry("System.BoardColumnDone", false),
                Map.entry("System.BoardLane", "Основная"),
                Map.entry("KL.MilestonesDate", "2026-09-30T00:00:00Z"),
                Map.entry("KL.MilestonesType", "Technical Preview"),
                Map.entry("KL.ReleaseState", "Project Planned"),
                Map.entry("KL.Release_Completeness_State", "Not Started"),
                Map.entry("KL.Release_Notes", "Первый публичный сборочный поток"),
                Map.entry("KL.JiraID", "JIRA-4711")));
        tfs.revise(id, NOON.plusSeconds(3600), Map.of("System.State", "Active"));
        tfs.revise(id, NOON.plusSeconds(7200), Map.of("System.State", "Closed"));
        return id;
    }

    /**
     * An identity as the live collection serves one: an <b>object</b>, though
     * the field catalogue calls the field a string, and the only value in it
     * that identifies anybody across systems is {@code uniqueName} — a logon of
     * the form {@code MACHINE\\User}, carrying neither a domain nor an address
     * (D-M28).
     *
     * <p>Seeded on purpose rather than left out. A user field absent from the
     * created record proves the declared policy fired only if the work item
     * <em>had</em> a person in it; without one the assertion would pass for the
     * dullest of reasons.
     */
    private static Map<String, String> identity(String displayName) {
        return Map.of(
                "displayName", displayName,
                "uniqueName", "TFSSRV\\" + displayName.replace(" ", ""),
                "id", "6a83c230-d1fa-0ce4-4636-a094e1a8a1cf");
    }

    /**
     * Заводит поток, подаёт ему отгружаемый документ и запускает его — три
     * обращения, которыми поток заводит поверхность (FAPI-2, FAPI-3, FAPI-4).
     */
    private UUID activate() {
        seedPairDictionary();
        return Flows.started(context, ShippedFlow.productsDocument());
    }

    /**
     * The three {@code enum+} fields — area path, iteration path and tags —
     * resolve through the connector pair's dictionary rather than through an
     * inline table (TSP-18), and the document ships that dictionary
     * <b>empty</b>: the right half of every correspondence is a code of a
     * «Сфера» installation nobody has chosen yet.
     *
     * <p>So the values are fixture data of this test, seeded here, exactly as
     * the inline tables' right halves are fixture data of the document (D-P12).
     * <b>Not optional politeness</b>: {@code area} is one of the four
     * attributes «Сфера» refuses a creation without, so with an unseeded
     * dictionary no record of any type is created at all — which is TSP-18.3's
     * expected behaviour and would make every readiness test of TSP-12
     * unprovable.
     */
    private void seedPairDictionary() {
        seedDictionary(FIXTURE_CORRESPONDENCES);
    }

    /**
     * The correspondences these tests work on, TFS value → «Сфера» code.
     *
     * <p>Fixture data of the test, not of the document: the shipped
     * configuration declares one inline table — the work item type, which
     * TSP-16.1 requires it to hold — and leaves every other correspondence to
     * the connector pair's dictionary, unfilled (TSP-18, D-P7). Where a value
     * has to travel for a claim to be observable, the test that makes the claim
     * puts it there.
     */
    private static final Map<String, Map<String, String>> FIXTURE_CORRESPONDENCES = Map.of(
            "area", Map.of(AREA, "SPACE-PRODUCTS"),
            "actualSprint", Map.of(
                    "Products\\2026\\Q3", "SPR-2026-Q3",
                    "Products\\2026\\Q4", "SPR-2026-Q4"),
            "label", Map.of("Release", "LBL-RELEASE", "Milestone", "LBL-MILESTONE"),
            // Keyed «тип/статус», because one and the same status string means
            // different things in different work item types and a simple key
            // would collapse two native values onto one canonical (TSP-4, D44).
            "status", Map.of(
                    "Milestone/New", "milestone.created",
                    "Milestone/Active", "milestone.inProgress",
                    "Milestone/Closed", "milestone.done"),
            // Keyed «тип/причина» for the same reason the status is: a card's
            // workflow declares its own reasons, so `New` at a `Milestone` and
            // `New` at a `Product Release` are two rows of one pair dictionary
            // (TSMR-6).
            "reason", Map.of("Milestone/New", "created"),
            "releaseState", Map.of("Project Planned", "projectPlanned"),
            "releaseCompletenessState", Map.of("Not Started", "notStarted"),
            "milestonesType", Map.of(
                    "Technical Preview", "technicalPreview",
                    "Commercial Release", "commercialRelease"));

    /**
     * Повторный запуск уже заведённого потока. Документ ему не подаётся заново
     * — он уже сохранён, и активному потоку его подать нельзя (FAPI-3.2).
     */
    private UUID activate(UUID flowId) {
        assertThat(Flows.start(context, flowId))
                .as("the pilot runs the document that is shipped, not one written for the test")
                .isInstanceOf(FlowAdminOutcome.Started.class);
        return flowId;
    }

    /**
     * Every listing «Сфера» was asked for — a {@code GET} of the entity
     * collection carrying a query, which is how this connector enumerates.
     *
     * <p>Creation ({@code POST}), a read by number ({@code /entities/{n}}) and
     * the two catalogue calls activation makes are deliberately not in it: the
     * claim is about looking for a counterpart, not about touching the system.
     */
    private List<String> sferaListingsIssued() {
        return sferaServer.getAllServeEvents().stream()
                .filter(event -> event.getRequest().getMethod().isOneOf(RequestMethod.GET))
                .map(event -> event.getRequest().getUrl())
                .filter(url -> url.startsWith("/api/v1/entities?"))
                .toList();
    }

    private static Map<String, String> values(ObjectNode body) {
        return body.properties().stream()
                .collect(java.util.stream.Collectors.toMap(Map.Entry::getKey,
                        entry -> entry.getValue().asText()));
    }

    private Map<String, JsonNode> snapshotOf(EntityPair pair) {
        EntityPairSnapshot snapshot =
                new EntityPairSnapshotRepository(context.getBean(DSLContext.class))
                        .findById(pair.id())
                        .orElseThrow();
        return snapshot.fields();
    }

}
