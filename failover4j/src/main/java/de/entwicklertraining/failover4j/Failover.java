package de.entwicklertraining.failover4j;

import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.UnaryOperator;

/**
 * Asks the next provider when one fails.
 *
 * <pre>{@code
 * Failover<String> models = Failover.of("deepseek/deepseek-v4-flash", "anthropic/claude-haiku-5.5");
 *
 * String answer = models.call(model -> ask(model, "Which flights leave for Munich today?"));
 * }</pre>
 *
 * <p>A route is whatever your call needs to reach a model: a model name, a client, a Spring AI {@code ChatModel}, a
 * record of your own. The order of the routes is your order of preference.
 *
 * <p>An instance remembers which routes are down. So create it once and share it: thread-safe, and one call's
 * failure saves the next one the wait.
 *
 * @param <R> type of the routes
 */
public final class Failover<R> {

    /** One call to one route. Throw whatever you like, the library finds out what it means. */
    @FunctionalInterface
    public interface Call<R, T> {
        T apply(R route) throws Exception;
    }

    /** Like {@link Call}, for calls that want to know more about the attempt or report something back. */
    @FunctionalInterface
    public interface AttemptCall<R, T> {
        T apply(R route, Attempt attempt) throws Exception;
    }

    /** Settings for a single route. */
    public interface RouteOptions {

        /**
         * Routes with the same account name share its fate: if the key is invalid or the credit is gone, all of them
         * are left out. Without this, every model behind the same key has to fail on its own.
         */
        RouteOptions account(String account);

        /** Overrides {@link Builder#attemptTimeout} for this route. */
        RouteOptions attemptTimeout(Duration timeout);

        /**
         * How often you want to ask this route per minute at most. If it is used up, the next route is asked, and if there
         * is none, the call waits for the next minute. The provider never gets to see the request that is too much. Stay
         * a little below the limit of your provider.
         */
        RouteOptions requestsPerMinute(int limit);

        /**
         * The same for tokens, question and answer together. The calls have to report an estimate before the request with
         * {@link Attempt#reserveTokens} and the real number afterwards with {@link Attempt#usedTokens}. The adapters for
         * Spring AI and LangChain4j do that for you.
         */
        RouteOptions tokensPerMinute(long limit);
    }

    private final Settings settings;
    private final Health health;
    private final List<Route<R>> routes;

    private Failover(Settings settings, Health health, List<Route<R>> routes) {
        this.settings = settings;
        this.health = health;
        this.routes = List.copyOf(routes);
    }

    /** Routes in order of preference, with sensible defaults for everything else. */
    @SafeVarargs
    public static <R> Failover<R> of(R first, R... others) {
        Builder<R> builder = new Builder<R>().route(first);
        for (R other : others) builder.route(other);
        return builder.build();
    }

    /** For names, time limits, alerts and more: {@code Failover.<ChatModel>builder().route("claude", claude)...} */
    public static <R> Builder<R> builder() {
        return new Builder<>();
    }

    // ---- asking ----

    /**
     * Asks the routes in order until one gives a usable answer.
     *
     * <p>Null and blank text do not count as an answer. If you cannot use an answer for another reason, throw an
     * {@link UnusableAnswerException} inside the call.
     *
     * <p>Put the answer into a variable before you print it. {@code System.out.println(models.call(...))} does not compile
     * ("reference to println is ambiguous"), because Java cannot decide between {@code String} and {@code char[]}.
     *
     * @throws AllRoutesFailedException if no route answered
     * @throws CallAbortedException     if a checked exception shows that another route would not help. Unchecked ones
     *                                  are thrown as they are
     */
    public <T> T call(Call<? super R, ? extends T> call) {
        return this.<T>callForResult(call).value();
    }

    /** Like {@link #call(Call)}, with access to the current {@link Attempt}. Needed for streaming and feedback. */
    public <T> T call(AttemptCall<? super R, ? extends T> call) {
        return this.<T>callForResult(call).value();
    }

    /** Like {@link #call(Call)}, but also tells you who answered and what went wrong before. */
    public <T> Result<T> callForResult(Call<? super R, ? extends T> call) {
        Objects.requireNonNull(call, "call");
        return callForResult((route, attempt) -> call.apply(route));
    }

    /** Like {@link #call(AttemptCall)}, but also tells you who answered and what went wrong before. */
    public <T> Result<T> callForResult(AttemptCall<? super R, ? extends T> call) {
        Objects.requireNonNull(call, "call");
        return new Run<R, T>(settings, health, routes, call).execute();
    }

