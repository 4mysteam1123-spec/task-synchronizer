package org.tasksyncronizer.core.usermapping;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;

/**
 * A clock the registry tests move by hand, so "a second run wrote nothing" can
 * be asserted on the stored timestamps rather than inferred from a count.
 */
final class MovingClock extends Clock {

    private Instant now = Instant.parse("2026-08-27T10:00:00Z");

    void advance(Duration by) {
        now = now.plus(by);
    }

    @Override
    public ZoneId getZone() {
        return ZoneId.of("UTC");
    }

    @Override
    public Clock withZone(ZoneId zone) {
        return this;
    }

    @Override
    public Instant instant() {
        return now;
    }
}
