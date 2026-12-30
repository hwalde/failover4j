package de.entwicklertraining.failover4j;

import java.time.Duration;

/** The limit you have set for this route is used up for this minute. The provider has not been asked. */
final class OwnLimitException extends RuntimeException {

    private final transient Duration free;

    OwnLimitException(String what, Duration free) {
        super("your own limit of " + what + " per minute is reached", null, false, false);
        this.free = free;
    }

    /** Until the next minute begins. */
    Duration free() {
        return free;
    }
}
