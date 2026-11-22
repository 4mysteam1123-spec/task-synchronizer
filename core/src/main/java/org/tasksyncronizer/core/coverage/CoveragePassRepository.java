package org.tasksyncronizer.core.coverage;

import org.jooq.DSLContext;
import org.jooq.Record;
import org.tasksyncronizer.core.connector.PageCursor;
import org.tasksyncronizer.core.connector.ScopeDescriptor;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import static org.jooq.impl.DSL.coalesce;
import static org.tasksyncronizer.core.jooq.tables.CoverageEncounter.COVERAGE_ENCOUNTER;
import static org.tasksyncronizer.core.jooq.tables.CoveragePass.COVERAGE_PASS;

/**
 * The two things a coverage enumeration keeps: the pass, and what it has
 * accumulated (COV-5, COV-13, COV-14).
 *
 * <p>Takes the {@link DSLContext} it is handed and holds none of its own — the
 * shape every writer in this tree has. Here it is <em>not</em> because of the
 * flow's advisory lock: a coverage pass deliberately takes none (D34, COV-2.2),
 * because it mutates no {@code entity_pair} row. It is so that a caller may put
 * the pass's advance and its accumulation in one unit of work, which is what
 * keeps a counted page from being an uncounted one.
 */
public final class CoveragePassRepository {

    /** The pass of this unit, running or finished. */
    public Optional<CoveragePass> find(DSLContext dsl, CoverageUnit unit) {
        Objects.requireNonNull(dsl, "dsl");
        Objects.requireNonNull(unit, "unit");
        return dsl.selectFrom(COVERAGE_PASS)
                .where(COVERAGE_PASS.FLOW_ID.eq(unit.flowId()))
                .and(COVERAGE_PASS.SELECTION.eq(unit.selection()))
                .and(COVERAGE_PASS.SIDE.eq(unit.side().name()))
                .and(COVERAGE_PASS.SCOPE.eq(unit.scope()))
                .fetchOptional()
                .map(CoveragePassRepository::toPass);
    }

    public Optional<CoveragePass> findById(DSLContext dsl, UUID passId) {
        Objects.requireNonNull(dsl, "dsl");
        return dsl.selectFrom(COVERAGE_PASS)
                .where(COVERAGE_PASS.ID.eq(passId))
                .fetchOptional()
                .map(CoveragePassRepository::toPass);
    }

    /** Every pass of this flow, whatever state each is in. */
    public List<CoveragePass> passesOf(DSLContext dsl, UUID flowId) {
        Objects.requireNonNull(dsl, "dsl");
        return dsl.selectFrom(COVERAGE_PASS)
                .where(COVERAGE_PASS.FLOW_ID.eq(flowId))
                .orderBy(COVERAGE_PASS.SELECTION, COVERAGE_PASS.SIDE)
                .fetch(CoveragePassRepository::toPass);
    }

    /**
     * The enumerations of this flow that are still going — and so the ones that
     * refuse a save of its document (FAPI-3.5).
     *
     * <p>Running rather than merely present: a finished result locks nothing,
     * and the refusal has to name what actually holds the document or it is a
     * dead end with no way out (COV-13.3).
     */
    public List<CoveragePass> runningPassesOf(DSLContext dsl, UUID flowId) {
        Objects.requireNonNull(dsl, "dsl");
        return dsl.selectFrom(COVERAGE_PASS)
                .where(COVERAGE_PASS.FLOW_ID.eq(flowId))
                .and(COVERAGE_PASS.COMPLETED_AT.isNull())
                .orderBy(COVERAGE_PASS.SELECTION, COVERAGE_PASS.SIDE)
                .fetch(CoveragePassRepository::toPass);
    }

