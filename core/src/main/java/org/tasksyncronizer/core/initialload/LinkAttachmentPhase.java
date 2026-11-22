package org.tasksyncronizer.core.initialload;

import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tasksyncronizer.core.canon.EntityPairSnapshotRepository;
import org.tasksyncronizer.core.canon.SnapshotLinks;
import org.tasksyncronizer.core.connector.EntityPatch;
import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.links.AttachableLinks;
import org.tasksyncronizer.core.links.LinkAttachmentRepository;
import org.tasksyncronizer.core.links.LinkDependency;
import org.tasksyncronizer.core.links.LinkFault;
import org.tasksyncronizer.core.links.LinkOrigin;
import org.tasksyncronizer.core.links.LinkResolution;
import org.tasksyncronizer.core.links.LinkResolver;
import org.tasksyncronizer.core.links.LinkWriteConfirmations;
import org.tasksyncronizer.core.links.PendingLinks;
import org.tasksyncronizer.core.operatorconsole.IncidentClassifier;
import org.tasksyncronizer.core.operatorconsole.IncidentDetail;
import org.tasksyncronizer.core.operatorconsole.IncidentIntake;
import org.tasksyncronizer.core.operatorconsole.RaisedIncident;
import org.tasksyncronizer.core.mapping.CrossFlowValueSource;
import org.tasksyncronizer.core.mapping.SelectionMapping;
import org.tasksyncronizer.core.mapping.FieldComputation;
import org.tasksyncronizer.core.mapping.MappingComputer;
import org.tasksyncronizer.core.mapping.PatchComputation;
import org.tasksyncronizer.core.mapping.MappingOutcome;
import org.tasksyncronizer.core.enumdictionary.EnumDictionaries;
import org.tasksyncronizer.core.usermapping.UserIdentityResolvers;
import org.tasksyncronizer.core.pair.PairLifecycle;
import org.tasksyncronizer.core.pair.PairState;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.Objects;
import java.util.UUID;

/**
 * The load's second pass over an entity it created: the links it was created
 * without (D29), written once the records they name have counterparts (D31).
 *
 * <p><b>Why a pass and not part of creation.</b> A link is the one field whose
 * value is another record's identity, and the counterpart's identity for that
 * record exists only after that record has itself been loaded. Written at
 * creation, a link would carry the source system's id — a reference to whatever
 * that id happens to name in the target system, or to nothing — and two
 * entities linking to each other could not be created at all, since whichever
 * went first would have nothing to point at.
 *
 * <p><b>What a missing target costs.</b> Nothing is written for that entity:
 * the pair is deferred on the records it is waiting for (F11, D28), and it
 * comes back to this phase when the load creates them and the flow's own job
 * resumes it. A link set is attached whole — attaching the half that resolves
 * would write a set the source never had.
 */
public final class LinkAttachmentPhase implements LinkAttacher {

    private static final Logger LOG = LoggerFactory.getLogger(LinkAttachmentPhase.class);


    private final FlowConfigRepository configs;
    private final Connectors connectors;
    private final LinkAttachmentRepository attachments;
    private final LinkResolver resolver;
    private final PairLifecycle lifecycle;
    private final IncidentIntake incidents;
    private final UserIdentityResolvers users;
    private final EnumDictionaries dictionaries;
    private final LoadMetrics metrics;
    private final Clock clock;
    private final LinkWriteConfirmations confirmations;

    /**
     * The one place a record's patch is computed (D135). The phase writes; what
     * to write is not its own answer, and a second computation here would be
     * the one this rule exists to forbid.
     */
    private final MappingComputer computer;

    public LinkAttachmentPhase(
            FlowConfigRepository configs,
            Connectors connectors,
            LinkAttachmentRepository attachments,
            LinkResolver resolver,
            PairLifecycle lifecycle,
            IncidentIntake incidents,
            UserIdentityResolvers users,
            EnumDictionaries dictionaries,
            CrossFlowValueSource lookups,
            Clock clock) {
        this(configs, connectors, attachments, resolver, lifecycle, incidents, users, dictionaries,
                lookups, clock,
                LoadMetrics.none());
    }

