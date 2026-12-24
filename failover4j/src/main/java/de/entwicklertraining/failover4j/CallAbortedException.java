package de.entwicklertraining.failover4j;

/**
 * Wraps a checked exception that ended the call without asking another route. Unchecked exceptions are thrown as
 * they are, so the catch blocks you already have keep working.
 */
public class CallAbortedException extends RuntimeException {

    public CallAbortedException(Throwable cause) {
        super(cause.getMessage(), cause);
    }
}
