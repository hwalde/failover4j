package de.entwicklertraining.failover4j;

import java.time.Duration;
import java.util.Objects;

/** One way to an answer. */
record Route<R>(String name, R target, String account, Duration attemptTimeout, int requestsPerMinute, long tokensPerMinute) {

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
        int requestsPerMinute;
        long tokensPerMinute;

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

        @Override
        public Options requestsPerMinute(int limit) {
            if (limit <= 0) throw new IllegalArgumentException("requestsPerMinute must be positive, but was " + limit);
            this.requestsPerMinute = limit;
            return this;
        }

        @Override
        public Options tokensPerMinute(long limit) {
            if (limit <= 0) throw new IllegalArgumentException("tokensPerMinute must be positive, but was " + limit);
            this.tokensPerMinute = limit;
            return this;
        }
    }
}
