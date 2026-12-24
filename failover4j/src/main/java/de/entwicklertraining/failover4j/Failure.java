package de.entwicklertraining.failover4j;

import java.time.Duration;
import java.util.Objects;

/**
 * What went wrong, reduced to what matters for the decision.
 *
 * @param kind       the reason
 * @param status     HTTP status, or null if there was none
 * @param message    short description, one line
 * @param retryAfter how long the provider asks you to wait, or null if it did not say
 * @param error      the original exception, or null
 */
public record Failure(FailureKind kind, Integer status, String message, Duration retryAfter, Throwable error) {

    public Failure {
        Objects.requireNonNull(kind, "kind");
        message = Text.shorten(message);
    }

    /**
     * Classifies an exception the way the library does it. Useful in tests, and to find out why something was
     * (not) recognised.
     */
    public static Failure of(Throwable error) {
        return Classifier.classify(error);
    }

    Failure withKind(FailureKind other) {
        return new Failure(other, status, message, retryAfter, error);
    }

    @Override
    public String toString() {
        String text = message;
        if (status != null && !text.contains(status.toString())) text = "HTTP " + status + " " + text;
        if (retryAfter != null) text += " (retry after " + Text.duration(retryAfter) + ")";
        return kind + ": " + text;
    }
}