    public LinkAttachmentPhase(
            FlowConfigRepository configs,
            Connectors connectors,
            LinkAttachmentRepository attachments,
            LinkResolver resolver,
            PairLifecycle lifecycle,
            IncidentIntake incidents,
            UserIdentityResolvers users,
            EnumDictionaries dictionaries,
            CrossFlowValueSource lookups,
            Clock clock,
            LoadMetrics metrics) {
        this(configs, connectors, attachments, resolver, lifecycle, incidents, users, dictionaries,
                lookups, clock, metrics, LinkWriteConfirmations.none());
    }

    /**
     * @param confirmations told which link fields a pass wrote and saw kept, so
     *                      the journal row a master's win on one of them was
     *                      booked under is confirmed with the write (LINK-14,
     *                      CR-8.2); {@link LinkWriteConfirmations#none()} where
     *                      the deployment resolves no conflicts
     */
    public LinkAttachmentPhase(
            FlowConfigRepository configs,
            Connectors connectors,
            LinkAttachmentRepository attachments,
            LinkResolver resolver,
            PairLifecycle lifecycle,
            IncidentIntake incidents,
            UserIdentityResolvers users,
            EnumDictionaries dictionaries,
            CrossFlowValueSource lookups,
            Clock clock,
            LoadMetrics metrics,
            LinkWriteConfirmations confirmations) {
        this.confirmations = Objects.requireNonNull(confirmations, "confirmations");
        this.configs = Objects.requireNonNull(configs, "configs");
        this.connectors = Objects.requireNonNull(connectors, "connectors");
        this.attachments = Objects.requireNonNull(attachments, "attachments");
        this.resolver = Objects.requireNonNull(resolver, "resolver");
        this.lifecycle = Objects.requireNonNull(lifecycle, "lifecycle");
        this.incidents = Objects.requireNonNull(incidents, "incidents");
        this.users = Objects.requireNonNull(users, "users");
        this.dictionaries = Objects.requireNonNull(dictionaries, "dictionaries");
        this.computer = new MappingComputer(Objects.requireNonNull(lookups, "lookups"));
        this.clock = Objects.requireNonNull(clock, "clock");
        this.metrics = Objects.requireNonNull(metrics, "metrics");
    }

    @Override
    public int attach(
            UUID flowId, String selection, LinkOrigin origin, int records, Instant deadline,
            DSLContext lockedContext) {

        // What the load created since the last batch may have ended a wait
        // recorded then. Applying those records is the flow's own job's to do,
        // under its own lock (D28, D34) — and this is that job.
        lifecycle.resumeReadyPairs(lockedContext, flowId);

        Optional<FlowConfigEnvelope> configured = configs.find(lockedContext, flowId)
                .map(stored -> FlowConfigEnvelope.of(stored.document()));
        Optional<SelectionMapping> selectionMapping =
                configured.map(envelope -> SelectionMapping.of(envelope, selection));
        List<AttachableLinks> outstanding = attachments.attachable(lockedContext, flowId, selection,
                origin, sourcesCarriedFrom(origin, selectionMapping), records);
        if (outstanding.isEmpty()) {
            return 0;
        }

        FlowConfigEnvelope envelope = configured.orElseThrow(() -> new IllegalStateException(
                "Flow " + flowId + " lost its configuration mid-load"));
        SelectionMapping mapping = selectionMapping.orElseThrow();

        int attached = 0;
        try {
            for (AttachableLinks row : outstanding) {
                if (!clock.instant().isBefore(deadline)) {
                    return attached;
                }
                if (attachOne(row, origin, envelope, mapping, lockedContext)) {
                    attached++;
                }
            }
        } finally {
            // In a finally, because the pass that gives its lock back on the
            // deadline is the loaded backfill this summary was added for: it
            // has just written link fields onto forty-seven pairs in an
            // external system, and reported on the normal return alone it says
            // nothing about any of them. The rule this phase is held to —
            // anything that changed an external system writes at least one line
            // at INFO — is broken on exactly the path where the number is
            // interesting.
            reportPass(flowId, selection, origin, attached, outstanding.size());
        }
        return attached;
    }

