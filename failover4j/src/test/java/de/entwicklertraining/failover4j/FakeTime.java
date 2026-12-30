package de.entwicklertraining.failover4j;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/** Sleeping takes no time here, but the clock moves on. */
class FakeTime implements Time {

    private Instant now = Instant.parse("2026-12-24T12:00:00Z");
    private Duration ticks = Duration.ofDays(1);
    final List<Duration> naps = new ArrayList<>();

    @Override
    public synchronized Instant now() {
        return now;
    }

    @Override
    public synchronized Duration ticks() {
        return ticks;
    }

    /** Somebody sets the clock. */
    synchronized void jump(Duration duration) {
        now = now.plus(duration);
    }

    @Override
    public synchronized void sleep(Duration duration) {
        naps.add(duration);
        advance(duration);
    }

    synchronized void advance(Duration duration) {
        ticks = ticks.plus(duration);
        now = now.plus(duration);
    }
}
