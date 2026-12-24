package de.entwicklertraining.failover4j;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.UnaryOperator;

record Settings(int retries, Duration attemptTimeout, Duration totalTimeout, Duration cooldown, Duration maxCooldown,
                Duration recheck, Duration patience, double minTokensPerSecond, boolean callerThread,
                UnaryOperator<Runnable> context, Map<FailureKind, Reaction> reactions,
                List<Function<Throwable, FailureKind>> rules, BlockStore store,
                List<Consumer<FailoverEvent>> listeners, List<Consumer<Alert>> alerts, Time time, Backoff backoff) {

    Reaction reaction(FailureKind kind) {
        return reactions.getOrDefault(kind, kind.reaction);
    }

    /** Your own rules first, then the built-in ones. */
    Failure classify(Throwable error) {
        Failure failure = Classifier.classify(error);
        for (Function<Throwable, FailureKind> rule : rules) {
            FailureKind kind = rule.apply(error);
            if (kind != null) return failure.withKind(kind);
        }
        return failure;
    }
}
