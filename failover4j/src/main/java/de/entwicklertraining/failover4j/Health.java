package de.entwicklertraining.failover4j;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Consumer;

/** What we have learned about the routes. Shared by all calls. */
final class Health {

    /** May a route be asked? */
    enum Gate {
        OPEN,
        /** Rather not. But if nothing else is left, asking beats giving up. */
        RATHER_NOT,
        /** No. We know that it would fail. */
        CLOSED
    }

    private static final System.Logger LOG = System.getLogger("de.entwicklertraining.failover4j");
    private static final int UNUSABLE_ANSWERS_BEFORE_ALERT = 3;
    /** A probe may be a long stream. After that somebody else may try. */
    private static final Duration LONGEST_PROBE = Duration.ofMinutes(10);
    /** Some providers name the end of the month. Better to have a look every hour. */
    private static final Duration LONGEST_RETRY_AFTER = Duration.ofHours(1);

    private final Settings settings;
    private final Map<String, Memory> memories = new ConcurrentHashMap<>();
    private final Set<String> alerted = ConcurrentHashMap.newKeySet();

    Health(Settings settings) {
        this.settings = settings;
    }

    /** @param probe set if this call finds out for all others whether the route works again */
    record Entry(Gate gate, Instant probe) {
    }

    Entry enter(Route<?> route) {
        Block block = block(route);
        if (block == null) return new Entry(Gate.OPEN, null);
        Instant now = settings.time().now();
        if (block.isActive(now)) return new Entry(block.strict() ? Gate.CLOSED : Gate.RATHER_NOT, null);
        // The time is up. One call finds out whether the route works again, the others do not have to wait for it.
        AtomicReference<Instant> probing = memory(route).probing;
        Instant running = probing.get();
        boolean mayProbe = running == null || running.plus(LONGEST_PROBE).isBefore(now);
        return mayProbe && probing.compareAndSet(running, now)
                ? new Entry(Gate.OPEN, now) : new Entry(Gate.RATHER_NOT, null);
    }

    void leave(Route<?> route, Entry entry) {
        if (entry.probe() != null) memory(route).probing.compareAndSet(entry.probe(), null);
    }

    /** Somebody else may have learned in the meantime that asking is pointless. */
    boolean isClosed(Route<?> route) {
        Block block = block(route);
        return block != null && block.strict() && block.isActive(settings.time().now());
    }

    /** The block that weighs most, possibly an expired one, or null. */
    Block block(Route<?> route) {
        Block own = load(route.key());
        if (route.account() == null) return own;
        Block account = load(route.accountKey());
        if (account == null) return own;
        // An account is only ever blocked for good reason, so it outweighs a mere cooldown.
        return own == null || account.isActive(settings.time().now()) || account.until().isAfter(own.until())
                ? account : own;
    }

    boolean isBlocked(Route<?> route) {
        Block block = block(route);
        return block != null && block.isActive(settings.time().now());
    }

    void succeeded(Route<?> route, Instant startedAt, Duration duration, int attempt, long tokens) {
        Memory memory = memory(route);
        memory.successes.increment();
        memory.unusable.set(0);
        alerted.remove(route.name() + FailureKind.UNUSABLE);
        providerIsAlive(route, startedAt);
        emit(new FailoverEvent.Succeeded(route.name(), duration, attempt));
        if (settings.minTokensPerSecond() > 0 && memory.isTooSlow(tokens, duration, settings.minTokensPerSecond())) {
            String reason = "the last answers came at less than " + settings.minTokensPerSecond() + " tokens per second";
            cooldown(route, new Failure(FailureKind.TOO_SLOW, null, reason, null, null));
        }
    }

