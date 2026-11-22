package org.tasksyncronizer.core.coverage;

import com.fasterxml.jackson.databind.JsonNode;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tasksyncronizer.core.connector.Connector;
import org.tasksyncronizer.core.connector.ConnectorException;
import org.tasksyncronizer.core.connector.CredentialRefusedException;
import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.connector.FieldKind;
import org.tasksyncronizer.core.connector.Page;
import org.tasksyncronizer.core.connector.PageCursor;
import org.tasksyncronizer.core.connector.PermissionDeniedException;
import org.tasksyncronizer.core.connector.ScopeDescriptor;
import org.tasksyncronizer.core.dryrun.DocumentPointers;
import org.tasksyncronizer.core.dryrun.MappingDirection;
import org.tasksyncronizer.core.flowconfig.Direction;
import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.flowconfig.StoredFlowConfig;
import org.tasksyncronizer.core.initialload.Connectors;
import org.tasksyncronizer.core.mapping.CanonComputation;
import org.tasksyncronizer.core.mapping.CrossFlowValueSource;
import org.tasksyncronizer.core.mapping.EnumDictionary;
import org.tasksyncronizer.core.mapping.FieldComputation;
import org.tasksyncronizer.core.mapping.MappedField;
import org.tasksyncronizer.core.mapping.MappingComputer;
import org.tasksyncronizer.core.mapping.MappingEntry;
import org.tasksyncronizer.core.mapping.MappingOutcome;
import org.tasksyncronizer.core.mapping.ResolutionContext;
import org.tasksyncronizer.core.mapping.SelectionMapping;
import org.tasksyncronizer.core.mapping.SideMapping;
import org.tasksyncronizer.core.mapping.SkipDecision;
import org.tasksyncronizer.core.mapping.UserIdentityResolver;
import org.tasksyncronizer.core.selection.FlowSelection;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Enumerates one side of one selection, page by page, and accumulates what it
 * met — writing nothing but its own accumulation (COV-1, COV-2, COV-11).
 *
 * <p><b>An operator's action and not a flow's job.</b> A job kind is scheduled
 * only for an active flow (FA-1), which is exactly the flow this answer is not
 * wanted for: coverage is asked about before a flow is ever started. Scheduling
 * one past {@code FlowActivation} would mean a second scheduler, which is
 * forbidden outright — and a report on a timer would page somebody else's system
 * on every interval, spending reads nobody asked for.
 *
 * <p><b>It takes no advisory lock</b> (D34, COV-2.2), and not because the lock
 * would be the wrong one: it mutates no {@code entity_pair} row at all. The lock
 * is held for a whole job, so a pass that took it would queue behind the flow's
 * own cycle — and the flow it is asked about is stopped anyway.
 *
 * <p><b>It has no computation of its own.</b> Canonizing and the creation draft
 * are {@link MappingComputer}'s, which is what the transfer runs (D135): a
 * second, "just for the report" computation would not diverge when someone
 * edited it — it would diverge on the first record where nobody could tell any
 * more. What this adds is what the computation cannot know: which values were
 * <em>asked</em> about, and where in the document each choice was written.
 */
public final class MappingCoverage {

    private static final Logger LOG = LoggerFactory.getLogger(MappingCoverage.class);

    /** The one scope every flow is enumerated under, shared with every other cursor. */
    public static final String DEFAULT_SCOPE = "default";

    /**
     * The enumeration reads from the beginning of time (COV-2).
     *
     * <p>Through {@code listChanged} and deliberately not {@code listIds}: the
     * report needs values, that is, a record's payload, and enumerating
     * identifiers would mean one addressed read per record — the read volume of
     * a full reload for a report. {@code listIds} stays what it was introduced
     * for, enumerating identities for reconciliation.
     */
    private static final Instant FROM_THE_BEGINNING = Instant.EPOCH;

    private final DSLContext dsl;
    private final FlowConfigRepository configs;
    private final CoveragePassRepository passes;
    private final Connectors connectors;
    private final RunningFlows running;
    private final CoverageUsers users;
    private final CoverageDictionaries dictionaries;
    private final CrossFlowValueSource lookups;
    private final CoverageBudget budget;
    private final Clock clock;

