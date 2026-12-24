package de.entwicklertraining.failover4j.examples;

import de.entwicklertraining.failover4j.Failover;
import de.entwicklertraining.openrouter4j.OpenRouterClient;

/*
 * THE SITUATION
 * A title for a newsletter: any model will do, take the cheapest. A question about the law: take the best you have.
 * You want different orders for different tasks, but if a provider is down, both should know.
 *
 * WHAT YOU WILL SEE
 * A title, two sentences about flower boxes, and a status that has counted both calls.
 *
 * TRY IT (needs OPENROUTER_API_KEY, costs a fraction of a cent)
 *   mvn -q -pl failover4j-examples exec:java -Dexample=FavouritesExample
 */
public class FavouritesExample {

    public static void main(String[] args) {
        OpenRouterClient client = new OpenRouterClient();
        Failover<String> cheap = Failover.<String>builder()
                .route("small", "deepseek/deepseek-v4-flash-0731")
                .route("medium", "openai/gpt-6-luna")
                .route("large", "deepseek/deepseek-v4-pro-0813")
                .build();
        // The same routes in another order, and without "small". It shares everything it learns with "cheap".
        Failover<String> careful = cheap.withRoutes("large", "medium");

        System.out.println(ask(cheap, client, "A title for a newsletter about roses, please. Only the title."));
        System.out.println(ask(careful, client, "May a landlord in Germany forbid flower boxes on a balcony? Two sentences."));

        cheap.status().forEach(System.out::println);        // knows about both calls
    }

    static String ask(Failover<String> models, OpenRouterClient client, String question) {
        return models.call(model -> client.chat().completion().model(model).addMessage("user", question)
                .execute().assistantMessage());
    }
}
