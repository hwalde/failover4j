package de.entwicklertraining.failover4j;

import java.time.Duration;

/** The attempt took longer than allowed and was interrupted. */
class AttemptTimeoutException extends RuntimeException {

    AttemptTimeoutException(Duration limit) {
        super("no answer within " + Text.duration(limit));
    }
}