    /**
     * Starts an enumeration, recording the scope and the document version it is
     * counted against.
     *
     * <p>The descriptor arrives as a {@link ScopeDescriptor} rather than as its
     * fingerprint so it cannot be swapped with the scope's name beside it: one
     * is what the flow calls the scope, the other is what that name resolved
     * to, and as two strings they would be interchangeable to the compiler.
     */
    public CoveragePass begin(
            DSLContext dsl,
            CoverageUnit unit,
            ScopeDescriptor descriptor,
            long configVersion,
            Instant startedAt) {

        Objects.requireNonNull(dsl, "dsl");
        Objects.requireNonNull(unit, "unit");
        Objects.requireNonNull(descriptor, "descriptor");
        Objects.requireNonNull(startedAt, "startedAt");
        Record started = dsl.insertInto(COVERAGE_PASS)
                .set(COVERAGE_PASS.ID, UUID.randomUUID())
                .set(COVERAGE_PASS.FLOW_ID, unit.flowId())
                .set(COVERAGE_PASS.SELECTION, unit.selection())
                .set(COVERAGE_PASS.SIDE, unit.side().name())
                .set(COVERAGE_PASS.SCOPE, unit.scope())
                .set(COVERAGE_PASS.SCOPE_DESCRIPTOR, descriptor.fingerprint())
                .set(COVERAGE_PASS.CONFIG_VERSION, configVersion)
                .set(COVERAGE_PASS.STARTED_AT, at(startedAt))
                .set(COVERAGE_PASS.LAST_PAGE_AT, at(startedAt))
                .returning()
                .fetchSingle();
        return toPass(started);
    }

    /**
     * Releases a pass and everything it accumulated — what an explicit
     * cancellation does, and what a restart of the same unit does first
     * (COV-13.2, COV-14.2).
     *
     * <p>The accumulation goes by cascade rather than by a second statement: a
     * pass row deleted while its rows stayed would leave an accumulation
     * nothing could ever name or release.
     */
    public void forget(DSLContext dsl, UUID passId) {
        Objects.requireNonNull(dsl, "dsl");
        dsl.deleteFrom(COVERAGE_PASS).where(COVERAGE_PASS.ID.eq(passId)).execute();
    }

    /**
     * Records where the enumeration got to, what it has counted, and whether it
     * got to the end.
     *
     * <p><b>Completion is the caller's answer and is never derived from an
     * empty cursor here.</b> Empty is also where an enumeration starts, and —
     * the case this capability was designed around — a page that came back
     * empty because the external system refused is not the end of anything
     * (COV-12.2, CONN-21).
     *
     * @param at when this page was requested; the TTL of an abandoned pass is
     *           counted from it rather than from the start, because a pass
     *           somebody is paging is alive by definition (COV-13)
     */
    public CoveragePass advance(
            DSLContext dsl,
            UUID passId,
            Optional<PageCursor> nextCursor,
            boolean enumerationComplete,
            long recordsEnumerated,
            long recordsSkipped,
            long recordsUnmappable,
            Instant at) {

        Objects.requireNonNull(dsl, "dsl");
        Objects.requireNonNull(nextCursor, "nextCursor");
        Objects.requireNonNull(at, "at");
        return dsl.update(COVERAGE_PASS)
                .set(COVERAGE_PASS.NEXT_CURSOR, nextCursor.map(PageCursor::value).orElse(null))
                .set(COVERAGE_PASS.ENUMERATION_COMPLETE, enumerationComplete)
                .set(COVERAGE_PASS.RECORDS_ENUMERATED, recordsEnumerated)
                .set(COVERAGE_PASS.RECORDS_SKIPPED, recordsSkipped)
                .set(COVERAGE_PASS.RECORDS_UNMAPPABLE, recordsUnmappable)
                .set(COVERAGE_PASS.LAST_PAGE_AT, at(at))
                .set(COVERAGE_PASS.COMPLETED_AT, enumerationComplete ? at(at) : null)
                .where(COVERAGE_PASS.ID.eq(passId))
                .returning()
                .fetchOptional()
                .map(CoveragePassRepository::toPass)
                .orElseThrow(() -> new IllegalStateException(
                        "coverage_pass " + passId + " disappeared between reading it and advancing it"));
    }

