package de.entwicklertraining.failover4j.examples;

import de.entwicklertraining.failover4j.Failover;
import org.springframework.ai.chat.client.ChatClient;

import java.util.List;

import static de.entwicklertraining.failover4j.UnusableAnswerException.throwIf;

/*
 * THE SITUATION
 * You want a Java object instead of text, and Spring AI's entity() does that for you. But it reads the JSON after the
 * model has answered. A FailoverChatModel is done by then and does not notice that the JSON is broken.
 *
 * So make the ChatClients themselves the routes. Then reading the JSON belongs to the attempt, and so do your own rules.
 *
 * WHAT YOU WILL SEE
 * A recipe for tomato soup.
 *
 * TRY IT (needs OPENROUTER_API_KEY, costs a fraction of a cent)
 *   mvn -q -pl failover4j-examples exec:java -Dexample=SpringAiStructuredExample
 */
public class SpringAiStructuredExample {

    record Recipe(String title, int minutes, List<String> ingredients) {
    }

    public static void main(String[] args) {
        Failover<ChatClient> clients = Failover.<ChatClient>builder()
                .route("deepseek", ChatClient.create(SpringAiExample.model("deepseek/deepseek-v4-flash-0731")))
                .route("gpt", ChatClient.create(SpringAiExample.model("openai/gpt-6-luna")))
                .build();

        System.out.println(recipe(clients, "tomato soup"));
    }

    static Recipe recipe(Failover<ChatClient> clients, String dish) {
        return clients.call((chat, attempt) -> {
            Recipe recipe = chat.prompt("A recipe for " + dish + ", in 30 minutes at most."
                            + attempt.feedback().map(why -> " The last answer was rejected: " + why).orElse(""))
                    .call().entity(Recipe.class);
            // Your own rules. The text is what the next model gets to read.
            throwIf(recipe == null, "the answer was empty");
            throwIf(recipe.minutes() > 30, "it takes " + recipe.minutes() + " minutes");
            throwIf(recipe.ingredients() == null || recipe.ingredients().isEmpty(), "there are no ingredients");
            return recipe;
        });
    }
}
