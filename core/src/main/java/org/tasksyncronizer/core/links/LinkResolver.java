package org.tasksyncronizer.core.links;

import org.jooq.DSLContext;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.pair.EntityPair;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.PairState;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Turns the ids a link names on the side it was read from into the ids its
 * counterpart names on the other side.
 *
 * <p>This is the translation that makes a link mean the same thing in both
 * systems, and the reason a link cannot simply be written like a scalar: the
 * value read from the source is that system's identifier for another record,
 * and writing it verbatim into the target produces a reference to whatever
 * happens to carry that id over there, or to nothing at all.
 *
 * <p>The translation is {@code entity_pair}'s and nothing else's (D6): a
 * connector never learns another system's ids, and no second mapping of record
 * to record exists to consult.
 */
public final class LinkResolver {

    private final EntityPairRepository pairs;

    public LinkResolver(EntityPairRepository pairs) {
        this.pairs = Objects.requireNonNull(pairs, "pairs");
    }

    /**
     * Resolves {@code pending}'s targets against this flow's pairs.
     *
     * <p>By flow, side and identifier — the selection of a target is not
     * asked for and not declared: a link field names records that may belong to
     * several types (a parent that is an epic or a defect), and requiring one
     * would mean a separate field per type it could turn out to be (D-U1). What
     * makes an identifier enough is an assumption about the systems being
     * synchronized, which this checks rather than trusts: an id that selects
     * more than one pair comes back as a {@link LinkFault} (D-U3).
     *
     * <p>One query per entity, not one per target and no longer one per
     * selection. The caller runs this for every row of an attachment pass while
     * holding the flow's advisory lock, so a point lookup per target turns a
     * page of entities with a handful of links each into thousands of round
     * trips that every other job of the flow queues behind (D34).
     *
     * <p>Nothing here throws. The attachment phase reads its rows ordered by
     * pair id, so the same row is offered first on every batch: an escaping
     * failure would be a poison pill that stops the selection's load for good.
     * A target that cannot be resolved comes back as a {@link LinkFault}
     * instead, for the caller to report and move past.
     */
    public LinkResolution resolve(DSLContext dsl, PendingLinks pending) {
        return assemble(pending.links(), pending.sourceSide(),
                classify(dsl, pending.flowId(), pending.sourceSide(), pending.links()));
    }

    /**
     * What this flow's pairs say about each target of each link field, one entry
     * per target.
     *
     * <p>The same rule as {@link #resolve}, in the shape a reader that is not
     * attaching anything needs: a dry run has to say which identifier waits,
     * which one no identifier will ever settle, and which counterpart a link
     * would actually be written to (DRY-7). Written twice, the two would agree
     * until the first record where nobody could tell any more, so
     * {@code resolve} is assembled from this rather than beside it.
     */
    public List<ResolvedTarget> classify(
            DSLContext dsl, UUID flowId, SideLabel sourceSide, Map<String, List<String>> links) {

        Objects.requireNonNull(dsl, "dsl");
        Objects.requireNonNull(flowId, "flowId");
        Objects.requireNonNull(sourceSide, "sourceSide");
        Objects.requireNonNull(links, "links");

        // Every pair of the deployment that names one of these targets, read in
        // one statement — and split here rather than in two queries, because
        // this runs for every attachable row under the flow's advisory lock
        // (D34) and a second round trip per entity is the cost that matters.
        Map<String, List<EntityPair>> everywhere = pairs.findAllBySideIdsAcrossFlows(
                dsl, sourceSide, targetsOf(links));
        Map<String, List<EntityPair>> known = new LinkedHashMap<>();
        Map<String, List<UUID>> elsewhere = new LinkedHashMap<>();
        everywhere.forEach((target, claimants) -> {
            List<EntityPair> ours = claimants.stream()
                    .filter(pair -> pair.identity().flowId().equals(flowId))
                    .toList();
            if (ours.isEmpty()) {
                elsewhere.put(target, claimants.stream()
                        .map(pair -> pair.identity().flowId())
                        .distinct()
                        .toList());
            } else {
                known.put(target, ours);
            }
        });
        List<ResolvedTarget> classified = new ArrayList<>();
        links.forEach((field, targets) -> {
            for (String target : targets) {
                List<EntityPair> claimants = known.getOrDefault(target, List.of());
                if (claimants.size() > 1) {
                    classified.add(new ResolvedTarget(field, target, TargetVerdict.AMBIGUOUS,
                            null, null, selectionsOf(claimants)));
                    continue;
                }
                EntityPair pair = claimants.isEmpty() ? null : claimants.get(0);
                // A pair that exists but names no counterpart yet counts as
                // absent, not as resolved-to-nothing: it is a creation that was
                // interrupted or is still running, and the link has just as
                // little to point at as it would with no pair at all.
                String counterpart = pair == null ? null : pair.identity().idOn(sourceSide.other());
                if (counterpart == null) {
                    classified.add(new ResolvedTarget(field, target,
                            verdictOfAnUnresolvedTarget(pair, target, elsewhere),
                            null, null, flowsOf(pair, target, elsewhere)));
                    continue;
                }
                classified.add(new ResolvedTarget(
                        field, target, TargetVerdict.RESOLVED, counterpart, pair.id(), List.of()));
            }
        });
        return List.copyOf(classified);
    }

