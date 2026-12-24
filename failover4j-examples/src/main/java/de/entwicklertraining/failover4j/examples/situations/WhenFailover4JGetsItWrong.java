package de.entwicklertraining.failover4j.examples.situations;

import de.entwicklertraining.failover4j.Failover;
import de.entwicklertraining.failover4j.Failure;
import de.entwicklertraining.failover4j.FailureKind;
import de.entwicklertraining.failover4j.Reaction;
import de.entwicklertraining.failover4j.Result;

/*
 * THE SITUATION
 * Your company has a gateway of its own in front of the models. When a department has used up its budget, it throws a
 * CostCentreException, "limit of cost centre 4711 reached". No library in the world can know what that means.
 *
 * You can teach it. First you look what Failover4J makes of your exception, then you add a rule.
 *
 * WHAT YOU WILL SEE
 *   before: UNKNOWN
 *   mini answers
 *   gateway: ACCOUNT: limit of cost centre 4711 reached
 *
 * TRY IT (no key needed)
 *   mvn -q -pl failover4j-examples exec:java -Dexample=situations.WhenFailover4JGetsItWrong
 */
public class WhenFailover4JGetsItWrong {

    /** Comes from your own gateway. */
    static class CostCentreException extends RuntimeException {
        CostCentreException(String message) {
            super(message);
        }
    }

    public static void main(String[] args) {
        // Step 1: ask what Failover4J thinks. Handy in a unit test, or if a line in your log looks odd.
        // UNKNOWN means: the next route is asked, nobody is blocked. Not bad, but every call tries the gateway again.
        System.out.println("before: " + Failure.of(new CostCentreException("limit of cost centre 4711 reached")).kind());

        Failover<String> llm = Failover.<String>builder()
                .route("gateway")
                .route("mini")
                // Step 2: say what it means. ACCOUNT: switch at once, alert once, leave the route out until it is fixed.
                .classify(CostCentreException.class, FailureKind.ACCOUNT)
                // If the type is not enough, look inside. Return null if you have no opinion.
                .classify(e -> String.valueOf(e.getMessage()).contains("maintenance") ? FailureKind.UNAVAILABLE : null)
                // Step 3, only if you need it: change what happens. Here a refusal is final.
                .on(FailureKind.REFUSED, Reaction.ABORT)
                .build();

        Result<String> result = llm.callForResult(model -> ask(model));

        System.out.println(result.value());
        result.failures().forEach(f -> System.out.println(f.route() + ": " + f.failure()));

        // Is it an exception of a public provider? Then please send it to me, and everybody has one rule less to write:
        // https://github.com/hwalde/failover4j/issues
    }

    // ---- Backstage: plays the gateway. In your application your client is here. ----

    private static String ask(String model) {
        if (model.equals("gateway")) throw new CostCentreException("limit of cost centre 4711 reached");
        return model + " answers";
    }
}
