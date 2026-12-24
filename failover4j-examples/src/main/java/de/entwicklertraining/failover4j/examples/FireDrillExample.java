package de.entwicklertraining.failover4j.examples;

import de.entwicklertraining.failover4j.Failover;
import de.entwicklertraining.failover4j.Result;
import de.entwicklertraining.openrouter4j.OpenRouterClient;

import java.time.Duration;

/*
 * THE SITUATION
 * You have set up a failover. Does it work? Is the key of the second provider right, and are its answers good enough?
 * Find out on a quiet afternoon, not at night during an outage.
 *
 * WHAT YOU WILL SEE
 * An answer from deepseek, then one from gpt, then one from deepseek again, and all events in between.
 *
 * TRY IT (needs OPENROUTER_API_KEY, costs a fraction of a cent)
 *   mvn -q -pl failover4j-examples exec:java -Dexample=FireDrillExample
 */
public class FireDrillExample {

    public static void main(String[] args) {
        OpenRouterClient client = new OpenRouterClient();
        Failover<String> models = Failover.<String>builder()
                .route("deepseek", "deepseek/deepseek-v4-flash-0731")
                .route("gpt", "openai/gpt-6-luna")
                .onEvent(event -> System.out.println("  event: " + event))      // your metrics
                .build();

        ask(models, client);

        // Take the favourite away. Now use your application for a few minutes: this is what an outage feels like.
        models.block("deepseek", Duration.ofMinutes(5));
        ask(models, client);
        models.status().forEach(status -> System.out.println("  " + status));   // your health page

        // End of the drill. It would also end by itself, after the five minutes.
        models.reset("deepseek");
        ask(models, client);
    }

    private static void ask(Failover<String> models, OpenRouterClient client) {
        Result<String> result = models.callForResult(model -> client.chat().completion().model(model)
                .addMessage("user", "A slogan for a flower shop, please. Only the slogan.").execute().assistantMessage());
        System.out.println(result.route() + ": " + result.value());
    }
}
