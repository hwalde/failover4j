package de.entwicklertraining.failover4j;

/**
 * Why a call failed. The reason decides what helps: waiting, switching, or fixing something yourself.
 *
 * <p>Ask first who caused the problem. A provider that is down deserves a break. Your own broken request does not
 * get better at another provider, and blocking a healthy provider for it would take it away from everybody else.
 */
public enum FailureKind {

    /** The provider works but does not let you through right now (429). Waiting helps. */
    RATE_LIMITED(Reaction.RETRY, Blocking.COOLDOWN),

    /** The provider is down, overloaded or unreachable (5xx, 529, connection lost). */
    UNAVAILABLE(Reaction.RETRY, Blocking.COOLDOWN),

    /** No answer in time. Asking the same provider again would cost the same time again, so the next route is asked. */
    TIMEOUT(Reaction.NEXT_ROUTE, Blocking.COOLDOWN),

    /** The answers arrive, but the last ones came too slowly. See {@link Failover.Builder#minTokensPerSecond}. */
    TOO_SLOW(Reaction.NEXT_ROUTE, Blocking.COOLDOWN),

    /** Your account: invalid key, no credit left, quota used up (401, 402, 403, some 429). A human has to fix it. */
    ACCOUNT(Reaction.NEXT_ROUTE, Blocking.UNTIL_FIXED),

    /** The model does not exist, was retired, or is not available to you. A human has to fix it. */
    MODEL_NOT_FOUND(Reaction.NEXT_ROUTE, Blocking.UNTIL_FIXED),

    /** The conversation does not fit into this model's context window. A model with a larger one may still answer. */
    CONTEXT_TOO_LONG(Reaction.NEXT_ROUTE, Blocking.NONE),

    /**
     * This model cannot do what the request asks for, such as tools or images, or the provider behind a gateway did not
     * accept it. Another one may.
     */
    NOT_SUPPORTED(Reaction.NEXT_ROUTE, Blocking.NONE),

    /** The model or its content filter refused to answer. Another model may decide differently. */
    REFUSED(Reaction.NEXT_ROUTE, Blocking.NONE),

    /**
     * You have set a limit for this route, and it is used up for this minute. The provider was not even asked. See
     * {@link Failover.RouteOptions#requestsPerMinute}.
     */
    OWN_LIMIT(Reaction.NEXT_ROUTE, Blocking.NONE),
    /** Status 200, but the answer is no good: empty, broken JSON, or rejected by your own check. */
    UNUSABLE(Reaction.NEXT_ROUTE, Blocking.NONE),

    /** The request, or your code around it, is wrong. No other provider can solve that. */
    BAD_REQUEST(Reaction.ABORT, Blocking.NONE),

    /** Somebody cancelled the call. That is nobody's failure. */
    CANCELLED(Reaction.ABORT, Blocking.NONE),

    /** Nobody recognised the exception. The next route is asked, nobody is blocked. */
    UNKNOWN(Reaction.NEXT_ROUTE, Blocking.NONE);

    enum Blocking { NONE, COOLDOWN, UNTIL_FIXED }

    final Reaction reaction;
    final Blocking blocking;

    FailureKind(Reaction reaction, Blocking blocking) {
        this.reaction = reaction;
        this.blocking = blocking;
    }

    /** True if waiting does not help and somebody has to act: top up credit, replace a key, change a model name. */
    public boolean needsHuman() {
        return blocking == Blocking.UNTIL_FIXED;
    }
}
