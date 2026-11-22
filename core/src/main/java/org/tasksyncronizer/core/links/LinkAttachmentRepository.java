package org.tasksyncronizer.core.links;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jooq.DSLContext;
import org.jooq.JSONB;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.pair.EntityPairIdentity;
import org.tasksyncronizer.core.pair.PairState;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import static org.tasksyncronizer.core.jooq.tables.EntityPair.ENTITY_PAIR;
import static org.tasksyncronizer.core.jooq.tables.LinkAttachment.LINK_ATTACHMENT;

/**
 * The links a created entity is still missing (D29), until the phase that
 * attaches them gets to it (D31).
 *
 * <p>Written in the same unit of work as the creation it belongs to, over the
 * caller's {@link DSLContext} — the connection holding the flow's advisory lock
 * (D34).
 */
public final class LinkAttachmentRepository {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * The state a pair is in once its creation completed and before its links
     * are attached — taken from the enum rather than spelled out, so an
     * evolution of the D12 state machine finds this predicate by the same grep
     * that finds every other one.
     */
    private static final String ATTACHABLE_STATE = PairState.SYNCED.name();

    /**
     * Remembers what {@code pending}'s pair is owed, leaving an open row of the
     * same origin alone.
     *
     * <p>The load's way in. Does nothing when a row is already there: the only
     * way that happens is a batch re-reading a page it had committed, and
     * re-recording would either fail the batch or overwrite what the attachment
     * pass is working from.
     */
    public void record(DSLContext dsl, PendingLinks pending, LinkOrigin origin) {
        Objects.requireNonNull(dsl, "dsl");
        insert(dsl, pending, origin).onConflictDoNothing().execute();
    }

    /**
     * Replaces what {@code pending}'s pair is owed under this origin with the
     * set the source names now (LINK-26.1).
     *
     * <p>The applying half's way in, and the opposite decision from {@link
     * #record} for the opposite reason: a poll tick's row is the newest reading
     * of the record, and an older one left standing would have a later pass
     * write a target the source has since dropped — or go on waiting for one it
     * no longer names, to the TTL and to {@code ERROR}.
     */
    public void replace(DSLContext dsl, PendingLinks pending, LinkOrigin origin) {
        Objects.requireNonNull(dsl, "dsl");
        insert(dsl, pending, origin)
                // Inferred from the columns and the partial predicate, never by
                // constraint name: the uniqueness of an open row per origin is
                // a partial index, and Postgres knows no constraint of that
                // name to name.
                .onConflict(LINK_ATTACHMENT.PAIR_ID, LINK_ATTACHMENT.ORIGIN)
                .where(LINK_ATTACHMENT.ATTACHED_AT.isNull())
                .doUpdate()
                .set(LINK_ATTACHMENT.LINKS, toJsonb(pending.links()))
                .set(LINK_ATTACHMENT.SOURCE_SIDE, pending.sourceSide().name())
                .execute();
    }

    private static org.jooq.InsertOnDuplicateStep<org.tasksyncronizer.core.jooq.tables.records.LinkAttachmentRecord>
            insert(DSLContext dsl, PendingLinks pending, LinkOrigin origin) {

        return dsl.insertInto(LINK_ATTACHMENT)
                .set(LINK_ATTACHMENT.ID, UUID.randomUUID())
                .set(LINK_ATTACHMENT.PAIR_ID, pending.pairId())
                .set(LINK_ATTACHMENT.FLOW_ID, pending.flowId())
                .set(LINK_ATTACHMENT.SELECTION, pending.selection())
                .set(LINK_ATTACHMENT.SOURCE_SIDE, pending.sourceSide().name())
                .set(LINK_ATTACHMENT.ORIGIN, origin.name())
                .set(LINK_ATTACHMENT.LINKS, toJsonb(pending.links()));
    }

    /**
     * Every target this pair still owes on one side, over <b>all</b> of its open
     * rows (LINK-26).
     *
     * <p>The question a withdrawal has to ask, and it cannot be answered from
     * one row. A pair carries at most one open row per origin, and the two are
     * worked by different passes: the load's row names the targets the created
     * record was owed, and a poll tick's row names what the newest reading of
     * that record wants. A {@code pending_operation} key carries the side and
     * the identifier and no field and no origin (D-U4), so a wait recorded for
     * the load's row is indistinguishable from one recorded for the tick's —
     * and withdrawn against the tick's row alone it would be withdrawn on every
     * change to any other link field of the pair. The pair would then have no
     * open wait left, resume, be offered to the pass again and record the same
     * wait afresh, with a new {@code recorded_at}: the deferred-work TTL (D30)
     * counts from the oldest open wait, so a genuinely stuck wait would have its
     * clock reset by every unrelated link change and might never expire.
     *
     * <p>A row already attached names nothing: its targets were written, and a
     * wait on one of them has been resolved rather than withdrawn.
     */
    public Set<String> openTargetsOf(DSLContext dsl, UUID pairId, SideLabel side) {
        Objects.requireNonNull(dsl, "dsl");
        Objects.requireNonNull(side, "side");
        Set<String> targets = new LinkedHashSet<>();
        dsl.select(LINK_ATTACHMENT.LINKS)
                .from(LINK_ATTACHMENT)
                .where(LINK_ATTACHMENT.PAIR_ID.eq(pairId))
                .and(LINK_ATTACHMENT.SOURCE_SIDE.eq(side.name()))
                .and(LINK_ATTACHMENT.ATTACHED_AT.isNull())
                .fetch(LINK_ATTACHMENT.LINKS)
                .forEach(links -> fromJsonb(links).values().forEach(targets::addAll));
        return targets;
    }

