package de.entwicklertraining.failover4j;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

/** What happens inside, for logs and metrics. Subscribe with {@link Failover.Builder#onEvent}. */
public sealed interface FailoverEvent {

    /** Name of the route it is about. */
    String route();

    /** The route answered. */
    record Succeeded(String route, Duration duration, int attempt) implements FailoverEvent {
    }

    /** An attempt failed. {@code retryIn} is the wait before the same route is asked again, or null if it is not. */
    record Failed(String route, Failure failure, Duration duration, int attempt, Duration retryIn)
            implements FailoverEvent {
    }

    /** From now on the route is left out. {@code reason} is the message of the failure behind it. */
    record Blocked(String route, FailureKind kind, Instant until, String reason) implements FailoverEvent {
    }

    /** A route that had been blocked works again. */
    record Recovered(String route) implements FailoverEvent {
    }

    /** A call ended without an answer from any route. {@code route} is "all routes". */
    record NobodyAnswered(String route, Duration duration, List<FailedAttempt> failures) implements FailoverEvent {
    }
}