    void failed(Route<?> route, Failure failure, Instant startedAt, Duration duration, int attempt, Duration retryIn) {
        Memory memory = memory(route);
        memory.failures.increment();
        emit(new FailoverEvent.Failed(route.name(), failure, duration, attempt, retryIn));
        switch (failure.kind()) {
            case UNUSABLE -> {   // no proof that the route works again
                if (memory.unusable.incrementAndGet() >= UNUSABLE_ANSWERS_BEFORE_ALERT) {
                    alert(route.name(), route, failure, "Its last " + UNUSABLE_ANSWERS_BEFORE_ALERT
                            + " answers were all rejected. Check the prompt and your own check.");
                }
            }
            case REFUSED, CONTEXT_TOO_LONG, NOT_SUPPORTED -> providerIsAlive(route, startedAt);
            case BAD_REQUEST -> {   // without a status it is a bug in your code and says nothing about the provider
                if (failure.status() != null) providerIsAlive(route, startedAt);
            }
            default -> { }
        }
    }

    /** Leaves the route out for a while, if the failure calls for it. */
    void blockFor(Route<?> route, Failure failure) {
        switch (failure.kind().blocking) {
            case NONE -> { }
            case COOLDOWN -> cooldown(route, failure);
            case UNTIL_FIXED -> {
                Instant now = settings.time().now();
                boolean account = failure.kind() == FailureKind.ACCOUNT;
                String key = account && Classifier.concernsTheWholeAccount(failure) ? route.accountKey() : route.key();
                Block previous = load(key);
                save(key, route, new Block(failure.kind(), failure.message(), now, now.plus(settings.recheck()), 1, true));
                if (previous != null && previous.kind() == failure.kind()) return;   // the same incident as before
                alert(key, route, failure, account
                        ? "Check the API key, the credit and the limits of the account."
                        : "Check the model name, and whether the model has been retired.");
            }
        }
    }

    private void cooldown(Route<?> route, Failure failure) {
        Instant now = settings.time().now();
        Block previous = load(route.key());
        int level = 1;
        if (previous != null) level = previous.isActive(now) ? previous.level() : previous.level() + 1;
        Duration pause = failure.retryAfter();
        boolean strict = pause != null;
        if (strict && pause.compareTo(LONGEST_RETRY_AFTER) > 0) pause = LONGEST_RETRY_AFTER;
        if (pause == null) {
            long factor = 1L << Math.min(level - 1, 20);
            pause = settings.cooldown().multipliedBy(factor);
            if (pause.compareTo(settings.maxCooldown()) > 0) pause = settings.maxCooldown();
        }
        save(route.key(), route, new Block(failure.kind(), failure.message(), now, now.plus(pause), level, strict));
    }

    void blockByHand(Route<?> route, Duration duration) {
        Instant now = settings.time().now();
        save(route.key(), route, new Block(FailureKind.UNAVAILABLE, Block.BY_HAND, now, now.plus(duration), 1, true));
    }

    void reset(Route<?> route) {
        remove(route.key());
        remove(route.accountKey());
        for (FailureKind kind : FailureKind.values()) forgetAlert(route, kind);
        memory(route).forget();
    }

    RouteStatus status(Route<?> route) {
        Block block = block(route);
        boolean blocked = block != null && block.isActive(settings.time().now());
        Memory memory = memory(route);
        return new RouteStatus(route.name(), !blocked, blocked ? block : null, memory.successes.sum(),
                memory.failures.sum(), memory.median());
    }

    /** An answer from a call that began before the block says nothing about the time after it. */
    private void providerIsAlive(Route<?> route, Instant startedAt) {
        boolean recovered = false;
        for (String key : new TreeSet<>(List.of(route.key(), route.accountKey()))) {
            Block block = load(key);
            if (block == null) {   // the incident is over, even if another instance has noticed that before us
                alerted.remove(key + FailureKind.ACCOUNT);
                alerted.remove(key + FailureKind.MODEL_NOT_FOUND);
            }
            boolean byHand = block != null && block.isByHand() && block.isActive(settings.time().now());
            if (block != null && !byHand && !startedAt.isBefore(block.since())) {
                remove(key);
                recovered = true;
            }
        }
        if (recovered) {
            forgetAlert(route, FailureKind.ACCOUNT);
            forgetAlert(route, FailureKind.MODEL_NOT_FOUND);
            LOG.log(System.Logger.Level.INFO, "{0}: works again", route.name());
            emit(new FailoverEvent.Recovered(route.name()));
        }
    }

