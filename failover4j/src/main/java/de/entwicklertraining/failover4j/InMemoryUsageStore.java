package de.entwicklertraining.failover4j;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

final class InMemoryUsageStore implements UsageStore {

    private record Counter(String key, Instant minute) {
    }

    private final Map<Counter, Long> counters = new ConcurrentHashMap<>();

    @Override
    public long add(String key, Instant minute, long amount) {
        long sum = counters.merge(new Counter(key, minute), amount, Long::sum);
        if (sum == amount) {   // a new minute has begun, time to clean up
            Instant old = minute.minus(Duration.ofMinutes(5));
            counters.keySet().removeIf(counter -> counter.minute().isBefore(old));
        }
        return sum;
    }
}