    /**
     * The sides whose rows this pass may attach from.
     *
     * <p>A <b>change</b>'s rows only along an open direction (APL-13.5, D139):
     * a link change recorded on a side before its polling flag was set is an
     * operation of the direction the flag has since closed, and it stays owed
     * — its row open — until the direction opens again. Narrowed in the query
     * and not by skipping rows, since the window is ordered by pair and bounded
     * by a budget.
     *
     * <p>A <b>load</b>'s rows on every side. They are the second half of a
     * creation that has already crossed (D29, D31): the counterpart exists, and
     * holding its links back would leave a record the flow created standing
     * half-made, and the selection's load reported unfinished (IL-9.8) with
     * batches scheduled for it, for as long as the flag stands. The backfill's
     * source is the external side, which may not stop being polled (FC-11), so
     * such a row names an unpolled source only where the own side created
     * counterparts before its flag was set.
     */
    private static Set<SideLabel> sourcesCarriedFrom(LinkOrigin origin, Optional<SelectionMapping> mapping) {
        if (origin == LinkOrigin.LOAD || mapping.isEmpty()) {
            return EnumSet.allOf(SideLabel.class);
        }
        Set<SideLabel> open = EnumSet.noneOf(SideLabel.class);
        for (SideLabel side : SideLabel.values()) {
            if (mapping.get().carriesFrom(side)) {
                open.add(side);
            }
        }
        return open;
    }

    /**
     * What the pass closed, out of what it was offered.
     *
     * <p>Both numbers, because the difference is the news: a pass that finished
     * every row it was given has nothing outstanding, while one that closed
     * three of forty is a flow whose pairs are waiting on targets that have not
     * been loaded — the state this phase spends most of a large backfill in,
     * and one an operator reading the log had no way to see. The rows it did
     * not close are not failures and raise nothing; they are offered again next
     * pass.
     *
     * <p>INFO only where something was closed: a pass over a drained selection
     * finds no rows at all and runs on every tick for ever.
     */
    private static void reportPass(
            UUID flowId, String selection, LinkOrigin origin, int attached, int offered) {

        if (attached == 0) {
            LOG.debug("Flow {} selection {}: nothing of origin {} could be attached out of {} row(s)",
                    flowId, selection, origin, offered);
            return;
        }
        // "of origin", as the DEBUG twin above says it: the substituted value
        // is a LinkOrigin — LOAD or APPLICATION — and a side in this platform
        // is A or B (D79). Called a side, it sends an operator looking through
        // the flow's `sides` envelope for one named LOAD, and collides with the
        // real `targetSide` that attachOne's own DEBUG line prints.
        LOG.info("Flow {} selection {}: attached the links of {} of {} pair(s) of origin {}",
                flowId, selection, attached, offered, origin);
    }

