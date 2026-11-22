package org.tasksyncronizer.core.changeapplication;

import com.fasterxml.jackson.databind.JsonNode;
import org.tasksyncronizer.core.canon.EntityPairSnapshot;
import org.tasksyncronizer.core.flowconfig.Direction;
import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.mapping.ResolutionContext;
import org.tasksyncronizer.core.mapping.SelectionMapping;
import org.tasksyncronizer.core.mapping.SkipDecision;

import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/**
 * What the applying half decides about a pair, field by field, computed with no
 * write at all (D135, OCC-5).
 *
 * <p><b>One statement of the decision, two readers.</b> {@link
 * DetectedChangeApplier} takes its plan, the directions a rule or the document
 * closes, and the master rule's answer from here and then acts — writes,
 * journals, raises, transitions. The conflict console takes the same answers
 * and shows them. A second, "simplified for display" computation would be a
 * second answer, and it would part company with the tick on the first record
 * where nobody could tell any more.
 *
 * <p>What is deliberately <em>not</em> here is everything that needs a write or
 * a second read to be known: whether the patch the mapping computes for this
 * record actually carries a field master decided (APL-6.4 — known only once the
 * patch is computed, and then the field returns to the divergence under
 * {@code DirectionSuppressed}), and what a record one side no longer serves
 * comes to — that is the deletion and restore paths' decision about the record,
 * taken before any field is compared (DEL-7, RST-2).
 */
public final class TickVerdict {

    private TickVerdict() {
    }

    // ------------------------------------------------------------------ plan

    /**
     * What a tick owes the pair, sorted by what may be done about it.
     *
     * @param toWrite    per receiving side, the canonical values that travel to it
     * @param converged  fields both sides moved to the same value: nothing to
     *                   carry, and only the snapshot is behind
     * @param contested  fields both sides moved differently (APL-5)
     * @param deletions  fields whose only change is that a side no longer has
     *                   them — carrying a deletion is {@code deletions}' (D14)
     */
    record Plan(
            Map<SideLabel, Map<String, JsonNode>> toWrite,
            Map<String, JsonNode> converged,
            Set<String> contested,
            Set<String> deletions) {
    }

    static Plan planOf(Map<String, ThreeWayOutcome> moved, SideState onA, SideState onB) {
        Map<SideLabel, Map<String, JsonNode>> toWrite = new EnumMap<>(SideLabel.class);
        Map<String, JsonNode> converged = new LinkedHashMap<>();
        Set<String> contested = new LinkedHashSet<>();
        Set<String> deletions = new LinkedHashSet<>();

        moved.forEach((field, outcome) -> {
            switch (outcome) {
                case ThreeWayOutcome.InAgreement ignored -> {
                    // Never in this map: SnapshotComparison leaves out what did
                    // not move.
                }
                case ThreeWayOutcome.ChangedOnOneSide changed -> {
                    SideState source = changed.side() == SideLabel.A ? onA : onB;
                    SideState target = changed.side() == SideLabel.A ? onB : onA;
                    JsonNode value = source.values().get(field);
                    if (!target.present()) {
                        // The side this would travel to does not serve the
                        // record at all. `SideState` carries presence apart from
                        // emptiness for exactly this: read off the values alone,
                        // a field the snapshot never held and the surviving side
                        // has since set reads as an ordinary one-sided change,
                        // and the update goes to an identifier that is gone —
                        // which the receiving connector refuses, taking the
                        // whole poll of that side down with it. What to do about
                        // a record one side no longer has is `deletions`' (D14),
                        // so it is left outstanding with the rest.
                        deletions.add(field);
                        return;
                    }
                    if (value == null) {
                        // What moved is that the value is gone. Carrying that is
                        // a deletion, whose mechanics `deletions` owns (APL-3.3)
                        // — and until it exists the honest thing is to leave
                        // both sides alone and the snapshot where it is, so the
                        // change is still outstanding when there is something to
                        // carry it with.
                        deletions.add(field);
                        return;
                    }
                    toWrite.computeIfAbsent(changed.side().other(), side -> new LinkedHashMap<>())
                            .put(field, value);
                }
                case ThreeWayOutcome.Converged ignored -> {
                    JsonNode agreed = onA.values().get(field);
                    if (agreed == null) {
                        // Both sides stopped carrying it — §6.1's "both deleted,
                        // a tombstone" row. Not a conflict, and equally not
                        // something to record: removing it from the snapshot
                        // would erase what the pair last held, which is the only
                        // account of it left anywhere. `deletions` decides what a
                        // tombstone is; the field stays outstanding and the pair
                        // keeps its history.
                        deletions.add(field);
                        return;
                    }
                    // Both sides arrived at one value, so there is nothing to
                    // choose between and nothing to send. Only the snapshot is
                    // behind, and leaving it behind would present two agreeing
                    // systems to an operator as a conflict on every tick from
                    // here on.
                    converged.put(field, agreed);
                }
                case ThreeWayOutcome.Diverged ignored -> contested.add(field);
            }
        });
        return new Plan(toWrite, converged, contested, deletions);
    }