    /** Runs the call on a virtual thread. {@code cancel} and {@code orTimeout} also stop the request to the provider. */
    public <T> CompletableFuture<T> callAsync(Call<? super R, ? extends T> call) {
        Objects.requireNonNull(call, "call");
        return callAsync((route, attempt) -> call.apply(route));
    }

    /** Runs the call on a virtual thread. {@code cancel} and {@code orTimeout} also stop the request to the provider. */
    public <T> CompletableFuture<T> callAsync(AttemptCall<? super R, ? extends T> call) {
        Objects.requireNonNull(call, "call");
        CompletableFuture<T> future = new CompletableFuture<>();
        AtomicBoolean finished = new AtomicBoolean();
        Runnable work = settings.context().apply(() -> {
            try {
                T value = this.<T>call(call);
                finished.set(true);
                future.complete(value);
            } catch (Throwable error) {
                finished.set(true);
                future.completeExceptionally(error);
            }
        });
        Thread thread = Thread.ofVirtual().name("failover4j").unstarted(() -> {
            Throwable broken = null;
            try {
                work.run();
            } catch (Throwable error) {
                broken = error;
            }
            // The work above completes the future. If it has not, the wrapper of propagateContext never ran it.
            if (finished.compareAndSet(false, true)) future.completeExceptionally(Run.contextFailed(broken));
        });
        future.whenComplete((value, error) -> {
            if (!finished.get()) thread.interrupt();   // cancel(), orTimeout() or completed by somebody else
        });
        thread.start();
        return future;
    }

    // ---- looking after the routes ----

    /**
     * The same routes in another order, or only some of them. What one learns, the other knows too. So every task can
     * have its own favourite: {@code models.withRoutes("claude", "deepseek")}.
     */
    public Failover<R> withRoutes(String... names) {
        if (names.length == 0) throw new IllegalArgumentException("Name at least one route");
        List<Route<R>> selected = new ArrayList<>();
        for (String name : names) selected.add(find(name));
        return new Failover<>(settings, health, selected);
    }

    /** The routes in order of preference, as you added them. */
    public List<R> routes() {
        return routes.stream().map(Route::target).toList();
    }

    /** The state of every route, for a health page or a log line. */
    public List<RouteStatus> status() {
        return routes.stream().map(health::status).toList();
    }

    /** Leaves a route out for a while: maintenance, or you want to see your failover work. */
    public void block(String route, Duration duration) {
        health.blockByHand(find(route), positive(duration, "duration"));
    }

    /**
     * Asks the route again right away, for example after you topped up the credit. Also unblocks its account. The
     * successes and failures in {@link #status()} keep counting, so that your metrics do not jump. The measured speed is
     * forgotten.
     */
    public void reset(String route) {
        health.reset(find(route));
    }

    /** Asks all routes again right away, like {@link #reset}. */
    public void resetAll() {
        routes.forEach(health::reset);
    }

    @Override
    public String toString() {
        return "Failover" + routes.stream().map(Route::name).toList();
    }

    private Route<R> find(String name) {
        return routes.stream().filter(route -> route.name().equals(name)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("No route named \"" + name + "\". There are "
                        + routes.stream().map(Route::name).toList()));
    }

    static Duration positive(Duration duration, String name) {
        Objects.requireNonNull(duration, name);
        if (!duration.isPositive()) throw new IllegalArgumentException(name + " must be positive, but was " + duration);
        return duration;
    }

    /** Everything you can set. All of it is optional except for the routes. */
    public static final class Builder<R> {

        private final List<Route<R>> routes = new ArrayList<>();
        private final Map<FailureKind, Reaction> reactions = new EnumMap<>(FailureKind.class);
        private final List<Function<Throwable, FailureKind>> rules = new ArrayList<>();
        private final List<Consumer<FailoverEvent>> listeners = new ArrayList<>();
        private final List<Consumer<Alert>> alerts = new ArrayList<>();
        private int retries = 2;
        private Duration attemptTimeout;
        private Duration silenceTimeout;
        private UsageStore usageStore = new InMemoryUsageStore();
        private Duration totalTimeout = Duration.ofMinutes(5);
        private Duration cooldown = Duration.ofMinutes(1);
        private Duration maxCooldown = Duration.ofMinutes(15);
        private Duration recheck = Duration.ofMinutes(15);
        private Duration patience = Duration.ZERO;
        private double minTokensPerSecond;
        private boolean callerThread;
        private UnaryOperator<Runnable> context = MicrometerContext.wrapperIfPresent();
        private BlockStore store = new InMemoryBlockStore();
        private Time time = Time.SYSTEM;
        private Backoff backoff = new Backoff(() -> ThreadLocalRandom.current().nextDouble());