    public MappingCoverage(
            DSLContext dsl,
            FlowConfigRepository configs,
            CoveragePassRepository passes,
            Connectors connectors,
            RunningFlows running,
            CoverageUsers users,
            CoverageDictionaries dictionaries,
            CrossFlowValueSource lookups,
            CoverageBudget budget,
            Clock clock) {

        this.dsl = Objects.requireNonNull(dsl, "dsl");
        this.configs = Objects.requireNonNull(configs, "configs");
        this.passes = Objects.requireNonNull(passes, "passes");
        this.connectors = Objects.requireNonNull(connectors, "connectors");
        this.running = Objects.requireNonNull(running, "running");
        this.users = Objects.requireNonNull(users, "users");
        this.dictionaries = Objects.requireNonNull(dictionaries, "dictionaries");
        this.lookups = Objects.requireNonNull(lookups, "lookups");
        this.budget = Objects.requireNonNull(budget, "budget");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /** What one page of this enumeration costs at most, before it is spent (COV-2). */
    public CoverageBudget budget() {
        return budget;
    }

    /**
     * Begins an enumeration of {@code unit}, replacing whatever the last one of
     * the same unit left behind (COV-14.2).
     *
     * <p>Refused for a running flow, and the refusal is the capability's own
     * rather than a deployment's caution (COV-18): a running flow reports an
     * unmapped value on its own, as an incident about that value, and it reports
     * it more precisely than this could.
     */
    public CoverageOutcome start(CoverageUnit unit) {
        Objects.requireNonNull(unit, "unit");
        return resolved(unit)
                .map(resolved -> begin(unit, resolved))
                .orElseGet(() -> refusalFor(unit));
    }

    /**
     * Replaces whatever stood for this unit with a new pass, as <b>one</b> unit
     * of work (COV-14.2).
     *
     * <p>The release of the previous pass is inside the transaction that begins
     * the new one, and that is not tidiness: committed on its own, it is not
     * undone when what follows fails — and what it released is the finished
     * report the operator came back for (COV-14.2), leaving them with neither
     * answer and nothing saying why.
     *
     * <p>Takes the {@link Resolved} its caller already computed rather than
     * resolving again: the second resolve is a second read of the document, a
     * second envelope and a second scope, and two of them can legitimately
     * differ — at which point the pass would be begun against a document
     * nobody checked.
     */
    private CoverageOutcome begin(CoverageUnit unit, Resolved resolved) {
        CoveragePass pass = dsl.transactionResult(configuration -> {
            DSLContext tx = DSL.using(configuration);
            passes.find(tx, unit).ifPresent(previous -> passes.forget(tx, previous.id()));
            CoveragePass begun = passes.begin(tx, unit, resolved.scope(),
                    resolved.stored().version(), clock.instant());
            passes.accumulate(tx, begun.id(), documentSites(resolved));
            return begun;
        });
        LOG.info("Flow {} selection {} side {}: coverage enumeration begun against"
                        + " configuration version {}",
                unit.flowId(), unit.selection(), unit.side(), resolved.stored().version());
        return new CoverageOutcome.Paged(pass);
    }

    /**
     * Reads one page: as many records as the deployment's budget allows, and
     * not one more whatever the caller asked for (COV-16.1).
     *
     * <p>Each of the connector's own pages is accumulated and recorded before
     * the next is asked for, which is what makes a refusal half-way through a
     * property of the page that refused rather than of the whole call: what was
     * read stands, the cursor points at what was not, and the operator asks
     * again (COV-12.1).
     */
    public CoverageOutcome page(CoverageUnit unit) {
        Objects.requireNonNull(unit, "unit");
        Optional<Resolved> resolved = resolved(unit);
        if (resolved.isEmpty()) {
            return refusalFor(unit);
        }
        Resolved flow = resolved.get();
        Optional<CoveragePass> stored = passes.find(dsl, unit);
        if (stored.isEmpty()) {
            return new CoverageOutcome.NoEnumerationInProgress(unit);
        }
        CoveragePass pass = stored.get();
        if (pass.configVersion() != flow.stored().version()) {
            // The other half of D146, and it is a guard rather than a promise:
            // a save is refused while an enumeration runs, but the pass is
            // begun in a transaction of its own after the document was read,
            // so a save committing in that window stores a version this pass
            // never saw. What it accumulated afterwards belongs to another
            // document — as do the pointers seeded when it began (COV-3).
            LOG.info("Flow {} selection {} side {}: this enumeration ran against configuration"
                            + " version {} and the stored document is now at {}; what it"
                            + " accumulated is forgotten and it starts again",
                    unit.flowId(), unit.selection(), unit.side(),
                    pass.configVersion(), flow.stored().version());
            return begin(unit, flow);
        }
        if (!pass.wasEnumeratedUnder(flow.scope().fingerprint())) {
            // What was accumulated belongs to the filtering that produced it: a
            // listing made under another scope is a listing of records that were
            // never in this one (COV-15.2).
            LOG.info("Flow {} selection {} side {}: the declared scope is not the one this"
                            + " enumeration ran under; what it accumulated is forgotten and it"
                            + " starts again",
                    unit.flowId(), unit.selection(), unit.side());
            return begin(unit, flow);
        }
        if (pass.enumerationComplete()) {
            return new CoverageOutcome.Paged(pass);
        }
        String connectorName = flow.envelope().connectorOf(unit.side());
        Optional<Connector> source = connectors.byName(connectorName);
        if (source.isEmpty()) {
            return new CoverageOutcome.UnservedConnector(unit.side(), connectorName);
        }
        return read(flow, unit, pass, source.get());
    }

    /** Releases an enumeration and everything it accumulated (COV-13.2). */
    public CoverageOutcome cancel(CoverageUnit unit) {
        Objects.requireNonNull(unit, "unit");
        Optional<CoveragePass> stored = passes.find(dsl, unit);
        if (stored.isEmpty()) {
            return new CoverageOutcome.NoEnumerationInProgress(unit);
        }
        passes.forget(dsl, stored.get().id());
        LOG.info("Flow {} selection {} side {}: coverage enumeration cancelled; the flow's"
                + " document is savable again", unit.flowId(), unit.selection(), unit.side());
        return new CoverageOutcome.Cancelled(unit);
    }

    /** Everything one call needs about the flow, resolved once. */
    private record Resolved(
            StoredFlowConfig stored,
            FlowConfigEnvelope envelope,
            SelectionMapping mapping,
            ScopeDescriptor scope,
            Direction direction,
            SideLabel readSide) {
    }

    private Optional<Resolved> resolved(CoverageUnit unit) {
        if (running.isActive(unit.flowId())) {
            return Optional.empty();
        }
        Optional<StoredFlowConfig> stored = configs.find(dsl, unit.flowId());
        if (stored.isEmpty()) {
            return Optional.empty();
        }
        FlowConfigEnvelope envelope = FlowConfigEnvelope.of(stored.get().document());
        if (!envelope.selections().contains(unit.selection())) {
            return Optional.empty();
        }
        return Optional.of(new Resolved(
                stored.get(),
                envelope,
                SelectionMapping.of(envelope, unit.selection()),
                FlowSelection.of(envelope, unit.selection()).scopeFor(unit.side()),
                // Through the envelope and nowhere else (D79). Written out at a
                // call site the derivation reads as a tautology and is wrong in
                // silence — and being what a skip rule is decided against
                // (D106), it would suppress a record that should travel.
                envelope.directionFrom(unit.side()),
                unit.side()));
    }

    /** Which of the three things {@link #resolved} refuses on actually happened. */
    private CoverageOutcome refusalFor(CoverageUnit unit) {
        if (running.isActive(unit.flowId())) {
            return new CoverageOutcome.FlowIsActive(unit.flowId());
        }
        Optional<StoredFlowConfig> stored = configs.find(dsl, unit.flowId());
        if (stored.isEmpty()) {
            return new CoverageOutcome.NotConfigured(unit.flowId());
        }
        return new CoverageOutcome.UnknownSelection(unit.selection());
    }

    private CoverageOutcome read(
            Resolved flow, CoverageUnit unit, CoveragePass pass, Connector source) {

        SideMapping sourceMapping = flow.mapping().side(unit.side());
        SideMapping targetMapping = flow.mapping().side(unit.side().other());
        UserIdentityResolver sourceUsers = users.forSide(flow.envelope(), unit.side());
        UserIdentityResolver targetUsers = users.forSide(flow.envelope(), unit.side().other());
        // The pair's correspondences, exactly as a tick reads them, and for the
        // same reason a dry run reads them: resolved through the document alone,
        // every value the dictionary carries would fail — which is every value a
        // dictionary exists to hold (D136, ENM-9).
        EnumDictionary sourceEnums = dictionaries.forSide(flow.envelope(), unit.side());
        EnumDictionary targetEnums = dictionaries.forSide(flow.envelope(), unit.side().other());

        Instant deadline = clock.instant().plus(budget.time());
        Optional<PageCursor> cursor = pass.nextCursor();
        long enumerated = pass.recordsEnumerated();
        long skipped = pass.recordsSkipped();
        long unmappable = pass.recordsUnmappable();
        int read = 0;
        CoveragePass current = pass;
        do {
            Page<ExternalEntity> page;
            try {
                page = source.listChanged(flow.scope(), FROM_THE_BEGINNING, cursor);
            } catch (PermissionDeniedException | CredentialRefusedException e) {
                // Never read as an exhausted listing (CONN-21, COV-12.2): it is
                // the one wrong answer the contract admits that reaches a reader
                // as a coherent "there are no more records" — and here that
                // would read as "everything is covered".
                LOG.warn("Flow {} selection {} side {}: the external system refused the"
                                + " credential while a coverage page was being read; the"
                                + " enumeration stays where it was and concludes nothing",
                        unit.flowId(), unit.selection(), unit.side(), e);
                return new CoverageOutcome.AccessDenied(unit.side(), typeOf(e));
            } catch (ConnectorException e) {
                LOG.warn("Flow {} selection {} side {}: the external system did not answer a"
                                + " coverage page; the enumeration stays where it was",
                        unit.flowId(), unit.selection(), unit.side(), e);
                return new CoverageOutcome.SystemUnavailable(unit.side(), typeOf(e));
            }

            CoverageAccumulator accumulated = new CoverageAccumulator(unit.side());
            MappingComputer computer = MappingComputer.observing(lookups, accumulated);
            for (ExternalEntity record : page.items()) {
                enumerated++;
                accumulated.reading(record.id());
                try {
                    if (suppressed(flow, unit, record, accumulated)) {
                        skipped++;
                        continue;
                    }
                    accumulate(flow, unit, record, computer, accumulated,
                            sourceMapping, targetMapping, sourceUsers, targetUsers,
                            sourceEnums, targetEnums);
                } catch (RuntimeException e) {
                    // A barrier per record, the one SideMapping.applies already
                    // puts round a condition and for the same reason: an
                    // expression holds on one record and fails on the next — an
                    // arithmetic over a field that arrived as a string, say —
                    // and FieldEvaluation lets everything but an unresolved
                    // value out. Without this the throw leaves the loop before
                    // the page is recorded, so the cursor never moves: every
                    // further page request re-reads the same records and fails
                    // the same way, the enumeration can never complete, and the
                    // flow's document stays locked until the abandoned-pass TTL
                    // (D146). The failure's type and never its message (D90).
                    unmappable++;
                    LOG.warn("Flow {} selection {} side {}: record {} could not be put through"
                                    + " the flow's own mapping ({}); it is counted and the"
                                    + " enumeration goes on",
                            unit.flowId(), unit.selection(), unit.side(), record.id(), typeOf(e));
                }
            }
            read += page.items().size();
            cursor = page.nextCursor();

            long enumeratedSoFar = enumerated;
            long skippedSoFar = skipped;
            long unmappableSoFar = unmappable;
            Optional<PageCursor> next = cursor;
            // One unit of work per connector page: a page counted but not
            // accumulated, or accumulated but not counted, is an answer that
            // disagrees with itself and nothing would say which half is right.
            current = dsl.transactionResult(configuration -> {
                DSLContext tx = DSL.using(configuration);
                passes.accumulate(tx, pass.id(), accumulated.rows());
                return passes.advance(tx, pass.id(), next, next.isEmpty(),
                        enumeratedSoFar, skippedSoFar, unmappableSoFar, clock.instant());
            });
        } while (cursor.isPresent() && read < budget.records()
                && clock.instant().isBefore(deadline));

        LOG.info("Flow {} selection {} side {}: coverage page read {} records ({} enumerated,"
                        + " {} suppressed by skip rules, {} the mapping could not be computed"
                        + " for); enumeration {}",
                unit.flowId(), unit.selection(), unit.side(), read, enumerated, skipped,
                unmappable, current.enumerationComplete() ? "complete" : "not complete");
        return new CoverageOutcome.Paged(current);
    }

    /**
     * The flow's own skip rules, asked <b>before</b> anything is accumulated and
     * in the order the transfer asks them in (COV-6).
     *
     * <p>A record the flow would never carry holds values that need no
     * correspondence at all. Accumulated, they would make the report ask for a
     * correspondence to be added for a value that travels under no
     * circumstances — and on a selection where the rules suppress four fifths,
     * four fifths of the report would be that.
     *
     * <p>Resolved against nothing, exactly as the transfer resolves it (D104,
     * D106): a rule decides about the record as its own system holds it, and
     * resolving first would have the rule match a translation of the record.
     * The context is built per record and never held, for the reason every one
     * in this tree is (MAP-3).
     */
    private boolean suppressed(
            Resolved flow, CoverageUnit unit, ExternalEntity record, CoverageAccumulator into) {

        SkipDecision decision = flow.mapping().skipRules()
                .decide(record.nativePayload(), flow.direction(), ResolutionContext.resolvingNothing());
        for (SkipDecision.RuleVerdict verdict : decision.verdicts()) {
            if (verdict.verdict() == SkipDecision.Verdict.MATCHED) {
                DocumentPointers.skipRule(flow.stored().document(), unit.selection(), verdict.rule())
                        .ifPresent(pointer -> into.fired(unit.side(), pointer));
            }
        }
        return decision.suppressed();
    }

    /**
     * One record through the flow's own mapping, both halves of it: the side it
     * was read from turns native values into canonical ones, and the side it
     * would be written to turns them back.
     *
     * <p>Both, because a correspondence has two directions and the write one is
     * where an outgoing value meets the receiving system's own vocabulary. What
     * the write half can say is bounded by what the read half produced — a
     * canonical value nothing could resolve is a value the write half never
     * sees — and that is a property of the mapping rather than of this pass.
     */
    private void accumulate(
            Resolved flow,
            CoverageUnit unit,
            ExternalEntity record,
            MappingComputer computer,
            CoverageAccumulator into,
            SideMapping sourceMapping,
            SideMapping targetMapping,
            UserIdentityResolver sourceUsers,
            UserIdentityResolver targetUsers,
            EnumDictionary sourceEnums,
            EnumDictionary targetEnums) {

        CanonComputation canon =
                computer.canonOf(sourceMapping, record, sourceUsers, sourceEnums);
        note(flow, unit, unit.side(), MappingDirection.READ, canon.computations(), into);

        note(flow, unit, unit.side().other(), MappingDirection.WRITE,
                computer.draftOf(targetMapping, unit.selection(), canon, targetUsers, targetEnums)
                        .computations(),
                into);
    }

    /**
     * What one half of the computation said about each field: where the value
     * was missing, and which conditional entry of the document produced it.
     */
    private void note(
            Resolved flow,
            CoverageUnit unit,
            SideLabel side,
            MappingDirection direction,
            List<FieldComputation> computations,
            CoverageAccumulator into) {

        for (FieldComputation computation : computations) {
            MappedField field = computation.field();
            if (computation instanceof FieldComputation.Evaluated evaluated
                    && evaluated.outcome() instanceof MappingOutcome.Absent) {
                // "Nothing resolved it" and "it was not there" are different
                // answers and are counted apart: the second is what a declared
                // read of the wrong native field looks like from outside, and
                // nothing else in this platform catches that (COV-7).
                into.absent(side, field.canonField());
            }
            MappingEntry entry = field.entry();
            if (entry != null && !entry.unconditional()) {
                DocumentPointers.mappingEntry(flow.stored().document(), unit.selection(), side,
                                direction, field.canonField(), field.entryPosition())
                        .ifPresent(pointer -> into.fired(side, pointer));
            }
        }
    }

    /**
     * Every place in the document whose coverage is not expressible as a value,
     * at zero (COV-9).
     *
     * <p>Seeded when the enumeration begins rather than assembled when the
     * report is read, and the difference is the one that matters: the pointers
     * then belong to the document coverage was computed against, which is the
     * document the answer is about.
     */
    private List<CoverageRow> documentSites(Resolved flow) {
        JsonNode document = flow.stored().document();
        String selection = flow.mapping().selection();
        List<CoverageRow> sites = new ArrayList<>();

        // How many rules the selection declares is read off the parsed mapping —
        // the very object suppressed() asks — and never off the document by its
        // structural keys. A second walk is a second answer to which rules exist,
        // and this copy would be the one nobody edits: a renamed key leaves it
        // looking at a missing node, seeding nothing, and every skip rule drops
        // out of COV-9 without an error, an empty table or a single failing test.
        int declared = flow.mapping().skipRules().rules().size();
        for (int rule = 0; rule < declared; rule++) {
            DocumentPointers.skipRule(document, selection, rule)
                    .ifPresent(pointer ->
                            sites.add(CoverageAccumulator.unfired(flow.readSide(), pointer)));
        }
        conditionalEntries(flow, document, selection, flow.readSide(), MappingDirection.READ, sites);
        conditionalEntries(flow, document, selection, flow.readSide().other(),
                MappingDirection.WRITE, sites);
        return sites;
    }

    private void conditionalEntries(
            Resolved flow,
            JsonNode document,
            String selection,
            SideLabel side,
            MappingDirection direction,
            List<CoverageRow> into) {

        SideMapping mapping = flow.mapping().side(side);
        for (var declaration : mapping.declarations()) {
            if (direction == MappingDirection.WRITE
                    && declaration.kind() == FieldKind.CROSS_FLOW_LOOKUP) {
                // The write half of this pass is a creation draft, and a
                // creation carries no lookup (D118, SideMapping.fieldsToCreate):
                // no computation of such a field ever reaches note(), so a row
                // seeded here could only ever stay at zero. Indistinguishable
                // from the dead conditional entry COV-9 exists to find, it would
                // send an analyst to delete a declaration that works.
                continue;
            }
            List<MappingEntry> entries = direction == MappingDirection.READ
                    ? mapping.readEntriesOf(declaration.canonField())
                    : mapping.writeEntriesOf(declaration.canonField());
            for (int position = 0; position < entries.size(); position++) {
                if (entries.get(position).unconditional()) {
                    continue;
                }
                DocumentPointers.mappingEntry(document, selection, side, direction,
                                declaration.canonField(), position)
                        .ifPresent(pointer -> into.add(CoverageAccumulator.unfired(side, pointer)));
            }
        }
    }

    /**
     * A refusal's <b>type</b> and never its message: a connector words a
     * refusal out of whatever the client library threw, which is where a
     * request URI with its query string and a sign-in page served to an
     * unauthenticated call arrive (D90, D91). What the system said stays in the
     * log line above.
     */
    private static String typeOf(RuntimeException failure) {
        return failure.getClass().getSimpleName();
    }
}
