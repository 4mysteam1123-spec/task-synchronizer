package org.tasksyncronizer.core.operatorconsole;

import org.jooq.DSLContext;
import org.tasksyncronizer.core.connector.CredentialRefusedException;
import org.tasksyncronizer.core.connector.FieldRefusedException;
import org.tasksyncronizer.core.connector.PermissionDeniedException;
import org.tasksyncronizer.core.connector.RateLimitedException;
import org.tasksyncronizer.core.orchestration.FlowJobHandler;
import org.tasksyncronizer.core.orchestration.FlowJobHandlerRegistration;
import org.tasksyncronizer.core.orchestration.FlowLockWindow;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Turns a connector failure that is about the <em>flow</em> into a stored
 * incident, whatever job met it (OPS-3, OPS-6).
 *
 * <p><b>A decorator over the job rather than a change to each capability.</b>
 * Rights on an enumeration, a spent call budget and a refused credential are
 * failures of the flow's access to a system, and they abort whatever job was
 * running — so the one place all of them pass through is the job's own
 * boundary. Reported there, no capability has to learn to catch them, and none
 * can forget to.
 *
 * <p>The failure is <b>re-thrown</b>. Reporting is not handling: db-scheduler
 * reschedules a failed execution and counts it (D35), the batch's own retry
 * tiers see the same exception they always did, and swallowing it here would
 * make a flow that cannot reach its system look like one with nothing to do.
 *
 * <p>Written on the connection the handler was handed — the one holding the
 * flow's advisory lock (D34). That connection is still usable: these failures
 * come from an HTTP call, not from the database.
 */
public final class IncidentReportingJob implements FlowJobHandler {

    private final FlowJobHandler delegate;
    private final IncidentIntake incidents;

    public IncidentReportingJob(FlowJobHandler delegate, IncidentIntake incidents) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        this.incidents = Objects.requireNonNull(incidents, "incidents");
    }

    /** The same registration, with its handler reporting what it could not get past. */
    public static FlowJobHandlerRegistration reporting(
            FlowJobHandlerRegistration registration, IncidentIntake incidents) {
        return new FlowJobHandlerRegistration(registration.kind(),
                new IncidentReportingJob(registration.handler(), incidents));
    }

    @Override
    public void run(UUID flowId, DSLContext lockedContext) {
        report(flowId, lockedContext, () -> delegate.run(flowId, lockedContext));
    }

    /**
     * The windowed form, passed through (D145, ORCH-3).
     *
     * <p><b>Overridden rather than inherited, and that is the whole point of
     * this method.</b> {@link FlowJobHandler}'s default drops the window and
     * calls the two-argument form, which is right for a handler that does not
     * want one and silently wrong for a <em>decorator</em>: every registration
     * this deployment schedules is wrapped here, so inheriting the default would
     * hand the attachment job a window that never releases, and a
     * hundred-megabyte upload would hold that flow's advisory lock for its whole
     * duration — exactly what D16 and ORCH-3 exist to prevent, in the assembled
     * application only, with the mechanism's own tests green because they go
     * through {@code FlowLock} rather than through the scheduler.
     */
    @Override
    public void run(UUID flowId, DSLContext lockedContext, FlowLockWindow window) {
        report(flowId, lockedContext, () -> delegate.run(flowId, lockedContext, window));
    }

    private void report(UUID flowId, DSLContext lockedContext, Runnable job) {
        try {
            job.run();
        } catch (CredentialRefusedException e) {
            raise(flowId, lockedContext, IncidentClassifier.PERMISSION_DENIED, detail(e,
                    "the external system did not accept this flow's credential (CONN-21); it is"
                            + " not an absence of records, and no retry mends it"), null);
            throw e;
        } catch (PermissionDeniedException e) {
            raise(flowId, lockedContext, IncidentClassifier.PERMISSION_DENIED, detail(e,
                    "the integration account may not do what this flow asked; the right is granted"
                            + " outside the platform (D68)"), null);
            throw e;
        } catch (RateLimitedException e) {
            raise(flowId, lockedContext, IncidentClassifier.RATE_LIMITED, detail(e,
                    "the external system's call budget is spent; the flow is making no progress"
                            + " against a system that will not have it"), null);
            throw e;
        } catch (FieldRefusedException e) {
            // The one case here that is about a field rather than about access,
            // and the reason it is here at all: since schema discovery was
            // removed this refusal is the platform's only way of learning that a
            // nativeField written by hand does not exist, and read as transient
            // it repeats on every tick for ever.
            raise(flowId, lockedContext, IncidentClassifier.FIELD_MISSING, detail(e,
                    "the external system refused a write, naming a field it does not have; the"
                            + " platform reads no schema, so this is the only place it is found out"),
                    e.nativeField());
            throw e;
        }
    }

    private void raise(
            UUID flowId,
            DSLContext lockedContext,
            IncidentClassifier classifier,
            Map<String, String> detail,
            String nativeField) {

        Map<String, String> fields = new LinkedHashMap<>(detail);
        if (nativeField != null) {
            fields.put("nativeField", nativeField);
        }
        // No pair: these refusals read no record, and attributing one to fill
        // the column would send an operator to a record with nothing wrong with
        // it — while the threshold, which counts pairs, would never fire (OPS-3).
        incidents.raise(lockedContext,
                RaisedIncident.onFlow(flowId, IncidentDetail.of(classifier, fields)));
    }

    /**
     * What the connector said, and nothing it was handed.
     *
     * <p>The exception's own message only: D91 names {@code sync_incident} among
     * the places a secret must not reach, and an external system's response body
     * is exactly where an echoed authorization header or a URL carrying a token
     * arrives. A connector is obliged to classify its refusal rather than
     * forward it, and the contract already requires that of it.
     */
    private static Map<String, String> detail(RuntimeException failure, String message) {
        Map<String, String> detail = new LinkedHashMap<>();
        detail.put("errorType", failure.getClass().getSimpleName());
        detail.put("message", message);
        return detail;
    }
}
