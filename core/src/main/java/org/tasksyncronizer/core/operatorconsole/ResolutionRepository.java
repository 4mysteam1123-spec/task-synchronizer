package org.tasksyncronizer.core.operatorconsole;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jooq.DSLContext;
import org.jooq.JSONB;
import org.jooq.Record;
import org.jooq.impl.DSL;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import static org.tasksyncronizer.core.jooq.tables.Resolution.RESOLUTION;

/**
 * Reads and writes {@code resolution} — the one path an operator's decision
 * takes into the platform (D57, D71, OPS-8).
 *
 * <p>Two callers with opposite obligations, which is why every method takes the
 * caller's {@link DSLContext} rather than holding one. {@link #accept} is
 * called from the HTTP surface, on a pooled connection, holding <em>no</em>
 * flow lock — it writes no {@code entity_pair} row, and taking the lock would
 * queue an operator's decision behind the very cycle that is failing.
 * {@link #pending} and {@link #markApplied} are called from a tick, on the
 * connection that holds the lock, because what they lead to is a pair moving
 * (D34).
 */
public final class ResolutionRepository {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * Records a decision and returns its id. Writes nothing else: the incident
     * stays open until a pair actually goes through (OPS-9), and the pair stays
     * where it is until a tick applies this.
     */
    public UUID accept(DSLContext dsl, Resolution resolution, Instant at) {
        Objects.requireNonNull(dsl, "dsl");
        Objects.requireNonNull(resolution, "resolution");
        Objects.requireNonNull(at, "at");

        UUID id = UUID.randomUUID();
        dsl.insertInto(RESOLUTION)
                .set(RESOLUTION.ID, id)
                .set(RESOLUTION.INCIDENT_ID, resolution.incidentId())
                .set(RESOLUTION.PAIR_ID, resolution.pairId())
                .set(RESOLUTION.FLOW_ID, resolution.flowId())
                .set(RESOLUTION.ACTION, resolution.action().name())
                .set(RESOLUTION.DETAIL, JSONB.valueOf(write(resolution.detail())))
                .set(RESOLUTION.ACTOR, resolution.actor())
                .set(RESOLUTION.CREATED_AT, atUtc(at))
                .execute();
        return id;
    }

    /**
     * This flow's accepted decisions that no tick has applied yet, oldest
     * first — the order they were taken in, which is the order an operator
     * expects them to take effect in.
     *
     * <p><b>The bound reaches the query, not the loop.</b> Decisions arrive over
     * HTTP, take no flow lock and are accepted while the flow is stopped — which
     * is exactly when an operator makes most of them — so a backlog is the
     * ordinary case rather than the pathological one, and the first tick after a
     * start would hydrate the whole of it into {@code Resolution} objects under
     * the advisory lock before discarding all but a tick's worth. The same
     * lesson {@link SyncIncidentRepository#openRaisedUnderAnotherVersion} paid
     * for.
     *
     * @param limit how many a tick can act on; a caller that gets back as many
     *              as it asked for has to assume there are more and come back
     *              next tick
     */
    public List<Resolution> pending(DSLContext dsl, UUID flowId, int limit) {
        Objects.requireNonNull(dsl, "dsl");
        if (limit <= 0) {
            return List.of();
        }
        return dsl.select(RESOLUTION.fields())
                .from(RESOLUTION)
                .where(RESOLUTION.FLOW_ID.eq(flowId))
                .and(RESOLUTION.APPLIED_AT.isNull())
                .orderBy(RESOLUTION.CREATED_AT.asc(), RESOLUTION.ID.asc())
                .limit(limit)
                .fetch(ResolutionRepository::toResolution);
    }

    /** Every decision ever taken about one incident, oldest first. */
    public List<Resolution> forIncident(DSLContext dsl, UUID incidentId) {
        Objects.requireNonNull(dsl, "dsl");
        return dsl.select(RESOLUTION.fields())
                .from(RESOLUTION)
                .where(RESOLUTION.INCIDENT_ID.eq(incidentId))
                .orderBy(RESOLUTION.CREATED_AT.asc(), RESOLUTION.ID.asc())
                .fetch(ResolutionRepository::toResolution);
    }

    /** One decision, by its id. */
    public Optional<Resolution> find(DSLContext dsl, UUID resolutionId) {
        Objects.requireNonNull(dsl, "dsl");
        return dsl.select(RESOLUTION.fields())
                .from(RESOLUTION)
                .where(RESOLUTION.ID.eq(resolutionId))
                .fetchOptional(ResolutionRepository::toResolution);
    }

    /** Every decision ever taken about one pair, oldest first — what its card shows (DEC-7). */
    public List<Resolution> forPair(DSLContext dsl, UUID pairId) {
        Objects.requireNonNull(dsl, "dsl");
        return dsl.select(RESOLUTION.fields())
                .from(RESOLUTION)
                .where(RESOLUTION.PAIR_ID.eq(pairId))
                .orderBy(RESOLUTION.CREATED_AT.asc(), RESOLUTION.ID.asc())
                .fetch(ResolutionRepository::toResolution);
    }

    /**
     * The newest decision on each open incident of a flow — what the console
     * shows beside the incident's row, with its outcome (DEC-7, OPS-8.6). One
     * read for the whole list rather than one per row.
     */
    public List<Resolution> lastOnOpenIncidents(DSLContext dsl, UUID flowId) {
        Objects.requireNonNull(dsl, "dsl");
        return dsl.resultQuery("""
                        select distinct on (r.incident_id) r.*
                          from resolution r
                          join sync_incident i on i.id = r.incident_id
                         where r.flow_id = ? and i.open
                         order by r.incident_id, r.created_at desc, r.id desc""", flowId)
                .fetch()
                .into(RESOLUTION)
                .map(ResolutionRepository::toResolution);
    }

