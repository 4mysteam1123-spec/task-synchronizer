package org.tasksyncronizer.core.usermapping;

import org.jooq.DSLContext;
import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.mapping.UserIdentityResolver;

import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Resolvers over the real registry, with the visibility boundary UM-11 asks for.
 *
 * <p>A pass latches one snapshot per system on first use and answers out of it
 * until the pass ends, so a registry written to while the pass runs cannot make
 * one identifier resolve two ways inside it. The pass is identified by the
 * {@link DSLContext} the job was handed: that object's lifetime is exactly one
 * job's (see {@code FlowLock}, which builds one per lock acquisition), and it is
 * per flow — so two flows running concurrently on one node latch independently,
 * which a node-wide "refresh now" could not offer.
 *
 * <p>Which is also why the latch is keyed <em>weakly</em> by that context rather
 * than held in a {@link ThreadLocal}. This is a singleton bean, so a thread-held
 * latch is never collected: every db-scheduler worker would keep its last
 * finished job's snapshots — one full copy of the registry per connector that
 * job touched — alive for the lifetime of the process, and a reload after an
 * invalidation would add a copy rather than replace one. A weak key expires the
 * latch exactly when the thing it was scoped to becomes unreachable, which is
 * the lifetime the paragraph above claims.
 */
public final class RegistryUserIdentityResolvers implements UserIdentityResolvers {

    private final UserRegistryCache cache;

    /**
     * The passes currently in flight, by the context that identifies each.
     *
     * <p>Weak keys and no value that reaches back to its key: a latched
     * {@link UserIdentityResolver} closes over its system's snapshot and nothing
     * else, so a finished job's entry is collectable as soon as the job's
     * context is.
     */
    private final Map<DSLContext, Map<String, UserIdentityResolver>> passes =
            Collections.synchronizedMap(new WeakHashMap<>());

    public RegistryUserIdentityResolvers(UserRegistryCache cache) {
        this.cache = Objects.requireNonNull(cache, "cache");
    }

    @Override
    public UserIdentityResolver forSide(DSLContext pass, FlowConfigEnvelope flow, SideLabel side) {
        Objects.requireNonNull(pass, "pass");
        Objects.requireNonNull(flow, "flow");
        Objects.requireNonNull(side, "side");

        Map<String, UserIdentityResolver> latched =
                passes.computeIfAbsent(pass, context -> new ConcurrentHashMap<>());
        // Loaded outside the map above on purpose: the pass map is guarded by
        // one lock, and reading a system's rows is a query.
        return latched.computeIfAbsent(
                flow.connectorOf(side), connector -> cache.snapshotOf(pass, connector).resolver());
    }
}
