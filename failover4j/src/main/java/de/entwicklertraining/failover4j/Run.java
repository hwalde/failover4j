package de.entwicklertraining.failover4j;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;

/**
 * A single call on its way through the routes. Start reading at {@link #execute}.
 *
 * <p>In short: ask the routes in order. If one fails, the reason decides whether to ask it again, move on or stop.
 */
final class Run<R, T> {

    /** With another route at hand, nobody wants to wait longer than this for the current one. */
    private static final Duration LONGEST_WAIT_BEFORE_SWITCHING = Duration.ofSeconds(5);
    /** Without one, waiting is the only chance. */
    private static final Duration LONGEST_WAIT_ON_THE_LAST_ROUTE = Duration.ofSeconds(60);
    private static final Duration FOREVER = Duration.ofDays(365);
    private static final int REMEMBERED_FAILURES = 50;

    private final Settings settings;
    private final Health health;
    private final List<Route<R>> routes;
    private final Failover.AttemptCall<? super R, ? extends T> call;

    private final Instant start;
    private final Instant deadline;
    private final List<FailedAttempt> failures = new ArrayList<>();
    private int attempts;
    private String feedback;
    private boolean outOfTime;

    Run(Settings settings, Health health, List<Route<R>> routes, Failover.AttemptCall<? super R, ? extends T> call) {
        this.settings = settings;
        this.health = health;
        this.routes = routes;
        this.call = call;
        this.start = settings.time().now();
        this.deadline = settings.totalTimeout() == null
                ? start.plus(FOREVER) : start.plus(settings.totalTimeout()).plus(settings.patience());
    }

    Result<T> execute() {
        Instant patienceEnds = start.plus(settings.patience());
        int round = 0;
        while (true) {
            Instant roundStart = settings.time().now();
            Result<T> result = askEveryRouteOnce();
            if (result != null) return result;

            Instant next = nextRound(++round, roundStart);
            if (outOfTime || next == null || next.isAfter(patienceEnds)) throw nobodyAnswered(earliestReopening());
            sleep(Duration.between(settings.time().now(), next));
        }
    }

    /**
     * When it is worth asking everybody again. Null if waiting changes nothing. A little chance is part of it, because
     * hundreds of calls may be waiting for the same route.
     */
    private Instant nextRound(int round, Instant roundStart) {
        Instant now = settings.time().now();
        if (routes.stream().anyMatch(route -> reopenedSince(roundStart, route))) {
            return now.plus(settings.backoff().delay(1, null));
        }
        Instant reopening = earliestReopening();
        if (reopening == null) return null;
        Instant atReopening = reopening.plus(settings.backoff().delay(1, null));
        if (routes.stream().allMatch(route -> !health.isBlocked(route) || health.isClosed(route))) return atReopening;
        // A mere cooldown is a guess, so have a look earlier, but less and less often.
        Instant earlier = now.plus(settings.backoff().delay(round, null));
        return earlier.isBefore(atReopening) ? earlier : atReopening;
    }

    /** Its time was up while we were still busy with the others. */
    private boolean reopenedSince(Instant roundStart, Route<R> route) {
        Block block = health.block(route);
        return block != null && !block.kind().needsHuman() && !block.isActive(settings.time().now())
                && !block.until().isBefore(roundStart);
    }

    /** Returns null if no route answered. */
    private Result<T> askEveryRouteOnce() {
        Set<Route<R>> lastResort = new LinkedHashSet<>();
        for (int i = 0; i < routes.size() && !outOfTime; i++) {
            Route<R> route = routes.get(i);
            Health.Entry entry = health.enter(route);
            if (entry.gate() == Health.Gate.OPEN) {
                try {
                    Result<T> result = ask(route, settings.retries(), anotherRouteAfter(i, lastResort));
                    if (result != null) return result;
                } finally {
                    health.leave(route, entry);
                }
            } else if (entry.gate() == Health.Gate.RATHER_NOT) {
                lastResort.add(route);
            } else {
                skipped(route);
            }
        }
        // A cooldown is a guess. If your own network was down for five seconds, every route is cooling down now
        // although all of them work. So before giving up, ask them once.
        for (Route<R> route : lastResort) {
            if (outOfTime) break;
            Result<T> result = ask(route, 0, true);
            if (result != null) return result;
        }
        return null;
    }

    private boolean anotherRouteAfter(int index, Set<Route<R>> lastResort) {
        return !lastResort.isEmpty()
                || routes.stream().skip(index + 1L).anyMatch(route -> !health.isBlocked(route));
    }