    /**
     * Folds one page's worth of accumulation into the pass.
     *
     * <p>Counters add and the example is kept: the <b>first</b> record a value
     * was met on stays the one the report offers, because an example that
     * changed on every page would send an operator to a different record each
     * time they reloaded the answer (COV-8).
     */
    public void accumulate(DSLContext dsl, UUID passId, Collection<CoverageRow> rows) {
        Objects.requireNonNull(dsl, "dsl");
        if (rows.isEmpty()) {
            return;
        }
        for (CoverageRow row : rows) {
            dsl.insertInto(COVERAGE_ENCOUNTER)
                    .set(COVERAGE_ENCOUNTER.PASS_ID, passId)
                    .set(COVERAGE_ENCOUNTER.FORM, row.form().name())
                    .set(COVERAGE_ENCOUNTER.SIDE, row.side().name())
                    .set(COVERAGE_ENCOUNTER.CANON_FIELD, row.canonField())
                    .set(COVERAGE_ENCOUNTER.REVERSED, row.reversed())
                    .set(COVERAGE_ENCOUNTER.DETAIL, row.detail())
                    .set(COVERAGE_ENCOUNTER.NATIVE_VALUE, row.nativeValue())
                    .set(COVERAGE_ENCOUNTER.POINTER, row.pointer())
                    .set(COVERAGE_ENCOUNTER.RECORDS, row.records())
                    .set(COVERAGE_ENCOUNTER.EXAMPLE_EXTERNAL_ID, row.exampleExternalId())
                    .onConflict(COVERAGE_ENCOUNTER.PASS_ID, COVERAGE_ENCOUNTER.FORM,
                            COVERAGE_ENCOUNTER.SIDE, COVERAGE_ENCOUNTER.CANON_FIELD,
                            COVERAGE_ENCOUNTER.REVERSED, COVERAGE_ENCOUNTER.DETAIL,
                            COVERAGE_ENCOUNTER.NATIVE_VALUE, COVERAGE_ENCOUNTER.POINTER)
                    .doUpdate()
                    .set(COVERAGE_ENCOUNTER.RECORDS,
                            COVERAGE_ENCOUNTER.RECORDS.plus(row.records()))
                    .set(COVERAGE_ENCOUNTER.EXAMPLE_EXTERNAL_ID,
                            coalesce(COVERAGE_ENCOUNTER.EXAMPLE_EXTERNAL_ID,
                                    org.jooq.impl.DSL.val(row.exampleExternalId())))
                    .execute();
        }
    }

    /**
     * What this pass has accumulated: the most-met {@code valueLimit} values,
     * and every fact about the <b>document</b> whole.
     *
     * <p><b>Only one of the two is unbounded, and it is bounded by the
     * document.</b> Absences and document sites cannot outnumber the fields,
     * sides and conditional entries the analyst wrote; met values are bounded
     * by the data, and a free-text field declared as an {@code enum} — which is
     * one of the mistakes this report exists to find — gives one row per
     * distinct value over the whole selection. Read whole, the answer that
     * names the mistake is the answer too large to render.
     *
     * <p>Which is also why the cut falls on the values alone: ordered
     * most-met-first, a single cut across every form would drop the document
     * sites first — they sit at zero by construction (COV-9) — and silently
     * take the half of the report nothing else in the platform can answer.
     */
    public List<CoverageRow> accumulated(DSLContext dsl, UUID passId, int valueLimit) {
        Objects.requireNonNull(dsl, "dsl");
        List<CoverageRow> rows = new ArrayList<>(dsl.selectFrom(COVERAGE_ENCOUNTER)
                .where(COVERAGE_ENCOUNTER.PASS_ID.eq(passId))
                .and(COVERAGE_ENCOUNTER.FORM.in(valueForms()))
                .orderBy(COVERAGE_ENCOUNTER.RECORDS.desc(), COVERAGE_ENCOUNTER.CANON_FIELD,
                        COVERAGE_ENCOUNTER.NATIVE_VALUE, COVERAGE_ENCOUNTER.POINTER)
                .limit(valueLimit)
                .fetch(CoveragePassRepository::toRow));
        rows.addAll(dsl.selectFrom(COVERAGE_ENCOUNTER)
                .where(COVERAGE_ENCOUNTER.PASS_ID.eq(passId))
                .and(COVERAGE_ENCOUNTER.FORM.notIn(valueForms()))
                .orderBy(COVERAGE_ENCOUNTER.RECORDS.desc(), COVERAGE_ENCOUNTER.CANON_FIELD,
                        COVERAGE_ENCOUNTER.NATIVE_VALUE, COVERAGE_ENCOUNTER.POINTER)
                .fetch(CoveragePassRepository::toRow));
        return rows;
    }

