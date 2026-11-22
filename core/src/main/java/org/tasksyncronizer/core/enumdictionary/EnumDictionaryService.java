package org.tasksyncronizer.core.enumdictionary;

import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.jooq.DSLContext;
import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.mapping.EnumDeclarations;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * The programmatic entry point to the enum dictionary: recording a value,
 * correcting one, and removing one or all of a canonical field's.
 *
 * <p>Shaped the way {@code UserMappingService} is, and for the same reason: the
 * operator surface does not exist yet, so this is a bean called from inside the
 * process — deliberately shaped so a console later stands <em>in front of</em>
 * it rather than beside it.
 *
 * <p><b>The path around it is named rather than pretended away</b> (ENM-10).
 * Filling a dictionary of nine hundred area paths will in practice be a script
 * writing rows directly, and there ENM-7 and ENM-8 do not apply — the rules
 * below live here and nowhere else. What does hold on that path is
 * reversibility, because that is held by the store's own unique indexes
 * (ENM-3), which is exactly why it was put there.
 *
 * <p>Binds its {@link DSLContext} at construction, unlike everything that
 * touches {@code entity_pair}. The dictionary belongs to a pair of systems and
 * is shared by every flow spanning it, so a write takes no flow advisory lock —
 * D34's third stated exception, and here for the sharper form of the same
 * reason: with several flows over one pair, no single flow's lock would even be
 * the right one to take.
 */
public final class EnumDictionaryService {

    private static final Logger LOG = LoggerFactory.getLogger(EnumDictionaryService.class);

    private final DSLContext dsl;
    private final EnumDictionaryRepository repository;
    private final ConfiguredFlows flows;
    private final Clock clock;