    // ------------------------------------------------------------ directions

    /**
     * Which of a record's directions are closed, and why (D106, D139, CD-7).
     *
     * @param evaluated the receiving sides a decision was actually reached for —
     *                  a direction whose source record is not in hand cannot be
     *                  decided by a rule and is not counted as anything
     * @param closed    the subset of those whose operation is suppressed, each
     *                  with what suppresses it
     * @param decisions the skip rules' answer per receiving side a rule was asked
     *                  about, for the caller that acts on it (the skip gate) —
     *                  the answer itself writes nothing
     */
    public record Directions(
            Set<SideLabel> evaluated,
            Map<SideLabel, FieldVerdict.Closure> closed,
            Map<SideLabel, RuleDecision> decisions) {

        public Directions {
            evaluated = Collections.unmodifiableSet(new LinkedHashSet<>(evaluated));
            closed = Collections.unmodifiableMap(new LinkedHashMap<>(closed));
            decisions = Collections.unmodifiableMap(new LinkedHashMap<>(decisions));
        }

        /** Whether the operation into {@code target} is suppressed on this record. */
        public boolean forbids(SideLabel target) {
            return closed.containsKey(target);
        }

        /**
         * Whether every direction that could carry this record is suppressed —
         * the one case a divergence is held rather than presented (APL-5, CD-7).
         */
        public boolean everyDirectionForbidden() {
            return !evaluated.isEmpty() && closed.keySet().containsAll(evaluated);
        }
    }

    /** What the skip rules answered for the direction into one side. */
    public record RuleDecision(Direction direction, SkipDecision decision) {
    }

    /**
     * The receiving sides whose direction has to be decided: those with fields
     * to write and the side a link change travels to — and both, where anything
     * is contested. A divergence produces no write, so read off the writes alone
     * the rules would not be consulted for exactly the record whose fate they
     * most affect; and a link change is an operation on the receiving side like
     * any other.
     */
    static Set<SideLabel> toDecide(Plan plan, LinkChangeVerdict links) {
        Set<SideLabel> toDecide = new LinkedHashSet<>(plan.toWrite().keySet());
        links.receivingSide().ifPresent(toDecide::add);
        if (!plan.contested().isEmpty() || !links.diverged().isEmpty()) {
            toDecide.add(SideLabel.A);
            toDecide.add(SideLabel.B);
        }
        return toDecide;
    }