    /**
     * The selection's rows that can be attached now, oldest pair first.
     *
     * <p>A pair still in {@code DEFERRED} is deliberately not among them: it is
     * waiting on a record that has not been loaded yet, and re-resolving its
     * links on every batch is the scheduled re-probing D28 forbids. It comes
     * back into this answer when its wait ends and the flow's own job returns
     * it to {@code SYNCED}.
     *
     * @param fromSides the sides whose rows are wanted — narrowed by the caller
     *                  to the directions it may carry along, <em>in the query</em>:
     *                  the answer is ordered by pair and cut to {@code limit}, so
     *                  rows held back by a closed direction and filtered out
     *                  afterwards would fill every pass's window and leave
     *                  nothing else attached
     */
    public List<AttachableLinks> attachable(
            DSLContext dsl, UUID flowId, String selection, LinkOrigin origin,
            Set<SideLabel> fromSides, int limit) {

        Objects.requireNonNull(dsl, "dsl");
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(fromSides, "fromSides");
        if (fromSides.isEmpty()) {
            return List.of();
        }
        return dsl.select(
                        LINK_ATTACHMENT.ID,
                        LINK_ATTACHMENT.PAIR_ID,
                        LINK_ATTACHMENT.SOURCE_SIDE,
                        LINK_ATTACHMENT.LINKS,
                        ENTITY_PAIR.EXTERNAL_ID_A,
                        ENTITY_PAIR.EXTERNAL_ID_B)
                .from(LINK_ATTACHMENT)
                .join(ENTITY_PAIR).on(ENTITY_PAIR.ID.eq(LINK_ATTACHMENT.PAIR_ID))
                .where(LINK_ATTACHMENT.FLOW_ID.eq(flowId))
                .and(LINK_ATTACHMENT.SELECTION.eq(selection))
                .and(LINK_ATTACHMENT.ORIGIN.eq(origin.name()))
                .and(LINK_ATTACHMENT.SOURCE_SIDE.in(fromSides.stream().map(SideLabel::name).toList()))
                .and(LINK_ATTACHMENT.ATTACHED_AT.isNull())
                .and(ENTITY_PAIR.STATE.eq(ATTACHABLE_STATE))
                .orderBy(LINK_ATTACHMENT.PAIR_ID.asc())
                .limit(limit)
                .fetch(row -> {
                    SideLabel sourceSide = SideLabel.valueOf(row.get(LINK_ATTACHMENT.SOURCE_SIDE));
                    EntityPairIdentity identity = new EntityPairIdentity(
                            flowId, selection,
                            row.get(ENTITY_PAIR.EXTERNAL_ID_A), row.get(ENTITY_PAIR.EXTERNAL_ID_B));
                    return new AttachableLinks(
                            row.get(LINK_ATTACHMENT.ID),
                            new PendingLinks(
                                    row.get(LINK_ATTACHMENT.PAIR_ID),
                                    flowId,
                                    selection,
                                    sourceSide,
                                    fromJsonb(row.get(LINK_ATTACHMENT.LINKS))),
                            identity.idOn(sourceSide.other()));
                });
    }

    /**
     * Records that the counterpart now carries what this row owed.
     *
     * <p>By row and not by pair, which the surrogate key is there for: a pair
     * may owe links from its load and from a later change at once, and closing
     * both because one was written is how a link change would be lost with the
     * row that carried it.
     */
    public void markAttached(DSLContext dsl, UUID rowId, Instant attachedAt) {
        Objects.requireNonNull(dsl, "dsl");
        dsl.update(LINK_ATTACHMENT)
                .set(LINK_ATTACHMENT.ATTACHED_AT, attachedAt.atOffset(ZoneOffset.UTC))
                .where(LINK_ATTACHMENT.ID.eq(rowId))
                .execute();
    }

    /**
     * How many of this selection's entities are still missing the links their
     * <em>load</em> owed them — including the ones whose pair is deferred,
     * which is what makes this the question "is this selection's load finished"
     * rather than "is there work for this batch".
     *
     * <p>Rows of any other origin take no part (IL-9.8). Carrying a link change
     * to an already-paired record is the work of the steady state, which has no
     * end; counted here, one such row would keep a finished backfill reported
     * unfinished for ever, and flow activation would go on scheduling batches
     * for a load that has nothing left to read.
     */
    public int outstanding(DSLContext dsl, UUID flowId, String selection) {
        Objects.requireNonNull(dsl, "dsl");
        return dsl.fetchCount(LINK_ATTACHMENT,
                LINK_ATTACHMENT.FLOW_ID.eq(flowId)
                        .and(LINK_ATTACHMENT.SELECTION.eq(selection))
                        .and(LINK_ATTACHMENT.ORIGIN.eq(LinkOrigin.LOAD.name()))
                        .and(LINK_ATTACHMENT.ATTACHED_AT.isNull()));
    }

    private static JSONB toJsonb(Map<String, List<String>> links) {
        try {
            return JSONB.valueOf(MAPPER.writeValueAsString(links));
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException("Link targets could not be serialized", e);
        }
    }

    private static Map<String, List<String>> fromJsonb(JSONB links) {
        try {
            return MAPPER.readValue(links.data(), new TypeReference<java.util.LinkedHashMap<String, List<String>>>() { });
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException("Stored link targets are not readable", e);
        }
    }
}