    /**
     * What one target of one link field resolved to, and to what it did not.
     *
     * @param counterpart the record the link is <em>written</em> to, as the
     *                    receiving system names it
     * @param pair        the same answer as the snapshot records it — a pair
     *                    rather than either side's identifier, because the
     *                    baseline both sides are compared with may not carry a
     *                    side (CANON-10, D140). Null wherever {@code
     *                    counterpart} is
     */
    public record ResolvedTarget(
            String canonField,
            String externalId,
            TargetVerdict verdict,
            String counterpart,
            UUID pair,
            List<String> selections) {

        public ResolvedTarget {
            Objects.requireNonNull(canonField, "canonField");
            Objects.requireNonNull(externalId, "externalId");
            Objects.requireNonNull(verdict, "verdict");
            selections = List.copyOf(Objects.requireNonNull(selections, "selections"));
        }
    }

    /**
     * What a target that this flow does not pair is, and it is one of two very
     * different things (LINK-21, LINK-23).
     *
     * <p>A record no pair of any flow names has simply not been loaded yet, and
     * the wait ends when it is. A record another flow pairs will never gain a
     * pair of <em>this</em> flow, so a wait on it is a wait on something that
     * has already happened: the pair would sit to the TTL and go to {@code
     * ERROR}, stopping a record from synchronizing at all over a link this flow
     * does not carry. Carrying such a link is {@code cross-flow-dependencies}'
     * (F19, D95, XF-2).
     */
    private static TargetVerdict verdictOfAnUnresolvedTarget(
            EntityPair pair, String target, Map<String, List<UUID>> elsewhere) {

        if (pair != null && pair.state() == PairState.SKIPPED) {
            return TargetVerdict.AWAITING_SUPPRESSED_COUNTERPART;
        }
        if (pair == null && elsewhere.containsKey(target)) {
            return TargetVerdict.PAIRED_BY_ANOTHER_FLOW;
        }
        return TargetVerdict.AWAITING_COUNTERPART;
    }

    /**
     * The flows a target is named in, where that is what is wrong with it —
     * which an operator needs, because the whole point of the report is that
     * the record is being synchronized, just not here.
     */
    private static List<String> flowsOf(
            EntityPair pair, String target, Map<String, List<UUID>> elsewhere) {

        if (pair != null || !elsewhere.containsKey(target)) {
            return List.of();
        }
        return elsewhere.get(target).stream().map(UUID::toString).toList();
    }

    /** The things this deployment's pairs can say about one link target. */
    public enum TargetVerdict {