    /**
     * The decisions about this pair a tick has taken and nobody has settled yet
     * — what the executor that meets the pair carries out (DEC-1, DEC-7).
     *
     * <p>Taken, and not merely accepted: the tick that takes one is what puts
     * the pair back where the applying half works on it and owes it the re-read
     * (D150), so a decision met before that would be executed over a pair that
     * was never released for it.
     */
    public List<Resolution> openOnPair(DSLContext dsl, UUID pairId) {
        Objects.requireNonNull(dsl, "dsl");
        return dsl.select(RESOLUTION.fields())
                .from(RESOLUTION)
                .where(RESOLUTION.PAIR_ID.eq(pairId))
                .and(RESOLUTION.OUTCOME.isNull())
                .and(RESOLUTION.APPLIED_AT.isNotNull())
                .and(RESOLUTION.ACTION.in(executorSettled()))
                .orderBy(RESOLUTION.CREATED_AT.asc(), RESOLUTION.ID.asc())
                .fetch(ResolutionRepository::toResolution);
    }

    /**
     * Records what became of a decision its executor met (DEC-7). Written once:
     * a decision already settled keeps the outcome it was given.
     *
     * @param reason the classified reason, required for {@link DecisionOutcome#STALE}
     *               and {@link DecisionOutcome#REFUSED} and absent for
     *               {@link DecisionOutcome#APPLIED} — the schema holds both
     */
    public void settle(DSLContext dsl, UUID resolutionId, DecisionOutcome outcome, String reason, Instant at) {
        Objects.requireNonNull(dsl, "dsl");
        Objects.requireNonNull(outcome, "outcome");
        dsl.update(RESOLUTION)
                .set(RESOLUTION.OUTCOME, outcome.name())
                .set(RESOLUTION.OUTCOME_REASON, outcome == DecisionOutcome.APPLIED ? null : reason)
                .set(RESOLUTION.OUTCOME_AT, atUtc(at))
                .set(RESOLUTION.APPLIED_AT, DSL.coalesce(RESOLUTION.APPLIED_AT, DSL.val(atUtc(at))))
                .where(RESOLUTION.ID.eq(resolutionId))
                .and(RESOLUTION.OUTCOME.isNull())
                .execute();
    }

    private static List<String> executorSettled() {
        List<String> names = new java.util.ArrayList<>();
        for (ResolutionAction action : ResolutionAction.values()) {
            if (action.settledByItsExecutor()) {
                names.add(action.name());
            }
        }
        return names;
    }

    /**
     * Records that a tick consumed this decision.
     *
     * <p>The one write to an existing row, and it touches nothing the operator
     * wrote: append-only is a property of the <em>intention</em>, and this
     * column is the platform's own note that it took the intention off the
     * queue. Marked whatever the outcome was — a decision applied and still
     * failing leaves its incident open and its count moving (OPS-9), which is
     * the honest report; re-applying it every tick would instead retry for ever
     * on the operator's behalf without them having asked twice.
     *
     * <p>A form with nothing to go stale is {@link DecisionOutcome#APPLIED} in
     * the same statement; a form its executor settles is only taken here, and
     * its outcome waits for the delivery that meets it (DEC-7). Which is which
     * is read off the row, so a caller cannot get it wrong.
     */
    public void markApplied(DSLContext dsl, UUID resolutionId, Instant at) {
        Objects.requireNonNull(dsl, "dsl");
        OffsetDateTime when = atUtc(at);
        var settledOnTaking = RESOLUTION.ACTION.notIn(executorSettled());
        dsl.update(RESOLUTION)
                .set(RESOLUTION.APPLIED_AT, when)
                .set(RESOLUTION.OUTCOME, DSL.when(settledOnTaking, DSL.inline(DecisionOutcome.APPLIED.name()))
                        .otherwise(RESOLUTION.OUTCOME))
                .set(RESOLUTION.OUTCOME_AT, DSL.when(settledOnTaking, DSL.val(when))
                        .otherwise(RESOLUTION.OUTCOME_AT))
                .where(RESOLUTION.ID.eq(resolutionId))
                .and(RESOLUTION.APPLIED_AT.isNull())
                .execute();
    }

    private static OffsetDateTime atUtc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }

    private static String write(Map<String, String> detail) {
        try {
            return MAPPER.writeValueAsString(detail);
        } catch (JsonProcessingException e) {
            throw new UncheckedIOException("Failed to write a resolution detail " + detail, e);
        }
    }

    private static Resolution toResolution(Record row) {
        OffsetDateTime appliedAt = row.get(RESOLUTION.APPLIED_AT);
        String outcome = row.get(RESOLUTION.OUTCOME);
        return new Resolution(
                row.get(RESOLUTION.ID),
                row.get(RESOLUTION.INCIDENT_ID),
                row.get(RESOLUTION.PAIR_ID),
                row.get(RESOLUTION.FLOW_ID),
                ResolutionAction.valueOf(row.get(RESOLUTION.ACTION)),
                read(row.get(RESOLUTION.DETAIL).data()),
                row.get(RESOLUTION.ACTOR),
                row.get(RESOLUTION.CREATED_AT).toInstant(),
                appliedAt == null ? null : appliedAt.toInstant(),
                outcome == null ? null : DecisionOutcome.valueOf(outcome),
                row.get(RESOLUTION.OUTCOME_REASON));
    }

    private static Map<String, String> read(String json) {
        try {
            Map<String, String> detail = new LinkedHashMap<>();
            MAPPER.readTree(json).properties()
                    .forEach(entry -> detail.put(entry.getKey(), entry.getValue().asText()));
            return detail;
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to read a resolution detail: " + json, e);
        }
    }
}
