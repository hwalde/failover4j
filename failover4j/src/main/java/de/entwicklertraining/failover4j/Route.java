package de.entwicklertraining.failover4j;

import java.time.Duration;
import java.util.Objects;

/** One way to an answer. */
record Route<R>(String name, R target, String account, Duration attemptTimeout) {

    String key() {
        return "route:" + name;
    }

    String accountKey() {
        return account == null ? key() : "account:" + account;
    }

    /** Settings for a single route. */
    static final class Options implements Failover.RouteOptions {
        String account;
        Duration attemptTimeout;

        @Override
        public Options account(String account) {
            this.account = Objects.requireNonNull(account, "account");
            return this;
        }

        @Override
        public Options attemptTimeout(Duration timeout) {
            this.attemptTimeout = Failover.positive(timeout, "attemptTimeout");
            return this;
        }
    }
}