    /**
     * Decides the directions into {@code toDecide}: closed by the document
     * first, without the record, and otherwise by the selection's skip rules
     * over the source record as its own system holds it (D104, D106).
     *
     * @param nativeRecordOf the native record a side holds, or {@code null} where
     *                       it is not in hand — that direction is then not decided
     */
    public static Directions directions(
            Set<SideLabel> toDecide,
            SelectionMapping mapping,
            FlowConfigEnvelope envelope,
            Function<SideLabel, JsonNode> nativeRecordOf) {

        Set<SideLabel> evaluated = new LinkedHashSet<>();
        Map<SideLabel, FieldVerdict.Closure> closed = new EnumMap<>(SideLabel.class);
        Map<SideLabel, RuleDecision> decisions = new EnumMap<>(SideLabel.class);
        for (SideLabel target : toDecide) {
            SideLabel from = target.other();
            if (!mapping.carriesFrom(from)) {
                // Closed by the document — its source declared unpolled, or the
                // receiving side writing nothing (FC-10, D139) — and closed
                // exactly as a rule closes it (APL-13).
                evaluated.add(target);
                closed.put(target, FieldVerdict.Closure.DIRECTION_CLOSED);
                continue;
            }
            JsonNode nativeRecord = nativeRecordOf.apply(from);
            if (nativeRecord == null) {
                continue;
            }
            evaluated.add(target);
            Direction direction = envelope.directionFrom(from);
            // A rule decides on nothing resolved (D104, D106), and the context
            // is built per record: the slots it carries are mutable.
            SkipDecision decision = mapping.skipRules()
                    .decide(nativeRecord, direction, ResolutionContext.resolvingNothing());
            decisions.put(target, new RuleDecision(direction, decision));
            if (decision.suppressed()) {
                closed.put(target, FieldVerdict.Closure.SKIP_RULE);
            }
        }
        return new Directions(evaluated, closed, decisions);
    }

    // ---------------------------------------------------------------- master

    /**
     * Why the declared master cannot settle this field, or {@code null} where it
     * can (CR-13's reasons, less the one about links, which is the baseline's).
     */
    static UnresolvedBecause whyMasterCannotSettle(
            String field, SideState onMaster, boolean slaveForbidden, SideLabel slave,
            SelectionMapping mapping) {

        // "The slave's record went" is not asked here: it is a question about
        // the record's existence and is decided once for the record before any
        // field is compared (CR-5.3, restoreOrContest).
        if (!onMaster.present() || onMaster.values().get(field) == null) {
            // Master's win is an absence: its record is gone, or it no longer
            // carries the field. Executing either means removing something on
            // the slave, and what a field's disappearance means belongs to
            // `deletions` (APL-3.3) (CR-16.2, CR-6.2).
            return UnresolvedBecause.MASTER_WINS_BY_ABSENCE;
        }
        if (slaveForbidden || !mapping.side(slave).writes(field)) {
            // The way out of master is closed on this record — by a skip rule,
            // by the polling flag, or by the receiving side declaring no write
            // for this field. What must not be done instead is carry the other
            // side's value because *its* direction is open (CR-7.2, CR-10).
            // `writes` is structural; the half of the question a record settles
            // is answered after the write (settledButNotCarried).
            return UnresolvedBecause.DIRECTION_SUPPRESSED;
        }
        return null;
    }

    /** What master does with one contested link field on this tick (LINK-14, CR-17). */
    enum LinkMasterStep {

        /** The way to the slave is closed: a residue, CR-7.2 as for a value. */
        SUPPRESSED,

        /** Master's set names records with no pair yet: wait for them (LINK-14.3). */
        WAIT_FOR_TARGETS,

        /**
         * The carrier row of this record already holds the slave's reading of
         * another field; decided on the next tick, once that row is written.
         */
        NEXT_TICK,

        /** Decided now: master's set is written over the slave's. */
        SETTLE
    }

    static LinkMasterStep linkMasterStep(
            String field,
            SideLabel slave,
            Directions directions,
            SelectionMapping mapping,
            SideLinks onMaster,
            SideLabel carrierSource) {

        if (directions.forbids(slave) || !mapping.side(slave).writes(field)) {
            return LinkMasterStep.SUPPRESSED;
        }
        if (!onMaster.awaitingOf(field).isEmpty()) {
            return LinkMasterStep.WAIT_FOR_TARGETS;
        }
        if (carrierSource == slave) {
            return LinkMasterStep.NEXT_TICK;
        }
        return LinkMasterStep.SETTLE;
    }

    // ----------------------------------------------------- the whole answer

    /**
     * One compared field: how the three corners compare, and what the tick does.
     *
     * @param snapshot the snapshot's hash of the field, or {@code null} where it
     *                 holds none — the values the outcome was computed from, as
     *                 hashes, so a decision taken over them can be told stale
     *                 later (D153)
     */
    public record ComparedField(
            String canonField,
            boolean link,
            ThreeWayOutcome outcome,
            FieldVerdict verdict,
            String snapshot,
            ComparedValue sideA,
            ComparedValue sideB) {
    }

