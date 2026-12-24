package de.entwicklertraining.failover4j.examples.situations;

import de.entwicklertraining.failover4j.Failover;
import de.entwicklertraining.failover4j.HttpFailureException;
import de.entwicklertraining.failover4j.Result;

import java.time.Duration;

/*
 * THE SITUATION
 * It is Tuesday, 3 pm, and your provider has an outage. Every request comes back with "503 Service Unavailable".
 * Your users sit in front of your application and wait for an answer.
 *
 * What you want: a short second try, because many hiccups are over after a second. Then the next provider. And the calls
 * after that should not run into the same wall again. As soon as the first provider is back, you want it back, too.
 *
 * WHAT YOU WILL SEE
 *   1st question: claude answered, after 2 failed attempts
 *   2nd question: claude answered, after 0 failed attempts
 *   ... the outage is over ...
 *   3rd question: gpt answered, after 0 failed attempts
 *
 * TRY IT (no key needed)
 *   mvn -q -pl failover4j-examples exec:java -Dexample=situations.WhenTheProviderIsDown
 */
public class WhenTheProviderIsDown {

    public static void main(String[] args) throws InterruptedException {
        // Two routes, in the order in which you want them to be asked. The names are up to you.
        Failover<String> llm = Failover.<String>builder()
                .route("gpt")
                .route("claude")
                .retries(1)                                                     // one more try (the default is two)
                .cooldown(Duration.ofSeconds(3), Duration.ofMinutes(15))        // the default starts with a minute
                .build();

        // First question. gpt is asked, fails, is asked again a moment later, fails again. Then it is claude's turn.
        // callForResult gives you the answer and the story behind it. If you only want the answer, use call.
        Result<String> first = llm.callForResult(model -> ask(model, "Hello?"));
        tell("1st question", first);

        // Second question. gpt is not even asked now, so this user does not have to wait for its failures.
        tell("2nd question", llm.callForResult(model -> ask(model, "Hello?")));

        System.out.println("... the outage is over ...");
        outage = false;
        Thread.sleep(3_500);

        // The break is over, so one call finds out whether gpt works again. It does, and everything is as before.
        // Had it failed, the next break would have been twice as long.
        tell("3rd question", llm.callForResult(model -> ask(model, "Hello?")));
    }

    private static void tell(String question, Result<String> result) {
        System.out.println(question + ": " + result.route() + " answered, after " + result.failures().size() + " failed attempts");
    }

    // ---- Backstage: plays the providers. In your application your client is here. ----

    private static volatile boolean outage = true;

    private static String ask(String model, String question) {
        if (outage && model.equals("gpt")) throw new HttpFailureException(503, "Service Unavailable", null);
        return "Hello from " + model;
    }
}
