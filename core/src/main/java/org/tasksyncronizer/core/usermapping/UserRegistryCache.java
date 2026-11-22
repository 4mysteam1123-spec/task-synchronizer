package org.tasksyncronizer.core.usermapping;

import org.jooq.DSLContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * One system's registry rows, held in memory so that resolution costs no query
 * (UM-11).
 *
 * <p>It exists because of where resolution happens: a resolve context is built
 * per record — and, during a revision replay, per replayed revision — so every
 * {@code kind: user} field of every record would otherwise be a point query.
 * Enum tables get away without this because they arrive whole inside the flow's
 * own document; the registry lives in a table.
 *
 * <p>Thread-safe and one per node. What it deliberately does
 * <em>not</em> do is refresh on its own: it reloads a system only after
 * {@link #invalidate} says something wrote to that system's rows, which is what
 * lets a pass be handed a fixed view. It is equally not a notification channel
 * — the signal that would let suppressed work be retried because its cause was
 * removed (D69) belongs to the capability that implements that retry.
 *
 * <p>Staleness is a per-system counter rather than a flag, and a snapshot is
 * published together with the counter value it was read at. A flag cannot carry
 * either half of UM-11 safely: cleared before the reload it describes, it lets a
 * second thread entering that window serve the snapshot already known to be
 * stale; and set only for a system already in the map, it is lost entirely when
 * the write lands while that system's very first load is in flight — the load
 * would then publish a pre-write snapshot with nothing left to say so, and the
 * node would answer out of it until the process restarted.
 */
public final class UserRegistryCache {

    private static final Logger LOG = LoggerFactory.getLogger(UserRegistryCache.class);

    private final UserMappingRepository repository;
    private final Map<String, Loaded> loaded = new ConcurrentHashMap<>();
    private final Map<String, AtomicLong> generations = new ConcurrentHashMap<>();

    public UserRegistryCache(UserMappingRepository repository) {
        this.repository = Objects.requireNonNull(repository, "repository");
    }

    /**
     * This system's rows, loaded on first use and after an invalidation, and
     * served from memory otherwise.
     *
     * <p>Two threads racing to load one system build two equivalent snapshots
     * and one wins — an allocation and a query, never a different answer.
     * "Never a different answer"
     * is what the generation is read <em>before</em> the map for: a caller that
     * misses reloads, so the one thing that cannot happen is being handed a
     * snapshot another thread has already established is out of date.
     */
    public UserRegistrySnapshot snapshotOf(DSLContext dsl, String connector) {
        Objects.requireNonNull(dsl, "dsl");
        Objects.requireNonNull(connector, "connector");

        long generation = generationOf(connector).get();
        Loaded held = loaded.get(connector);
        if (held != null && held.generation() == generation) {
            return held.snapshot();
        }
        UserRegistrySnapshot reloaded = UserRegistrySnapshot.of(repository.allFor(dsl, connector));
        // Published only if no newer read won the race: two threads reloading
        // after one invalidation read the same rows, but a thread whose read
        // began a generation ago must not overwrite a newer one on its way out.
        loaded.merge(connector, new Loaded(generation, reloaded),
                (current, fresh) -> current.generation() >= fresh.generation() ? current : fresh);
        LOG.debug("Loaded {} user mapping(s) for connector '{}' at generation {}",
                reloaded.size(), connector, generation);
        return reloaded;
    }

    /**
     * Says that this system's rows changed — an import, a manual confirmation,
     * an inference run.
     *
     * <p>Marks rather than reloads: the write happens outside any flow's
     * advisory lock, so reloading here would replace the snapshot a running
     * pass is answering out of.
     *
     * <p>Marks whether or not the system is in the map. A system whose first
     * load is in flight is exactly the case a "only if already loaded" guard
     * drops on the floor, and the loss is permanent: the in-flight read
     * publishes what it saw before the write, and nothing afterwards is left
     * to say the snapshot predates it.
     */
    public void invalidate(String connector) {
        Objects.requireNonNull(connector, "connector");
        generationOf(connector).incrementAndGet();
    }

    private AtomicLong generationOf(String connector) {
        return generations.computeIfAbsent(connector, name -> new AtomicLong());
    }

    /** One system's snapshot together with the generation it was read at. */
    private record Loaded(long generation, UserRegistrySnapshot snapshot) {
    }
}
