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
        user.set("lea");
        assertThat(llm.<String>call(route -> user.get())).isEqualTo("lea");
        assertThat(llm.<String>callAsync(route -> user.get()).join()).isEqualTo("lea");
    }

    @Test
    void canStayOnTheCallersThread() {
        Thread me = Thread.currentThread();
        assertThat(impatient().runInCallerThread().build().<Boolean>call(
                (route, attempt) -> Thread.currentThread() == me && attempt.timeLeft().toMillis() <= 200)).isTrue();
    }

    @Test
    void beingCutShortByTheTotalTimeIsNotTheRoutesFault() {
        Failover<String> llm = Failover.<String>builder().route("a").totalTimeout(Duration.ofMillis(100)).build();
        assertThatThrownBy(() -> llm.call(route -> {
            Thread.sleep(5_000);
            return route;
        })).isInstanceOf(AllRoutesFailedException.class);
        assertThat(llm.status()).allMatch(RouteStatus::available);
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
        Failover<String> llm = Failover.<String>builder().route("a").runInCallerThread().totalTimeout(Duration.ofMillis(100)).build();
        assertThatThrownBy(() -> llm.call((route, attempt) -> {
            Thread.sleep(attempt.timeLeft());
            throw new java.net.SocketTimeoutException("Read timed out");
        })).isInstanceOf(AllRoutesFailedException.class);
        assertThat(llm.status()).allMatch(RouteStatus::available);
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
}
