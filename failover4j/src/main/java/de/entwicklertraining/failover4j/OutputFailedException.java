package de.entwicklertraining.failover4j;

/** Ends the client's stream when the output has failed. Nobody outside sees it. */
final class OutputFailedException extends RuntimeException {

    OutputFailedException(Exception reason) {
        super("The output failed: " + reason.getMessage(), reason);
    }
}
