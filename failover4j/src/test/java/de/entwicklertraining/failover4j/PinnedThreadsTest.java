package de.entwicklertraining.failover4j;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.parallel.Isolated;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

@Isolated("takes all carrier threads away on Java 21")
@Timeout(20)
class PinnedThreadsTest {

    /** Before Java 24 such a client takes all carrier threads away. It must not take the healthy route down with it. */
    @Test
    void aClientThatHangsInsideOfSynchronizedDoesNotStopTheOthers() {
        Failover<String> llm = Failover.<String>builder().route("a").route("b").retries(0).attemptTimeout(Duration.ofMillis(500)).build();
        long end = System.nanoTime() + 2_500_000_000L;
        var answers = IntStream.range(0, Runtime.getRuntime().availableProcessors() * 3).mapToObj(i ->
                CompletableFuture.supplyAsync(() -> llm.<String>call(route -> {
                    if (route.equals("a")) {
                        synchronized (new Object()) {
                            while (System.nanoTime() < end) {
                                try {
                                    Thread.sleep(50);
                                } catch (InterruptedException e) {
                                    // does not care
                                }
                            }
                        }
                    }
                    return route;
                }), command -> Thread.ofPlatform().daemon().start(command))).toList();
        assertThat(answers).allSatisfy(answer -> assertThat(answer.join()).isEqualTo("b"));
        assertThat(llm.status().get(1).available()).isTrue();
    }

    /** Healthy, but it blocks inside of synchronized. On Java 21 only a few of them run at the same time. */
    @Test
    void aHealthyClientIsNotBlamedForMissingThreads() {
        Failover<String> llm = Failover.<String>builder().route("a").route("b").attemptTimeout(Duration.ofSeconds(2)).build();
        var answers = IntStream.range(0, 300).mapToObj(i -> CompletableFuture.supplyAsync(() -> llm.<String>call(route -> {
            synchronized (new Object()) {
                Thread.sleep(200);
            }
            return route;
        }), command -> Thread.ofPlatform().daemon().start(command))).toList();
        assertThat(answers).allSatisfy(answer -> assertThat(answer.join()).isEqualTo("a"));
        assertThat(llm.status()).allMatch(RouteStatus::available);
    }

    /** The rescuer is at work when the virtual thread gets its turn after all. That must not disturb anybody. */
    @Test
    void theVirtualThreadMayComeLate() throws Exception {
        long busyUntil = System.nanoTime() + 400_000_000L;
        for (int i = 0; i < Runtime.getRuntime().availableProcessors() * 2; i++) {
            Thread.startVirtualThread(() -> {
                while (System.nanoTime() < busyUntil) Thread.onSpinWait();
            });
        }
        java.util.concurrent.atomic.AtomicInteger asked = new java.util.concurrent.atomic.AtomicInteger();
        Failover<String> llm = Failover.of("a", "b");
        var answers = IntStream.range(0, 50).mapToObj(i -> CompletableFuture.supplyAsync(() -> llm.<String>call(route -> {
            asked.incrementAndGet();
            Thread.sleep(1_000);
            return route;
        }), command -> Thread.ofPlatform().daemon().start(command))).toList();
        assertThat(answers).allSatisfy(answer -> assertThat(answer.join()).isEqualTo("a"));
        assertThat(asked.get()).as("nobody is asked twice").isEqualTo(50);
    }
}
