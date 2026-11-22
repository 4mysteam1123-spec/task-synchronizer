package org.tasksyncronizer.core.initialload;

import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.operatorconsole.IncidentClosing;
import org.tasksyncronizer.core.operatorconsole.IncidentThreshold;
import org.tasksyncronizer.core.orchestration.FlowJobHandlerRegistration;
import org.tasksyncronizer.core.orchestration.FlowJobKind;

import java.time.Clock;
import java.util.List;

/**
 * The scheduled work this capability owns, as a registration orchestration's
 * scheduler routes to (D34).
 *
 * <p>One kind: {@code INITIAL_LOAD}. Scheduling it for a flow belongs to flow
 * activation, which calls {@code FlowJobScheduler.schedule} last of all
 * (FA-2); nothing here decides when a load starts.
 */
public final class InitialLoadFlowJobs {

    private InitialLoadFlowJobs() {
    }

    /** One batch of a flow's backfill, bounded by {@code budget}. */
    public static FlowJobHandlerRegistration initialLoad(
            FlowConfigRepository configs,
            Connectors connectors,
            LoadProgressRepository progress,
            LoadedRecordSink sink,
            InitialLoadBatchBudget budget,
            Clock clock,
            ReplayResumer resumer) {
        return initialLoad(configs, connectors, progress, sink, budget, clock, resumer,
                LinkAttacher.none());
    }

    /** One batch, with the phase that attaches the links a create left out (D29, D31). */
    public static FlowJobHandlerRegistration initialLoad(
            FlowConfigRepository configs,
            Connectors connectors,
            LoadProgressRepository progress,
            LoadedRecordSink sink,
            InitialLoadBatchBudget budget,
            Clock clock,
            ReplayResumer resumer,
            LinkAttacher attacher) {
        return initialLoad(configs, connectors, progress, sink, budget, clock, resumer, attacher,
                IncidentClosing.none());
    }

    /**
     * One batch that also closes the incidents of the pairs it put right
     * (OPS-9) — which the backfill has to do and not only the poll cycle,
     * because a pair whose creation was never confirmed is re-created here.
     */
    public static FlowJobHandlerRegistration initialLoad(
            FlowConfigRepository configs,
            Connectors connectors,
            LoadProgressRepository progress,
            LoadedRecordSink sink,
            InitialLoadBatchBudget budget,
            Clock clock,
            ReplayResumer resumer,
            LinkAttacher attacher,
            IncidentClosing closing) {
        return initialLoad(configs, connectors, progress, sink, budget, clock, resumer, attacher,
                closing, IncidentThreshold.none());
    }

    /** The same, with the threshold this job owes an evaluation of (OPS-11). */
    public static FlowJobHandlerRegistration initialLoad(
            FlowConfigRepository configs,
            Connectors connectors,
            LoadProgressRepository progress,
            LoadedRecordSink sink,
            InitialLoadBatchBudget budget,
            Clock clock,
            ReplayResumer resumer,
            LinkAttacher attacher,
            IncidentClosing closing,
            IncidentThreshold threshold) {
        return new FlowJobHandlerRegistration(
                FlowJobKind.INITIAL_LOAD,
                new InitialLoadBatchHandler(configs, connectors, progress, sink, budget, clock,
                        resumer, attacher, closing, threshold));
    }

    /** The same, with the pass that creates the pairs permitted to be created (IL-21). */
    public static FlowJobHandlerRegistration initialLoad(
            FlowConfigRepository configs,
            Connectors connectors,
            LoadProgressRepository progress,
            LoadedRecordSink sink,
            InitialLoadBatchBudget budget,
            Clock clock,
            ReplayResumer resumer,
            LinkAttacher attacher,
            IncidentClosing closing,
            IncidentThreshold threshold,
            PermittedCreations permitted) {
        return new FlowJobHandlerRegistration(
                FlowJobKind.INITIAL_LOAD,
                new InitialLoadBatchHandler(configs, connectors, progress, sink, budget, clock,
                        resumer, attacher, closing, threshold, permitted));
    }

    /** Every kind this capability registers, in one list. */
    public static List<FlowJobHandlerRegistration> registrations(
            FlowConfigRepository configs,
            Connectors connectors,
            LoadProgressRepository progress,
            LoadedRecordSink sink,
            InitialLoadBatchBudget budget,
            Clock clock,
            ReplayResumer resumer) {
        return List.of(initialLoad(configs, connectors, progress, sink, budget, clock, resumer));
    }
}
