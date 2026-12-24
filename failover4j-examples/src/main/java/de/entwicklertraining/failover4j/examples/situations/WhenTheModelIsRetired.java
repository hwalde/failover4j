package de.entwicklertraining.failover4j.examples.situations;

import de.entwicklertraining.failover4j.Failover;
import de.entwicklertraining.failover4j.HttpFailureException;

/*
 * THE SITUATION
 * Models do not live long. The one you built everything on is switched off, half a year after you have forgotten its name
 * in a configuration file. The provider says "404", and it will say so forever.
 *
 * Waiting is pointless. Another model has to answer, and you have to change a line in your configuration.
 *
 * WHAT YOU WILL SEE
 *   MAIL TO YOU: LLM route "gpt-4" needs you. MODEL_NOT_FOUND: HTTP 404 The model 'gpt-4' does not exist. Check the model name, and whether the model has been retired.
 *   answer from gpt-6-luna
 *   gpt-4: left out, MODEL_NOT_FOUND
 *   gpt-6-luna: available
 *
 * TRY IT (no key needed)
 *   mvn -q -pl failover4j-examples exec:java -Dexample=situations.WhenTheModelIsRetired
 */
public class WhenTheModelIsRetired {

    public static void main(String[] args) throws InterruptedException {
        Failover<String> llm = Failover.<String>builder()
                .route("gpt-4")
                .route("gpt-6-luna")
                .onAlert(alert -> System.out.println("MAIL TO YOU: " + alert.message()))
                .build();

        String answer = llm.call(model -> ask(model));
        System.out.println(answer);
        Thread.sleep(200);      // the alert is sent in the background

        // Only this model is left out. Others of the same provider, with the same key, go on working.
        llm.status().forEach(route -> System.out.println(route.name() + ": "
                + (route.available() ? "available" : "left out, " + route.block().kind())));
    }

    // ---- Backstage: plays the provider. In your application your client is here. ----

    private static String ask(String model) {
        if (model.equals("gpt-4")) throw new HttpFailureException(404, "The model 'gpt-4' does not exist", null);
        return "answer from " + model;
    }
}
