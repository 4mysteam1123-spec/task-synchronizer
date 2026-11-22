package org.tasksyncronizer.core.operatorconsole;

import org.jooq.DSLContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The one way a capability reports something an operator has to deal with
 * (OPS-6).
 *
 * <p>One point, and no capability keeps an incident store, an incident table or
 * an alert channel of its own. Two stores would give an operator two answers to
 * "what is open", and the first person to rely on both would find them
 * disagreeing — which is the reason this port exists rather than each capability
 * writing its own rows.
 *
 * <p><b>The locked context is a parameter, not a field.</b> A raise from inside
 * a job handler has to travel on the connection holding that flow's advisory
 * lock (D34, OPS-6), and the only object that has it is the handler. Held as a
 * field it would be some pooled connection, which is a write outside the lock —
 * the very interleaving the lock exists to prevent, arriving through the code
 * path that reports trouble.
 */
@FunctionalInterface
public interface IncidentIntake {

    void raise(DSLContext lockedContext, RaisedIncident incident);

    /**
     * A stand-in for tests and for a context with no store behind it.
     *
     * <p>Not a deployment's answer: OPS-6.3 says no capability may limit itself
     * to the log where a store exists, and one does. The deployment wires
     * {@link StoringIncidentIntake}.
     */
    static IncidentIntake logging() {
        Logger log = LoggerFactory.getLogger(IncidentIntake.class);
        return (lockedContext, incident) -> log.warn("{} on flow {} {} '{}'/'{}': {}",
                incident.classifier(), incident.flowId(), incident.selection(),
                incident.externalIdA(), incident.externalIdB(), incident.detail().canonicalJson());
    }
}
