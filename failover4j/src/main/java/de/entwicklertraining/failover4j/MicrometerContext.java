package de.entwicklertraining.failover4j;

import io.micrometer.context.ContextSnapshotFactory;

import java.util.function.UnaryOperator;

/** Carries traces over to the virtual threads, if Micrometer's context-propagation is there. It does not have to be. */
final class MicrometerContext {

    private MicrometerContext() {
    }

    static UnaryOperator<Runnable> wrapperIfPresent() {
        try {
            Class.forName("io.micrometer.context.ContextSnapshotFactory", false, MicrometerContext.class.getClassLoader());
        } catch (ClassNotFoundException | LinkageError e) {
            return UnaryOperator.identity();
        }
        return Snapshot.wrapper();
    }

    /** A class of its own, so that it is only loaded if the library is present. */
    private static final class Snapshot {
        static UnaryOperator<Runnable> wrapper() {
            ContextSnapshotFactory factory = ContextSnapshotFactory.builder().build();
            return work -> factory.captureAll().wrap(work);
        }
    }
}
