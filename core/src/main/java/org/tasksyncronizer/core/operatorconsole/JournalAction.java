package org.tasksyncronizer.core.operatorconsole;

/**
 * What one entry of the operator journal records (OPS-12).
 *
 * <p>A closed set, matched by the column's own constraint: an entry no action
 * accounts for reads on the timeline as something nobody did.
 */
public enum JournalAction {

    FLOW_CREATED,
    FLOW_STARTED,

    /** An operator stopped the flow. */
    FLOW_STOPPED,

    /**
     * The platform stopped the flow, and the entry says why (OPS-11, OPS-12.1).
     *
     * <p>A separate action rather than {@link #FLOW_STOPPED} with a reason
     * attached, because this is the distinction the journal exists for:
     * {@code flow.state} carries the desired state — the operator's intention —
     * so after a platform stop "I stopped it" and "it stopped itself" are
     * indistinguishable, and an operator who cannot tell will press start and be
     * stopped again with no explanation.
     */
    FLOW_STOPPED_BY_PLATFORM,

    // No FLOW_DELETED. A journal entry references its flow and goes with it
    // under ON DELETE CASCADE, so the entry would be removed by the very
    // operation it describes — a code with no possible reader rather than one
    // with no raiser yet.

    CONFIGURATION_REPLACED,

    /** An operator accepted a decision about an incident (OPS-8). */
    DECISION_ACCEPTED,

    /**
     * A tick wound this flow's watermark back to the bound an operator named
     * (APL-7), and the entry carries their reason.
     *
     * <p>Separate from {@link #DECISION_ACCEPTED}, which says a decision was
     * taken. This says the cursor actually moved — and those are the two things
     * an operator most needs to tell apart about the one action in the platform
     * that makes it re-read a window it has already been through. A cursor that
     * moved backwards with no entry saying so is indistinguishable from a lost
     * cursor, which is the reason there was no lever at all until now.
     */
    WATERMARK_REWOUND,

    /**
     * An operator gave the flow a display name, changed it, or took it away
     * (FAPI-18, OPS-12.4), and the entry names both the old one and the new.
     *
     * <p>The one action after which the journal's own earlier entries — and
     * every past conversation — refer to a name that no longer exists. Nothing
     * else can tie two names of one flow together afterwards, which is what
     * makes this entry cheap: the damage is bounded by the flow being named
     * alongside its identifier everywhere (UI-22), so the entry only has to
     * link two names of one identifier.
     */
    FLOW_RENAMED
}
