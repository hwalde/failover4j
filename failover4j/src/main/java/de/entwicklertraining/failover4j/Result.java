package de.entwicklertraining.failover4j;

import java.time.Duration;
import java.util.List;

/**
 * An answer together with the way it took.
 *
 * @param value    the answer
 * @param route    name of the route that gave it
 * @param duration time for the whole call, including failed attempts and waiting
 * @param failures what went wrong before, in order. Empty if the first attempt worked
 */
public record Result<T>(T value, String route, Duration duration, List<FailedAttempt> failures) {

    public Result {
        failures = List.copyOf(failures);
    }

    /** True if the answer did not come at the first attempt. */
    public boolean hadFailures() {
        return !failures.isEmpty();
    }
}