    /** Asks one route, several times if that makes sense. Returns null if it is the next route's turn. */
    private Result<T> ask(Route<R> route, int retries, boolean alternatives) {
        for (int retry = 1; ; retry++) {
            Instant now = settings.time().now();
            Duration left = Duration.between(now, deadline);
            if (!left.isPositive()) {
                outOfTime = true;
                return null;
            }
            Duration own = route.attemptTimeout() != null ? route.attemptTimeout() : settings.attemptTimeout();
            boolean fullTime = own != null && own.compareTo(left) <= 0;
            Current attempt = new Current(route.name(), ++attempts, now, fullTime ? own : left);
            try {
                T value = invoke(route.target(), attempt);
                if (!attempt.isCommitted()) requireContent(value);
                health.succeeded(route, now, since(now), attempt.number(), attempt.tokens);
                return new Result<>(value, route.name(), since(start), failures);
            } catch (Exception error) {
                attempt.close();
                if (attempt.outputFailure != null) throw original(attempt.outputFailure);   // the user has left, the provider did its job
                if (settings.callerThread() && Thread.currentThread().isInterrupted()) throw interrupted(error);
                Failure failure = settings.classify(error);
                if (failure.kind() == FailureKind.CANCELLED) throw original(error);
                if (failure.kind() == FailureKind.UNUSABLE) feedback = failure.message();

                Reaction reaction = attempt.isCommitted() ? Reaction.ABORT : settings.reaction(failure.kind());
                Duration delay = reaction == Reaction.RETRY ? retryDelay(failure, retry, retries, alternatives) : null;
                health.failed(route, failure, now, since(now), attempt.number(), delay);
                remember(new FailedAttempt(route.name(), failure, false));

                if (delay == null) {
                    // Cut short by the total time: the route never had a fair chance.
                    boolean fair = failure.kind() != FailureKind.TIMEOUT || fullTime;
                    if (fair) health.blockFor(route, failure);
                    if (reaction == Reaction.ABORT) throw original(error);
                    return null;
                }
                if (delay.isPositive()) sleep(delay);
                // Others may have learned in the meantime that it is no use.
                if (health.isClosed(route) || alternatives && health.isBlocked(route)) return null;
            }
        }
    }

    /** Returns null if the same route should not be asked again. */
    private Duration retryDelay(Failure failure, int retry, int retries, boolean alternatives) {
        boolean waitingHelps = failure.kind().blocking == FailureKind.Blocking.COOLDOWN;
        if (retry > (waitingHelps ? retries : Math.min(1, retries))) return null;
        if (!waitingHelps) return Duration.ZERO;
        Duration delay = settings.backoff().delay(retry, failure.retryAfter());
        Duration longest = alternatives ? LONGEST_WAIT_BEFORE_SWITCHING : LONGEST_WAIT_ON_THE_LAST_ROUTE;
        if (failure.retryAfter() != null && delay.compareTo(longest) > 0) return null;
        return settings.time().now().plus(delay).isBefore(deadline) ? delay : null;
    }

    // ---- running the user's code ----

    private T invoke(R target, Current attempt) throws Exception {
        if (settings.callerThread()) return call.apply(target, attempt);

        FutureTask<T> task = new FutureTask<>(() -> call.apply(target, attempt)) {
            @Override
            protected void done() {
                attempt.settled.complete(null);
            }
        };
        Thread worker = Thread.ofVirtual().name("failover4j-" + attempt.route()).unstarted(settings.context().apply(task));
        worker.start();
        try {
            // Interrupting closes the connection, so nobody pays for an answer that nobody reads.
            try {
                attempt.settled.get(attempt.limit.toMillis(), java.util.concurrent.TimeUnit.MILLISECONDS);
            } catch (TimeoutException e) {
                if (attempt.giveUp()) {
                    worker.interrupt();
                    throw new AttemptTimeoutException(attempt.limit);
                }
            }
            return task.get();   // finished, or committed and allowed to take its time
        } catch (InterruptedException e) {
            attempt.close();
            worker.interrupt();
            throw e;
        } catch (ExecutionException e) {
            if (e.getCause() instanceof Error error) throw error;
            if (e.getCause() instanceof InterruptedException) {   // the call's own doing, the caller was not interrupted
                throw (Exception) new CancellationException("The call was cancelled").initCause(e.getCause());
            }
            throw (Exception) e.getCause();
        }
    }

