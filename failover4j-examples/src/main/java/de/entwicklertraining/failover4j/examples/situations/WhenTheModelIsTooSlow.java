package de.entwicklertraining.failover4j.examples.situations;

import de.entwicklertraining.failover4j.Failover;
import de.entwicklertraining.failover4j.Result;

import java.time.Duration;

/*
 * THE SITUATION
 * Nothing is broken. The answers of your provider are good, they just come drop by drop today: five words per second
 * instead of a hundred. No error, no timeout, only users who are losing patience.
 *
 * WHAT YOU WILL SEE
 *   question 1: slowpoke
 *   question 2: slowpoke
 *   question 3: slowpoke
 *   question 4: slowpoke
 *   question 5: slowpoke
 *   question 6: sprinter
 *   slowpoke is left out because of TOO_SLOW
 *
 * TRY IT (no key needed)
 *   mvn -q -pl failover4j-examples exec:java -Dexample=situations.WhenTheModelIsTooSlow
 */
public class WhenTheModelIsTooSlow {

    public static void main(String[] args) {
        Failover<String> llm = Failover.<String>builder()
                .route("slowpoke")
                .route("sprinter")
                // The limit counts for the median of the last five answers. A single slow one does no harm, and
                // answers of less than 50 tokens do not count, they say nothing about the speed. Look at
                // status() for a few days before you choose a number: it shows the speed of every route.
                // 300 is only for this example, 15 is a more usual value.
                .minTokensPerSecond(300)
                .build();

        for (int i = 1; i <= 6; i++) {
            Result<String> result = llm.callForResult((model, attempt) -> {
                String answer = ask(model);
                // Failover4J does not know your client, so tell it how many tokens you got. Every API reports it
                // under "usage". The adapters for Spring AI and LangChain4j do this for you.
                attempt.outputTokens(60);
                return answer;
            });
            System.out.println("question " + i + ": " + result.route());
        }

        var slowpoke = llm.status().get(0);
        System.out.println(slowpoke.name() + " is left out because of " + slowpoke.block().kind());
    }

    // ---- Backstage: plays the models. In your application your client is here. ----

    private static String ask(String model) throws InterruptedException {
        Thread.sleep(Duration.ofMillis(model.equals("slowpoke") ? 400 : 10));
        return "answer from " + model;
    }
}