    public EnumDictionaryService(
            DSLContext dsl, EnumDictionaryRepository repository, ConfiguredFlows flows, Clock clock) {
        this.dsl = Objects.requireNonNull(dsl, "dsl");
        this.repository = Objects.requireNonNull(repository, "repository");
        this.flows = Objects.requireNonNull(flows, "flows");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * Records one value of one canonical field (ENM-7).
     *
     * <p>Allowed while flows over the pair are running, which is the whole
     * point of the dictionary: a value that has just appeared in the external
     * system reaches a working synchronization on the next tick, rather than
     * waiting for stop → replace the document → start (D127). Nothing already
     * paired is touched by it — the value is entering the canon for the first
     * time.
     *
     * @throws EnumDictionaryEditRefusedException if a stored document of this
     * pair declares the same canonical field's correspondences inline (MAP-3.9)
     */
    public void add(ConnectorPair pair, String canonField, EnumDictionaryEntry entry) {
        Objects.requireNonNull(pair, "pair");
        Objects.requireNonNull(canonField, "canonField");
        Objects.requireNonNull(entry, "entry");

        List<ConfiguredFlow> spanning = flowsOver(pair);
        refuseIfDeclaredInline(pair, canonField, spanning);
        repository.insert(dsl, pair, canonField, entry, clock.instant());
        LOG.info("Recorded '{}' = '{}' / '{}' for '{}' in {}",
                entry.canonValue(), entry.nativeFirst(), entry.nativeSecond(), canonField, pair);
    }

    /**
     * Replaces what one system's {@code nativeValue} stands for (ENM-8).
     *
     * @param connector which system {@code nativeValue} belongs to, so the row
     *                  is addressed by the half an operator has in hand
     * @return how many rows were rewritten — zero when nothing carried that
     * native value, which is the answer a mistyped value or the wrong half of
     * the pair produces and is otherwise indistinguishable from a correction
     * that landed. Returned rather than only logged, because the surface this
     * method is shaped for (ENM-10) would otherwise show a successful edit
     * @throws EnumDictionaryEditRefusedException while any flow over this pair
     * is active, or if a stored document declares the field inline
     */
    public int change(
            ConnectorPair pair, String canonField, String nativeValue, String connector,
            EnumDictionaryEntry replacement) {

        Objects.requireNonNull(pair, "pair");
        Objects.requireNonNull(replacement, "replacement");

        List<ConfiguredFlow> spanning = flowsOver(pair);
        refuseIfAnyIsActive(pair, "a value cannot be changed", spanning);
        refuseIfDeclaredInline(pair, canonField, spanning);
        int changed = repository.update(
                dsl, pair, canonField, nativeValue, connector, replacement, clock.instant());
        report("Changed", changed, canonField, nativeValue, connector, pair);
        return changed;
    }

    /**
     * Removes the value one system spells {@code nativeValue} (ENM-8).
     *
     * @return how many rows were removed; zero means nothing carried that
     * native value, for the reasons {@link #change} states
     * @throws EnumDictionaryEditRefusedException while any flow over this pair
     * is active
     */
    public int remove(ConnectorPair pair, String canonField, String nativeValue, String connector) {
        Objects.requireNonNull(pair, "pair");

        refuseIfAnyIsActive(pair, "a value cannot be removed", flowsOver(pair));
        int removed = repository.delete(dsl, pair, canonField, nativeValue, connector);
        report("Removed", removed, canonField, nativeValue, connector, pair);
        return removed;
    }

    /**
     * Removes every value this pair records for one canonical field (ENM-8.2).
     *
     * <p>Refused while a stored document still declares that field as
     * {@code kind: enum}, whether or not any flow is running: such a document
     * takes its correspondences from here, and clearing them leaves every
     * record carrying the field with nothing to resolve through.
     */
    public int removeField(ConnectorPair pair, String canonField) {
        Objects.requireNonNull(pair, "pair");
        Objects.requireNonNull(canonField, "canonField");

        List<ConfiguredFlow> spanning = flowsOver(pair);
        refuseIfAnyIsActive(pair, "a canonical field cannot be cleared", spanning);

        List<UUID> relying = spanning.stream()
                .filter(flow -> EnumDeclarations.enumFields(flow.document()).contains(canonField))
                .map(ConfiguredFlow::id)
                .toList();
        if (!relying.isEmpty()) {
            throw EnumDictionaryEditRefusedException.documentReliesOnIt(canonField, relying);
        }
        int removed = repository.deleteField(dsl, pair, canonField);
        LOG.info("Cleared '{}' in {} — {} value(s)", canonField, pair, removed);
        return removed;
    }

    /** Every value this pair records for one canonical field. */
    public List<EnumDictionaryEntry> valuesOf(ConnectorPair pair, String canonField) {
        return repository.entriesOf(dsl, pair, canonField);
    }

    /** The canonical field codes this pair records any value for. */
    public Set<String> fieldsOf(ConnectorPair pair) {
        return repository.canonFieldsOf(dsl, pair);
    }

    /**
     * What an edit did, at a level that matches whether it did anything.
     *
     * <p>An edit matching no row is not a failure — nothing about the store
     * makes it one, and {@code remove} of a value already gone is a no-op an
     * operator may legitimately repeat — but it is the shape a typo in the
     * native value, or the wrong half of the pair named, always takes. Logged at
     * {@code WARN} so it is visible without a surface, and returned so a surface
     * does not have to read the log.
     */
    private static void report(
            String what, int rows, String canonField, String nativeValue, String connector,
            ConnectorPair pair) {

        if (rows == 0) {
            LOG.warn("{} nothing: {} records no '{}' spelled '{}' by '{}'",
                    what, pair, canonField, nativeValue, connector);
            return;
        }
        LOG.info("{} {} value(s) of '{}' in {}", what, rows, canonField, pair);
    }

    /**
     * The flows of this deployment whose two sides name both connectors of
     * {@code pair}.
     *
     * <p>Read out of the documents rather than asked of the port: which
     * connectors a flow spans is written in its envelope, and the pair is
     * normalized here so that a flow putting the same connector under either
     * side label is recognized as the same pair (ENM-6.1).
     */
    private List<ConfiguredFlow> flowsOver(ConnectorPair pair) {
        List<ConfiguredFlow> spanning = new ArrayList<>();
        for (ConfiguredFlow flow : flows.all(dsl)) {
            if (pair.equals(pairOf(flow.document()))) {
                spanning.add(flow);
            }
        }
        return spanning;
    }

    /**
     * @return the pair a document spans, or {@code null} for a document whose
     * envelope cannot be read or whose two sides name one connector — neither
     * addresses a pair dictionary, so neither can be affected by this edit
     */
    private static ConnectorPair pairOf(JsonNode document) {
        try {
            return ConnectorPair.of(
                    FlowConfigEnvelope.connectorOf(document, SideLabel.A),
                    FlowConfigEnvelope.connectorOf(document, SideLabel.B));
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static void refuseIfAnyIsActive(
            ConnectorPair pair, String what, List<ConfiguredFlow> spanning) {

        List<UUID> active = spanning.stream()
                .filter(ConfiguredFlow::active)
                .map(ConfiguredFlow::id)
                .toList();
        if (!active.isEmpty()) {
            throw EnumDictionaryEditRefusedException.flowsAreActive(pair, what, active);
        }
    }

    private static void refuseIfDeclaredInline(
            ConnectorPair pair, String canonField, List<ConfiguredFlow> spanning) {

        List<UUID> declaring = spanning.stream()
                .filter(flow -> EnumDeclarations.declaredInline(flow.document()).contains(canonField))
                .map(ConfiguredFlow::id)
                .toList();
        if (!declaring.isEmpty()) {
            throw EnumDictionaryEditRefusedException.declaredInline(pair, canonField, declaring);
        }
    }
}