    private void save(String key, Route<?> route, Block block) {
        Block current = load(key);
        // A call that was already on its way must not soften what is known for sure.
        if (current != null && current.strict() && current.isActive(block.since()) && !block.isByHand()
                && (!block.strict() || block.until().isBefore(current.until()))) return;
        try {
            settings.store().put(key, block);
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.WARNING, "BlockStore failed, " + route.name() + " is not blocked", e);
        }
        // With hundreds of calls at once, each of them reports the same trouble. Once is enough.
        if (current != null && current.isActive(block.since()) && current.kind() == block.kind()) return;
        LOG.log(System.Logger.Level.WARNING, "{0}: left out until {1}, {2}: {3}", route.name(), block.until(),
                block.kind(), block.reason());
        emit(new FailoverEvent.Blocked(route.name(), block.kind(), block.until()));
    }

    private Block load(String key) {
        try {
            return settings.store().get(key);
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.WARNING, "BlockStore failed, treating " + key + " as not blocked", e);
            return null;
        }
    }

    private void remove(String key) {
        try {
            settings.store().remove(key);
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.WARNING, "BlockStore failed, could not unblock " + key, e);
        }
    }

    private void forgetAlert(Route<?> route, FailureKind kind) {
        for (String key : List.of(route.name(), route.key(), route.accountKey())) alerted.remove(key + kind);
    }

    /** Once per incident, not once per call. On a thread of its own, because sending a mail takes time. */
    private void alert(String key, Route<?> route, Failure failure, String advice) {
        if (!alerted.add(key + failure.kind())) return;
        Alert alert = new Alert(route.name(), failure, "LLM route \"" + route.name() + "\" needs you. "
                + sentence(failure.toString()) + " " + advice);
        LOG.log(System.Logger.Level.ERROR, alert.message());
        for (Consumer<Alert> listener : settings.alerts()) {
            Thread.ofVirtual().name("failover4j-alert").start(() -> tell(listener, alert));
        }
    }

    private static String sentence(String text) {
        return text.endsWith(".") ? text : text + ".";
    }

    private void emit(FailoverEvent event) {
        settings.listeners().forEach(listener -> tell(listener, event));
    }

    private static <E> void tell(Consumer<E> listener, E event) {
        try {
            listener.accept(event);
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.WARNING, "A listener failed for " + event, e);
        }
    }

    private Memory memory(Route<?> route) {
        return memories.computeIfAbsent(route.name(), name -> new Memory());
    }

    /** What only this instance knows. */
    private static final class Memory {
        private static final int SAMPLES = 5;
        private static final int MIN_TOKENS = 50;   // short answers say nothing about speed

        final AtomicReference<Instant> probing = new AtomicReference<>();
        final AtomicInteger unusable = new AtomicInteger();
        final LongAdder successes = new LongAdder();
        final LongAdder failures = new LongAdder();
        private final Deque<Double> speeds = new ArrayDeque<>();

        /** The median forgives a single slow answer. After the verdict the route starts afresh. */
        synchronized boolean isTooSlow(long tokens, Duration duration, double min) {
            if (tokens < MIN_TOKENS) return false;
            speeds.addLast(tokens * 1000.0 / Math.max(1, duration.toMillis()));
            if (speeds.size() > SAMPLES) speeds.removeFirst();
            boolean tooSlow = speeds.size() == SAMPLES && median().orElseThrow() < min;
            if (tooSlow) speeds.clear();
            return tooSlow;
        }

        synchronized OptionalDouble median() {
            return speeds.stream().mapToDouble(d -> d).sorted().skip(speeds.size() / 2).findFirst();
        }

        synchronized void forget() {
            speeds.clear();
            unusable.set(0);
            probing.set(null);
        }
    }
}
