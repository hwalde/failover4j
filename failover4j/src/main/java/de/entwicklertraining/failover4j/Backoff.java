package de.entwicklertraining.failover4j;

import java.time.Duration;
import java.util.function.DoubleSupplier;

/**
 * Exponential backoff with jitter: the upper limit doubles after every failure, chance decides within it.
 * Without the chance, all calls that failed together would come back together.
 */
final class Backoff {

    private static final long BASE_MS = 2_000;
    private static final long CAP_MS = 32_000;
    private static final long MIN_MS = 500;

    private final DoubleSupplier random;

    /** @param random numbers between 0 and 1 */
    Backoff(DoubleSupplier random) {
        this.random = random;
    }

    /** @param retry 1 before the first repetition */
    Duration delay(int retry, Duration retryAfter) {
        long max = Math.min(CAP_MS, BASE_MS << Math.min(retry - 1, 10));
        long jitter = (long) (random.getAsDouble() * max);
        if (retryAfter != null) return retryAfter.plusMillis(jitter / 4);   // never earlier than the server allows
        return Duration.ofMillis(Math.max(MIN_MS, jitter));
    }
}
