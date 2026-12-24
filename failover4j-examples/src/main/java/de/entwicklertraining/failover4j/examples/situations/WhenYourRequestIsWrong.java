package de.entwicklertraining.failover4j.examples.situations;

import de.entwicklertraining.failover4j.Failover;
import de.entwicklertraining.failover4j.HttpFailureException;
import de.entwicklertraining.failover4j.RouteStatus;

/*
 * THE SITUATION
 * You have a typo in your code: "temprature" instead of "temperature". The provider answers "400 Bad Request".
 *
 * The next provider would reject it for the same reason. If you switched now, all three would reject your request, and your log
 * would look as if all of them were down. Worse: if you blocked them for it, they would be gone for all your other users,
 * whose requests are fine. So this is the one case in which Failover4J does NOT switch.
 *
 * WHAT YOU WILL SEE
 *   your exception: HTTP 400 Unknown parameter: 'temprature'
 *   gpt still available: true
 *   claude still available: true
 *
 * TRY IT (no key needed)
 *   mvn -q -pl failover4j-examples exec:java -Dexample=situations.WhenYourRequestIsWrong
 */
public class WhenYourRequestIsWrong {

    public static void main(String[] args) {
        Failover<String> llm = Failover.of("gpt", "claude");

        try {
            llm.call(model -> ask(model));
        } catch (HttpFailureException e) {
            // You get the exception of your client, as if there were no failover at all. So the catch blocks
            // you already have go on working. (A checked exception comes as the cause of a CallAbortedException.)
            // Fix the bug, there is nothing else to do.
            System.out.println("your exception: " + e.getMessage());
        }

        for (RouteStatus route : llm.status()) {
            System.out.println(route.name() + " still available: " + route.available());
        }
    }

    // ---- Backstage: plays the providers. In your application your client is here. ----

    private static String ask(String model) {
        throw new HttpFailureException(400, "Unknown parameter: 'temprature'", null);
    }
}
