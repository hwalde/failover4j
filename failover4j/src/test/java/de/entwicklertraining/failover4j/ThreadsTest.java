package de.entwicklertraining.failover4j;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Hanging calls, streaming and cancelling, with real threads and real (short) times. */
@Timeout(20)
class ThreadsTest {

    private static Failover.Builder<String> impatient() {
        return Failover.<String>builder().route("a").route("b").attemptTimeout(Duration.ofMillis(200));
    }

    @Test
    void interruptsAHangingCallAndAsksTheNext() throws Exception {
        CountDownLatch interrupted = new CountDownLatch(1);
        Result<String> result = impatient().build().callForResult(route -> {
            if (route.equals("b")) return "ok";
            try {
                Thread.sleep(Duration.ofMinutes(1));
            } catch (InterruptedException e) {
                interrupted.countDown();
                throw e;
            }
            return "too late";
        });
        assertThat(result.value()).isEqualTo("ok");
        assertThat(result.failures().get(0).failure().kind()).isEqualTo(FailureKind.TIMEOUT);
        interrupted.await();
    }

    @Test
    void doesNotEvenWaitForACallThatIgnoresTheInterrupt() {
        AtomicBoolean stop = new AtomicBoolean();
        String answer = impatient().build().call(route -> {
            while (route.equals("a") && !stop.get()) Thread.onSpinWait();
            return route;
        });
        stop.set(true);
        assertThat(answer).isEqualTo("b");
    }

    @Test
    void aStreamThatHasBegunMayTakeItsTime() {
        StringBuilder seen = new StringBuilder();
        Result<String> result = impatient().build().callForResult((route, attempt) -> {
            for (String token : List.of("Hel", "lo")) {
                attempt.commit();
                seen.append(token);
                Thread.sleep(250);
            }
            return null;   // nothing to return, the user has seen it
        });
        assertThat(result.route()).isEqualTo("a");
        assertThat(seen).hasToString("Hello");
    }

    @Test
    void doesNotSwitchInTheMiddleOfASentence() {
        List<String> asked = new CopyOnWriteArrayList<>();
        Failover<String> llm = impatient().build();
        assertThatThrownBy(() -> llm.call((route, attempt) -> {
            asked.add(route);
            attempt.commit();
            throw new IllegalStateException("connection reset", new java.io.IOException("connection reset"));
        })).isInstanceOf(IllegalStateException.class);
        assertThat(asked).containsExactly("a");
        assertThat(llm.status().get(0).available()).as("but the next call goes elsewhere").isFalse();
    }

    @Test
    void lateTokensDoNotReachTheUser() throws Exception {
        List<String> seen = new CopyOnWriteArrayList<>();
        CountDownLatch rejected = new CountDownLatch(1);
        CountDownLatch bAnswered = new CountDownLatch(1);
        impatient().build().call((route, attempt) -> {
            if (route.equals("a")) {
                while (true) {
                    try {
                        bAnswered.await();
                        break;
                    } catch (InterruptedException ignored) {
                        // a client that does not care
                    }
                }
                try {
                    attempt.commit();
                } catch (CancellationException e) {
                    rejected.countDown();
                    throw e;
                }
            }
            attempt.commit();
            seen.add(route);
            bAnswered.countDown();
            return route;
        });
        rejected.await();
        assertThat(seen).containsExactly("b");
    }

    @Test
    void interruptingTheCallerCancelsTheCallAndBlocksNobody() throws Exception {
        Failover<String> llm = Failover.of("a", "b");
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch requestStopped = new CountDownLatch(1);
        List<Object> outcome = new CopyOnWriteArrayList<>();
        Thread caller = Thread.ofPlatform().start(() -> {
            try {
                llm.call(route -> hang(started, requestStopped));
            } catch (CancellationException e) {
                outcome.add(e);
                outcome.add(Thread.currentThread().isInterrupted());
            }
        });
        started.await();
        caller.interrupt();
        caller.join();
        requestStopped.await();
        assertThat(outcome).hasSize(2).last().isEqualTo(true);
        assertThat(llm.status()).allMatch(RouteStatus::available);
    }

