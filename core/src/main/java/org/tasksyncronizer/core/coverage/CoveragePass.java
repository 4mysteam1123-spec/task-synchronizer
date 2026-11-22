package org.tasksyncronizer.core.coverage;

import org.tasksyncronizer.core.connector.PageCursor;

import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * One enumeration of one unit: where it has got to, what it has counted, and
 * whether it is still going (COV-2, COV-4, COV-13).
 *
 * <p><b>Running and finished are not degrees of the same thing.</b> A running
 * enumeration holds the flow's document still — a save is refused while one is
 * in progress (D146, FAPI-3.5) — because what values will be met is decided by
 * the document, and an edit between two pages makes the third incomparable with
 * the fourth without a single refusal. A finished one holds nothing: it is a
 * result an operator keeps to come back to, and a result that locked the
 * document would leave throwing the report away as the only way to edit it
 * again (COV-13.3).
 *
 * @param configVersion the version of the document coverage was computed
 *                      against, carried because a report read a day later
 *                      otherwise reads as a statement about the data now
 *                      (COV-14)
 * @param recordsUnmappable how many records the flow's own mapping could not be
 *                      computed for at all — an expression that threw on that
 *                      record rather than on every record. Counted apart from
 *                      {@code recordsSkipped}, which is a decision the document
 *                      made on purpose, and counted at all because such a record
 *                      contributed nothing: silently dropped, it would let a
 *                      completed enumeration say "nothing is uncovered" about
 *                      records nothing could even read (COV-4)
 */
public record CoveragePass(
        UUID id,
        CoverageUnit unit,
        String scopeDescriptor,
        long configVersion,
        Optional<PageCursor> nextCursor,
        boolean enumerationComplete,
        long recordsEnumerated,
        long recordsSkipped,
        long recordsUnmappable,
        Instant startedAt,
        Instant lastPageAt,
        Optional<Instant> completedAt) {

    public CoveragePass {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(unit, "unit");
        Objects.requireNonNull(scopeDescriptor, "scopeDescriptor");
        Objects.requireNonNull(nextCursor, "nextCursor");
        Objects.requireNonNull(startedAt, "startedAt");
        Objects.requireNonNull(lastPageAt, "lastPageAt");
        Objects.requireNonNull(completedAt, "completedAt");
    }

    /** Whether this enumeration is still going — and so whether it holds the document. */
    public boolean running() {
        return completedAt.isEmpty();
    }

    /**
     * Whether the scope this was enumerated under is the one the flow declares
     * now (COV-15.2).
     *
     * <p>Compared as a canonical fingerprint and never parsed: a scope is
     * written in the external system's own query language and only its
     * connector can read it (D98).
     */
    public boolean wasEnumeratedUnder(String fingerprint) {
        return scopeDescriptor.equals(fingerprint);
    }
}
