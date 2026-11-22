package org.tasksyncronizer.core.conflictconsole;

import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.mapping.EnumDictionary;
import org.tasksyncronizer.core.mapping.UserIdentityResolver;

/**
 * The two registries a side resolves against, for a comparison on the pair card
 * (OCC-5) — the ones the tick resolves through, read per call.
 *
 * <p>A port for the reason the dry run's are ({@code DryRunUsers},
 * {@code DryRunDictionaries}): which registry a side resolves against is the
 * flow's, while the connection it is read over is the deployment's. The wiring
 * mints a context per call, because a registry latched by a pooled context would
 * hold what it read for the life of the process (ENM-9, UM-11).
 */
public interface ComparisonRegistries {

    UserIdentityResolver users(FlowConfigEnvelope envelope, SideLabel side);

    EnumDictionary enums(FlowConfigEnvelope envelope, SideLabel side);

    /** Nothing recorded: every identity and every enum value is unmapped. */
    static ComparisonRegistries empty() {
        return new ComparisonRegistries() {

            @Override
            public UserIdentityResolver users(FlowConfigEnvelope envelope, SideLabel side) {
                return UserIdentityResolver.empty();
            }

            @Override
            public EnumDictionary enums(FlowConfigEnvelope envelope, SideLabel side) {
                return EnumDictionary.empty();
            }
        };
    }
}
