package de.entwicklertraining.failover4j;

import java.time.Duration;
import java.time.Instant;

/** So that tests do not have to wait. */
interface Time {

    Time SYSTEM = new Time() {
        @Override
        public Instant now() {
            return Instant.now();
        }

        @Override
        public void sleep(Duration duration) throws InterruptedException {
            Thread.sleep(duration);
        }
    };

    Instant now();

    void sleep(Duration duration) throws InterruptedException;
}
