package org.tasksyncronizer.core.coverage;

import java.time.Duration;
import java.util.Objects;

/**
 * How long an enumeration and its result live (COV-13, COV-14).
 *
 * <p>Two periods because they answer two questions, and folding them into one
 * would make the shorter of the two decide both. The first is a <b>safety
 * valve</b>: a refused save is a new way to jam a flow — the tab was closed, the
 * enumeration stayed, the document is savable by nobody — so it is released on
 * its own after a while. The second is <b>how long an answer is worth
 * keeping</b>, which has nothing to do with jamming anything: a finished result
 * locks no document, and it is released only because an answer about data read
 * a month ago is not an answer anyone should act on.
 *
 * <p>Deployment parameters, like the page budget and for the same reason: their
 * question belongs to whoever runs these nodes (COV-16).
 *
 * @param abandonedEnumeration counted from the <b>last requested page</b> and
 *                             never from the start — an enumeration somebody is
 *                             paging is alive by definition, and a large
 *                             selection must not die in the middle of the work
 * @param finishedResult       counted from the moment the enumeration reached
 *                             its end
 */
public record CoverageRetention(Duration abandonedEnumeration, Duration finishedResult) {

    public CoverageRetention {
        Objects.requireNonNull(abandonedEnumeration, "abandonedEnumeration");
        Objects.requireNonNull(finishedResult, "finishedResult");
        if (abandonedEnumeration.isZero() || abandonedEnumeration.isNegative()) {
            throw new IllegalArgumentException(
                    "an enumeration released the instant it begins can never be paged");
        }
        if (finishedResult.isZero() || finishedResult.isNegative()) {
            throw new IllegalArgumentException("a result released the instant it exists is not a result");
        }
    }
}