    /**
     * Every compared field of a pair whose two sides were both read, with the
     * outcome of the comparison and the verdict the tick reaches — computed by
     * the same functions the tick acts on.
     *
     * @param nativeRecordOf the native record each side returned, which the skip
     *                       rules decide on
     */
    public static List<ComparedField> of(
            EntityPairSnapshot snapshot,
            SideState onA,
            SideState onB,
            SideLinks linksA,
            SideLinks linksB,
            Map<SideLabel, Map<String, List<String>>> rawLinks,
            SelectionMapping mapping,
            FlowConfigEnvelope envelope,
            Optional<SideLabel> master,
            Function<SideLabel, JsonNode> nativeRecordOf) {

        Objects.requireNonNull(snapshot, "snapshot");
        Set<String> excluded = ComparedFields.outsideTheComparison(mapping);
        Set<String> linkFields = ComparedFields.linkFieldsInTheComparison(mapping);
        Map<String, ThreeWayOutcome> every = SnapshotComparison.everyField(snapshot, onA, onB, excluded);
        Map<String, ThreeWayOutcome> moved = new LinkedHashMap<>();
        every.forEach((field, outcome) -> {
            if (!(outcome instanceof ThreeWayOutcome.InAgreement)) {
                moved.put(field, outcome);
            }
        });
        LinkChangeVerdict links = LinkComparison.of(snapshot, linksA, linksB,
                Map.of(SideLabel.A, onA.present(), SideLabel.B, onB.present()),
                rawLinks,
                linkFields,
                ComparedFields.linkFieldsMergedElementwise(mapping),
                mapping::carriesFrom,
                (side, field) -> mapping.side(side).writes(field));
        Plan plan = planOf(moved, onA, onB);
        Directions directions = directions(toDecide(plan, links), mapping, envelope, nativeRecordOf);
        boolean presented = !directions.everyDirectionForbidden();

        java.util.ArrayList<ComparedField> fields = new java.util.ArrayList<>();
        every.forEach((field, outcome) -> {
            Corners corners = cornersOfValue(snapshot, field, onA, onB);
            fields.add(new ComparedField(field, false, outcome,
                    valueVerdict(field, outcome, plan, directions, master, onA, onB, mapping, presented),
                    corners.snapshot().hash(), corners.a(), corners.b()));
        });
        for (String field : linkFields) {
            Corners corners = cornersOfLink(snapshot, field, onA, onB, linksA, linksB);
            ThreeWayOutcome outcome = ThreeWayComparison.compare(corners.snapshot(), corners.a(), corners.b());
            fields.add(new ComparedField(field, true, outcome,
                    linkVerdict(field, outcome, links, directions, master, mapping,
                            master.map(side -> side == SideLabel.A ? linksA : linksB).orElse(null),
                            presented),
                    corners.snapshot().hash(), corners.a(), corners.b()));
        }
        return List.copyOf(fields);
    }

    /**
     * The three corners of one field — what the comparison block shows and what
     * an operator's decision taken from it is checked against before anything
     * is destroyed (OCC-5, DEC-6, D153).
     *
     * <p>One statement for both readers: computed apart, the block and the
     * executor would part company on the first field where the two spellings
     * differ, and every decision would go stale on the way (D135).
     */
    public record Corners(ComparedValue snapshot, ComparedValue a, ComparedValue b) {

        /** Whether these corners are the ones an operator was shown, as hashes. */
        public boolean areTheOnesShown(String shownSnapshot, String shownA, String shownB) {
            return Objects.equals(snapshot.hash(), shownSnapshot)
                    && Objects.equals(a.hash(), shownA)
                    && Objects.equals(b.hash(), shownB);
        }
    }

    /** The corners of a value field. */
    public static Corners cornersOfValue(EntityPairSnapshot snapshot, String field, SideState onA, SideState onB) {
        return new Corners(ComparedValue.ofHash(snapshot.fieldHashes().get(field)),
                onA.valueOf(field), onB.valueOf(field));
    }