    /**
     * @return whether this row is done with — which is not quite "its links
     *         were written": a row short only of a link field this flow will
     *         never resolve (LINK-23.1) is finished too, having written what it
     *         could. What it is never true for is a row the next pass has to
     *         pick up again
     */
    private boolean attachOne(
            AttachableLinks row,
            LinkOrigin origin,
            FlowConfigEnvelope envelope,
            SelectionMapping mapping,
            DSLContext lockedContext) {

        PendingLinks pending = row.pending();
        SideLabel targetSide = pending.sourceSide().other();

        LinkResolution resolution = resolver.resolve(lockedContext, pending);
        report(pending, resolution, lockedContext);
        if (resolution.waitable()) {
            defer(pending, resolution, lockedContext);
            return false;
        }
        if (resolution.parksThePair()) {
            park(pending, lockedContext);
            return false;
        }
        // What is left is either complete, or short only of link fields this
        // flow will never resolve: a target another flow pairs (LINK-23.1).
        // Those fields are dropped whole and the rest of the row is written and
        // closed — and the closing is the half that had to be corrected.
        //
        // Left open, the row is never complete and never parked, so it stays in
        // the attachable window for ever: that window is ordered by pair id and
        // bounded by a budget, so a few hundred such rows with low pair ids fill
        // every batch and nothing else is ever attached. For a row of origin
        // LOAD there is a second consequence — `outstanding()` counts exactly
        // these rows, so `InitialLoadCompletion` would never call the selection
        // loaded. Which is the outcome `park` exists to prevent, reached by
        // another road; the pair is not the thing to move, because the record
        // does synchronize, minus the one link. So the row is closed.
        Set<String> unwritable = resolution.faultedFields();
        if (!unwritable.isEmpty()) {
            LOG.info("Pair {} of flow {} carries link field(s) {} this flow does not pair; they are"
                            + " left out, the rest of its links are written, and the row is closed"
                            + " so the pass stops offering a row nothing can ever complete",
                    pending.pairId(), pending.flowId(), unwritable);
        }

        if (row.counterpartId() == null) {
            // A pair that lost its counterpart id between creation and this
            // phase cannot be written to, and guessing which entity to write is
            // exactly what CREATE_UNCONFIRMED refuses to do. Left recorded, so
            // the row is still there once an operator has resolved the pair.
            LOG.warn("Pair {} of flow {} names no counterpart; its links stay unattached",
                    pending.pairId(), pending.flowId());
            return false;
        }

        // What the receiving side already holds, as it names it. Nothing at
        // all for a creation, which is made without its links (D29); for a
        // later change, the pair's baseline translated back into the receiving
        // system's identifiers — and only over the fields this row is about,
        // because a field the row does not name is one the source has no
        // opinion about and an empty set for it would be carried out as a
        // clearing.
        Map<String, List<String>> before = without(unwritable, origin == LinkOrigin.LOAD
                ? Map.of()
                : heldByTheReceivingSide(row, targetSide, lockedContext));
        PatchComputation computed = computer.linkPatchOf(mapping.side(targetSide),
                before, without(unwritable, resolution.resolved()),
                users.forSide(lockedContext, envelope, targetSide),
                dictionaries.forSide(lockedContext, envelope, targetSide));
        if (reportWhatCouldNotBeWritten(pending, computed, lockedContext)) {
            // Nothing is written and the row is not closed: the pass that
            // follows the correction finds it exactly as it is now.
            return false;
        }
        if (computed.patch().isPresent()) {
            EntityPatch patch = computed.patch().get();
            connectors.forSide(envelope, targetSide).update(row.counterpartId(), patch);
            metrics.write(pending.flowId(), pending.selection());
            // A write to the external system, so it is said. Everything this
            // phase logged before was a link that could *not* be written — a
            // target of another flow's, an unresolvable one, a wait — and a set
            // that went through left no line, which made the log read as though
            // link attachment only ever failed.
            //
            // Behind an explicit isDebugEnabled, the way SkipGate.reportSuppression
            // is: the field names are built by a stream into a list, and that
            // list is an *argument*, so slf4j's lazy formatting never gets the
            // chance to skip it. Left unguarded it allocates on every record
            // carrying links, on the hot path of a backfill, in a deployment
            // running at INFO where the line is then thrown away.
            //
            // The field names and never the identifiers they now hold: a
            // resolved link is the identifier of a record in the other system,
            // which is business data, and the pair card shows it on demand.
            if (LOG.isDebugEnabled()) {
                LOG.debug("Pair {} of flow {}: attached link field(s) {} on side {}",
                        pending.pairId(), pending.flowId(),
                        patch.changes().stream().map(change -> change.canonField()).toList(),
                        targetSide);
            }
        }
        // The row is closed and the pair's links established as one unit of
        // work, for the same reason the creation's three writes are one: on the
        // plain connection the flow's lock hands out these are two commits, and
        // a closed row whose baseline was never written is a pair that holds
        // links nothing knows about — the first comparison reads the other side
        // as having added every one of them.
        //
        // An entity whose links resolved to nothing to write is attached all
        // the same: it has the links it is meant to have, which are none.
        Instant attachedAt = clock.instant();
        Advanced advanced = advancedBaselineOf(
                row, origin, resolution, unwritable, envelope, mapping, targetSide, lockedContext);
        if (advanced == null) {
            // The receiving side answered nothing for a record it has just
            // accepted a write to, so there is no account of what that record
            // now holds and the baseline may not move (APL-6.5). The row is not
            // closed either, and the two go together: closed, it would report
            // work that was not paid for — the pass would count the entity
            // attached and spend a slot of its budget, while the unchanged
            // baseline has the very next comparison find the same change, write
            // a fresh carrier row and send the same update again. One repeat is
            // the price of a receiving side that will not read back; two is a
            // defect. Kept open, the same row is retried by the next pass and
            // nothing is detected twice.
            return false;
        }
        lockedContext.transaction(configuration -> {
            DSLContext unit = DSL.using(configuration);
            attachments.markAttached(unit, row.rowId(), attachedAt);
            establishLinks(unit, pending.pairId(), advanced.links());
            confirmations.confirmed(unit, pending.pairId(), advanced.kept());
        });
        return true;
    }

    /** The same link sets without the fields this pass may not write (LINK-23.1). */
    private static Map<String, List<String>> without(
            Set<String> unwritable, Map<String, List<String>> links) {

        if (unwritable.isEmpty()) {
            return links;
        }
        Map<String, List<String>> kept = new LinkedHashMap<>(links);
        kept.keySet().removeAll(unwritable);
        return kept;
    }

