package de.entwicklertraining.failover4j;

/**
 * Throw this if the call worked but you cannot use the answer. The next model is asked, and nobody is blocked.
 * The message reaches the next model via {@link Attempt#feedback()}, so say what you expected and what you got.
 */
public class UnusableAnswerException extends RuntimeException {

    private final boolean refusal;

    public UnusableAnswerException(String reason) {
        this(reason, null);
    }

    public UnusableAnswerException(String reason, Throwable cause) {
        this(reason, cause, false);
    }

    private UnusableAnswerException(String reason, Throwable cause, boolean refusal) {
        super(reason, cause);
        this.refusal = refusal;
    }

    /** The model declined to answer. Counts as {@link FailureKind#REFUSED}. */
    public static UnusableAnswerException refusal(String reason) {
        return new UnusableAnswerException(reason, null, true);
    }

    boolean isRefusal() {
        return refusal;
    }

    /** {@code throwIf(ideas.size() != 3, "expected 3 ideas, got " + ideas.size())} */
    public static void throwIf(boolean unusable, String reason) {
        if (unusable) throw new UnusableAnswerException(reason);
    }
}
