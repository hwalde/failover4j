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
     * Time left for this attempt. Handy as the timeout of an HTTP request, and necessary with
     * {@link Failover.Builder#runInCallerThread}.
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

    /**
     * Like {@link #commit()}, and passes on a piece of the answer: {@code attempt.commit(() -> page.print(token))}.
     * If {@code output} fails, that is not the provider's fault. The usual reason is a user who has closed the browser.
     * The call ends with that exception, and nobody is blocked.
     */
    void commit(Output output);

    /** Passes a piece of the answer on to your user. */
    @FunctionalInterface
    interface Output {
        void write() throws Exception;
    }

    /** Reports how many tokens the model wrote. Needed for {@link Failover.Builder#minTokensPerSecond}. */
    void outputTokens(long tokens);

    /**
     * Call this before the request if the route has a limit of {@link Failover.RouteOptions#tokensPerMinute}. If the
     * estimate does not fit into this minute any more, the next route is asked instead. Otherwise it does nothing.
     *
     * @param estimate question and answer together. A token is about four letters of English, or three of German
     */
    void reserveTokens(long estimate);

    /** Call this after the answer, with the real number of tokens, question and answer. Corrects the estimate. */
    void usedTokens(long total);
}