        private Builder() {
        }

        /** Adds a route. Text and enums name themselves, everything else goes by its class name. */
        public Builder<R> route(R target) {
            Objects.requireNonNull(target, "route");
            String base = nameOf(target);
            String name = base;
            for (int i = 2; isTaken(name); i++) name = base + "#" + i;
            return route(name, target);
        }

        /** Adds a route. The name appears in logs, alerts and exceptions. */
        public Builder<R> route(String name, R target) {
            return route(name, target, options -> { });
        }

        /** Adds a route with settings of its own: {@code route("gpt", gpt, o -> o.account("openai"))}. */
        public Builder<R> route(String name, R target, Consumer<RouteOptions> options) {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(target, "route");
            if (target instanceof java.util.Collection) {
                throw new IllegalArgumentException("A list is not a route. Add its elements one by one");
            }
            if (isTaken(name)) throw new IllegalArgumentException("There is already a route named \"" + name + "\"");
            Route.Options chosen = new Route.Options();
            options.accept(chosen);
            routes.add(new Route<>(name, target, chosen.account, chosen.attemptTimeout,
                    chosen.requestsPerMinute, chosen.tokensPerMinute));
            return this;
        }

        /** How often the same route is asked again if waiting may help. Default: 2, so up to three attempts. */
        public Builder<R> retries(int retries) {
            if (retries < 0) throw new IllegalArgumentException("retries must not be negative, but was " + retries);
            this.retries = retries;
            return this;
        }

        /**
         * How long a single attempt may take. After that it is interrupted and the next route is asked. When
         * streaming, it is the time until the first token. Default: 2 minutes, but at most half of the total timeout,
         * so that there is time left for the next route. Lower it if a user is waiting.
         */
        public Builder<R> attemptTimeout(Duration timeout) {
            this.attemptTimeout = positive(timeout, "attemptTimeout");
            return this;
        }

        /**
         * For streams: how long the model may fall silent after the first token. After that the call ends with an
         * {@link AttemptTimeoutException}, because nobody can take over any more. Only set this if you call
         * {@link Attempt#commit(Attempt.Output)} for every piece, as the adapters do. Default: no limit.
         */
        public Builder<R> silenceTimeout(Duration timeout) {
            this.silenceTimeout = positive(timeout, "silenceTimeout");
            return this;
        }

        /** How long all attempts may take together, including the waiting in between. Default: 5 minutes. */
        public Builder<R> totalTimeout(Duration timeout) {
            this.totalTimeout = positive(timeout, "totalTimeout");
            return this;
        }

        /**
         * How long a failing route is left out. Doubles every time it fails again, up to {@code max}. Default: 1
         * minute, at most 15. If the provider names a time, that one counts.
         */
        public Builder<R> cooldown(Duration first, Duration max) {
            this.cooldown = positive(first, "first");
            this.maxCooldown = positive(max, "max");
            if (max.compareTo(first) < 0) throw new IllegalArgumentException("max must not be shorter than first");
            return this;
        }

        /**
         * How often a route that needs a human is tried again, to find out whether somebody has fixed it. Default:
         * every 15 minutes. Costs nothing, because such a call is rejected right away.
         */
        public Builder<R> recheckEvery(Duration interval) {
            this.recheck = positive(interval, "interval");
            return this;
        }

        /**
         * For jobs that nobody is waiting for: if no route answers, but waiting may change that, keep trying for up to
         * this long instead of giving up. Comes on top of {@link #totalTimeout}. Default: zero, do not wait.
         */
        public Builder<R> patience(Duration patience) {
            Objects.requireNonNull(patience, "patience");
            if (patience.isNegative()) throw new IllegalArgumentException("patience must not be negative, but was " + patience);
            this.patience = patience;
            return this;
        }

        /**
         * Leaves a route out for a while if the median of its last five answers is slower than this. The calls have to
         * report their size with {@link Attempt#outputTokens}. Default: off.
         */
        public Builder<R> minTokensPerSecond(double tokensPerSecond) {
            if (tokensPerSecond <= 0) throw new IllegalArgumentException("tokensPerSecond must be positive");
            this.minTokensPerSecond = tokensPerSecond;
            return this;
        }

