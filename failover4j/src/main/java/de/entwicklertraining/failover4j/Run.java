package de.entwicklertraining.failover4j;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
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
    /** After a timeout or a useless answer the tokens are gone. After these they are not. */
    private static final Set<FailureKind> COST_NOTHING = Set.of(FailureKind.UNAVAILABLE, FailureKind.RATE_LIMITED,
            FailureKind.ACCOUNT, FailureKind.MODEL_NOT_FOUND, FailureKind.CONTEXT_TOO_LONG, FailureKind.NOT_SUPPORTED,
            FailureKind.BAD_REQUEST);
    /**
     * Before Java 24 a virtual thread that blocks inside of synchronized keeps its carrier thread, and there are only as
     * many of those as processor cores. A few hanging calls of such a client could then stop all others, including those
     * to healthy providers. So whoever does not get a thread in time is run by an ordinary one.
     */
    private static final boolean CARRIERS_CAN_RUN_OUT = Runtime.version().feature() < 24;
    private static final Duration PATIENCE_WITH_CARRIERS = Duration.ofMillis(100);
    private static final Semaphore RESCUERS = new Semaphore(500);
    private static final long NOT_YET = Long.MIN_VALUE;

    private final Settings settings;
    private final Health health;
    private final List<Route<R>> routes;
    private final Failover.AttemptCall<? super R, ? extends T> call;

    private final Duration start;
    private final Duration deadline;
    private final List<FailedAttempt> failures = new ArrayList<>();
    private int attempts;
    private String feedback;
    private boolean outOfTime;
    /** How long until a limit of your own ends. Null if none was in the way in this round. */
    private Duration ownLimitFree;

    Run(Settings settings, Health health, List<Route<R>> routes, Failover.AttemptCall<? super R, ? extends T> call) {
        this.settings = settings;
        this.health = health;
        this.routes = routes;
        this.call = call;
        this.start = settings.time().ticks();
        this.deadline = settings.totalTimeout() == null
                ? start.plus(FOREVER) : start.plus(settings.totalTimeout()).plus(settings.patience());
    }

    Result<T> execute() {
        try {
            return askUntilSomebodyAnswers();
        } catch (AllRoutesFailedException e) {
            health.nobodyAnswered(failures, since(start));
            throw e;
        }
    }

    private Result<T> askUntilSomebodyAnswers() {
        Duration patienceEnds = start.plus(settings.patience());
        int round = 0;
        while (true) {
            Instant roundStart = settings.time().now();
            ownLimitFree = null;
            Result<T> result = askEveryRouteOnce();
            if (result != null) return result;

            // A limit of your own ends with the minute, and that is certain. So wait for it, even without patience.
            Duration pause = ownLimitFree == null ? null : ownLimitFree.plus(settings.backoff().delay(1, null));
            boolean worthIt = pause != null && !outOfTime && now().plus(pause).compareTo(deadline) < 0;
            if (!worthIt) {
                Instant next = nextRound(++round, roundStart);
                if (outOfTime || next == null) throw nobodyAnswered(earliestReopening());
                pause = Duration.between(settings.time().now(), next);
                if (now().plus(pause).compareTo(patienceEnds) > 0) throw nobodyAnswered(earliestReopening());
            }
            if (pause.isPositive()) sleep(pause);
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
                    Result<T> result = ask(route, entry, settings.retries(), anotherRouteAfter(i, lastResort));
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
            Result<T> result = ask(route, new Health.Entry(Health.Gate.RATHER_NOT, null, true), 0, true);
            if (result != null) return result;
        }
        return null;
    }

    private boolean anotherRouteAfter(int index, Set<Route<R>> lastResort) {
        return !lastResort.isEmpty()
                || routes.stream().skip(index + 1L).anyMatch(route -> !health.isBlocked(route));
    }

    /** Asks one route, several times if that makes sense. Returns null if it is the next route's turn. */
    private Result<T> ask(Route<R> route, Health.Entry entry, int retries, boolean alternatives) {
        Failure before = null;
        for (int retry = 1; ; retry++) {
            Instant now = settings.time().now();
            Duration began = now();
            Duration left = deadline.minus(began);
            if (!left.isPositive()) {
                outOfTime = true;
                return null;
            }
            Duration own = route.attemptTimeout() != null ? route.attemptTimeout() : settings.attemptTimeout();
            boolean fullTime = own != null && own.compareTo(left) <= 0;
            Current attempt = new Current(route, attempts + 1, began, fullTime ? own : left);
            try {
                attempt.countRequest();
                attempts++;
                T value = invoke(route.target(), attempt);
                if (!attempt.isCommitted()) requireContent(value);
                health.succeeded(route, entry, now, since(began), attempt.number(), attempt.tokens);
                return new Result<>(value, route.name(), since(start), failures);
            } catch (Exception error) {
                boolean committed = attempt.isCommitted();
                attempt.end();
                if (attempt.outputFailure != null) throw original(attempt.outputFailure);   // the user has left, the provider did its job
                if (settings.callerThread() && Thread.currentThread().isInterrupted()) throw interrupted(error);
                Failure failure = settings.classify(error);
                if (failure.kind() == FailureKind.CANCELLED) throw original(error);
                if (failure.kind() == FailureKind.OWN_LIMIT && !committed) {
                    attempt.giveBack();
                    Duration free = Classifier.ownLimit(error);
                    if (free != null && (ownLimitFree == null || free.compareTo(ownLimitFree) < 0)) ownLimitFree = free;
                    health.notAsked(route, failure, attempt.number());
                    remember(new FailedAttempt(route.name(), failure, true));
                    if (before != null) health.blockFor(route, before, began);   // it was a repetition, and the provider is still down
                    return null;
                }
                if (failure.kind() == FailureKind.UNUSABLE) feedback = failure.message();
                if (!committed && failure.status() != null && COST_NOTHING.contains(failure.kind())) attempt.giveBackTokens();
                before = failure;

                Reaction reaction = committed ? Reaction.ABORT : settings.reaction(failure.kind());
                Duration delay = reaction == Reaction.RETRY ? retryDelay(failure, retry, retries, alternatives) : null;
                health.failed(route, entry, failure, now, since(began), attempt.number(), delay);
                remember(new FailedAttempt(route.name(), failure, false));

                if (delay == null) {
                    // Cut short by the total time, or no thread was free: the route never had a fair chance.
                    boolean fair = failure.kind() != FailureKind.TIMEOUT || attempt.hadAThread
                            && (fullTime || attempt.limit.multipliedBy(2).compareTo(settings.totalTimeout()) >= 0);
                    if (fair) health.blockFor(route, failure, began);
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
        return now().plus(delay).compareTo(deadline) < 0 ? delay : null;
    }

    // ---- running the user's code ----

    private T invoke(R target, Current attempt) throws Exception {
        if (settings.callerThread()) return call.apply(target, attempt);

        Work<T> work = new Work<>(() -> call.apply(target, attempt), attempt.settled);
        Runnable withContext = settings.context().apply(work);
        Runnable safe = () -> {
            if (!work.claim()) return;   // the other thread was faster
            Throwable broken = null;
            try {
                withContext.run();
            } catch (Throwable error) {
                broken = error;
            }
            work.failUnlessDone(broken);
        };
        Thread.ofVirtual().name("failover4j-" + attempt.route()).start(safe);
        try {
            if (!settled(attempt, work, safe) && attempt.giveUp()) {
                attempt.hadAThread = work.startedWithin(attempt.limit);
                throw new AttemptTimeoutException(attempt.limit);
            }
            if (settings.silenceTimeout() != null && attempt.isCommitted()) watchForSilence(attempt, work);
            return work.get();   // finished, or committed and allowed to take its time
        } catch (InterruptedException e) {
            attempt.end();
            throw e;
        } catch (ExecutionException e) {
            if (e.getCause() instanceof Error error) throw error;
            if (e.getCause() instanceof InterruptedException) {   // the call's own doing, the caller was not interrupted
                throw (Exception) new CancellationException("The call was cancelled").initCause(e.getCause());
            }
            throw (Exception) e.getCause();
        } finally {
            work.cancel(true);   // Interrupting closes the connection, so nobody pays for an answer that nobody reads.
        }
    }

    /** Waits until the call is done or has committed. False if the time is up. */
    private boolean settled(Current attempt, Work<T> work, Runnable safe) throws InterruptedException, ExecutionException {
        Duration limit = attempt.limit;
        if (CARRIERS_CAN_RUN_OUT && limit.compareTo(PATIENCE_WITH_CARRIERS) > 0) {
            if (settledWithin(attempt, PATIENCE_WITH_CARRIERS)) return true;
            limit = limit.minus(PATIENCE_WITH_CARRIERS);
            if (!work.hasStarted() && RESCUERS.tryAcquire()) {
                Thread.ofPlatform().daemon().name("failover4j-rescue").start(() -> {
                    try {
                        safe.run();
                    } finally {
                        RESCUERS.release();
                    }
                });
            }
        }
        return settledWithin(attempt, limit);
    }

    private boolean settledWithin(Current attempt, Duration time) throws InterruptedException, ExecutionException {
        try {
            attempt.settled.get(time.toNanos(), TimeUnit.NANOSECONDS);
            return true;
        } catch (TimeoutException e) {
            return false;
        }
    }

    /** After the first token the attempt may take as long as it likes, but it has to keep talking. */
    private void watchForSilence(Current attempt, Work<T> work) throws InterruptedException, ExecutionException {
        Duration silence = settings.silenceTimeout();
        while (true) {
            // While your page takes its time to show something, the model is not to blame.
            Duration left = attempt.writing ? silence : silence.minus(now().minus(attempt.lastSign));
            if (!left.isPositive()) {
                throw new AttemptTimeoutException("the stream fell silent for " + Text.duration(silence));
            }
            try {
                work.get(left.toNanos(), TimeUnit.NANOSECONDS);
                return;
            } catch (TimeoutException e) {
                // look again, there may have been a sign of life in the meantime
            }
        }
    }

    static RuntimeException contextFailed(Throwable cause) {
        return new IllegalStateException("The wrapper given to propagateContext " + (cause == null
                ? "did not run the work" : "failed: " + cause), cause);
    }

    /** The user's code. Whichever thread comes first runs it. */
    private static final class Work<T> extends FutureTask<T> {

        private final CompletableFuture<Void> settled;
        private final long created;
        private final AtomicLong started = new AtomicLong(NOT_YET);

        Work(Callable<T> call, CompletableFuture<Void> settled) {
            super(call);
            this.settled = settled;
            this.created = System.nanoTime();
        }

        /** Only one thread may run it, and with it everything around it. */
        boolean claim() {
            return started.compareAndSet(NOT_YET, System.nanoTime());
        }

        boolean hasStarted() {
            return started.get() != NOT_YET;
        }

        /** Did it have most of the time for itself? */
        boolean startedWithin(Duration limit) {
            return hasStarted() && (started.get() - created) * 4 < limit.toNanos();
        }

        void failUnlessDone(Throwable broken) {
            if (!isDone()) setException(contextFailed(broken));
        }

        @Override
        protected void done() {
            settled.complete(null);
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
        if (ownLimitFree != null && (retryAfter == null || ownLimitFree.compareTo(retryAfter) < 0)) retryAfter = ownLimitFree;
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

    private Duration now() {
        return settings.time().ticks();
    }

    private Duration since(Duration earlier) {
        return now().minus(earlier);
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
        private final Route<R> target;
        private final Duration startedAt;
        volatile boolean hadAThread = true;
        volatile Duration lastSign;
        volatile boolean writing;
        private Instant minute;
        private volatile long reserved;
        private final AtomicReference<State> state = new AtomicReference<>(State.OPEN);

        Current(Route<R> target, int number, Duration startedAt, Duration limit) {
            this.target = target;
            this.route = target.name();
            this.number = number;
            this.startedAt = startedAt;
            this.limit = limit;
        }

        boolean giveUp() {
            return state.compareAndSet(State.OPEN, State.GIVEN_UP);
        }

        /** Whatever still arrives from this attempt comes too late. */
        void end() {
            state.updateAndGet(now -> now == State.GIVEN_UP ? now : State.CLOSED);
        }

        /** Before the request goes out, so that the provider never sees the one that is too much. */
        void countRequest() {
            minute = settings.usage().reserve(target, "requests", target.requestsPerMinute(), 1);
        }

        /** The tokens did not fit, so the request was not sent. */
        void giveBack() {
            if (minute != null) settings.usage().correct(target, "requests", target.requestsPerMinute(), minute, -1);
        }

        /** The provider has rejected the request, so nobody has written anything. */
        void giveBackTokens() {
            if (reserved > 0) usedTokens(0);
        }

        @Override
        public void reserveTokens(long estimate) {
            if (target.tokensPerMinute() <= 0 || estimate <= 0) return;
            settings.usage().reserve(target, "tokens", target.tokensPerMinute(), estimate);
            reserved += estimate;
        }

        @Override
        public void usedTokens(long total) {
            settings.usage().correct(target, "tokens", target.tokensPerMinute(), minute, total - reserved);
            reserved = total;
        }

        boolean isCommitted() {
            return state.get() == State.COMMITTED;
        }

        @Override
        public void commit() {
            lastSign = now();
            if (state.compareAndSet(State.OPEN, State.COMMITTED)) settled.complete(null);
            else if (!isCommitted()) throw new CancellationException("Too late, this attempt has been given up");
        }

        @Override
        public void commit(Output output) {
            writing = true;
            try {
                commit();
                output.write();
            } catch (CancellationException e) {
                if (state.get() != State.COMMITTED) throw e;   // too late, not the output's fault
                outputFailure = e;
                throw new OutputFailedException(e);
            } catch (Exception e) {
                outputFailure = e;   // remembered here, because the client may replace the exception by one of its own
                throw new OutputFailedException(e);
            } finally {
                lastSign = now();
                writing = false;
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
