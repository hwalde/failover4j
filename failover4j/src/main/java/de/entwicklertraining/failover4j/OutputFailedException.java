package de.entwicklertraining.failover4j;

/** Carries a failure of the output through the client of the provider, which may wrap it. Nobody outside sees it. */
final class OutputFailedException extends RuntimeException {

    private final transient Exception reason;

    OutputFailedException(Exception reason) {
        super("The output failed: " + reason.getMessage(), reason);
        this.reason = reason;
    }

    Exception reason() {
        return reason;
    }

    static OutputFailedException in(Throwable error) {
        for (Throwable e : Classifier.chain(error)) {
            if (e instanceof OutputFailedException output) return output;
        }
        return null;
    }
}
