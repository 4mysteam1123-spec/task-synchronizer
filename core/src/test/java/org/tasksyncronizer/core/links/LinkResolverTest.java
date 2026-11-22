package org.tasksyncronizer.core.links;

import org.jooq.DSLContext;
import org.jooq.ExecuteContext;
import org.jooq.ExecuteListener;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.jooq.impl.DefaultConfiguration;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.AbstractFlowConfigPostgresTest;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.orchestration.FlowRepository;
import org.tasksyncronizer.core.pair.EntityPair;
import org.tasksyncronizer.core.pair.EntityPairIdentity;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.PairState;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * Task 2: turning the ids a link names into the ids its counterpart names,
 * knowing only the side they were read from (LINK-2).
 *
 * <p>The selection left this lookup with `untyped-link-targets`: a link field
 * no longer declares what type its targets are, because a parent may be a record
 * of any of several. What replaces it is an assumption — a synchronized system
 * numbers its records uniquely — which the platform states, does not enforce,
 * and reports rather than uses when it turns out to be wrong (D-U3).
 */
class LinkResolverTest extends AbstractFlowConfigPostgresTest {

    private static final Instant NOW = Instant.parse("2026-08-24T10:00:00Z");
    private static final String TASK = "task";

    private final EntityPairRepository pairs = new EntityPairRepository();
    private final LinkResolver resolver = new LinkResolver(pairs);

    @Test
    void aTargetOfAnotherSelectionResolvesLikeOneOfItsOwn() {
        UUID flowId = newFlow();
        // The parent is an epic; the child is a task. Under the old contract the
        // task's `parent` field had to name one selection, so this link was
        // unresolvable unless the analyst split the field per possible type.
        pair(flowId, "epic", "own-parent", "EXT-PARENT");
        EntityPair child = pair(flowId, TASK, "own-child", "EXT-CHILD");

        LinkResolution resolution = resolver.resolve(dsl(), links(child, "parent", "EXT-PARENT"));

        assertThat(resolution.complete()).isTrue();
        assertThat(resolution.resolved())
                .as("what the target system knows the parent by, whatever type it is")
                .containsExactly(Map.entry("parent", List.of("own-parent")));
    }

    @Test
    void aTargetWithNoPairAtAllIsSomethingToWaitFor() {
        UUID flowId = newFlow();
        EntityPair child = pair(flowId, TASK, "own-child", "EXT-CHILD");

        LinkResolution resolution = resolver.resolve(dsl(), links(child, "parent", "EXT-404"));

        assertThat(resolution.waitable()).isTrue();
        assertThat(resolution.missing())
                .singleElement()
                .satisfies(dependency -> assertThat(dependency.externalId()).isEqualTo("EXT-404"));
        assertThat(resolution.faults()).isEmpty();
    }

    @Test
    void aPairThatNamesNoCounterpartYetIsStillUnresolved() {
        UUID flowId = newFlow();
        // A creation reserved but not confirmed: the pair exists and names only
        // the record it was created for (LINK-2.2).
        pairs.createPending(dsl(), new EntityPairIdentity(flowId, TASK, null, "EXT-PARENT"), NOW);
        EntityPair child = pair(flowId, TASK, "own-child", "EXT-CHILD");

        LinkResolution resolution = resolver.resolve(dsl(), links(child, "parent", "EXT-PARENT"));

        assertThat(resolution.missing())
                .as("a pair naming no counterpart points at just as little as no pair at all —"
                        + " the creation was interrupted or is still running")
                .singleElement()
                .satisfies(dependency -> assertThat(dependency.externalId()).isEqualTo("EXT-PARENT"));
        assertThat(resolution.resolved().get("parent")).isEmpty();
    }

    @Test
    void aTargetWhoseCreationIsSuppressedIsSingledOutAmongTheWaits() {
        UUID flowId = newFlow();
        EntityPair skipped = pairs.createPending(
                dsl(), new EntityPairIdentity(flowId, TASK, null, "EXT-PARENT"), NOW);
        pairs.updateState(dsl(), skipped.id(), PairState.PENDING, PairState.SKIPPED, null, 1L, NOW);
        EntityPair child = pair(flowId, TASK, "own-child", "EXT-CHILD");

        LinkResolution resolution = resolver.resolve(dsl(), links(child, "parent", "EXT-PARENT"));

        assertThat(resolution.suppressed())
                .as("a wait only a configuration edit ends (D69) — reported now rather than as a"
                        + " TTL alert hours later")
                .singleElement()
                .satisfies(dependency -> assertThat(dependency.externalId()).isEqualTo("EXT-PARENT"));
    }