    /** The corners of a link field, the baseline unknown where the pair holds none (CANON-10). */
    public static Corners cornersOfLink(
            EntityPairSnapshot snapshot, String field, SideState onA, SideState onB,
            SideLinks linksA, SideLinks linksB) {

        ComparedValue base = snapshot.links().written()
                ? SideLinks.asCompared(snapshot.links().targetsOf(field))
                : ComparedValue.unknown();
        return new Corners(base, linksA.cornerOf(field, onA.present()), linksB.cornerOf(field, onB.present()));
    }

    private static FieldVerdict valueVerdict(
            String field,
            ThreeWayOutcome outcome,
            Plan plan,
            Directions directions,
            Optional<SideLabel> master,
            SideState onA,
            SideState onB,
            SelectionMapping mapping,
            boolean presented) {

        if (plan.deletions().contains(field)) {
            return new FieldVerdict.LeftToDeletions();
        }
        return switch (outcome) {
            case ThreeWayOutcome.InAgreement ignored -> new FieldVerdict.Nothing();
            case ThreeWayOutcome.Converged ignored -> new FieldVerdict.CatchUp();
            case ThreeWayOutcome.ChangedOnOneSide changed -> {
                SideLabel to = changed.side().other();
                FieldVerdict.Closure closure = directions.closed().get(to);
                if (closure != null) {
                    yield new FieldVerdict.NotCarried(changed.side(), to, closure);
                }
                if (!mapping.side(to).writes(field)) {
                    yield new FieldVerdict.NotCarried(changed.side(), to, FieldVerdict.Closure.NO_WRITE);
                }
                yield new FieldVerdict.Carry(changed.side(), to);
            }
            case ThreeWayOutcome.Diverged ignored -> {
                if (master.isEmpty()) {
                    yield new FieldVerdict.Residual(UnresolvedBecause.NO_MASTER_DECLARED, presented);
                }
                SideLabel masterSide = master.get();
                SideLabel slave = masterSide.other();
                UnresolvedBecause because = whyMasterCannotSettle(field,
                        masterSide == SideLabel.A ? onA : onB, directions.forbids(slave), slave, mapping);
                yield because == null
                        ? new FieldVerdict.ResolvedByMaster(masterSide, slave)
                        : new FieldVerdict.Residual(because, presented);
            }
        };
    }

    private static FieldVerdict linkVerdict(
            String field,
            ThreeWayOutcome outcome,
            LinkChangeVerdict links,
            Directions directions,
            Optional<SideLabel> master,
            SelectionMapping mapping,
            SideLinks onMaster,
            boolean presented) {

        if (links.unbaselined().contains(field)) {
            return new FieldVerdict.Residual(UnresolvedBecause.NO_LINK_BASELINE, presented);
        }
        if (links.contested().contains(field)) {
            if (master.isEmpty()) {
                return new FieldVerdict.Residual(UnresolvedBecause.NO_MASTER_DECLARED, presented);
            }
            SideLabel slave = master.get().other();
            return switch (linkMasterStep(field, slave, directions, mapping, onMaster, links.source())) {
                case SUPPRESSED -> new FieldVerdict.Residual(UnresolvedBecause.DIRECTION_SUPPRESSED, presented);
                case WAIT_FOR_TARGETS -> new FieldVerdict.MasterWaits();
                case NEXT_TICK, SETTLE -> new FieldVerdict.ResolvedByMaster(master.get(), slave);
            };
        }
        if (links.carry().containsKey(field)) {
            SideLabel to = links.source().other();
            FieldVerdict.Closure closure = directions.closed().get(to);
            return closure == null
                    ? new FieldVerdict.Carry(links.source(), to)
                    : new FieldVerdict.NotCarried(links.source(), to, closure);
        }
        if (links.uncarriable().contains(field)
                && outcome instanceof ThreeWayOutcome.ChangedOnOneSide changed) {
            return new FieldVerdict.NotCarried(
                    changed.side(), changed.side().other(), FieldVerdict.Closure.NO_WRITE);
        }
        if (links.settled().containsKey(field)
                || links.establish().isPresent()) {
            return new FieldVerdict.CatchUp();
        }
        return new FieldVerdict.Nothing();
    }
}
