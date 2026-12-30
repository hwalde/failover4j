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
                List<Consumer<FailoverEvent>> listeners, List<Consumer<Alert>> alerts, Duration silenceTimeout, Usage usage,
                Time time, Backoff backoff) {

    Reaction reaction(FailureKind kind) {
        return reactions.getOrDefault(kind, kind.reaction);
    }

    /** Your own rules first, then the built-in ones. */
    Failure classify(Throwable error) {
        Failure failure = Classifier.classify(error);
        for (Function<Throwable, FailureKind> rule : rules) {
            FailureKind kind = null;
            try {
                kind = rule.apply(error);
            } catch (RuntimeException broken) {   // must not hide the failure it was asked about
                broken.addSuppressed(error);
                System.getLogger("de.entwicklertraining.failover4j")
                        .log(System.Logger.Level.WARNING, "A rule of classify() failed and is ignored", broken);
            }
            if (kind != null) return failure.withKind(kind);
        }
        return failure;
    }
}
