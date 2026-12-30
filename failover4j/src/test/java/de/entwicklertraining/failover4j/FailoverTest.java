package de.entwicklertraining.failover4j;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.http.HttpHeaders;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The decisions: who is asked, how often, and who is left out afterwards. Time is faked, nothing waits. */
class FailoverTest {

    private final FakeTime time = new FakeTime();
    private final List<String> asked = new CopyOnWriteArrayList<>();
    private final List<FailoverEvent> events = new CopyOnWriteArrayList<>();
    private final LinkedBlockingQueue<Alert> alerts = new LinkedBlockingQueue<>();

    private Failover<String> routes(Consumer<Failover.Builder<String>> more, String... names) {
        Failover.Builder<String> builder = Failover.<String>builder()
                .time(time, new Backoff(() -> 0.5))
                .onEvent(events::add).onAlert(alerts::add);
        for (String name : names) builder.route(name);
        more.accept(builder);
        return builder.build();
    }

    private Failover<String> routes(String... names) {
        return routes(builder -> { }, names);
    }

    /** A call in which the given routes fail with the given exception. */
    private Failover.Call<String, String> failing(Map<String, ? extends Exception> errors) {
        return route -> {
            asked.add(route);
            Exception error = errors.get(route);
            if (error != null) throw error;
            return "answer from " + route;
        };
    }

    static HttpFailureException http(int status, String body, String... headers) {
        Map<String, List<String>> map = headers.length == 0 ? Map.of() : Map.of(headers[0], List.of(headers[1]));
        return new HttpFailureException(status, body, HttpHeaders.of(map, (a, b) -> true));
    }

    // ---- the good day ----

    @Test
    void asksOnlyTheFirstRouteIfItWorks() {
        assertThat(routes("a", "b").call(failing(Map.of()))).isEqualTo("answer from a");
        assertThat(asked).containsExactly("a");
    }

    @Test
    void routesOfDifferentTypesShareACommonOne() {
        Failover<Number> numbers = Failover.of(1, 2.5);
        assertThat(numbers.call(Number::intValue)).isEqualTo(1);
        assertThat(numbers.toString()).isEqualTo("Failover[Integer, Double]");
    }

    // ---- the provider's fault ----

    @Test
    void retriesTwiceThenSwitchesIfTheProviderIsDown() {
        Failover<String> llm = routes("a", "b");
        Result<String> result = llm.callForResult(failing(Map.of("a", http(503, "overloaded"))));

        assertThat(result.value()).isEqualTo("answer from b");
        assertThat(result.route()).isEqualTo("b");
        assertThat(result.failures()).extracting(f -> f.failure().kind()).containsOnly(FailureKind.UNAVAILABLE).hasSize(3);
        assertThat(asked).containsExactly("a", "a", "a", "b");
        assertThat(time.naps).containsExactly(Duration.ofSeconds(1), Duration.ofSeconds(2));
    }

    @Test
    void leavesAFailingRouteOutAndComesBackToItLater() {
        Failover<String> llm = routes("a", "b");
        llm.call(failing(Map.of("a", http(500, ""))));
        asked.clear();

        llm.call(failing(Map.of()));
        assertThat(asked).as("still cooling down").containsExactly("b");
        assertThat(llm.status().get(0).available()).isFalse();

        time.advance(Duration.ofSeconds(61));
        llm.call(failing(Map.of()));
        assertThat(asked).containsExactly("b", "a");
        assertThat(events).contains(new FailoverEvent.Recovered("a"));
        assertThat(llm.status().get(0).available()).isTrue();
    }

    @Test
    void cooldownDoublesUpToTheMaximumAndStartsOverAfterASuccess() {
        Failover<String> llm = routes(b -> b.retries(0).cooldown(Duration.ofMinutes(1), Duration.ofMinutes(3)), "a", "b");
        List<Long> pauses = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            llm.call(failing(Map.of("a", http(500, ""))));
            Block block = llm.status().get(0).block();
            pauses.add(Duration.between(time.now(), block.until()).toMinutes());
            time.advance(Duration.between(time.now(), block.until()));
        }
        assertThat(pauses).containsExactly(1L, 2L, 3L, 3L);

