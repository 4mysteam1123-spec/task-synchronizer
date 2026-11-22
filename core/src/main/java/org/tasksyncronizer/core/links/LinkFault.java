package org.tasksyncronizer.core.links;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tasksyncronizer.core.operatorconsole.IncidentClassifier;

import java.util.List;
import java.util.Objects;

/**
 * A link field that could not be resolved at all — not "its target has not been
 * loaded yet", but "this field cannot be turned into a target id under any
 * amount of waiting".
 *
 * <p>Separate from {@link LinkDependency} because the two lead to opposite
 * actions. A dependency is waited for; a fault is reported and the entity's
 * links are left alone. Raising it as an exception instead is what this type
 * exists to avoid: the attachment phase reads its rows ordered by pair id, so a
 * throw on the first row is a poison pill that stops the selection's whole
 * load from ever advancing.
 *
 * @param canonField the link field the fault is about
 * @param classifier which of D70's fixed codes the operator sees it under —
 *                   carried here rather than chosen by the phase that reports
 *                   it, so a second kind of fault cannot inherit the first
 *                   one's code by omission
 * @param externalId the target the fault is about, as the side it was read from
 *                   names it — carried apart from {@code detail} so that the
 *                   report can fill the {@code identifier} its classifier
 *                   declares. Joined into the message instead, it would be a
 *                   per-pair fact inside the text the cause fingerprint is
 *                   hashed from, and an operator's console would have nothing
 *                   to filter on (OPS-4)
 * @param detail     what is wrong with it, for the operator who has to fix it —
 *                   the <em>class</em> of fault and never this one instance of
 *                   it, so that one cause on a hundred pairs reads as one cause
 * @param parksThePair whether the pair has to be moved out of the pass's way.
 *                   Carried per fault and never derived from the classifier,
 *                   because the two faults that exist answer it differently and
 *                   a third would have to choose: an identifier naming two
 *                   pairs is a defect nobody is working on, so the pair is
 *                   parked or it is offered first on every batch for ever,
 *                   while a target another flow pairs leaves the pair exactly
 *                   where it was (LINK-23.1) — the record synchronizes
 *                   perfectly well, minus one link
 */
public record LinkFault(
        String canonField,
        String externalId,
        IncidentClassifier classifier,
        String detail,
        boolean parksThePair) {

    private static final Logger LOG = LoggerFactory.getLogger(LinkFault.class);

    public LinkFault {
        Objects.requireNonNull(canonField, "canonField");
        Objects.requireNonNull(externalId, "externalId");
        Objects.requireNonNull(classifier, "classifier");
        Objects.requireNonNull(detail, "detail");
    }

    /**
     * One identifier selected more than one pair, so it does not name one
     * record of this flow and a link cannot be resolved from it (D-U3).
     *
     * <p>Not a wait: both pairs already exist, and no amount of loading makes
     * the id name one record. Not a choice either — writing either pair's
     * counterpart would point the link at an arbitrary record and leave nothing
     * to notice.
     *
     * <p><b>Two causes, and the message names both</b>, because the pairs alone
     * cannot tell them apart. Either the system does not number its records
     * uniquely across these types — the assumption that lets a link be resolved
     * without naming its target's type — or the flow's own selections overlap
     * and one record was paired once under each of them, which is legitimate as
     * far as {@code entity_pair} is concerned: its uniqueness is per selection
     * (V6), and a {@code selections} key names a selection of this flow, not a
     * type of the external system (D78). The second is a flow that can be fixed
     * by narrowing a selection; the first is not, and the selections found are
     * what an analyst needs to tell which they are looking at.
     */
    static LinkFault ambiguousTarget(String canonField, String externalId, List<String> selections) {
        LOG.warn("Link field '{}' names '{}', which {} pairs of this flow claim — of selections {}",
                canonField, externalId, selections.size(), selections);
        return new LinkFault(canonField, externalId, IncidentClassifier.MATCH_AMBIGUOUS,
                "this link field names an identifier that more than one pair of this flow claims."
                        + " A link target is found by the flow, the side and the identifier alone,"
                        + " so an identifier has to name one record; choosing one of these pairs"
                        + " would write the link to an arbitrary record. Either the system does not"
                        + " number its records uniquely across those types, or two of this flow's"
                        + " selections cover the same record and it was paired once under each —"
                        + " see docs/flow-configuration.md, `scope`. Which selections claim it is"
                        + " in the service log", true);
    }

    /**
     * The target is paired, but by another flow of this deployment (LINK-23).
     *
     * <p><b>A fixed impossibility, not a wait.</b> Deferring here would be
     * waiting for something that has already happened: the target's pair
     * exists, it simply belongs to another flow, and {@code LinkResolver}
     * searches by {@code flow_id}. The deferred pair would wait for nobody and
     * go to {@code ERROR} at the TTL (D30) — a record that stops synchronizing
     * altogether over a link this flow does not carry.
     *
     * <p><b>Its own classifier, and it does not fold into either neighbour.</b>
     * {@code MATCH_AMBIGUOUS} says an identifier named several records of
     * <em>this</em> flow, which breaks the assumption D121 rests on;
     * {@code LINK_TARGET_SUPPRESSED} says a rule suppressed the target and an
     * edit to that rule is worth waiting for. Here the target is synchronized
     * perfectly well, and there is nothing for an operator to go and fix in
     * either place. Carrying the link belongs to {@code
     * cross-flow-dependencies} (F19, D95, XF-2).
     */
    static LinkFault pairedByAnotherFlow(String canonField, String externalId, List<String> flows) {
        LOG.info("Link field '{}' names '{}', paired by flow(s) {} of this deployment and not by"
                + " this one", canonField, externalId, flows);
        return new LinkFault(canonField, externalId,
                IncidentClassifier.LINK_TARGET_IN_ANOTHER_FLOW,
                "this link field names a record another flow of this deployment pairs, and this"
                        + " flow never will. The link is not written and the pair is not deferred:"
                        + " a wait here would be a wait for a pair that already exists elsewhere,"
                        + " ending at the deferred-work TTL with the record in ERROR. Carrying a"
                        + " link to a record another flow pairs is `cross-flow-dependencies`'"
                        + " (F19, D95). Which flow pairs it is in the service log, and"
                        + " `pair-inspection` finds it from the identifier this incident names",
                false);
    }
}