    /**
     * How many distinct values this pass accumulated in all — so that a report
     * showing the most-met of them can say it is showing some of them.
     *
     * <p>A count of accumulated rows and never of records: how many records a
     * selection holds is what {@code Page<T>} does not carry and what this
     * report may not claim (COV-4).
     */
    public int accumulatedValueCount(DSLContext dsl, UUID passId) {
        Objects.requireNonNull(dsl, "dsl");
        return dsl.fetchCount(COVERAGE_ENCOUNTER,
                COVERAGE_ENCOUNTER.PASS_ID.eq(passId).and(COVERAGE_ENCOUNTER.FORM.in(valueForms())));
    }

    /** The forms whose row is a value met in the data rather than a fact about the document. */
    private static List<String> valueForms() {
        return List.of(CoverageForm.ENUM_VALUE.name(), CoverageForm.USER_IDENTIFIER.name(),
                CoverageForm.LOOKUP_KEY.name());
    }

    /**
     * Releases every enumeration nobody has paged since {@code before}
     * (COV-13.1).
     *
     * <p>Running ones only. A finished result is not an abandoned pass — it is
     * what an operator came back for — and it is released by its own retention
     * instead.
     *
     * @return how many were released
     */
    public int releaseAbandoned(DSLContext dsl, Instant before) {
        Objects.requireNonNull(dsl, "dsl");
        return dsl.deleteFrom(COVERAGE_PASS)
                .where(COVERAGE_PASS.COMPLETED_AT.isNull())
                .and(COVERAGE_PASS.LAST_PAGE_AT.lessThan(at(before)))
                .execute();
    }

    /** Releases every finished result older than {@code before} (COV-14). */
    public int releaseExpiredResults(DSLContext dsl, Instant before) {
        Objects.requireNonNull(dsl, "dsl");
        return dsl.deleteFrom(COVERAGE_PASS)
                .where(COVERAGE_PASS.COMPLETED_AT.isNotNull())
                .and(COVERAGE_PASS.COMPLETED_AT.lessThan(at(before)))
                .execute();
    }

    private static CoveragePass toPass(Record row) {
        return new CoveragePass(
                row.get(COVERAGE_PASS.ID),
                new CoverageUnit(
                        row.get(COVERAGE_PASS.FLOW_ID),
                        row.get(COVERAGE_PASS.SELECTION),
                        SideLabel.valueOf(row.get(COVERAGE_PASS.SIDE)),
                        row.get(COVERAGE_PASS.SCOPE)),
                row.get(COVERAGE_PASS.SCOPE_DESCRIPTOR),
                row.get(COVERAGE_PASS.CONFIG_VERSION),
                Optional.ofNullable(row.get(COVERAGE_PASS.NEXT_CURSOR)).map(PageCursor::new),
                row.get(COVERAGE_PASS.ENUMERATION_COMPLETE),
                row.get(COVERAGE_PASS.RECORDS_ENUMERATED),
                row.get(COVERAGE_PASS.RECORDS_SKIPPED),
                row.get(COVERAGE_PASS.RECORDS_UNMAPPABLE),
                row.get(COVERAGE_PASS.STARTED_AT).toInstant(),
                row.get(COVERAGE_PASS.LAST_PAGE_AT).toInstant(),
                Optional.ofNullable(row.get(COVERAGE_PASS.COMPLETED_AT))
                        .map(OffsetDateTime::toInstant));
    }

    private static CoverageRow toRow(Record row) {
        return new CoverageRow(
                CoverageForm.valueOf(row.get(COVERAGE_ENCOUNTER.FORM)),
                SideLabel.valueOf(row.get(COVERAGE_ENCOUNTER.SIDE)),
                row.get(COVERAGE_ENCOUNTER.CANON_FIELD),
                row.get(COVERAGE_ENCOUNTER.REVERSED),
                row.get(COVERAGE_ENCOUNTER.DETAIL),
                row.get(COVERAGE_ENCOUNTER.NATIVE_VALUE),
                row.get(COVERAGE_ENCOUNTER.POINTER),
                row.get(COVERAGE_ENCOUNTER.RECORDS),
                row.get(COVERAGE_ENCOUNTER.EXAMPLE_EXTERNAL_ID));
    }

    private static OffsetDateTime at(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