    /**
     * Writes the pair's links as this pass leaves them (CANON-10).
     *
     * <p>In pair identifiers, which is what {@code LinkResolver} was asked for
     * alongside the counterpart ids it writes with: the baseline is what both
     * sides are compared against, and a set written in one side's identifiers
     * agrees with at most one of them (D140).
     *
     * <p>A pair whose snapshot does not exist yet is left alone rather than
     * conjured: a snapshot is a property of a pair the creation finished, and
     * this pass only ever sees pairs that reached {@code SYNCED}.
     *
     * <p>Never reached with nothing to write: a pass that could not find out
     * what the receiving side now holds leaves the row open and returns, rather
     * than closing it and writing no baseline (APL-6.5).
     */
    private static void establishLinks(DSLContext unit, UUID pairId, SnapshotLinks links) {
        EntityPairSnapshotRepository snapshots = new EntityPairSnapshotRepository(unit);
        snapshots.findById(pairId).ifPresent(snapshot -> snapshots.save(snapshot.withLinks(links)));
    }

    /**
     * What the pair's links become after this pass wrote them.
     *
     * <p><b>A creation's links are what the pass applied; a later change's are
     * what it applied <em>and the receiving side confirms</em></b> (IL-9,
     * APL-6, D151). An entity created moments ago holds exactly what was
     * written to it. A later change moves the baseline by its own composition —
     * each target it added that the read-back holds, each target it removed
     * that the read-back no longer holds — and by nothing else the read-back
     * shows.
     *
     * <p>The difference is the whole of D151. The receiving side's set also
     * holds what arrived there <em>not</em> by this transfer: an edit made on
     * it between the comparison and this write, or the other side's delta of an
     * elementwise merge (LINK-15). Taken into the baseline whole, it makes the
     * source read, on the next tick, as having removed it — and that removal is
     * then carried, silently. The confirmation keeps what APL-6 is for: a target
     * the receiving system did not keep does not advance, so the change stays
     * outstanding rather than being filed as agreed.
     *
     * @return the links to record, or {@code null} when nothing may be recorded
     *         — the receiving side answered nothing at all for a record it has
     *         just accepted a write to, which is a replica catching up or a
     *         refusal misread as an absence (CONN-21, APL-6.5), never an
     *         account of what the record now holds
     */
    private Advanced advancedBaselineOf(
            AttachableLinks row,
            LinkOrigin origin,
            LinkResolution resolution,
            Set<String> unwritable,
            FlowConfigEnvelope envelope,
            SelectionMapping mapping,
            SideLabel targetSide,
            DSLContext lockedContext) {

        if (origin == LinkOrigin.LOAD) {
            Map<String, List<UUID>> applied = new LinkedHashMap<>(resolution.pairs());
            // A field this pass left out was not written, so the baseline says
            // nothing about it: recorded empty it would read, on the next
            // comparison, as a set the other side had emptied.
            applied.keySet().removeAll(unwritable);
            return new Advanced(SnapshotLinks.of(applied), Set.of());
        }
        Optional<ExternalEntity> stored =
                connectors.forSide(envelope, targetSide).get(row.counterpartId());
        if (stored.isEmpty()) {
            LOG.warn("Flow {}: side {} served nothing for '{}' straight after accepting its links,"
                            + " so the baseline of pair {} is not advanced — the change stays"
                            + " outstanding and is compared again next cycle (APL-6.5)",
                    row.pending().flowId(), targetSide, row.counterpartId(), row.pending().pairId());
            return null;
        }
        Map<String, List<String>> readBack = computer.canonOf(mapping.side(targetSide), stored.get(),
                        users.forSide(lockedContext, envelope, targetSide),
                        dictionaries.forSide(lockedContext, envelope, targetSide))
                .links();
        Map<String, Set<UUID>> heldByField = new LinkedHashMap<>();
        for (LinkResolver.ResolvedTarget target
                : resolver.classify(lockedContext, row.pending().flowId(), targetSide, readBack)) {
            if (target.pair() != null) {
                heldByField.computeIfAbsent(target.canonField(), field -> new LinkedHashSet<>())
                        .add(target.pair());
            }
        }
        SnapshotLinks baseline = new EntityPairSnapshotRepository(lockedContext)
                .findById(row.pending().pairId())
                .map(snapshot -> snapshot.links())
                .orElseGet(SnapshotLinks::notWritten);
        SnapshotLinks result = baseline.written() ? baseline : SnapshotLinks.of(Map.of());
        Set<String> kept = new LinkedHashSet<>();
        for (String field : row.pending().links().keySet()) {
            if (unwritable.contains(field)) {
                continue;
            }
            boolean whole = true;
            Set<UUID> before = baseline.targetsOf(field);
            Set<UUID> desired = new LinkedHashSet<>(resolution.pairs().getOrDefault(field, List.of()));
            Set<UUID> held = heldByField.getOrDefault(field, Set.of());
            List<UUID> advanced = new ArrayList<>();
            for (UUID target : before) {
                // Removed by this transfer and gone from the receiving side:
                // the removal is confirmed. Anything else the baseline held stays.
                if (desired.contains(target) || held.contains(target)) {
                    advanced.add(target);
                    whole &= desired.contains(target);
                }
            }
            for (UUID target : desired) {
                // Added by this transfer and kept by the receiving side.
                if (!before.contains(target) && held.contains(target)) {
                    advanced.add(target);
                } else if (!before.contains(target)) {
                    whole = false;
                }
            }
            result = result.with(field, advanced);
            if (whole) {
                kept.add(field);
            }
        }
        return new Advanced(result, kept);
    }

