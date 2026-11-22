package org.tasksyncronizer.core.changedetection;

import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * How far steady-state polling of one side of one selection has got, for one
 * scope of one flow (D37, D41, D78).
 *
 * <p>Unlike {@code LoadProgress}, the absence of a row does not distinguish
 * "never started" from "finished": this cursor has no terminal state (CD-15).
 * No row means no cycle has yet observed a record on this side — which is the
 * same answer a cycle gets after its declared scope changed and the row was
 * forgotten (CD-2.3), and deliberately so: in both cases the honest lower bound
 * is the beginning of time.
 *
 * @param value           the greatest {@code updated_at} this side has been
 *                        observed to carry (D37) — read out of the data, never
 *                        off a clock
 * @param scopeDescriptor the canonical form of the scope this watermark was
 *                        polled under ({@code ScopeDescriptor.fingerprint()}).
 *                        A lower bound means nothing against a differently
 *                        filtered listing, and the scope is editable, so the
 *                        row has to say which one produced it
 * @param advancedAt      when this row last moved — clock-derived, and the one
 *                        thing here that is. It separates "the source has been
 *                        quiet" from "this flow has stopped polling" for an
 *                        operator reading the row; the staleness alert is
 *                        computed against {@link #value}, not this
 */
public record Watermark(
        UUID flowId,
        String selection,
        SideLabel side,
        String scope,
        String scopeDescriptor,
        Instant value,
        Instant advancedAt) {

    public Watermark {
        Objects.requireNonNull(flowId, "flowId");
        Objects.requireNonNull(selection, "selection");
        Objects.requireNonNull(side, "side");
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(scopeDescriptor, "scopeDescriptor");
        Objects.requireNonNull(value, "value");
        Objects.requireNonNull(advancedAt, "advancedAt");
    }

    /**
     * Whether this row was polled under {@code descriptor}'s scope.
     *
     * <p>Named rather than left as a comparison at the call site, because what
     * makes it correct is that both sides are canonical forms: a document whose
     * keys were reordered in storage is the same scope, and a raw-text
     * comparison would re-read the side from the beginning on every cycle
     * without anything raising.
     */
    public boolean wasPolledUnder(String scopeDescriptorFingerprint) {
        return scopeDescriptor.equals(scopeDescriptorFingerprint);
    }
}
