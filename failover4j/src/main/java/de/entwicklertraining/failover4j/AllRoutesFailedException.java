package de.entwicklertraining.failover4j;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * No route answered. Tell your user, or try again later. Never turn this into {@code return false} or
 * {@code return null}: "nobody answered" is not the same as "no".
 */
public class AllRoutesFailedException extends RuntimeException {

    private final transient List<FailedAttempt> failures;
    private final transient Duration retryAfter;

    AllRoutesFailedException(List<FailedAttempt> failures, Duration retryAfter, Duration elapsed, boolean outOfTime) {
        super(describe(failures, elapsed, outOfTime), lastError(failures));
        this.failures = List.copyOf(failures);
        this.retryAfter = retryAfter;
        for (int i = 0; i < failures.size(); i++) {
            Throwable error = failures.get(i).failure().error();
            if (error != null && error != getCause()) addSuppressed(error);
        }
    }

    /** What every route said, in order. */
    public List<FailedAttempt> failures() {
        return failures == null ? List.of() : failures;
    }

    /** When it is worth trying again. Empty if a human has to act first, or if nothing speaks against doing it now. */
    public Optional<Duration> retryAfter() {
        return Optional.ofNullable(retryAfter);
    }

    private static Throwable lastError(List<FailedAttempt> failures) {
        for (int i = failures.size() - 1; i >= 0; i--) {
            if (failures.get(i).failure().error() != null) return failures.get(i).failure().error();
        }
        return null;
    }

    private static String describe(List<FailedAttempt> failures, Duration elapsed, boolean outOfTime) {
        int width = failures.stream().mapToInt(f -> f.route().length()).max().orElse(0);
        Map<String, Integer> lines = new LinkedHashMap<>();
        for (FailedAttempt f : failures) {
            lines.merge(f.route() + " ".repeat(width - f.route().length()) + "  "
                    + (!f.skipped() ? "" : f.failure().kind() == FailureKind.OWN_LIMIT ? "(not asked) " : "(skipped, blocked) ") + f.failure(), 1, Integer::sum);
        }
        String details = lines.entrySet().stream()
                .map(line -> "\n  " + line.getKey() + (line.getValue() > 1 ? " (" + line.getValue() + " times)" : ""))
                .collect(Collectors.joining());
        return "No route answered within " + Text.duration(elapsed)
                + (outOfTime ? ", the total time is used up" : "") + ":" + details + hint(failures);
    }

    /** If every model stumbles over the same thing, it is hardly the models' fault. */
    private static String hint(List<FailedAttempt> failures) {
        long routes = failures.stream().map(FailedAttempt::route).distinct().count();
        List<FailureKind> kinds = failures.stream().map(f -> f.failure().kind()).distinct().toList();
        if (kinds.size() != 1 || routes < 2 && kinds.get(0) != FailureKind.OWN_LIMIT) return "";
        return switch (kinds.get(0)) {
            case UNUSABLE -> "\nEvery model's answer was rejected. Check your prompt, your input and your own check "
                    + "before you blame the models.";
            case UNAVAILABLE, TIMEOUT -> "\nAll providers at once is unlikely. Check your own network or proxy.";
            case CONTEXT_TOO_LONG -> "\nThe conversation is too long for every model. Shorten it, or add a model with "
                    + "a larger context window.";
            case OWN_LIMIT -> "\nThe limits you have set yourself are used up. Raise them, wait, or add a route.";
            default -> "";
        };
    }
}