        /** A pair names a counterpart, and the link would be written to it. */
        RESOLVED,

        /** Nothing names the target yet; the wait ends when it is created (D28). */
        AWAITING_COUNTERPART,

        /**
         * Another flow of this deployment pairs the target, so no wait of this
         * flow's can ever end (LINK-23). Reported, never deferred; carrying
         * such a link belongs to {@code cross-flow-dependencies} (F19, D95).
         */
        PAIRED_BY_ANOTHER_FLOW,

        /**
         * The target's pair exists and is suppressed, so the wait ends only when
         * the flow's configuration changes (D69, D106) — not by loading more.
         */
        AWAITING_SUPPRESSED_COUNTERPART,

        /** The identifier selects more than one pair, and no wait settles that (D-U3). */
        AMBIGUOUS
    }

    /**
     * The per-target verdicts turned back into what an attachment pass acts on.
     *
     * <p>Ordered by field and, within a field, by the order the targets were
     * declared in — the same order the classification walked them in, so a
     * {@code cardinality: many} link keeps the set the source read.
     */
    private static LinkResolution assemble(
            Map<String, List<String>> links, SideLabel sourceSide, List<ResolvedTarget> classified) {

        Map<String, List<String>> resolved = new LinkedHashMap<>();
        Map<String, List<UUID>> pairs = new LinkedHashMap<>();
        links.keySet().forEach(field -> {
            resolved.put(field, new ArrayList<>());
            pairs.put(field, new ArrayList<>());
        });
        List<LinkDependency> missing = new ArrayList<>();
        List<LinkDependency> suppressed = new ArrayList<>();
        List<LinkFault> faults = new ArrayList<>();

        for (ResolvedTarget target : classified) {
            switch (target.verdict()) {
                case RESOLVED -> {
                    resolved.get(target.canonField()).add(target.counterpart());
                    pairs.get(target.canonField()).add(target.pair());
                }
                case AWAITING_COUNTERPART ->
                        missing.add(LinkDependency.on(sourceSide, target.externalId()));
                case AWAITING_SUPPRESSED_COUNTERPART -> {
                    LinkDependency dependency = LinkDependency.on(sourceSide, target.externalId());
                    missing.add(dependency);
                    suppressed.add(dependency);
                }
                case PAIRED_BY_ANOTHER_FLOW -> faults.add(LinkFault.pairedByAnotherFlow(
                        target.canonField(), target.externalId(), target.selections()));
                case AMBIGUOUS -> faults.add(LinkFault.ambiguousTarget(
                        target.canonField(), target.externalId(), target.selections()));
            }
        }
        return new LinkResolution(resolved, pairs, missing, suppressed, faults);
    }

    /** Every identifier these link fields name, once each. */
    private static Set<String> targetsOf(Map<String, List<String>> links) {
        Set<String> wanted = new LinkedHashSet<>();
        links.values().forEach(wanted::addAll);
        return wanted;
    }

    /**
     * The identifiers these pairs carry on one side.
     *
     * <p>The inverse of the translation above, and it exists for the same
     * reason: the pair's baseline names pairs (D140), and a patch names the
     * receiving system's records. A pair naming nothing on that side is left
     * out — there is no identifier to write and none to compare against.
     */
    public Map<UUID, String> idsOn(DSLContext dsl, Collection<UUID> pairIds, SideLabel side) {
        Objects.requireNonNull(dsl, "dsl");
        Objects.requireNonNull(side, "side");
        Map<UUID, String> ids = new LinkedHashMap<>();
        for (EntityPair pair : pairs.findAllById(dsl, pairIds)) {
            String id = pair.identity().idOn(side);
            if (id != null) {
                ids.put(pair.id(), id);
            }
        }
        return ids;
    }

    private static List<String> selectionsOf(List<EntityPair> claimants) {
        return claimants.stream().map(pair -> pair.identity().selection()).toList();
    }
}
