package de.entwicklertraining.failover4j;

import java.time.Instant;

/**
 * Counts what you have used up in the current minute, for {@link Failover.RouteOptions#requestsPerMinute} and
 * {@link Failover.RouteOptions#tokensPerMinute}. By default in memory. The limits of a provider apply to all instances
 * of your application together, so if there are several, count in a shared place. With Redis it is
 * {@code INCRBY} and {@code EXPIRE}.
 *
 * <p>If the method throws, the library logs it and does not limit the call.
 */
public interface UsageStore {

    /**
     * Adds to a counter and returns the new sum, in one atomic step. A counter that does not exist yet starts with 0.
     *
     * @param key    what is counted
     * @param minute the minute it belongs to. Counters of past minutes are not needed any more after five minutes
     * @param amount may be negative, to give back what was reserved but not used
     */
    long add(String key, Instant minute, long amount);
}
