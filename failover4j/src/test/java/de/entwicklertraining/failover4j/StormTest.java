package de.entwicklertraining.failover4j;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.parallel.Isolated;

import java.time.Duration;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.LongAdder;
import java.util.logging.Level;
import java.util.logging.Logger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Thousands of calls at once, while two of three providers are down, overloaded, silent, locked or talking nonsense, and
 * change their minds several times a second. Runs for a few seconds with every build. For a real endurance test:
 * {@code mvn -pl failover4j test -Dtest=StormTest -Dstorm.parallel=10000 -Dstorm.seconds=600}
 */
@Isolated("needs the machine for itself")
class StormTest {

    private static final int PARALLEL = Integer.getInteger("storm.parallel", 2_000);
    private static final int SECONDS = Integer.getInteger("storm.seconds", 5);
    private static final Logger LOG = Logger.getLogger("de.entwicklertraining.failover4j");

    private final AtomicIntegerArray weather = new AtomicIntegerArray(2);
    private final AtomicInteger running = new AtomicInteger();

    @Test
    @Timeout(value = 2, unit = TimeUnit.HOURS)
    void everybodyGetsTheirOwnAnswerWhateverHappens() throws Exception {
        LOG.setLevel(Level.OFF);
        try {
            LongAdder calls = new LongAdder(), unanswered = new LongAdder(), mixedUp = new LongAdder(), alerts = new LongAdder();
            Failover<Integer> llm = Failover.<Integer>builder().route("p0", 0).route("p1", 1).route("good", 2)
                    .attemptTimeout(Duration.ofSeconds(1)).retries(1)
                    .cooldown(Duration.ofMillis(300), Duration.ofSeconds(1)).recheckEvery(Duration.ofMillis(500))
                    .onAlert(alert -> alerts.increment()).build();
            long before = usedMemory();

            AtomicBoolean over = new AtomicBoolean();
            AtomicInteger changes = new AtomicInteger();
            Random random = new Random(7);
            Thread sky = Thread.ofPlatform().start(() -> {
                while (!over.get()) {
                    weather.set(random.nextInt(2), random.nextInt(6));
                    changes.incrementAndGet();
                    sleep(150);
                }
            });
            long end = System.nanoTime() + SECONDS * 1_000_000_000L;
            CountDownLatch done = new CountDownLatch(PARALLEL);
            try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
                for (int i = 0; i < PARALLEL; i++) {
                    String me = "user " + i + ", question ";
                    threads.submit(() -> {
                        for (int n = 0; System.nanoTime() < end; n++) {
                            String mine = me + n;
                            try {
                                if (!mine.equals(llm.<String>call(route -> ask(route, mine)))) mixedUp.increment();
                            } catch (RuntimeException e) {
                                unanswered.increment();
                            }
                            calls.increment();
                        }
                        done.countDown();
                    });
                }
                assertThat(done.await(SECONDS + 30, TimeUnit.SECONDS)).as("nobody waits forever").isTrue();
            }
            over.set(true);
            sky.join();
            sleep(200);
            System.out.printf("storm: %,d calls, %d unanswered, %d alerts, weather changed %d times%n",
                    calls.sum(), unanswered.sum(), alerts.sum(), changes.get());

            assertThat(mixedUp.sum()).isZero();
            assertThat(unanswered.sum()).as("one provider was always fine").isLessThanOrEqualTo(calls.sum() / 10_000);
            assertThat(alerts.sum()).as("two accounts, and an incident lasts at least as long as a cooldown")
                    .isLessThanOrEqualTo(changes.get());
            assertThat(running.get()).as("no request is left behind").isZero();

            weather.set(0, 0);
            weather.set(1, 0);
            sleep(1_200);
            for (int i = 0; i < 5; i++) llm.call(route -> route);
            assertThat(llm.status()).as("after the storm everybody is back").allMatch(RouteStatus::available);
            assertThat(usedMemory() - before).as("kilobytes that stayed").isLessThan(20_000);
        } finally {
            LOG.setLevel(null);
        }
    }

    /** Every second call hangs. The others work, but that is no reason to let half of all users wait. */
    @Test
    void aRouteThatHangsEverySecondTimeIsLeftOut() throws Exception {
        LOG.setLevel(Level.OFF);
        try {
            Failover<String> llm = Failover.<String>builder().route("a").route("b").attemptTimeout(Duration.ofMillis(500)).build();
            AtomicInteger hung = new AtomicInteger(), all = new AtomicInteger();
            long end = System.nanoTime() + 3_000_000_000L;
            try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
                for (int i = 0; i < 200; i++) {
                    threads.submit(() -> {
                        while (System.nanoTime() < end) {
                            all.incrementAndGet();
                            llm.call(route -> {
                                if (route.equals("a") && ThreadLocalRandom.current().nextBoolean()) {
                                    hung.incrementAndGet();
                                    Thread.sleep(60_000);
                                }
                                Thread.sleep(20);
                                return route;
                            });
                        }
                    });
                }
            }
            assertThat(llm.status().get(0).available()).isFalse();
            assertThat(hung.get()).as("of %d calls", all.get()).isLessThan(500);
        } finally {
            LOG.setLevel(null);
        }
    }

    private String ask(int route, String question) throws InterruptedException {
        running.incrementAndGet();
        try {
            if (route < 2) {
                switch (weather.get(route)) {
                    case 1 -> throw new HttpFailureException(503, "down", null);
                    case 2 -> throw new HttpFailureException(429, "slow down", null);
                    case 3 -> Thread.sleep(60_000);
                    case 4 -> throw new HttpFailureException(401, "invalid api key", null);
                    case 5 -> {
                        return "";
                    }
                    default -> { }
                }
            }
            Thread.sleep(20 + ThreadLocalRandom.current().nextInt(60));
            return question;
        } finally {
            running.decrementAndGet();
        }
    }

    private static long usedMemory() {
        for (int i = 0; i < 3; i++) {
            System.gc();
            sleep(50);
        }
        return (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / 1024;
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
