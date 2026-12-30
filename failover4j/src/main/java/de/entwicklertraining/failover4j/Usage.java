package de.entwicklertraining.failover4j;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

/** Counts requests and tokens per route and minute, before the provider does. */
final class Usage {

    private static final System.Logger LOG = System.getLogger("de.entwicklertraining.failover4j");

    private final UsageStore store;
    private final Time time;

    Usage(UsageStore store, Time time) {
        this.store = store;
        this.time = time;
    }

    /** @throws OwnLimitException if it does not fit into this minute any more */
    Instant reserve(Route<?> route, String what, long limit, long amount) {
        Instant now = time.now();
        Instant minute = now.truncatedTo(ChronoUnit.MINUTES);
        if (limit <= 0 || amount <= 0) return minute;
        long sum = add(route, what, minute, amount);
        // Something larger than the whole limit would never fit. Let it through if nobody else is there.
        if (sum > limit && sum != amount) {
            add(route, what, minute, -amount);
            throw new OwnLimitException(limit + " " + what, Duration.between(now, minute.plus(1, ChronoUnit.MINUTES)));
        }
        return minute;
    }

    /** Afterwards the real number is known. */
    void correct(Route<?> route, String what, long limit, Instant minute, long difference) {
        if (limit > 0 && difference != 0) add(route, what, minute, difference);
    }

    private long add(Route<?> route, String what, Instant minute, long amount) {
        try {
            return store.add(route.name() + ":" + what, minute, amount);
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.WARNING, "UsageStore failed, " + route.name() + " is not limited", e);
            return amount;
        }
    }
}
