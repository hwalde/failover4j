package de.entwicklertraining.failover4j;

import java.time.Duration;
import java.util.Optional;

/** What your call may want to know about the current attempt, and may want to report back. */
public interface Attempt {

    /** Name of the route that is being asked. */
    String route();

    /** 1 for the first attempt of this call, counted over all routes. */
    int number();

    /**
     * Why the previous answer was rejected. Put it into the prompt, so that the model does not have to guess.
     * Empty if no answer has been rejected so far.
     */
    Optional<String> feedback();

    /**
     * Time left for this attempt. Handy as the timeout of an HTTP request. If there is no limit
     * ({@link Failover.Builder#runInCallerThread} without timeouts), this is a very long time.
     */
    Duration timeLeft();

    /**
     * For streaming: call this before you pass on the first piece of the answer. Once your user has seen half a
     * sentence from one model, no other model can continue it. From here on nobody switches any more, and the time
     * limits no longer apply. May be called for every token, only the first call matters.
     *
     * @throws java.util.concurrent.CancellationException if this attempt has already been given up. Its late tokens
     *                                                    must not reach the user, because another route is answering
     */
    void commit();

    /** Reports how many tokens the model wrote. Needed for {@link Failover.Builder#minTokensPerSecond}. */
    void outputTokens(long tokens);
}
