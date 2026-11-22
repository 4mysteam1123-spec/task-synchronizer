package org.tasksyncronizer.core.pair;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * One pair whose wait outlived its flow's deferred-work TTL, and what it had
 * been waiting on (D30).
 *
 * <p>The dependencies are carried out of the expiry rather than looked up after
 * it, because expiry closes them: read a moment later there is nothing
 * unresolved to read, and the incident (OPS-6.2) would name a pair with no
 * account of why it stopped — which is the report an operator has to act on.
 *
 * @param pair          the pair, already moved to {@code ERROR}
 * @param dependencies  what it was still waiting on, as those waits were
 *                      recorded — never interpreted here
 * @param waitingSince  when the oldest of those waits was recorded, which is
 *                      what the TTL was reckoned against
 */
public record ExpiredDeferral(EntityPair pair, List<String> dependencies, Instant waitingSince) {

    public ExpiredDeferral {
        Objects.requireNonNull(pair, "pair");
        dependencies = List.copyOf(Objects.requireNonNull(dependencies, "dependencies"));
        Objects.requireNonNull(waitingSince, "waitingSince");
    }
}
