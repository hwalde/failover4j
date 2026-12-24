package de.entwicklertraining.failover4j;

/** What happens after a failure. Every {@link FailureKind} has a default, {@link Failover.Builder#on} changes it. */
public enum Reaction {

    /** Ask the same route again after a short wait, then move on to the next one. */
    RETRY,

    /** Move on to the next route at once. */
    NEXT_ROUTE,

    /** Stop and throw the original exception. */
    ABORT
}
