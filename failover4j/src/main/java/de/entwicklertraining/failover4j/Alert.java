package de.entwicklertraining.failover4j;

/**
 * Something only a human can fix. Your users do not notice it, because another route answers. That is exactly why
 * somebody has to be told.
 *
 * @param route   name of the route
 * @param failure what went wrong
 * @param message ready to be sent: what happened and what to do about it
 */
public record Alert(String route, Failure failure, String message) {
}
