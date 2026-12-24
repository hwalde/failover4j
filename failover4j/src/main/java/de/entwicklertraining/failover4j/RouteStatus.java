package de.entwicklertraining.failover4j;

import java.time.Instant;
import java.util.OptionalDouble;

/**
 * A snapshot of one route, for a health page or a log line.
 *
 * @param name            name of the route
 * @param available       true if the route is asked at the moment
 * @param block           why not, or null
 * @param successes       answers since the start of this instance
 * @param failures        failed attempts since the start of this instance
 * @param tokensPerSecond median of the last answers, if token counts were reported
 */
public record RouteStatus(String name, boolean available, Block block, long successes, long failures,
                          OptionalDouble tokensPerSecond) {

    @Override
    public String toString() {
        String state = available ? "available" : block.kind() + " until " + time(block) + " (" + block.reason() + ")";
        return name + ": " + state + ", " + successes + " ok, " + failures + " failed";
    }

    private static Instant time(Block block) {
        return block.until().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
    }
}