        /** Changes what happens after a failure: {@code on(FailureKind.REFUSED, Reaction.ABORT)}. */
        public Builder<R> on(FailureKind kind, Reaction reaction) {
            Objects.requireNonNull(kind, "kind");
            if (kind == FailureKind.CANCELLED) throw new IllegalArgumentException("A cancelled call always ends");
            reactions.put(kind, Objects.requireNonNull(reaction, "reaction"));
            return this;
        }

        /** Tells the library what one of your exceptions means. Looks at the whole chain of causes. */
        public Builder<R> classify(Class<? extends Throwable> type, FailureKind kind) {
            Objects.requireNonNull(type, "type");
            Objects.requireNonNull(kind, "kind");
            return classify(error -> Classifier.chain(error).stream().anyMatch(type::isInstance) ? kind : null);
        }

        /** A rule of your own. Return null if it does not apply, then the built-in rules decide. */
        public Builder<R> classify(Function<Throwable, FailureKind> rule) {
            rules.add(Objects.requireNonNull(rule, "rule"));
            return this;
        }

        /**
         * Called once per incident if a human has to act: invalid key, no credit left, model retired, or nobody answers
         * at all.
         */
        public Builder<R> onAlert(Consumer<Alert> listener) {
            alerts.add(Objects.requireNonNull(listener, "listener"));
            return this;
        }

        /** Called for everything that happens, on the calling thread. For metrics. Be quick. */
        public Builder<R> onEvent(Consumer<FailoverEvent> listener) {
            listeners.add(Objects.requireNonNull(listener, "listener"));
            return this;
        }

        /** Shares the blocks between several instances of your application. Default: in memory. */
        public Builder<R> blockStore(BlockStore store) {
            this.store = Objects.requireNonNull(store, "store");
            return this;
        }

        /** Counts requests and tokens for all instances of your application together. Default: in memory. */
        public Builder<R> usageStore(UsageStore store) {
            this.usageStore = Objects.requireNonNull(store, "store");
            return this;
        }

        /**
         * Calls run on virtual threads, because there an interrupt stops a hanging one, whichever client is used. Thread-bound context such
         * as a logging MDC would get lost on the way. This function wraps the work and carries it over. You do not
         * need it for traces and everything else that is registered with Micrometer: if its context-propagation
         * library is on the classpath, it is used by default.
         */
        public Builder<R> propagateContext(UnaryOperator<Runnable> wrapper) {
            this.context = Objects.requireNonNull(wrapper, "wrapper");
            return this;
        }

        /**
         * Runs the calls on the thread that made them. Nothing can stop a hanging call then: pass
         * {@link Attempt#timeLeft()} to your client as its timeout.
         */
        public Builder<R> runInCallerThread() {
            this.callerThread = true;
            return this;
        }

        Builder<R> time(Time time, Backoff backoff) {
            this.time = time;
            this.backoff = backoff;
            return this;
        }

        public Failover<R> build() {
            if (routes.isEmpty()) throw new IllegalStateException("Add at least one route");
            Settings settings = new Settings(retries, attemptTimeout != null ? attemptTimeout : defaultAttemptTimeout(), totalTimeout, cooldown, maxCooldown, recheck,
                    patience, minTokensPerSecond, callerThread, context, Map.copyOf(reactions), List.copyOf(rules),
                    store, List.copyOf(listeners), List.copyOf(alerts), silenceTimeout,
                    new Usage(usageStore, time), time, backoff);
            return new Failover<>(settings, new Health(settings), routes);
        }

        private Duration defaultAttemptTimeout() {
            Duration most = Duration.ofMinutes(2);
            Duration share = routes.size() == 1 ? totalTimeout : totalTimeout.dividedBy(2);
            return share.compareTo(most) < 0 ? share : most;
        }

        private boolean isTaken(String name) {
            return routes.stream().anyMatch(route -> route.name().equals(name));
        }

        private static String nameOf(Object target) {
            // Not toString() for everything: names end up in logs, and a client or record may contain an API key.
            if (target instanceof CharSequence || target instanceof Enum) return target.toString();
            Class<?> type = target.getClass();
            if (java.lang.reflect.Proxy.isProxyClass(type)) type = type.getInterfaces()[0];   // AiServices and the like
            String simple = type.getSimpleName();
            return simple.isEmpty() ? "route" : simple;
        }
    }
}