    /**
     * The baseline a pass leaves, and the fields whose whole composition the
     * receiving side kept — the ones a booked decision may be confirmed on
     * (CR-8.2).
     */
    private record Advanced(SnapshotLinks links, Set<String> kept) {
    }

    /**
     * The pair's baseline as the receiving system names it, over the fields
     * this row is about (LINK-24.1).
     *
     * <p>Recomputed at the moment of applying and never stored with the row:
     * the composition of a change saved in advance would later add a target the
     * source has since dropped, with nothing able to notice.
     */
    private Map<String, List<String>> heldByTheReceivingSide(
            AttachableLinks row, SideLabel targetSide, DSLContext lockedContext) {

        SnapshotLinks baseline = new EntityPairSnapshotRepository(lockedContext)
                .findById(row.pending().pairId())
                .map(snapshot -> snapshot.links())
                .orElseGet(SnapshotLinks::notWritten);
        if (!baseline.written()) {
            return Map.of();
        }
        Set<UUID> wanted = new LinkedHashSet<>();
        row.pending().links().keySet().forEach(field -> wanted.addAll(baseline.targetsOf(field)));
        Map<UUID, String> ids = resolver.idsOn(lockedContext, wanted, targetSide);
        Map<String, List<String>> held = new LinkedHashMap<>();
        row.pending().links().keySet().forEach(field -> {
            List<String> targets = new ArrayList<>();
            baseline.targetsOf(field).forEach(pair -> {
                String id = ids.get(pair);
                if (id != null) {
                    targets.add(id);
                }
            });
            held.put(field, targets);
        });
        return held;
    }

    /**
     * What an operator has to know before the deferred-work TTL tells them
     * something less useful.
     *
     * <p>A misconfigured link field is a defect that no amount of loading
     * fixes. A target the flow is configured to skip is a wait that only a
     * configuration edit ends (D69) — left unreported, its first signal is the
     * D30 alert on a TTL that expired hours later, which names the waiting pair
     * and not the rule that caused the wait.
     */
    private void report(
            PendingLinks pending, LinkResolution resolution, DSLContext lockedContext) {

        for (LinkFault fault : resolution.faults()) {
            // The identifier goes in the key its classifier declares for it, and
            // the message carries no instance of the fault at all. Both
            // classifiers declare `identifier`, and filled through the message
            // instead it was declared and empty — nothing for a console to
            // filter on — while the text the fingerprint is hashed from grew a
            // per-pair list of flows or selections, which is the shape OPS-4
            // names: one cause on a hundred pairs read as a hundred causes of
            // one pair each, so the threshold never fires and
            // `v_incidents_by_cause` shows no spike. What is dropped is in the
            // service log, where an instance belongs.
            incidents.raise(lockedContext, onPair(pending, IncidentDetail.of(
                    fault.classifier(), java.util.Map.of(
                            "canonField", fault.canonField(),
                            "identifier", fault.externalId(),
                            "side", pending.sourceSide().name(),
                            "message", fault.detail()))));
        }
        for (LinkDependency dependency : resolution.suppressed()) {
            incidents.raise(lockedContext, onPair(pending, IncidentDetail.of(
                    IncidentClassifier.LINK_TARGET_SUPPRESSED, java.util.Map.of(
                            "identifier", dependency.externalId(),
                            "side", dependency.side().name(),
                            "message", "the link target's creation is suppressed by a skip rule; the"
                                    + " link cannot be written until that rule stops matching"
                                    + " (D69, D106)"))));
        }
    }

