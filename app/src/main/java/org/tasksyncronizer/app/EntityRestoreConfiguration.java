package org.tasksyncronizer.app;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.tasksyncronizer.core.changeapplication.Restoration;
import org.tasksyncronizer.core.flowconfig.SectionDescriptor;
import org.tasksyncronizer.core.initialload.LoadedRecordSink;
import org.tasksyncronizer.core.pair.PairLifecycle;
import org.tasksyncronizer.core.restore.EntityRestore;
import org.tasksyncronizer.core.restore.RestoreSections;

/**
 * Wires the restore of an entity into the deployable service (RST-1, D77,
 * D152).
 *
 * <p><b>No job kind and no pass of its own.</b> A restore is met where the
 * platform already reads both sides of a pair — the applying half of the poll
 * tick and the reconciliation pass — and is carried out by the one creation path
 * there is (D135). What this configuration adds is the section a flow declares
 * it in.
 */
@Configuration
class EntityRestoreConfiguration {

    /**
     * Unconditional, like every other section bean: a section's schema is a
     * constant, and a deployment with no datasource simply has no document to
     * validate against it.
     */
    @Bean
    SectionDescriptor restoreSection() {
        return RestoreSections.RESTORE;
    }

    /**
     * What the applying half asks when the master rule decides a restore
     * (RST-2): whether the flow declares one, and the rebinding with the
     * hand-over to the creation door (D152).
     *
     * <p>The door is the same bean every other delivery reaches — the one door
     * for a record whose pair exists (D135) — so a re-created record takes
     * exactly the orderings and outcomes an ordinary creation takes.
     */
    @Bean
    @ConditionalOnProperty(name = "spring.datasource.url")
    Restoration restoration(PairLifecycle lifecycle, LoadedRecordSink door) {
        return new EntityRestore(lifecycle, door);
    }
}