    private static void requireContent(Object value) {
        if (value == null || value instanceof CharSequence text && text.toString().isBlank()) {
            throw new UnusableAnswerException("the answer was empty");
        }
    }

    // ---- endings ----

    /** Existing catch blocks shall keep working, therefore the original exception and not one of ours. */
    private RuntimeException original(Exception error) {
        if (error instanceof InterruptedException) {
            Thread.currentThread().interrupt();
            return interrupted(error);
        }
        if (!settings.callerThread() && error.getSuppressed().length == 0) error.addSuppressed(new CalledFrom());
        return error instanceof RuntimeException runtime ? runtime : new CallAbortedException(error);
    }

    private static CancellationException interrupted(Exception error) {
        CancellationException cancelled = new CancellationException("The call was interrupted");
        cancelled.initCause(error);
        return cancelled;
    }

    private AllRoutesFailedException nobodyAnswered(Instant reopening) {
        Duration retryAfter = reopening == null ? null : Duration.between(settings.time().now(), reopening);
        return new AllRoutesFailedException(failures, retryAfter == null || !retryAfter.isPositive() ? null : retryAfter,
                since(start), outOfTime);
    }

    /** When the first blocked route comes back. Null if there is none, or if only a human can open it. */
    private Instant earliestReopening() {
        Instant earliest = null;
        for (Route<R> route : routes) {
            Block block = health.block(route);
            if (block == null || !block.isActive(settings.time().now())) continue;
            if (!block.kind().needsHuman() && (earliest == null || block.until().isBefore(earliest))) {
                earliest = block.until();
            }
        }
        return earliest;
    }

    private void skipped(Route<R> route) {
        Block block = health.block(route);
        if (block == null) return;
        remember(new FailedAttempt(route.name(), new Failure(block.kind(), null, block.reason(), null, null), true));
    }

    private void remember(FailedAttempt failure) {
        if (failures.size() == REMEMBERED_FAILURES) failures.remove(0);
        failures.add(failure);
    }

    private void sleep(Duration duration) {
        try {
            settings.time().sleep(duration);
        } catch (InterruptedException e) {
            throw original(e);
        }
    }

    private Duration since(Instant instant) {
        return Duration.between(instant, settings.time().now());
    }

    /** Your code runs on a thread of its own, so its stack trace does not show who called. This one does. */
    private static final class CalledFrom extends Throwable {
        CalledFrom() {
            super("the failover call was made here");
        }
    }

    /** The attempt that is running now. Either it commits or it is given up, never both. */
    private final class Current implements Attempt {

        private enum State { OPEN, COMMITTED, GIVEN_UP, CLOSED }

        final CompletableFuture<Void> settled = new CompletableFuture<>();
        final Duration limit;
        volatile long tokens;
        volatile Exception outputFailure;
        private final String route;
        private final int number;
        private final Instant startedAt;
        private final AtomicReference<State> state = new AtomicReference<>(State.OPEN);

        Current(String route, int number, Instant startedAt, Duration limit) {
            this.route = route;
            this.number = number;
            this.startedAt = startedAt;
            this.limit = limit;
        }

        boolean giveUp() {
            return state.compareAndSet(State.OPEN, State.GIVEN_UP);
        }

        /** Whatever still arrives from this attempt comes too late. */
        void close() {
            state.compareAndSet(State.OPEN, State.CLOSED);
        }

        boolean isCommitted() {
            return state.get() == State.COMMITTED;
        }

        @Override
        public void commit() {
            if (state.compareAndSet(State.OPEN, State.COMMITTED)) settled.complete(null);
            else if (!isCommitted()) throw new CancellationException("Too late, this attempt has been given up");
        }

        @Override
        public void commit(Output output) {
            commit();
            try {
                output.write();
            } catch (Exception e) {
                outputFailure = e;   // remembered here, because the client may replace the exception by one of its own
                throw new OutputFailedException(e);
            }
        }

        @Override
        public String route() {
            return route;
        }

        @Override
        public int number() {
            return number;
        }

        @Override
        public java.util.Optional<String> feedback() {
            return java.util.Optional.ofNullable(feedback);
        }

        @Override
        public Duration timeLeft() {
            Duration left = limit.minus(since(startedAt));
            return left.isPositive() ? left : Duration.ofMillis(1);
        }

        @Override
        public void outputTokens(long tokens) {
            this.tokens = tokens;
        }
    }
}
