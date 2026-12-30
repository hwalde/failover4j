package de.entwicklertraining.failover4j;

/**
 * A route that did not answer during a call.
 *
 * @param route   name of the route
 * @param failure what went wrong
 * @param skipped true if the route was not asked at all because it was already blocked, or because a limit of your own
 *                was used up
 */
public record FailedAttempt(String route, Failure failure, boolean skipped) {
}
