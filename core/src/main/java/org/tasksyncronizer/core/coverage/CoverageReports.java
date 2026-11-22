package org.tasksyncronizer.core.coverage;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jooq.DSLContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tasksyncronizer.core.flowadmin.FlowConfigRevision;
import org.tasksyncronizer.core.flowadmin.FlowConfigRevisionRepository;
import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.flowconfig.StoredFlowConfig;
import org.tasksyncronizer.core.mapping.CanonFieldDeclaration;
import org.tasksyncronizer.core.mapping.CrossFlowValueSource;
import org.tasksyncronizer.core.mapping.EnumDictionary;
import org.tasksyncronizer.core.mapping.EnumMappings;
import org.tasksyncronizer.core.mapping.SelectionMapping;
import org.tasksyncronizer.core.mapping.SideMapping;
import org.tasksyncronizer.core.mapping.UnmappedPolicy;
import org.tasksyncronizer.core.mapping.UserIdentityResolver;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Reads an enumeration's accumulation and answers which of it is uncovered —
 * <b>now</b> (COV-4, COV-5, COV-14, COV-17).
 *
 * <p>The verdict is taken here and not by the pass, and that is the whole shape
 * of the capability. The dictionary a tick loads does not outlive that tick
 * (ENM-9), so verdicts taken page by page would be several dictionaries'
 * answers stitched together with nothing to tell them apart; and a correction
 * made to the dictionary has to show without enumerating the selection again,
 * because "corrected it, looked at what is left" is the cycle a dictionary is
 * corrected for (ENM-7).
 *
 * <p>It writes nothing at all — not even the accumulation, which is the pass's.
 */
public final class CoverageReports {

    private static final Logger LOG = LoggerFactory.getLogger(CoverageReports.class);

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final DSLContext dsl;
    private final FlowConfigRepository configs;
    private final CoveragePassRepository passes;
    private final CoverageUsers users;
    private final CoverageDictionaries dictionaries;
    private final CrossFlowValueSource lookups;
    private final int valueRows;
    /**
     * The saved history, read only — for the document a pass was computed
     * against once the flow's own has moved on (COV-20, COV-3). Its clock
     * stamps a save and is never consulted by a read.
     */
    private final FlowConfigRevisionRepository revisions =
            new FlowConfigRevisionRepository(java.time.Clock.systemUTC());

    public CoverageReports(
            DSLContext dsl,
            FlowConfigRepository configs,
            CoveragePassRepository passes,
            CoverageUsers users,
            CoverageDictionaries dictionaries,
            CrossFlowValueSource lookups,
            int valueRows) {

        this.dsl = Objects.requireNonNull(dsl, "dsl");
        this.configs = Objects.requireNonNull(configs, "configs");
        this.passes = Objects.requireNonNull(passes, "passes");
        this.users = Objects.requireNonNull(users, "users");
        this.dictionaries = Objects.requireNonNull(dictionaries, "dictionaries");
        this.lookups = Objects.requireNonNull(lookups, "lookups");
        if (valueRows <= 0) {
            throw new IllegalArgumentException("a report reading no value at all is not a report");
        }
        this.valueRows = valueRows;
    }

    /**
     * The coverage of one unit, or why there is none.
     *
     * <p>The selection is checked here for the same reason an enumeration
     * checks it (COV-3): a finished pass releases the document (COV-13.3), so
     * renaming or dropping the selection afterwards is ordinary, and the pass
     * row outlives it. Unchecked, {@code SelectionMapping.of} raises and the
     * operator gets an internal error about a rename the platform allowed.
     */
    public CoverageReading of(CoverageUnit unit) {
        Objects.requireNonNull(unit, "unit");
        Optional<CoveragePass> stored = passes.find(dsl, unit);
        if (stored.isEmpty()) {
            return new CoverageReading.Refused(new CoverageOutcome.NoCoverageResult(unit));
        }
        CoveragePass pass = stored.get();
        Optional<StoredFlowConfig> config = configs.find(dsl, unit.flowId());
        if (config.isEmpty()) {
            return new CoverageReading.Refused(new CoverageOutcome.NotConfigured(unit.flowId()));
        }
        FlowConfigEnvelope envelope = FlowConfigEnvelope.of(config.get().document());
        if (!envelope.selections().contains(unit.selection())) {
            return new CoverageReading.Refused(
                    new CoverageOutcome.UnknownSelection(unit.selection()));
        }
        SelectionMapping mapping = SelectionMapping.of(envelope, unit.selection());
        Correspondences correspondences = correspondencesOf(envelope, mapping, unit);

        List<CoverageRow> uncovered = new ArrayList<>();
        List<CoverageRow> absences = new ArrayList<>();
        List<CoverageRow> sites = new ArrayList<>();
        int values = 0;
        for (CoverageRow row : passes.accumulated(dsl, pass.id(), valueRows)) {
            switch (row.form()) {
                case FIELD_ABSENT -> absences.add(row);
                case DOCUMENT_SITE -> sites.add(row);
                default -> {
                    values++;
                    if (!correspondences.covers(row)) {
                        uncovered.add(row);
                    }
                }
            }
        }
        return new CoverageReading.Read(new CoverageReport(
                unit,
                pass.configVersion(),
                pass.startedAt(),
                pass.completedAt(),
                pass.enumerationComplete(),
                pass.recordsEnumerated(),
                pass.recordsSkipped(),
                pass.recordsUnmappable(),
                passes.accumulatedValueCount(dsl, pass.id()),
                values,
                List.copyOf(uncovered),
                List.copyOf(absences),
                List.copyOf(sites),
                fieldsSubstitutingADefault(mapping, unit),
                caveatsOf(unit, pass, config.get())));
    }