    /**
     * The pair this phase is attaching links to, as an incident names it.
     *
     * <p>The counterpart id is left empty rather than read back: the phase's
     * subject is the link, and a pair that has no counterpart is not this
     * phase's case at all — the attachable window only holds pairs that were
     * created.
     */
    private static RaisedIncident onPair(PendingLinks pending, IncidentDetail detail) {
        return RaisedIncident.onPair(
                pending.flowId(), pending.selection(), pending.pairId(), pending.sourceSide(),
                null, null, detail);
    }

    /**
     * Moves a pair whose links no amount of loading resolves out of the way of
     * the batches that follow (D12).
     *
     * <p>A fault is not a wait: an identifier that selects two pairs selects two
     * of them however long the load runs. Left in {@code SYNCED} the pair stays
     * in {@link LinkAttachmentRepository#attachable}'s window forever — offered
     * first on every batch, since that window is ordered by pair id — spending a
     * slot and re-issuing the same incident on every tick of a job scheduled by
     * the minute. {@code NEEDS_ATTENTION} is what D12 has for a pair only an
     * operator can move: the incident is raised once, the batch stops finding
     * it, and the pair comes back to this phase the moment it is returned to
     * {@code SYNCED}.
     *
     * <p>Its {@code link_attachment} row stays open on purpose, so
     * {@link InitialLoadCompletion} keeps reporting the selection unfinished.
     * An entity that never got the links it was created without is not loaded,
     * and a backfill that called itself complete over one would be the silent
     * loss this whole phase exists to prevent.
     */
    private void park(PendingLinks pending, DSLContext lockedContext) {
        lifecycle.transition(lockedContext, pending.pairId(), PairState.NEEDS_ATTENTION);
        LOG.warn("Pair {} of flow {} carries a link that cannot be resolved at all; parked in {}"
                        + " until an operator acts on the incident already reported",
                pending.pairId(), pending.flowId(), PairState.NEEDS_ATTENTION);
    }

    /**
     * Records what this entity is waiting for and lets the pair carry the wait
     * (F11, D28). One dependency per unloaded target, because the pair returns
     * only when the last of them has arrived.
     */
    private void defer(PendingLinks pending, LinkResolution resolution, DSLContext lockedContext) {
        for (LinkDependency dependency : resolution.missing()) {
            lifecycle.defer(lockedContext, pending.pairId(), dependency.key());
        }
        LOG.debug("Pair {} waits on {} unloaded link target(s) before its links can be attached",
                pending.pairId(), resolution.missing().size());
    }

    /**
     * Files what the computation could not write, and says whether anything
     * may be written at all.
     *
     * <p><b>Nothing is written for this entity when any one target failed.</b>
     * Writing the rest is the one outcome that must not happen: a {@code many}
     * field would carry a set the source never had, and a {@code one} field an
     * explicit null over a target that resolved. The computation already left
     * such a field out of its patch; this decides that the record's other
     * fields are held back with it, and leaves the row open for the pass that
     * follows the correction.
     *
     * @return whether the write is refused
     */
    private boolean reportWhatCouldNotBeWritten(
            PendingLinks pending, PatchComputation computed, DSLContext lockedContext) {

        boolean refused = false;
        for (FieldComputation computation : computed.computations()) {
            if (!(computation instanceof FieldComputation.Evaluated evaluated)) {
                continue;
            }
            switch (evaluated.outcome()) {
                case MappingOutcome.Incident incident -> {
                    incidents.raise(lockedContext, onPair(pending,
                            IncidentDetail.forDeclaredCode(
                                    incident.code(),
                                    IncidentClassifier.VALUE_NOT_MAPPED,
                                    java.util.Map.of(
                                            "canonField", computation.field().canonField(),
                                            "side", pending.sourceSide().other().name(),
                                            "message", incident.detail()))));
                    refused = true;
                }
                case MappingOutcome.Deferred deferred -> LOG.debug(
                        "Link field '{}' defers on {}",
                        computation.field().canonField(), deferred.reason());
                default -> { }
            }
        }
        return refused;
    }
}
