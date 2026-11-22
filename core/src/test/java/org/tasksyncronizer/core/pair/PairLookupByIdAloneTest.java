package org.tasksyncronizer.core.pair;

import org.jooq.DSLContext;
import org.jooq.ExecuteContext;
import org.jooq.ExecuteListener;
import org.jooq.SQLDialect;
import org.jooq.conf.StatementType;
import org.jooq.impl.DSL;
import org.jooq.impl.DefaultConfiguration;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Task 1: a link target selects a pair by the flow, the side it was read from
 * and its identifier alone — no selection, because the field that names it
 * does not declare one any more (`untyped-link-targets`).
 *
 * <p>Which makes the lookup one that can find more than one row, where the
 * per-side unique index used to make that impossible. Returning all of them is
 * the point: the platform assumes a system numbers its records uniquely, and an
 * answer that quietly returned the first would use a violated assumption
 * instead of letting the caller name it (D-U3).
 */
class PairLookupByIdAloneTest extends AbstractPairPostgresTest {

    private static final Instant CREATED_AT = Instant.parse("2026-08-24T10:00:00Z");

    private final EntityPairRepository pairs = new EntityPairRepository();

    @Test
    void pairsOfDifferentSelectionsNamingOneRecordAreAllReturned() {
        UUID flowId = newFlow();
        pairs.createPending(dsl(), new EntityPairIdentity(flowId, "task", "own-1", "EXT-1"), CREATED_AT);
        pairs.createPending(dsl(), new EntityPairIdentity(flowId, "bug", "own-2", "EXT-1"), CREATED_AT);

        List<EntityPair> found = pairs.findAllBySideIds(dsl(), flowId, SideLabel.B, List.of("EXT-1"))
                .get("EXT-1");

        assertThat(found)
                .as("the uniqueness of an identifier is an assumption about the external system, not"
                        + " something the schema enforces — a lookup that answered with one of two"
                        + " rows would resolve a link to an arbitrary record and hide the violation")
                .hasSize(2)
                .extracting(pair -> pair.identity().selection())
                .containsExactlyInAnyOrder("task", "bug");
    }

    @Test
    void aTargetOfAnotherSelectionIsFoundWithoutBeingNamed() {
        UUID flowId = newFlow();
        pairs.createPending(dsl(), new EntityPairIdentity(flowId, "epic", "own-9", "PRJ-1"), CREATED_AT);

        assertThat(pairs.findAllBySideIds(dsl(), flowId, SideLabel.B, List.of("PRJ-1")))
                .as("the whole reason the selection left the lookup: a parent may be a record of"
                        + " a type the linking record's own mapping never mentions")
                .hasEntrySatisfying("PRJ-1", found -> assertThat(found)
                        .singleElement()
                        .satisfies(pair -> assertThat(pair.identity().externalIdA()).isEqualTo("own-9")));
    }

    @Test
    void anIdNoPairNamesIsSimplyAbsentFromTheAnswer() {
        UUID flowId = newFlow();
        pairs.createPending(dsl(), new EntityPairIdentity(flowId, "task", "own-1", "EXT-1"), CREATED_AT);

        assertThat(pairs.findAllBySideIds(dsl(), flowId, SideLabel.B, List.of("EXT-1", "EXT-404")))
                .as("'no pair' and 'a pair naming no counterpart' are the caller's to tell apart")
                .containsOnlyKeys("EXT-1");
    }

    @Test
    void anotherFlowsPairIsNeverReturned() {
        UUID flowId = newFlow();
        UUID otherFlow = newFlow();
        pairs.createPending(dsl(), new EntityPairIdentity(otherFlow, "task", "own-1", "EXT-1"), CREATED_AT);

        assertThat(pairs.findAllBySideIds(dsl(), flowId, SideLabel.B, List.of("EXT-1")))
                .as("dropping the selection from the key does not widen it past the flow")
                .isEmpty();
    }

    @Test
    void theSideAskedAboutIsTheSideMatched() {
        UUID flowId = newFlow();
        pairs.createPending(dsl(), new EntityPairIdentity(flowId, "task", "own-1", "EXT-1"), CREATED_AT);

        assertThat(pairs.findAllBySideIds(dsl(), flowId, SideLabel.A, List.of("EXT-1")))
                .as("the ids a link names belong to the side it was read from; the other side's"
                        + " column happens to hold different strings and must not be searched")
                .isEmpty();
    }

    @Test
    void theLookupGoesByTheIndexAddedForIt() {
        UUID flowId = newFlow();
        bulkPairs(flowId, 2000);

        String plan = planOf(dsl -> pairs.findAllBySideIds(
                dsl, flowId, SideLabel.B, List.of("EXT-7", "EXT-8", "EXT-9")));

        assertThat(plan)
                .as("the per-side unique indexes have selection in the middle, so a lookup"
                        + " without it is not a prefix of either; asserted from the plan rather"
                        + " than assumed, because a scan of every pair of a flow runs under that"
                        + " flow's advisory lock, once per entity with links (D34, D-U5)")
                .doesNotContain("Seq Scan")
                // `entity_pair_lookup_b` (V24) and no longer `entity_pair_target_b` (V12),
                // because the question changed rather than the answer. Since
                // `link-change-propagation` the lookup runs across the whole
                // deployment in one statement: "this flow does not pair the
                // target" and "nobody pairs it" lead to opposite actions — a
                // wait that will end, and one that never can (LINK-21, LINK-23)
                // — and asking twice would be a second round trip per entity on
                // exactly the path this test exists to keep cheap.
                .contains("entity_pair_lookup_b");
    }

    /**
     * Enough pairs that a sequential scan is the more expensive plan — the
     * point being to see the planner choose the index, not to see that it
     * could be forced to.
     */
    private static void bulkPairs(UUID flowId, int count) {
        dsl().execute("""
                insert into entity_pair
                    (id, flow_id, selection, external_id_a, external_id_b,
                     state, state_entered_at, canon_version)
                select gen_random_uuid(), ?, 'bulk', 'own-' || g, 'EXT-' || g, 'PENDING', now(), 0
                from generate_series(1, ?) g
                """, flowId, count);
        dsl().execute("analyze entity_pair");
    }

    /** The plan Postgres has for the statement the repository actually issues. */
    private static String planOf(Consumer<DSLContext> query) {
        List<String> issued = new ArrayList<>();
        DefaultConfiguration config = new DefaultConfiguration();
        config.set(dataSource());
        config.set(SQLDialect.POSTGRES);
        // Inlined literals, so the captured statement is one EXPLAIN can take
        // and the planner sees the values it would really be given.
        config.settings().setStatementType(StatementType.STATIC_STATEMENT);
        config.set(() -> new ExecuteListener() {
            @Override
            public void executeStart(ExecuteContext ctx) {
                issued.add(ctx.sql());
            }
        });

        query.accept(DSL.using(config));

        assertThat(issued).as("the lookup is one statement, not one per id").hasSize(1);
        return String.join("\n", dsl().fetch("explain " + issued.get(0)).getValues(0, String.class));
    }
}
