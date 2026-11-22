package org.tasksyncronizer.core.conflictconsole;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jooq.DSLContext;
import org.jooq.JSONB;
import org.jooq.Record2;
import org.tasksyncronizer.core.canon.EntityPairSnapshot;
import org.tasksyncronizer.core.canon.EntityPairSnapshotRepository;
import org.tasksyncronizer.core.changeapplication.CarriedPair;
import org.tasksyncronizer.core.changeapplication.ComparedFields;
import org.tasksyncronizer.core.changeapplication.FieldVerdict;
import org.tasksyncronizer.core.changeapplication.SideLinks;
import org.tasksyncronizer.core.changeapplication.SideState;
import org.tasksyncronizer.core.changeapplication.SnapshotComparison;
import org.tasksyncronizer.core.changeapplication.ThreeWayOutcome;
import org.tasksyncronizer.core.changeapplication.TickVerdict;
import org.tasksyncronizer.core.conflictresolution.MasterSettings;
import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.jooq.tables.records.EntityPairRecord;
import org.tasksyncronizer.core.links.LinkResolver;
import org.tasksyncronizer.core.mapping.CanonComputation;
import org.tasksyncronizer.core.mapping.CrossFlowValueSource;
import org.tasksyncronizer.core.mapping.MappingComputer;
import org.tasksyncronizer.core.mapping.MappingExpressionException;
import org.tasksyncronizer.core.mapping.SelectionMapping;
import org.tasksyncronizer.core.pair.PairState;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.tasksyncronizer.core.jooq.tables.EntityPair.ENTITY_PAIR;
import static org.tasksyncronizer.core.jooq.tables.Flow.FLOW;

/**
 * The comparison block of the pair card: the two live answers canonized through
 * the flow's own mapping and compared against the stored snapshot by the same
 * functions the tick acts on (OCC-5, D135).
 *
 * <p><b>Nothing here writes</b> (INSP-14): not to an external system, not to
 * {@code entity_pair}, not to the incident store. The tick canonizes and files
 * what the mapping could not resolve; this canonizes and drops it, because the
 * incident is the tick's to raise. It takes no flow advisory lock (D34): a read
 * beside a running tick sees the snapshot that tick has committed or the one
 * before it, and both are honest answers about a moment.
 */
public final class PairComparisons implements ComparisonOfALiveRead {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final DSLContext dsl;
    private final LinkResolver links;
    private final ComparisonRegistries registries;
    private final MappingComputer computer;

    public PairComparisons(
            DSLContext dsl, LinkResolver links, ComparisonRegistries registries,
            CrossFlowValueSource lookups) {

        this.dsl = Objects.requireNonNull(dsl, "dsl");
        this.links = Objects.requireNonNull(links, "links");
        this.registries = Objects.requireNonNull(registries, "registries");
        this.computer = new MappingComputer(Objects.requireNonNull(lookups, "lookups"));
    }