    @Test
    void anIdentifierTwoPairsShareIsReportedInsteadOfChosenBetween() {
        UUID flowId = newFlow();
        pair(flowId, TASK, "own-task", "EXT-PARENT");
        pair(flowId, "epic", "own-epic", "EXT-PARENT");
        EntityPair child = pair(flowId, TASK, "own-child", "EXT-CHILD");

        LinkResolution resolution = resolver.resolve(dsl(), links(child, "parent", "EXT-PARENT"));

        assertThat(resolution.faults())
                .as("the uniqueness assumption is wrong for this system, and writing one of the two"
                        + " would point the link at an arbitrary record and hide that for good")
                .singleElement()
                .satisfies(fault -> {
                    assertThat(fault.canonField()).isEqualTo("parent");
                    assertThat(fault.externalId())
                            .as("carried apart from the text, so the report can fill the"
                                    + " `identifier` its classifier declares")
                            .isEqualTo("EXT-PARENT");
                    assertThat(fault.detail())
                            .as("and the text names the class of fault and no instance of it: a"
                                    + " detail is hashed into the fingerprint the threshold groups"
                                    + " by, so a per-pair list of selections gives every pair a"
                                    + " cause of its own (OPS-4). The selections are in the log")
                            .doesNotContain("EXT-PARENT").doesNotContain("epic");
                });
        assertThat(resolution.waitable())
                .as("there is nothing to wait for: both counterparts already exist (LINK-3.4)")
                .isFalse();
        assertThat(resolution.missing()).isEmpty();
    }

    @Test
    void anAmbiguousTargetNeverEscapesAsAnException() {
        UUID flowId = newFlow();
        pair(flowId, TASK, "own-task", "EXT-PARENT");
        pair(flowId, "epic", "own-epic", "EXT-PARENT");
        EntityPair child = pair(flowId, TASK, "own-child", "EXT-CHILD");

        assertThatCode(() -> resolver.resolve(dsl(), links(child, "parent", "EXT-PARENT")))
                .as("the attachment phase offers its rows ordered by pair id, so a throw is a"
                        + " poison pill: the same row comes first on every batch for ever")
                .doesNotThrowAnyException();
    }

    @Test
    void anEntityWithSeveralLinkFieldsIsResolvedInOneStatement() {
        UUID flowId = newFlow();
        pair(flowId, "epic", "own-epic", "EXT-PARENT");
        pair(flowId, "release", "own-release", "EXT-REL");
        pair(flowId, TASK, "own-sibling", "EXT-SIB");
        EntityPair child = pair(flowId, TASK, "own-child", "EXT-CHILD");
        PendingLinks pending = new PendingLinks(child.id(), flowId, TASK, SideLabel.B, Map.of(
                "parent", List.of("EXT-PARENT"),
                "release", List.of("EXT-REL"),
                "related", List.of("EXT-SIB", "EXT-404")));

        List<String> statements = statementsOf(dsl -> resolver.resolve(dsl, pending));

        assertThat(statements)
                .as("one per entity, not one per link field and not one per target: this runs for"
                        + " every attachable row while the flow's advisory lock is held (D34)")
                .hasSize(1);
    }

    /** A pair naming a record on each side — a counterpart a link can point at. */
    private EntityPair pair(UUID flowId, String selection, String ownId, String externalId) {
        return pairs.createPending(
                dsl(), new EntityPairIdentity(flowId, selection, ownId, externalId), NOW);
    }

    /** One entity's outstanding links, read from side B. */
    private static PendingLinks links(EntityPair carrier, String canonField, String... targets) {
        return new PendingLinks(
                carrier.id(),
                carrier.identity().flowId(),
                carrier.identity().selection(),
                SideLabel.B,
                Map.of(canonField, List.of(targets)));
    }

    /** Every statement a piece of work issued, so a cost claim can be checked. */
    private static List<String> statementsOf(java.util.function.Consumer<DSLContext> work) {
        List<String> issued = new ArrayList<>();
        DefaultConfiguration config = new DefaultConfiguration();
        config.set(dataSource());
        config.set(SQLDialect.POSTGRES);
        config.set(() -> new ExecuteListener() {
            @Override
            public void executeStart(ExecuteContext ctx) {
                issued.add(ctx.sql());
            }
        });
        work.accept(DSL.using(config));
        return issued;
    }

    private static DSLContext dsl() {
        return DSL.using(dataSource(), SQLDialect.POSTGRES);
    }

    private static UUID newFlow() {
        UUID flowId = UUID.randomUUID();
        new FlowRepository(dsl()).create(flowId);
        return flowId;
    }
}