    /**
     * The four caveats every report says (COV-17), and the fifth where the
     * side enumerated is not polled (COV-20).
     *
     * <p>The flag is read from the document the pass was computed against
     * (COV-3), not from whatever the flow holds now: a finished pass releases
     * the document (COV-13.3), turning polling back on is the ordinary next
     * edit, and the report says nothing about that later document. The stored
     * one when the versions agree; otherwise the saved history, which the save
     * path fills on every accepted save. A version the history does not hold
     * says nothing, because nothing is known about it.
     */
    private List<CoverageCaveat> caveatsOf(CoverageUnit unit, CoveragePass pass, StoredFlowConfig current) {
        List<CoverageCaveat> caveats = new ArrayList<>(List.of(
                CoverageCaveat.SAYS_NOTHING_ABOUT_WHETHER_THE_PATCH_IS_ACCEPTED,
                CoverageCaveat.SPEAKS_OF_THE_DATA_AT_THE_TIME_OF_THE_PASS,
                CoverageCaveat.COVERS_ONLY_THE_DECLARED_SCOPE,
                CoverageCaveat.COVERAGE_IS_NOT_CORRECTNESS));
        Optional<JsonNode> computedAgainst = current.version() == pass.configVersion()
                ? Optional.of(current.document())
                : revisions.find(dsl, unit.flowId(), pass.configVersion()).map(FlowConfigRevision::document);
        if (computedAgainst.filter(document -> !FlowConfigEnvelope.polled(document, unit.side())).isPresent()) {
            caveats.add(CoverageCaveat.SIDE_IS_NOT_POLLED);
        }
        return List.copyOf(caveats);
    }

    /**
     * What both sides resolve through, as they stand at this moment — the
     * document's inline correspondences with the pair's dictionary behind them,
     * and the identity registry (MAP-3, D136).
     */
    private record Correspondences(
            Map<SideLabel, EnumMappings> enums,
            Map<SideLabel, UserIdentityResolver> identities,
            CrossFlowValueSource lookups) {

        boolean covers(CoverageRow row) {
            return switch (row.form()) {
                case ENUM_VALUE -> enums.get(row.side())
                        .covers(row.canonField(), row.nativeValue(), row.reversed());
                case USER_IDENTIFIER -> {
                    UserIdentityResolver registry = identities.get(row.side());
                    yield (row.reversed()
                            ? registry.toNative(row.nativeValue(), row.detail())
                            : registry.resolve(row.nativeValue(), row.detail())).isPresent();
                }
                case LOOKUP_KEY -> coversLookup(row);
                // Nothing else in this switch can say "I could not tell", and
                // that is deliberate: see coversLookup.
                // An absence and a document site are not values and are never
                // asked this: they are answers in their own right, and folded
                // into "uncovered" they would read as correspondences nobody
                // recorded.
                case FIELD_ABSENT, DOCUMENT_SITE -> true;
            };
        }

        private boolean coversLookup(CoverageRow row) {
            String[] address = row.detail().split("/", 3);
            if (address.length < 3) {
                return false;
            }
            try {
                return lookups.valueOf(address[0], address[1], address[2],
                        MAPPER.readTree(row.nativeValue())).isPresent();
            } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
                // A key that will not parse back is a defect of the
                // accumulation and never an uncovered value — the accumulation
                // now keeps a key too long for the store out altogether, so
                // this is reachable only by a row an older pass left behind.
                // Raised, as it was, it made every read of that report answer
                // 500 for the life of the pass, with cancelling it — losing
                // the whole enumeration — the only way out. Left out of the
                // uncovered list instead, and said in the log: "uncovered"
                // about it would send an operator to fix a correspondence that
                // has nothing wrong with it.
                LOG.warn("Coverage: a cross-flow key accumulated for {} does not parse back as"
                                + " JSON ({}); it is left out of the report",
                        row.detail(), e.getClass().getSimpleName());
                return true;
            }
        }
    }

    private Correspondences correspondencesOf(
            FlowConfigEnvelope envelope, SelectionMapping mapping, CoverageUnit unit) {

        Map<SideLabel, EnumMappings> enums = new EnumMap<>(SideLabel.class);
        Map<SideLabel, UserIdentityResolver> identities = new EnumMap<>(SideLabel.class);
        for (SideLabel side : SideLabel.values()) {
            EnumDictionary dictionary = dictionaries.forSide(envelope, side);
            enums.put(side, mapping.side(side).enums().behind(dictionary));
            identities.put(side, users.forSide(envelope, side));
        }
        return new Correspondences(enums, identities, lookups);
    }

    /**
     * The canonical fields whose unmapped policy substitutes a value (D26, D70).
     *
     * <p>Named because such a field is the one blind spot this capability
     * cannot close from either side: at a running flow it raises no incident,
     * and coverage is not computed for a running flow at all (COV-18.2). Read
     * from both sides, since either may declare one.
     */
    private static List<String> fieldsSubstitutingADefault(
            SelectionMapping mapping, CoverageUnit unit) {

        List<String> fields = new ArrayList<>();
        for (SideLabel side : List.of(unit.side(), unit.side().other())) {
            SideMapping sideMapping = mapping.side(side);
            for (CanonFieldDeclaration declaration : sideMapping.declarations()) {
                if (declaration.onUnmapped() != null
                        && declaration.onUnmapped().kind() == UnmappedPolicy.Kind.DEFAULT_VALUE
                        && !fields.contains(declaration.canonField())) {
                    fields.add(declaration.canonField());
                }
            }
        }
        return List.copyOf(fields);
    }
}