    @Override
    public PairComparison of(
            UUID pairId, Map<SideLabel, ExternalEntity> answered, Map<SideLabel, String> unanswered) {

        Objects.requireNonNull(pairId, "pairId");
        if (!unanswered.isEmpty()) {
            // A side that refused or did not answer is named, and nothing is
            // compared against it: a missing corner read as a value would show
            // every field as moved by the other side (OCC-5.3). A side that
            // answered with no record is the deletion path's question about the
            // record, taken before any field is compared (DEL-7, RST-2).
            boolean onlyEmpty = unanswered.values().stream().allMatch("EMPTY_ANSWER"::equals);
            if (!onlyEmpty) {
                return PairComparison.notCompared("SIDE_NOT_READ", unanswered);
            }
            if (answered.size() != 1) {
                return PairComparison.notCompared("RECORD_NOT_SERVED", unanswered);
            }
        }
        Optional<Record2<EntityPairRecord, JSONB>> row = dsl
                .select(ENTITY_PAIR, FLOW.CONFIG)
                .from(ENTITY_PAIR)
                .join(FLOW).on(FLOW.ID.eq(ENTITY_PAIR.FLOW_ID))
                .where(ENTITY_PAIR.ID.eq(pairId))
                .fetchOptional();
        if (row.isEmpty()) {
            return PairComparison.notCompared("NO_SUCH_PAIR", Map.of());
        }
        EntityPairRecord pair = row.get().value1();
        EntityPairSnapshot snapshot = EntityPairSnapshotRepository.fromRow(pair);
        if (snapshot.canonVersion() == 0) {
            return PairComparison.notCompared("NO_SNAPSHOT", Map.of());
        }
        JsonNode document = documentOf(row.get().value2());
        FlowConfigEnvelope envelope;
        SelectionMapping mapping;
        try {
            envelope = FlowConfigEnvelope.of(document);
            if (!envelope.selections().contains(pair.getSelection())) {
                return PairComparison.notCompared("NO_SUCH_SELECTION", Map.of());
            }
            mapping = SelectionMapping.of(envelope, pair.getSelection());
        } catch (IllegalArgumentException | MappingExpressionException e) {
            return PairComparison.notCompared("MAPPING_UNREADABLE", Map.of());
        }

        if (!unanswered.isEmpty()) {
            // One side gone, the other read. Nothing is compared field by
            // field — what the tick does is the deletion and restore paths'
            // decision about the record — but the survivor is canonized and
            // hashed the way the executor of a carried deletion hashes it, so
            // that a decision taken from this block carries what it was shown
            // (DEC-6).
            SideLabel survivor = answered.keySet().iterator().next();
            CanonComputation canon = computer.canonOf(mapping.side(survivor), answered.get(survivor),
                    registries.users(envelope, survivor), registries.enums(envelope, survivor));
            SideState surviving = SideState.of(survivor,
                    SideState.readableFieldsOf(mapping.side(survivor)), canon.values());
            return PairComparison.recordNotServed(unanswered, pair.getState(), survivor,
                    SnapshotComparison.stateHash(surviving, ComparedFields.outsideTheDeletionCheck(mapping)));
        }
        Set<String> linkFields = ComparedFields.linkFieldsInTheComparison(mapping);
        Map<SideLabel, SideState> states = new EnumMap<>(SideLabel.class);
        Map<SideLabel, SideLinks> sideLinks = new EnumMap<>(SideLabel.class);
        Map<SideLabel, Map<String, List<String>>> raw = new EnumMap<>(SideLabel.class);
        for (SideLabel side : SideLabel.values()) {
            ExternalEntity entity = answered.get(side);
            Set<String> reads = SideState.readableFieldsOf(mapping.side(side));
            Set<String> linkReads = new LinkedHashSet<>(reads);
            linkReads.retainAll(linkFields);
            if (entity == null || entity.deleted()) {
                states.put(side, SideState.deleted(side, reads));
                sideLinks.put(side, SideLinks.noneOf(side, linkReads));
                raw.put(side, Map.of());
                continue;
            }
            CanonComputation canon = computer.canonOf(mapping.side(side), entity,
                    registries.users(envelope, side), registries.enums(envelope, side));
            Map<String, List<String>> sideRaw = new LinkedHashMap<>();
            canon.links().forEach((field, targets) -> {
                if (linkFields.contains(field)) {
                    sideRaw.put(field, targets);
                }
            });
            states.put(side, SideState.of(side, reads, canon.values()));
            raw.put(side, sideRaw);
            sideLinks.put(side, SideLinks.fromClassified(side,
                    links.classify(dsl, pair.getFlowId(), side, sideRaw), linkReads));
        }

        Optional<SideLabel> master = MasterSettings.from(document);
        List<TickVerdict.ComparedField> compared = TickVerdict.of(snapshot,
                states.get(SideLabel.A), states.get(SideLabel.B),
                sideLinks.get(SideLabel.A), sideLinks.get(SideLabel.B), raw,
                mapping, envelope, master,
                side -> answered.containsKey(side) ? answered.get(side).nativePayload() : null);

        List<PairComparison.Row> rows = new ArrayList<>();
        compared.forEach(field -> rows.add(rowOf(field)));
        PairState state = PairState.valueOf(pair.getState());
        return new PairComparison(PairComparison.Status.COMPARED, null, Map.of(), state.name(),
                CarriedPair.mayBeCarriedTo(state), master.orElse(null), rows, null, null);
    }

    private static PairComparison.Row rowOf(TickVerdict.ComparedField field) {
        SideLabel movedSide = field.outcome() instanceof ThreeWayOutcome.ChangedOnOneSide changed
                ? changed.side() : null;
        String outcome = switch (field.outcome()) {
            case ThreeWayOutcome.InAgreement ignored -> "IN_AGREEMENT";
            case ThreeWayOutcome.ChangedOnOneSide ignored -> "CHANGED_ON_ONE_SIDE";
            case ThreeWayOutcome.Converged ignored -> "CONVERGED";
            case ThreeWayOutcome.Diverged ignored -> "DIVERGED";
        };
        String verdict;
        SideLabel from = null;
        SideLabel to = null;
        String because = null;
        String closure = null;
        boolean presented = false;
        switch (field.verdict()) {
            case FieldVerdict.Nothing ignored -> verdict = "NOTHING";
            case FieldVerdict.Carry carry -> {
                verdict = "CARRY";
                from = carry.from();
                to = carry.to();
            }
            case FieldVerdict.NotCarried notCarried -> {
                verdict = "NOT_CARRIED";
                from = notCarried.from();
                to = notCarried.to();
                closure = notCarried.why().name();
            }
            case FieldVerdict.CatchUp ignored -> verdict = "CATCH_UP";
            case FieldVerdict.LeftToDeletions ignored -> verdict = "LEFT_TO_DELETIONS";
            case FieldVerdict.ResolvedByMaster resolved -> {
                verdict = "RESOLVED_BY_MASTER";
                from = resolved.master();
                to = resolved.to();
            }
            case FieldVerdict.MasterWaits ignored -> verdict = "MASTER_WAITS";
            case FieldVerdict.Residual residual -> {
                verdict = "RESIDUAL";
                because = residual.because().errorType();
                presented = residual.presented();
            }
        }
        return new PairComparison.Row(field.canonField(), field.link(), outcome, movedSide, verdict,
                from, to, because, closure, presented, field.snapshot(),
                field.sideA().hash(), field.sideA().known(),
                field.sideB().hash(), field.sideB().known());
    }

    private static JsonNode documentOf(JSONB config) {
        if (config == null || config.data() == null) {
            return MAPPER.createObjectNode();
        }
        try {
            return MAPPER.readTree(config.data());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
