package org.tasksyncronizer.app;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.tasksyncronizer.core.flowconfig.SectionDescriptor;
import org.tasksyncronizer.core.selection.ScopeSections;

/**
 * Wires flow-selection into the deployable service: the section a flow declares
 * what each side's passes cover in (F16, D78, D98).
 *
 * <p>One bean, and nothing else. The capability owns a section and the
 * resolution of a declared selection into the {@code ScopeDescriptor} the D8
 * surface already takes — resolution happens inside whichever job enumerates a
 * side, on the connection holding that flow's advisory lock (D34), so there is
 * no service of its own to construct here.
 *
 * <p>Unconditional, like every section's registration: a section's schema is a
 * constant, and a deployment with no datasource simply has no document to
 * validate it against. Unregistered, an analyst's selection would be rejected
 * by name, and every flow would read both of its systems in full.
 */
@Configuration
class FlowSelectionConfiguration {

    @Bean
    SectionDescriptor scopeSection() {
        return ScopeSections.SCOPE;
    }
}
