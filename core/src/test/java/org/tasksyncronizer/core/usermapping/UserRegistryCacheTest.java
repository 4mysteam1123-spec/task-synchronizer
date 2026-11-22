package org.tasksyncronizer.core.usermapping;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jooq.DSLContext;
import org.jooq.ExecuteContext;
import org.jooq.ExecuteListener;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.jooq.impl.DefaultConfiguration;
import org.jooq.impl.DefaultExecuteListenerProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.AbstractFlowConfigPostgresTest;
import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.mapping.UserIdentityResolver;

import java.lang.ref.WeakReference;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tasks 2.5, 2.8 / UM-11. Resolution is served from a cache, so the question
 * the cache has to answer is when a registry change becomes visible. The answer
 * this change settles on: a pass finishes on the registry state it began with,
 * and sees a change no later than the next pass.
 *
 * <p>A pass is identified by the {@link DSLContext} carrying the flow's
 * advisory lock — the one object in this codebase whose lifetime is exactly one
 * job's (see {@code FlowLock}). Two concurrent flows therefore latch
 * independently, which a node-wide "refresh now" could not offer.
 */
class UserRegistryCacheTest extends AbstractFlowConfigPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Instant NOW = Instant.parse("2026-08-27T10:00:00Z");

    private static final String DOCUMENT = """
            {"sides": {"A": {"connector": "sferaTasks", "own": true},
                       "B": {"connector": "msTfs"}},
             "selections": {"task": {}}}""";

    private final UserMappingRepository repository = new UserMappingRepository();

    private UserRegistryCache cache;
    private UserIdentityResolvers resolvers;
    private FlowConfigEnvelope envelope;

    @BeforeEach
    void freshRegistry() {
        DSL.using(dataSource(), SQLDialect.POSTGRES).execute("delete from user_mapping");
        cache = new UserRegistryCache(repository);
        resolvers = new RegistryUserIdentityResolvers(cache);
        envelope = FlowConfigEnvelope.of(document());
    }

    @Test
    void aPassFinishesOnTheRegistryStateItBeganWith() {
        UUID alice = record("sferaTasks", "alice@example.com");

        DSLContext pass = newPass();
        assertThat(resolve(pass, "alice@example.com")).contains(alice.toString());

        UUID bob = record("sferaTasks", "bob@example.com");
        cache.invalidate("sferaTasks");

        assertThat(resolve(pass, "bob@example.com"))
                .as("the pass began before bob was recorded and must not change its answers mid-way")
                .isEmpty();
        assertThat(resolve(pass, "alice@example.com")).contains(alice.toString());
        assertThat(bob).isNotNull();
    }

    @Test
    void theNextPassAnswersOutOfTheChangedRegistry() {
        record("sferaTasks", "alice@example.com");
        DSLContext first = newPass();
        assertThat(resolve(first, "bob@example.com")).isEmpty();

        UUID bob = record("sferaTasks", "bob@example.com");
        cache.invalidate("sferaTasks");

        assertThat(resolve(newPass(), "bob@example.com")).contains(bob.toString());
    }

    /**
     * The cache's reason to exist, asserted without a mock: a row written
     * straight into the table, with nothing telling the cache about it, stays
     * invisible — which it could only do if resolution never went to the
     * database for it.
     */
    @Test
    void resolutionIsServedFromMemoryRatherThanFromTheTable() {
        record("sferaTasks", "alice@example.com");
        assertThat(resolve(newPass(), "alice@example.com")).isPresent();

        record("sferaTasks", "bob@example.com");

        assertThat(resolve(newPass(), "bob@example.com"))
                .as("no read of the table happened, so the new row cannot have been seen")
                .isEmpty();
    }

    @Test
    void eachSystemIsCachedOnItsOwnAndInvalidatedOnItsOwn() {
        record("sferaTasks", "alice@example.com");
        UUID tfsBob = record("msTfs", "bob@example.com");

        DSLContext pass = newPass();
        assertThat(resolvers.forSide(pass, envelope, SideLabel.B).resolve("bob@example.com", "email"))
                .contains(tfsBob.toString());
        assertThat(resolve(pass, "bob@example.com"))
                .as("an identifier recorded for one system does not answer for the other (UM-8.1)")
                .isEmpty();
    }

    /**
     * The invalidation that a flag guarded by "only if already loaded" drops:
     * it lands while that system's very first load is in flight, so the load
     * publishes a snapshot from before the write with nothing left to say so.
     * The loss is permanent — nothing reloads that system again until another
     * write happens to it or the process restarts — which is UM-11.2 broken for
     * every pass in between, not just the one that raced.
     */
    @Test
    void anInvalidationLandingDuringASystemsFirstLoadIsNotLost() throws Exception {
        record("sferaTasks", "alice@example.com");
        CountDownLatch read = new CountDownLatch(1);
        CountDownLatch written = new CountDownLatch(1);

        Thread loading = new Thread(
                () -> cache.snapshotOf(pausingAfterTheRead(read, written), "sferaTasks"), "first-load");
        loading.start();
        assertThat(read.await(30, TimeUnit.SECONDS)).as("the first load reached the database").isTrue();

        UUID bob = record("sferaTasks", "bob@example.com");
        cache.invalidate("sferaTasks");
        written.countDown();
        loading.join();

        assertThat(resolve(newPass(), "bob@example.com"))
                .as("the write landed after the in-flight read and before it was published; the next"
                        + " pass has to see it (UM-11.2)")
                .contains(bob.toString());
    }

    /**
     * The other half of the same window: a reload in flight must not let a pass
     * beginning beside it latch the very snapshot that reload exists to replace.
     * A flag cleared on the way in rather than on the way out does exactly that,
     * and the two passes then answer one identifier two different ways.
     */
    @Test
    void aPassBeginningDuringAReloadIsNotHandedTheSnapshotBeingReplaced() throws Exception {
        UUID alice = record("sferaTasks", "alice@example.com");
        assertThat(resolve(newPass(), "alice@example.com")).contains(alice.toString());

        UUID bob = record("sferaTasks", "bob@example.com");
        cache.invalidate("sferaTasks");

        CountDownLatch read = new CountDownLatch(1);
        CountDownLatch checked = new CountDownLatch(1);
        Thread reloading = new Thread(
                () -> cache.snapshotOf(pausingAfterTheRead(read, checked), "sferaTasks"), "reload");
        reloading.start();
        try {
            assertThat(read.await(30, TimeUnit.SECONDS)).as("the reload reached the database").isTrue();
            assertThat(resolve(newPass(), "bob@example.com"))
                    .as("a second pass must not latch a snapshot already established as out of date")
                    .contains(bob.toString());
        } finally {
            checked.countDown();
            reloading.join();
        }
    }

    /**
     * A finished pass's latched snapshots become collectable. They used to be
     * held in a {@link ThreadLocal} of a singleton bean, so every db-scheduler
     * worker kept its last job's view of every connector that job touched —
     * one full copy of the registry per connector, per worker, for the lifetime
     * of the process, and a copy that an invalidation and reload added to
     * rather than replaced.
     */
    @Test
    void aFinishedPassDoesNotPinItsSnapshotsToTheWorkerThatRanIt() throws Exception {
        record("sferaTasks", "alice@example.com");
        // A worker that outlives the job, which is what a scheduler thread is.
        ExecutorService worker = Executors.newSingleThreadExecutor();
        try {
            WeakReference<UserIdentityResolver> latched = worker.submit(() ->
                    new WeakReference<>(resolvers.forSide(newPass(), envelope, SideLabel.A))).get();

            for (int attempt = 0; attempt < 100 && latched.get() != null; attempt++) {
                System.gc();
                // Later passes on another thread, which is what expires the
                // finished one — and what the thread-held latch never noticed.
                resolve(newPass(), "alice@example.com");
            }

            assertThat(latched.get())
                    .as("the pass ended and its context is unreachable, so its view of the registry"
                            + " must not still be alive on the worker that ran it")
                    .isNull();
        } finally {
            worker.shutdownNow();
        }
    }

    /**
     * A context whose reads stop, once, between the database answering and the
     * caller seeing the answer — the window both races above live in.
     */
    private static DSLContext pausingAfterTheRead(CountDownLatch read, CountDownLatch release) {
        return DSL.using(new DefaultConfiguration()
                .set(dataSource())
                .set(SQLDialect.POSTGRES)
                .set(new DefaultExecuteListenerProvider(new ExecuteListener() {
                    @Override
                    public void fetchEnd(ExecuteContext ctx) {
                        read.countDown();
                        try {
                            if (!release.await(30, TimeUnit.SECONDS)) {
                                throw new IllegalStateException("the paused read was never released");
                            }
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            throw new IllegalStateException(e);
                        }
                    }
                })));
    }

    private java.util.Optional<String> resolve(DSLContext pass, String identifier) {
        UserIdentityResolver resolver = resolvers.forSide(pass, envelope, SideLabel.A);
        return resolver.resolve(identifier, "email");
    }

    private UUID record(String connector, String email) {
        UUID identity = UUID.randomUUID();
        repository.insert(
                DSL.using(dataSource(), SQLDialect.POSTGRES),
                UserMappingRow.of(identity, connector, UserMatchType.EMAIL, email, UserMappingSource.AUTO),
                NOW);
        return identity;
    }

    /** A fresh {@link DSLContext}, which is what beginning a pass looks like. */
    private static DSLContext newPass() {
        return DSL.using(dataSource(), SQLDialect.POSTGRES);
    }

    private static JsonNode document() {
        try {
            return MAPPER.readTree(DOCUMENT);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
