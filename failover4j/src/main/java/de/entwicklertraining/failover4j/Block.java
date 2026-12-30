package de.entwicklertraining.failover4j;

import java.time.Instant;
import java.util.Objects;

/**
 * Why a route is left out for a while.
 *
 * @param kind   the failure behind it
 * @param reason the message of the failure
 * @param since  when it began
 * @param until  when the route may be asked again
 * @param level  1 for the first block, higher if the route kept failing. Every level doubles the cooldown
 * @param strict true if asking earlier is pointless: the provider named the time itself, a human has to act, or you
 *               blocked the route by hand. Other blocks are only a preference: if no other route is left, the route
 *               is asked anyway
 */
public record Block(FailureKind kind, String reason, Instant since, Instant until, int level, boolean strict) {

    public Block {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(since, "since");
        Objects.requireNonNull(until, "until");
    }

    static final String BY_HAND = "blocked by hand";

    /** Such a block ends when its time is up or when you reset it, and not because a call happened to work. */
    boolean isByHand() {
        return BY_HAND.equals(reason);
    }

    public boolean isActive(Instant now) {
        // If it began in the future, somebody has set the clock back, and nobody knows how long it would last.
        return now.isBefore(until) && !now.isBefore(since.minusSeconds(60));
    }
}