    @Test
    void cancellingTheFutureStopsTheRequest() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch requestStopped = new CountDownLatch(1);
        var future = Failover.of("a", "b").callAsync(route -> hang(started, requestStopped));
        started.await();
        future.cancel(true);
        requestStopped.await();
    }

    private static String hang(CountDownLatch started, CountDownLatch stopped) throws InterruptedException {
        started.countDown();
        try {
            Thread.sleep(Duration.ofMinutes(1));
            return "never";
        } finally {
            stopped.countDown();
        }
    }

    @Test
    void carriesContextOver() {
        ThreadLocal<String> user = new ThreadLocal<>();
        Failover<String> llm = Failover.<String>builder().route("a").propagateContext(work -> {
            String value = user.get();
            return () -> {
                user.set(value);
                work.run();
            };
        }).build();
        user.set("anna");
        assertThat(llm.<String>call(route -> user.get())).isEqualTo("anna");
        assertThat(llm.<String>callAsync(route -> user.get()).join()).isEqualTo("anna");
    }

    @Test
    void canStayOnTheCallersThread() {
        Thread me = Thread.currentThread();
        assertThat(impatient().runInCallerThread().build().<Boolean>call(
                (route, attempt) -> Thread.currentThread() == me && attempt.timeLeft().toMillis() <= 200)).isTrue();
    }

    @Test
    void whoOnlyGotTheRestOfTheTotalTimeIsNotToBlame() {
        Failover<String> llm = Failover.<String>builder().route("a").route("b")
                .attemptTimeout(Duration.ofMillis(200)).totalTimeout(Duration.ofMillis(260)).build();
        assertThatThrownBy(() -> llm.call(route -> {
            Thread.sleep(5_000);
            return route;
        })).isInstanceOf(AllRoutesFailedException.class);
        assertThat(llm.status().get(0).available()).as("had all the time it was promised").isFalse();
        assertThat(llm.status().get(1).available()).as("had 60 ms").isTrue();
    }

    @Test
    void aClosedBrowserIsNotTheProvidersFault() {
        Failover<String> llm = Failover.of("a", "b");
        java.io.IOException brokenPipe = new java.io.IOException("Broken pipe");
        assertThatThrownBy(() -> llm.call((route, attempt) -> {
            try {
                attempt.commit(() -> { throw brokenPipe; });
            } catch (RuntimeException e) {
                throw new IllegalStateException("the client wraps it", e);
            }
            return route;
        })).isInstanceOf(CallAbortedException.class).hasCause(brokenPipe);
        assertThat(llm.status()).allMatch(RouteStatus::available);
    }

    @Test
    void aFailedOutputBlocksNobodyEvenIfTheClientHidesTheCause() {
        Failover<String> llm = Failover.of("a", "b");
        assertThatThrownBy(() -> llm.call((route, attempt) -> {
            try {
                attempt.commit(() -> { throw new java.io.IOException("Broken pipe"); });
            } catch (RuntimeException e) {
                throw new java.io.IOException("stream closed: " + e.getMessage());
            }
            return route;
        })).isInstanceOf(CallAbortedException.class).hasRootCauseMessage("Broken pipe");
        assertThat(llm.status()).allMatch(RouteStatus::available);
    }

    @Test
    void aTimeoutOfTheFutureStopsTheRequest() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch requestStopped = new CountDownLatch(1);
        Failover.of("a").callAsync(route -> hang(started, requestStopped)).orTimeout(100, java.util.concurrent.TimeUnit.MILLISECONDS);
        requestStopped.await();
    }

    @Test
    void aClientTimeoutWithTheRestOfTheTotalTimeIsNotTheRoutesFault() {
        Failover<String> llm = Failover.<String>builder().route("a").route("b").runInCallerThread()
                .attemptTimeout(Duration.ofMillis(200)).totalTimeout(Duration.ofMillis(260)).build();
        assertThatThrownBy(() -> llm.call((route, attempt) -> {
            Thread.sleep(attempt.timeLeft());
            throw new java.net.SocketTimeoutException("Read timed out");
        })).isInstanceOf(AllRoutesFailedException.class);
        assertThat(llm.status().get(1).available()).isTrue();
    }

    @Test
    void anInterruptOnTheCallersThreadEndsTheCallWhateverTheClientMakesOfIt() {
        Failover<String> llm = Failover.<String>builder().route("a").route("b").runInCallerThread().build();
        List<String> asked = new CopyOnWriteArrayList<>();
        assertThatThrownBy(() -> llm.call(route -> {
            asked.add(route);
            Thread.currentThread().interrupt();
            throw new java.io.InterruptedIOException("interrupted");
        })).isInstanceOf(CancellationException.class);
        assertThat(Thread.interrupted()).isTrue();
        assertThat(asked).containsExactly("a");
        assertThat(llm.status()).allMatch(RouteStatus::available);
    }

    @Test
    void aTotalTimeoutAloneLeavesTimeForTheNextRoute() {
        Failover<String> llm = Failover.<String>builder().route("a").route("b").totalTimeout(Duration.ofMillis(400)).build();
        Failover.Call<String, String> aHangs = route -> {
            if (route.equals("a")) Thread.sleep(5_000);
            return route;
        };
        assertThat(llm.<String>call(aHangs)).isEqualTo("b");
        assertThat(llm.status().get(0).available()).as("the next call does not wait for it again").isFalse();
    }

    @Test
    void nothingIsWrittenAfterTheCallWasCancelledInTheMiddleOfAStream() throws Exception {
        List<Integer> page = new CopyOnWriteArrayList<>();
        CountDownLatch begun = new CountDownLatch(3);
        CountDownLatch clientDone = new CountDownLatch(1);
        var answer = Failover.of("a").callAsync((route, attempt) -> {
            try {
                for (int i = 0; i < 200; i++) {
                    int token = i;
                    attempt.commit(() -> page.add(token));
                    begun.countDown();
                    try {
                        Thread.sleep(5);
                    } catch (InterruptedException e) {
                        // a client that does not care
                    }
                }
                return route;
            } finally {
                clientDone.countDown();
            }
        });
        begun.await();
        answer.cancel(true);
        clientDone.await();
        assertThat(page.size()).as("commit throws, so even this client has to stop").isLessThan(20);
    }

    @Test
    void aStreamThatFallsSilentEndsIfYouWantItTo() {
        Failover<String> llm = impatient().silenceTimeout(Duration.ofMillis(150)).build();
        StringBuilder page = new StringBuilder();
        String fine = llm.call((route, attempt) -> {
            for (int i = 0; i < 6; i++) {
                attempt.commit(() -> page.append('.'));
                Thread.sleep(60);   // 360 ms altogether, but never silent for long
            }
            return route;
        });
        assertThat(fine).isEqualTo("a");
        assertThatThrownBy(() -> llm.call((route, attempt) -> {
            attempt.commit(() -> page.append('!'));
            Thread.sleep(10_000);
            return route;
        })).isInstanceOf(AttemptTimeoutException.class).hasMessageContaining("silent");
    }

    @Test
    void aBrokenContextWrapperIsReportedAtOnce() {
        Failover<String> throwing = impatient().propagateContext(work -> () -> { throw new IllegalStateException("no tenant"); }).build();
        Failover<String> forgetful = impatient().propagateContext(work -> () -> { }).build();
        for (Failover<String> llm : List.of(throwing, forgetful)) {
            assertThatThrownBy(() -> llm.call(route -> route)).hasMessageContaining("propagateContext");
            assertThatThrownBy(() -> llm.callAsync(route -> route).get(2, java.util.concurrent.TimeUnit.SECONDS))
                    .hasMessageContaining("propagateContext");
            assertThat(llm.status()).as("not the providers' fault").allMatch(RouteStatus::available);
        }
    }

    @Test
    void theSilenceTimeoutOnlyConcernsStreams() {
        Failover<String> llm = impatient().retries(0).silenceTimeout(Duration.ofMillis(100)).build();
        assertThat(llm.<String>call(route -> route)).isEqualTo("a");
        assertThat(llm.<String>call(route -> {
            if (route.equals("a")) throw new HttpFailureException(503, "", null);
            Thread.sleep(150);
            return route;
        })).isEqualTo("b");
    }

    @Test
    void aSlowPageIsNotASilentModel() {
        Failover<String> llm = impatient().silenceTimeout(Duration.ofMillis(100)).build();
        String answer = llm.call((route, attempt) -> {
            for (int i = 0; i < 3; i++) attempt.commit(() -> Thread.sleep(250));
            return route;
        });
        assertThat(answer).isEqualTo("a");
        assertThat(Thread.currentThread().isInterrupted()).isFalse();
        assertThat(llm.status()).allMatch(RouteStatus::available);
    }
}