        llm.call(failing(Map.of()));
        llm.call(failing(Map.of("a", http(500, ""))));
        assertThat(Duration.between(time.now(), llm.status().get(0).block().until())).isEqualTo(Duration.ofMinutes(1));
    }

    @Test
    void doesNotWaitForALongRetryAfterIfAnotherRouteIsThere() {
        Failover<String> llm = routes("a", "b");
        llm.call(failing(Map.of("a", http(429, "rate limit exceeded", "Retry-After", "20"))));

        assertThat(asked).containsExactly("a", "b");
        assertThat(time.naps).isEmpty();
        assertThat(llm.status().get(0).block().until()).isEqualTo(time.now().plusSeconds(20));
    }

    @Test
    void waitsAsLongAsTheServerSaysIfThereIsNoOtherRoute() {
        List<Exception> errors = new ArrayList<>(List.of(http(429, "", "Retry-After", "20")));
        String answer = routes("a").call(route -> {
            if (!errors.isEmpty()) throw errors.remove(0);
            return "ok";
        });
        assertThat(answer).isEqualTo("ok");
        assertThat(time.naps).containsExactly(Duration.ofMillis(20_250));   // never earlier, plus a little jitter
    }

    @Test
    void aTimeoutIsNotRepeatedOnTheSameRoute() {
        routes("a", "b").call(failing(Map.of("a", new java.net.http.HttpTimeoutException("request timed out"))));
        assertThat(asked).containsExactly("a", "b");
    }

    @Test
    void onlyOneCallProbesARouteWhoseCooldownIsOver() throws Exception {
        Failover<String> llm = routes(b -> b.retries(0), "a", "b");
        llm.call(failing(Map.of("a", http(500, ""))));
        time.advance(Duration.ofMinutes(2));

        CountDownLatch probing = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);
        var probe = llm.callAsync(route -> {
            probing.countDown();
            finish.await();
            return route;
        });
        probing.await();
        assertThat(llm.<String>call(route -> route)).as("does not wait for the probe").isEqualTo("b");
        finish.countDown();
        assertThat(probe.get()).isEqualTo("a");
        assertThat(llm.<String>call(route -> route)).isEqualTo("a");
    }

    @Test
    void aLateSuccessFromBeforeTheBlockDoesNotLiftIt() throws Exception {
        Failover<String> llm = routes(b -> b.retries(0), "a", "b");
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);
        var slow = llm.callAsync(route -> {
            started.countDown();
            finish.await();
            return route;
        });
        started.await();
        time.advance(Duration.ofSeconds(1));
        llm.call(failing(Map.of("a", http(500, ""))));
        finish.countDown();
        assertThat(slow.get()).isEqualTo("a");
        assertThat(llm.status().get(0).available()).isFalse();
    }

    // ---- everything is cooling down ----

    @Test
    void asksCoolingRoutesAnywayIfNothingElseIsLeft() {
        Failover<String> llm = routes(b -> b.retries(0), "a", "b");
        IOException offline = new IOException("Network is unreachable");
        assertThatThrownBy(() -> llm.call(failing(Map.of("a", offline, "b", offline))))
                .isInstanceOf(AllRoutesFailedException.class).hasMessageContaining("Check your own network");

        // The network is back after a second. Nobody should have to wait for the cooldown to end.
        time.advance(Duration.ofSeconds(1));
        assertThat(llm.call(failing(Map.of()))).isEqualTo("answer from a");
        assertThat(llm.status().get(0).available()).isTrue();
    }

    @Test
    void doesNotAskARouteThatNamedItsOwnTime() {
        Failover<String> llm = routes(b -> b.retries(0), "a");
        assertThatThrownBy(() -> llm.call(failing(Map.of("a", http(429, "", "Retry-After", "90")))));
        time.advance(Duration.ofSeconds(30));
        assertThatThrownBy(() -> llm.call(failing(Map.of())))
                .isInstanceOfSatisfying(AllRoutesFailedException.class, e -> {
                    assertThat(e.retryAfter()).contains(Duration.ofSeconds(60));
                    assertThat(e.failures().get(0).skipped()).isTrue();
                });
        assertThat(asked).containsExactly("a");
    }

    @Test
    void patienceWaitsForTheFirstRouteToComeBack() {
        Failover<String> llm = routes(b -> b.retries(0).patience(Duration.ofMinutes(10)), "a", "b");
        List<Exception> errors = new ArrayList<>(List.of(
                http(429, "", "Retry-After", "300"), http(429, "", "Retry-After", "120")));
        String answer = llm.call(route -> {
            asked.add(route);
            if (!errors.isEmpty()) throw errors.remove(0);
            return route;
        });
        assertThat(answer).isEqualTo("b");
        assertThat(asked).containsExactly("a", "b", "b");
        assertThat(time.naps).as("until b comes back, and a little chance").containsExactly(Duration.ofSeconds(121));
    }

    @Test
    void aBlockSaysWhyAndAResetKeepsTheNumbers() {
        Failover<String> llm = routes(b -> b.retries(0), "a", "b");
        llm.call(failing(Map.of("a", http(503, "down"))));
        assertThat(events).filteredOn(FailoverEvent.Blocked.class::isInstance).singleElement()
                .satisfies(e -> assertThat(((FailoverEvent.Blocked) e).reason()).contains("down"));

        llm.resetAll();
        assertThat(llm.status().get(0).available()).isTrue();
        assertThat(llm.status().get(0).failures()).isEqualTo(1);
    }

    @Test
    void zeroSwitchesPatienceOff() {
        Failover<String> llm = routes(b -> b.retries(0).patience(Duration.ofHours(1)).patience(Duration.ZERO), "a", "b");
        assertThatThrownBy(() -> llm.call(failing(Map.of("a", http(503, ""), "b", http(503, "")))))
                .isInstanceOf(AllRoutesFailedException.class);
        assertThat(time.naps).isEmpty();
        assertThatThrownBy(() -> Failover.builder().patience(Duration.ofSeconds(-1))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void whatTheProviderBehindAGatewayRejectsGoesToTheNextRouteOnly() {
        Failover<String> llm = routes("a", "b");
        llm.call(failing(Map.of("a", http(400, "{\"error\":{\"message\":\"Provider returned error\",\"code\":400}}"))));

        assertThat(asked).containsExactly("a", "b");
        assertThat(llm.status().get(0).available()).isTrue();
    }

    @Test
    void patienceDoesNotWaitForAHuman() {
        Failover<String> llm = routes(b -> b.patience(Duration.ofHours(1)), "a");
        assertThatThrownBy(() -> llm.call(failing(Map.of("a", http(401, "")))))
                .isInstanceOf(AllRoutesFailedException.class);
        assertThat(time.naps).isEmpty();
    }

    @Test
    void theTotalTimeCountsForAllAttemptsTogether() {
        Failover<String> llm = routes(b -> b.totalTimeout(Duration.ofSeconds(10)), "a", "b", "c");
        assertThatThrownBy(() -> llm.call(route -> {
            asked.add(route);
            time.advance(Duration.ofSeconds(6));
            throw new java.net.SocketTimeoutException("Read timed out");
        })).isInstanceOf(AllRoutesFailedException.class).hasMessageContaining("total time is used up");
        assertThat(asked).containsExactly("a", "b");
    }

    // ---- your account ----

    @Test
    void switchesAtOnceAndAlertsOnceIfTheAccountIsTheProblem() throws Exception {
        Failover<String> llm = routes("a", "b");
        var noCredit = failing(Map.of("a", http(429, "{\"error\":{\"code\":\"insufficient_quota\"}}")));
        llm.call(noCredit);
        llm.call(noCredit);
        time.advance(Duration.ofMinutes(16));
        llm.call(noCredit);   // looks whether somebody has fixed it. Nobody has.

        assertThat(asked).containsExactly("a", "b", "b", "a", "b");
        assertThat(alerts.poll(2, TimeUnit.SECONDS).message()).contains("\"a\" needs you", "credit");
        assertThat(alerts.poll(100, TimeUnit.MILLISECONDS)).isNull();

        time.advance(Duration.ofMinutes(16));
        llm.call(failing(Map.of()));   // now somebody has
        assertThat(llm.status().get(0).available()).isTrue();
        llm.call(noCredit);
        assertThat(alerts.poll(2, TimeUnit.SECONDS)).as("a new incident").isNotNull();
    }

    @Test
    void routesOnTheSameAccountShareItsFate() {
        Failover<String> llm = routes(b -> b
                .route("or-1", "or-1", o -> o.account("openrouter"))
                .route("or-2", "or-2", o -> o.account("openrouter"))
                .route("direct", "direct"));
        llm.call(failing(Map.of("or-1", http(402, "Insufficient credits"))));
        assertThat(asked).containsExactly("or-1", "direct");

        llm.reset("or-1");
        asked.clear();
        llm.call(failing(Map.of("or-1", http(503, ""))));
        assertThat(asked).as("a 503 is not the account's fault").containsExactly("or-1", "or-1", "or-1", "or-2");
    }

    @Test
    void aBlockedAccountOutweighsACooldown() {
        Failover<String> llm = routes(b -> b.retries(0)
                .cooldown(Duration.ofMinutes(60), Duration.ofMinutes(60))
                .route("or-1", "or-1", o -> o.account("openrouter"))
                .route("or-2", "or-2", o -> o.account("openrouter")));
        assertThatThrownBy(() -> llm.call(failing(Map.of("or-1", http(500, ""), "or-2", http(402, "")))));
        asked.clear();
        assertThatThrownBy(() -> llm.call(failing(Map.of())));
        assertThat(asked).as("asking a cooling route is no last resort without credit").isEmpty();
    }

    // ---- your request ----

    @Test
    void abortsWithTheOriginalExceptionIfTheRequestIsWrong() {
        Failover<String> llm = routes("a", "b");
        HttpFailureException error = http(400, "Unknown parameter: 'temprature'");
        assertThatThrownBy(() -> llm.call(failing(Map.of("a", error)))).isSameAs(error);
        assertThat(asked).containsExactly("a");
        assertThat(llm.status()).allMatch(RouteStatus::available);
    }

    @Test
    void showsWhereTheCallCameFrom() {
        assertThatThrownBy(() -> routes("a").call(route -> { throw new NullPointerException("oops"); }))
                .isInstanceOf(NullPointerException.class)
                .satisfies(e -> assertThat(e.getSuppressed()[0].getStackTrace())
                        .anyMatch(frame -> frame.getClassName().startsWith(FailoverTest.class.getName())));
    }

    @Test
    void wrapsCheckedExceptions() {
        assertThatThrownBy(() -> routes("a", "b").call(route -> { throw new java.io.FileNotFoundException("prompt.txt"); }))
                .isInstanceOf(CallAbortedException.class).hasRootCauseInstanceOf(java.io.FileNotFoundException.class);
    }

    @Test
    void errorsAreNotCaught() {
        assertThatThrownBy(() -> routes("a", "b").call(route -> { throw new StackOverflowError(); }))
                .isInstanceOf(StackOverflowError.class);
    }

    @Test
    void reactionsCanBeChanged() {
        Failover<String> llm = routes(b -> b.on(FailureKind.BAD_REQUEST, Reaction.NEXT_ROUTE)
                .on(FailureKind.UNAVAILABLE, Reaction.ABORT), "a", "b", "c");
        assertThatThrownBy(() -> llm.call(failing(Map.of("a", http(400, "no"), "b", http(503, "down")))))
                .hasMessageContaining("down");
        assertThat(asked).containsExactly("a", "b");
    }

    @Test
    void yourOwnRulesComeFirst() {
        class Maintenance extends RuntimeException { }
        Failover<String> llm = routes(b -> b.classify(Maintenance.class, FailureKind.UNAVAILABLE)
                .classify(e -> e.getMessage() != null && e.getMessage().contains("nope") ? FailureKind.REFUSED : null)
                .retries(0), "a", "b", "c");
        llm.call(failing(Map.of("a", new RuntimeException(new Maintenance()), "b", http(500, "nope"))));
        assertThat(asked).containsExactly("a", "b", "c");
        assertThat(llm.status()).extracting(RouteStatus::available).containsExactly(false, true, true);
    }

    // ---- the answer is no good ----

    @Test
    void asksTheNextModelAndTellsItWhatWasWrong() {
        List<String> feedback = new ArrayList<>();
        String answer = routes("a", "b").call((route, attempt) -> {
            feedback.add(attempt.feedback().orElse("-"));
            UnusableAnswerException.throwIf(route.equals("a"), "expected 3 ideas, got 2");
            return route;
        });
        assertThat(answer).isEqualTo("b");
        assertThat(feedback).containsExactly("-", "expected 3 ideas, got 2");
    }

    @Test
    void emptyIsNotAnAnswer() {
        assertThat(routes("a", "b", "c").<String>call(route -> route.equals("a") ? null : route.equals("b") ? " \n" : "ok"))
                .isEqualTo("ok");
    }

    @Test
    void doesNotBlockForUnusableAnswersButAlertsAfterThree() throws Exception {
        Failover<String> llm = routes("a", "b");
        var rejected = failing(Map.of("a", new UnusableAnswerException("no title")));
        llm.call(rejected);
        llm.call(rejected);
        assertThat(llm.status()).allMatch(RouteStatus::available);
        assertThat(alerts).isEmpty();
        llm.call(rejected);
        llm.call(rejected);
        assertThat(alerts.poll(2, TimeUnit.SECONDS).message()).contains("no title", "rejected");
        assertThat(alerts.poll(100, TimeUnit.MILLISECONDS)).isNull();
    }

    @Test
    void retryingAnUnusableAnswerHappensOnceAndWithoutWaiting() {
        routes(b -> b.on(FailureKind.UNUSABLE, Reaction.RETRY), "a", "b")
                .call(failing(Map.of("a", new UnusableAnswerException("no"))));
        assertThat(asked).containsExactly("a", "a", "b");
        assertThat(time.naps).isEmpty();
    }

    @Test
    void pointsAtYourselfIfEveryModelIsRejected() {
        assertThatThrownBy(() -> routes("a", "b").call(route -> { throw new UnusableAnswerException("link has no address"); }))
                .isInstanceOf(AllRoutesFailedException.class)
                .hasMessageContaining("a  UNUSABLE: link has no address")
                .hasMessageContaining("before you blame the models");
    }

    // ---- too slow ----

    @Test
    void leavesASlowRouteOut() {
        Failover<String> llm = routes(b -> b.minTokensPerSecond(15), "a", "b");
        for (int i = 0; i < 5; i++) {
            assertThat(llm.<String>call((route, attempt) -> {
                time.advance(Duration.ofSeconds(20));
                attempt.outputTokens(100);
                return route;
            })).isEqualTo("a");
        }
        assertThat(llm.<String>call(route -> route)).isEqualTo("b");
        assertThat(llm.status().get(0).block().kind()).isEqualTo(FailureKind.TOO_SLOW);
    }

    // ---- looking after the routes ----

    @Test
    void anotherOrderSharesWhatIsKnown() {
        Failover<String> llm = routes("a", "b", "c");
        Failover<String> other = llm.withRoutes("c", "a");
        other.call(failing(Map.of("c", http(401, ""))));
        assertThat(asked).containsExactly("c", "a");
        assertThat(llm.status().get(2).available()).isFalse();
        assertThatThrownBy(() -> llm.withRoutes("d")).hasMessageContaining("[a, b, c]");
    }

    @Test
    void routesCanBeBlockedAndResetByHand() {
        Failover<String> llm = routes("a", "b");
        llm.block("a", Duration.ofHours(1));
        assertThat(llm.<String>call(route -> route)).isEqualTo("b");
        llm.resetAll();
        assertThat(llm.<String>call(route -> route)).isEqualTo("a");
    }

    @Test
    void aBrokenBlockStoreDoesNotTakeTheCallsDown() {
        BlockStore broken = new BlockStore() {
            public Block get(String key) { throw new IllegalStateException("Redis is down"); }
            public void put(String key, Block block) { throw new IllegalStateException("Redis is down"); }
            public void remove(String key) { throw new IllegalStateException("Redis is down"); }
        };
        Failover<String> llm = routes(b -> b.blockStore(broken).retries(0), "a", "b");
        assertThat(llm.call(failing(Map.of("a", http(500, ""))))).isEqualTo("answer from b");
    }

    @Test
    void aBrokenListenerDoesNotTakeTheCallsDown() {
        Failover<String> llm = routes(b -> b.onEvent(e -> { throw new IllegalStateException(); }), "a");
        assertThat(llm.call(failing(Map.of()))).isEqualTo("answer from a");
    }

    @Test
    void namesAreUniqueAndGiveNothingAway() {
        record Client(String apiKey) { }
        Failover<Object> llm = Failover.of(new Client("secret"), new Client("secret"), "gpt");
        assertThat(llm.toString()).isEqualTo("Failover[Client, Client#2, gpt]");
        assertThatThrownBy(() -> Failover.<String>builder().route("a", "x").route("a", "y"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // ---- calls that are already on their way ----

    /** Starts a call, lets something happen in the meantime, then lets it end with the given outcome. */
    private void meanwhile(Failover<String> llm, Runnable event, Failover.Call<String, String> ending) throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch goOn = new CountDownLatch(1);
        var slow = llm.callAsync(route -> {
            if (route.equals("a") && started.getCount() > 0) {
                started.countDown();
                goOn.await();
            }
            return ending.apply(route);
        });
        started.await();
        time.advance(Duration.ofSeconds(1));
        event.run();
        goOn.countDown();
        slow.get();
    }

    @Test
    void aBlockByHandIsNotSoftenedByALateFailure() throws Exception {
        Failover<String> llm = routes(b -> b.retries(0), "a", "b");
        meanwhile(llm, () -> llm.block("a", Duration.ofHours(1)), failing(Map.of("a", http(500, ""))));
        assertThat(llm.status().get(0).block().until()).isEqualTo(time.now().plus(Duration.ofHours(1)));
        assertThat(llm.status().get(0).block().strict()).isTrue();
    }

    @Test
    void aBlockByHandIsNotLiftedByARetryThatWorks() throws Exception {
        Failover<String> llm = routes("a", "b");
        List<Exception> once = new CopyOnWriteArrayList<>(List.of(http(500, "")));
        meanwhile(llm, () -> llm.block("a", Duration.ofHours(1)), route -> {
            asked.add(route);
            if (!once.isEmpty()) throw once.remove(0);
            return route;
        });
        assertThat(asked).as("the retry sees the block").containsExactly("a", "b");
        assertThat(llm.status().get(0).available()).isFalse();
    }

    @Test
    void anInvalidKeyIsNotForgottenBecauseOfALate503() throws Exception {
        Failover<String> llm = routes(b -> b.retries(0), "a", "b");
        meanwhile(llm, () -> llm.call(failing(Map.of("a", http(401, "")))), failing(Map.of("a", http(503, ""))));
        assertThat(llm.status().get(0).block().kind()).isEqualTo(FailureKind.ACCOUNT);
    }

    @Test
    void yourOwnBugDoesNotProveThatTheProviderWorksAgain() throws Exception {
        Failover<String> llm = routes(b -> b.retries(0), "a", "b");
        llm.call(failing(Map.of("a", http(401, ""))));
        alerts.poll(2, TimeUnit.SECONDS);
        time.advance(Duration.ofMinutes(16));
        assertThatThrownBy(() -> llm.call(failing(Map.of("a", new NullPointerException()))));
        assertThat(events).doesNotContain(new FailoverEvent.Recovered("a"));
        llm.call(failing(Map.of("a", http(401, ""))));
        assertThat(alerts.poll(200, TimeUnit.MILLISECONDS)).as("still the same incident").isNull();
    }

    @Test
    void oneAlertForAllInstancesThatShareABlockStore() throws Exception {
        BlockStore shared = new InMemoryBlockStore();
        for (int i = 0; i < 3; i++) {
            routes(b -> b.blockStore(shared), "a", "b").call(failing(Map.of("a", http(401, ""))));
            time.advance(Duration.ofMinutes(16));
        }
        assertThat(alerts.poll(2, TimeUnit.SECONDS)).isNotNull();
        assertThat(alerts.poll(200, TimeUnit.MILLISECONDS)).isNull();
    }

    @Test
    void aSecondIncidentIsReportedEvenIfAnotherInstanceSawTheRecovery() throws Exception {
        BlockStore shared = new InMemoryBlockStore();
        Failover<String> one = routes(b -> b.blockStore(shared), "a", "b");
        Failover<String> two = routes(b -> b.blockStore(shared), "a", "b");
        one.call(failing(Map.of("a", http(402, ""))));
        assertThat(alerts.poll(2, TimeUnit.SECONDS)).isNotNull();
        time.advance(Duration.ofMinutes(16));
        two.call(failing(Map.of()));
        one.call(failing(Map.of()));
        one.call(failing(Map.of("a", http(402, ""))));
        assertThat(alerts.poll(2, TimeUnit.SECONDS)).as("the credit is gone again").isNotNull();
    }

    @Test
    void aForbiddenModelDoesNotTakeTheWholeAccountAway() {
        Failover<String> llm = routes(b -> b.route("m1", "m1", o -> o.account("aws")).route("m2", "m2", o -> o.account("aws")));
        llm.call(failing(Map.of("m1", http(403, "You are not allowed to do that"))));
        assertThat(asked).containsExactly("m1", "m2");
    }

    @Test
    void theModelsLimitsAreNotTheRoutesFault() {
        Failover<String> llm = routes("a", "b");
        llm.call(failing(Map.of("a", http(404, "No endpoints found that support image input"))));
        assertThat(asked).containsExactly("a", "b");
        assertThat(llm.status()).allMatch(RouteStatus::available);
        assertThat(alerts).isEmpty();
    }

    @Test
    void looksEveryHourEvenIfTheProviderNamesTheEndOfTheMonth() {
        Failover<String> llm = routes("a", "b");
        llm.call(failing(Map.of("a", http(429, "", "Retry-After", "864000"))));
        assertThat(llm.status().get(0).block().until()).isEqualTo(time.now().plus(Duration.ofHours(1)));
    }

    @Test
    void patienceAlsoHelpsIfAnotherRouteFailedForGood() {
        Failover<String> llm = routes(b -> b.patience(Duration.ofMinutes(5)), "a", "b");
        List<Exception> once = new ArrayList<>(List.of(http(429, "", "Retry-After", "60")));
        assertThat(llm.<String>call(route -> {
            if (route.equals("b")) throw http(400, "prompt is too long");
            if (!once.isEmpty()) throw once.remove(0);
            return route;
        })).isEqualTo("a");
    }

    @Test
    void patienceNoticesThatALimitEndedWhileItWasBusyElsewhere() {
        Failover<String> llm = routes(b -> b.retries(0).patience(Duration.ofSeconds(20)), "a", "b");
        assertThat(llm.<String>call(route -> {
            asked.add(route);
            if (route.equals("b")) {
                time.advance(Duration.ofSeconds(3));
                throw http(400, "prompt is too long");
            }
            if (asked.size() == 1) throw http(429, "", "Retry-After", "1");
            return route;
        })).isEqualTo("a");
        assertThat(asked).containsExactly("a", "b", "a");
    }

    @Test
    void patienceDoesNotPayForTheSameNonsenseAgainAndAgain() {
        Failover<String> llm = routes(b -> b.retries(0).patience(Duration.ofMinutes(5)), "a");
        assertThatThrownBy(() -> llm.call(failing(Map.of("a", http(429, "", "Retry-After", "600")))));
        time.advance(Duration.ofMinutes(11));
        asked.clear();
        assertThatThrownBy(() -> llm.call(failing(Map.of("a", new UnusableAnswerException("nonsense")))));
        assertThat(asked).hasSize(1);
    }

    @Test
    void theStatusShowsTheSpeedEvenWithoutALimit() {
        Failover<String> llm = routes("a");
        for (int i = 0; i < 6; i++) {
            llm.call((route, attempt) -> {
                time.advance(Duration.ofSeconds(10));
                attempt.outputTokens(100);
                return route;
            });
        }
        assertThat(llm.status().get(0).tokensPerSecond()).hasValue(10);
        assertThat(llm.status().get(0).available()).isTrue();
    }

    // ---- one failure is not an outage ----

    /** While the first call is waiting for route a, {@code others} answers have come from there. */
    private void failsLateWhileOthersWork(Failover<String> llm, Exception error) {
        String answer = llm.call(route -> {
            if (!route.equals("a")) return route;
            time.advance(Duration.ofSeconds(1));
            assertThat(llm.<String>call(other -> other)).isEqualTo("a");
            throw error;
        });
        assertThat(answer).isEqualTo("b");
    }

    @Test
    void aSingleFailureDoesNotTakeTheRouteAwayFromThoseItWorksFor() throws Exception {
        for (Exception error : List.of(http(503, ""), new java.net.SocketTimeoutException("Read timed out"), http(401, "one odd answer"))) {
            Failover<String> llm = routes(b -> b.retries(0), "a", "b");
            failsLateWhileOthersWork(llm, error);
            assertThat(llm.status().get(0).available()).as(error.toString()).isTrue();
        }
        assertThat(alerts.poll(100, TimeUnit.MILLISECONDS)).isNull();
    }

    /** Answers take longer than errors, so the one that works usually began before the one that fails. */
    @Test
    void aSuccessThatArrivesInTheMeantimeIsEnough() {
        Failover<String> llm = routes(b -> b.retries(0), "a", "b");
        CountDownLatch slowIsUnderWay = new CountDownLatch(1), letItAnswer = new CountDownLatch(1);
        var slow = llm.<String>callAsync(route -> {
            slowIsUnderWay.countDown();
            letItAnswer.await();
            return route;
        });
        String answer = llm.call(route -> {
            if (!route.equals("a")) return route;
            slowIsUnderWay.await();
            time.advance(Duration.ofMillis(20));
            letItAnswer.countDown();
            assertThat(slow.join()).isEqualTo("a");
            throw http(503, "");
        });
        assertThat(answer).isEqualTo("b");
        assertThat(llm.status().get(0).available()).isTrue();
    }

    @Test
    void butNotIfItHappensAgainAndAgain() {
        Failover<String> llm = routes(b -> b.retries(0), "a", "b");
        for (int i = 0; i < 4; i++) failsLateWhileOthersWork(llm, http(503, ""));
        assertThat(llm.status().get(0).available()).as("four of eight, could be bad luck").isTrue();
        failsLateWhileOthersWork(llm, http(503, ""));
        assertThat(llm.status().get(0).available()).as("five of ten, that is no accident").isFalse();
    }

    @Test
    void aSecondKeyProblemIsEnough() throws Exception {
        Failover<String> llm = routes(b -> b.retries(0), "a", "b");
        for (int i = 0; i < 2; i++) failsLateWhileOthersWork(llm, http(402, ""));
        assertThat(llm.status().get(0).available()).isFalse();
        assertThat(alerts.poll(2, TimeUnit.SECONDS)).isNotNull();
    }

    @Test
    void aDeadRouteIsLeftOutEvenIfSomebodyHasSetTheClockBack() {
        Failover<String> llm = routes(b -> b.retries(0), "a", "b");
        llm.call(failing(Map.of()));
        time.jump(Duration.ofHours(-1));
        time.advance(Duration.ofSeconds(1));
        llm.call(failing(Map.of("a", http(503, ""))));
        assertThat(llm.status().get(0).available()).isFalse();
    }

    @Test
    void butIfTheProviderNamesATimeItCounts() {
        Failover<String> llm = routes(b -> b.retries(0), "a", "b");
        failsLateWhileOthersWork(llm, http(429, "", "Retry-After", "20"));
        assertThat(llm.status().get(0).available()).isFalse();
    }

    @Test
    void anOldFailureDoesNotUndoAReset() throws Exception {
        Failover<String> llm = routes(b -> b.retries(0), "a", "b");
        llm.call(route -> {
            if (!route.equals("a")) return route;
            time.advance(Duration.ofSeconds(5));
            llm.reset("a");
            throw http(401, "invalid api key");
        });
        assertThat(llm.status().get(0).available()).isTrue();
        assertThat(alerts.poll(100, TimeUnit.MILLISECONDS)).isNull();
    }

    @Test
    void aKeyThatComesAndGoesWithinSecondsIsOneIncident() throws Exception {
        Failover<String> llm = routes(b -> b.recheckEvery(Duration.ofSeconds(1)), "a", "b");
        for (int i = 0; i < 5; i++) {
            llm.call(failing(Map.of("a", http(401, "invalid api key"))));
            time.advance(Duration.ofSeconds(2));
            llm.call(failing(Map.of()));
            time.advance(Duration.ofSeconds(2));
        }
        assertThat(alerts.poll(2, TimeUnit.SECONDS)).isNotNull();
        assertThat(alerts.poll(200, TimeUnit.MILLISECONDS)).isNull();
    }

    @Test
    void aRouteThatStaysSlowIsLeftOutLongerEachTime() {
        Failover<String> llm = routes(b -> b.minTokensPerSecond(50), "a", "b");
        for (int minutes : new int[]{1, 2, 4, 8, 15, 15}) {
            for (int i = 0; i < 5; i++) {
                assertThat(llm.<String>call((route, attempt) -> {
                    time.advance(Duration.ofSeconds(10));
                    attempt.outputTokens(100);
                    return route;
                })).isEqualTo("a");
            }
            Block block = llm.status().get(0).block();
            assertThat(Duration.between(block.since(), block.until())).isEqualTo(Duration.ofMinutes(minutes));
            time.advance(Duration.ofMinutes(minutes).plusSeconds(1));
        }
    }

    // ---- nobody answers ----

    @Test
    void youHearAboutItIfNobodyAnswers() throws Exception {
        Failover<String> llm = routes(b -> b.retries(0), "a", "b");
        for (int i = 0; i < 3; i++) {
            assertThatThrownBy(() -> llm.call(failing(Map.of("a", http(503, ""), "b", http(503, "down"))))).isInstanceOf(AllRoutesFailedException.class);
        }
        Alert alert = alerts.poll(2, TimeUnit.SECONDS);
        assertThat(alert.route()).isEqualTo("all routes");
        assertThat(alert.message()).contains("No LLM route answers", "b, UNAVAILABLE: HTTP 503 down");
        assertThat(alerts.poll(200, TimeUnit.MILLISECONDS)).as("once").isNull();
        assertThat(events).filteredOn(FailoverEvent.NobodyAnswered.class::isInstance).hasSize(3);

        llm.resetAll();
        llm.call(failing(Map.of()));
        time.advance(Duration.ofMinutes(20));
        assertThatThrownBy(() -> llm.call(failing(Map.of("a", http(503, ""), "b", http(503, "")))));
        assertThat(alerts.poll(2, TimeUnit.SECONDS)).as("a new outage").isNotNull();
    }

    @Test
    void aQuestionThatNobodyWantsToAnswerIsNoOutage() throws Exception {
        Failover<String> llm = routes("a", "b");
        HttpFailureException policy = http(403, "This request violates our usage policy.");
        assertThatThrownBy(() -> llm.call(failing(Map.of("a", policy, "b", policy)))).isInstanceOf(AllRoutesFailedException.class);
        assertThat(llm.status()).as("the next user is innocent").allMatch(RouteStatus::available);
        assertThat(alerts.poll(200, TimeUnit.MILLISECONDS)).isNull();
    }

    // ---- limits of your own ----

    @Test
    void asksTheNextRouteBeforeTheProviderHasToSayNo() {
        Failover<String> llm = routes(b -> b.route("a", "a", o -> o.requestsPerMinute(2)).route("b", "b"));
        for (int i = 0; i < 4; i++) llm.call(failing(Map.of()));
        assertThat(asked).containsExactly("a", "a", "b", "b");
        assertThat(llm.status()).as("nobody is blocked for it").allMatch(RouteStatus::available);
        time.advance(Duration.ofMinutes(1));
        llm.call(failing(Map.of()));
        assertThat(asked).last().isEqualTo("a");
    }

    @Test
    void waitsForTheNextMinuteIfThereIsNobodyElse() {
        Failover<String> llm = routes(b -> b.route("a", "a", o -> o.requestsPerMinute(1)));
        llm.call(failing(Map.of()));
        time.advance(Duration.ofSeconds(20));
        llm.call(failing(Map.of()));
        assertThat(asked).hasSize(2);
        assertThat(time.naps).containsExactly(Duration.ofSeconds(41));   // the rest of the minute and a bit of chance
    }

    @Test
    void doesNotWaitForTheNextMinuteIfTheUserCannot() {
        Failover<String> llm = routes(b -> b.route("a", "a", o -> o.requestsPerMinute(1)).totalTimeout(Duration.ofSeconds(30)));
        llm.call(failing(Map.of()));
        assertThatThrownBy(() -> llm.call(failing(Map.of()))).isInstanceOfSatisfying(AllRoutesFailedException.class, e -> {
            assertThat(e).hasMessageContaining("limits you have set yourself");
            assertThat(e.retryAfter()).contains(Duration.ofMinutes(1));
        });
    }

    @Test
    void reservesTokensAndCorrectsTheEstimate() {
        Failover<String> llm = routes(b -> b.route("a", "a", o -> o.tokensPerMinute(1_000)).route("b", "b"));
        Failover.AttemptCall<String, String> call = (route, attempt) -> {
            attempt.reserveTokens(600);
            attempt.usedTokens(300);
            return route;
        };
        assertThat(java.util.stream.IntStream.range(0, 4).mapToObj(i -> llm.<String>call(call)).toList())
                .as("300 used each, and another 600 have to fit").containsExactly("a", "a", "b", "b");
    }

    @Test
    void aRequestThatWasNotSentDoesNotCount() {
        UsageStore store = new InMemoryUsageStore();
        Failover<String> llm = routes(b -> b.usageStore(store).route("a", "a", o -> o.requestsPerMinute(10).tokensPerMinute(100)).route("b", "b"));
        llm.call((route, attempt) -> {
            attempt.reserveTokens(90);
            return route;
        });
        llm.call((route, attempt) -> {
            attempt.reserveTokens(90);
            return route;
        });
        var minute = time.now().truncatedTo(java.time.temporal.ChronoUnit.MINUTES);
        assertThat(store.add("a:requests", minute, 0)).isEqualTo(1);
        assertThat(store.add("a:tokens", minute, 0)).isEqualTo(90);
    }

    @Test
    void anErrorCostsNoTokensAndTheRouteIsStillLeftOut() {
        Failover<String> llm = routes(b -> b.route("a", "a", o -> o.tokensPerMinute(1_000)).route("b", "b"));
        llm.call((route, attempt) -> {
            asked.add(route);
            attempt.reserveTokens(400);
            if (route.equals("a")) throw http(503, "");
            return route;
        });
        assertThat(asked).as("three attempts fit, because the failed ones are given back").containsExactly("a", "a", "a", "b");
        assertThat(llm.status().get(0).available()).isFalse();
    }

    @Test
    void aRepetitionThatDoesNotFitAnyMoreDoesNotHideTheOutage() {
        Failover<String> llm = routes(b -> b.route("a", "a", o -> o.requestsPerMinute(1)).route("b", "b"));
        llm.call(failing(Map.of("a", http(503, ""))));
        assertThat(asked).containsExactly("a", "b");
        assertThat(llm.status().get(0).block().kind()).isEqualTo(FailureKind.UNAVAILABLE);
    }

    @Test
    void youAlsoHearAboutAnOutageThatNobodyUnderstands() throws Exception {
        Failover<String> llm = routes("a", "b");
        Exception odd = new Exception("kaputt");
        assertThatThrownBy(() -> llm.call(failing(Map.of("a", odd, "b", odd))));
        assertThat(alerts.poll(2, TimeUnit.SECONDS).message()).contains("kaputt");
    }

    @Test
    void aBrokenUsageStoreLimitsNobody() {
        Failover<String> llm = routes(b -> b.route("a", "a", o -> o.requestsPerMinute(1))
                .usageStore((key, minute, amount) -> { throw new IllegalStateException("redis is down"); }));
        for (int i = 0; i < 3; i++) llm.call(failing(Map.of()));
        assertThat(asked).hasSize(3);
    }

    // ---- clocks, stores, rules ----

    @Test
    void somebodySetsTheClock() {
        Failover<String> llm = routes(b -> b.retries(0), "a", "b");
        llm.call(failing(Map.of("a", http(503, ""))));
        time.jump(Duration.ofHours(-1));
        assertThat(llm.status().get(0).available()).as("not left out for an hour").isTrue();
        assertThat(llm.<String>call(route -> {
            time.jump(Duration.ofHours(3));
            return route;
        })).as("the call does not run out of time").isEqualTo("a");
    }

    @Test
    void aGoodDayCostsOneLookIntoTheStore() {
        java.util.concurrent.atomic.AtomicInteger looks = new java.util.concurrent.atomic.AtomicInteger();
        InMemoryBlockStore memory = new InMemoryBlockStore();
        BlockStore counting = new BlockStore() {
            @Override
            public Block get(String key) {
                looks.incrementAndGet();
                return memory.get(key);
            }

            @Override
            public void put(String key, Block block) {
                memory.put(key, block);
            }

            @Override
            public void remove(String key) {
                memory.remove(key);
            }
        };
        Failover<String> llm = routes(b -> b.blockStore(counting), "a", "b");
        llm.call(failing(Map.of()));
        assertThat(looks.get()).isLessThanOrEqualTo(2);
    }

    @Test
    void aBrokenRuleDoesNotHideTheFailure() {
        Failover<String> llm = routes(b -> b.retries(0).classify(e -> { throw new NullPointerException("in the rule"); }), "a", "b");
        assertThat(llm.<String>call(failing(Map.of("a", http(503, ""))))).isEqualTo("answer from b");
    }

    @Test
    void aListIsNotARoute() {
        assertThatThrownBy(() -> Failover.of(List.of("a", "b"))).hasMessageContaining("one by one");
    }

    @Test
    void patienceKeepsTryingWhileRoutesAreMerelyCoolingDown() {
        Failover<String> llm = routes(b -> b.retries(0).patience(Duration.ofSeconds(30)), "a", "b");
        String answer = llm.call(route -> {
            asked.add(route);
            if (asked.size() < 9) throw http(429, "slow down");   // no Retry-After, so the cooldown is a minute
            return route;
        });
        assertThat(answer).isEqualTo("a");
        assertThat(time.naps).containsExactly(Duration.ofSeconds(1), Duration.ofSeconds(2), Duration.ofSeconds(4), Duration.ofSeconds(8));
    }

    @Test
    void patienceWaitsForALimitEvenIfTheOtherModelOnlyTalksNonsense() {
        Failover<String> llm = routes(b -> b.retries(0).patience(Duration.ofSeconds(20)), "a", "b");
        List<Exception> once = new ArrayList<>(List.of(http(429, "", "Retry-After", "3")));
        assertThat(llm.<String>call(route -> {
            UnusableAnswerException.throwIf(route.equals("a"), "broken JSON");
            if (!once.isEmpty()) throw once.remove(0);
            return route;
        })).isEqualTo("b");
    }

    @Test
    void nonsenseIsNoRecoveryAndNoNewAlert() throws Exception {
        Failover<String> llm = routes(b -> b.retries(0), "a", "b");
        var nonsense = failing(Map.of("a", new UnusableAnswerException("nonsense")));
        for (int i = 0; i < 4; i++) {
            llm.call(nonsense);
            llm.call(failing(Map.of("a", http(503, ""))));
            time.advance(Duration.ofMinutes(20));
        }
        assertThat(alerts.poll(2, TimeUnit.SECONDS)).isNotNull();
        assertThat(alerts.poll(200, TimeUnit.MILLISECONDS)).isNull();
        assertThat(events).doesNotContain(new FailoverEvent.Recovered("a"));
    }

    @Test
    void proxiesAreNamedAfterTheirInterface() {
        Object proxy = java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{java.util.concurrent.Callable.class}, (self, method, arguments) -> "x");
        assertThat(Failover.of(proxy, proxy)).hasToString("Failover[Callable, Callable#2]");
    }
}
