package de.entwicklertraining.failover4j;

import java.time.Duration;

/**
 * The attempt took longer than allowed and was interrupted. You only get to see it if a stream falls silent after its
 * first token, see {@link Failover.Builder#silenceTimeout}. Otherwise the next route is asked.
 */
public class AttemptTimeoutException extends RuntimeException {

    AttemptTimeoutException(Duration limit) {
        this("no answer within " + Text.duration(limit));
    }

    AttemptTimeoutException(String message) {
        super(message);
    }
}
