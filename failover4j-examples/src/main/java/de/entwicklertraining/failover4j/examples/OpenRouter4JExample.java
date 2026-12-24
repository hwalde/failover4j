package de.entwicklertraining.failover4j.examples;

import de.entwicklertraining.failover4j.Failover;
import de.entwicklertraining.openrouter4j.OpenRouterClient;

/*
 * THE SITUATION
 * You use OpenRouter4J. OpenRouter already switches between the providers of one model. But what if the model itself is
 * gone, overloaded everywhere, or refuses to answer? Then you want another model.
 *
 * WHAT YOU WILL SEE
 * One sentence about the sky.
 *
 * TRY IT (needs OPENROUTER_API_KEY, costs a fraction of a cent)
 *   mvn -q -pl failover4j-examples exec:java -Dexample=OpenRouter4JExample
 */
public class OpenRouter4JExample {

    public static void main(String[] args) {
        OpenRouterClient client = new OpenRouterClient();   // reads OPENROUTER_API_KEY
        // The models, in the order in which you want them to be asked. Create this once and use it everywhere,
        // because it remembers who is out of order.
        Failover<String> models = Failover.of("deepseek/deepseek-v4-flash-0731", "openai/gpt-6-luna");

        // "model" is the name of the model whose turn it is.
        String answer = models.call(model -> client.chat().completion()
                .model(model)
                .addMessage("user", "Why is the sky blue? One sentence.")
                .execute()                                  // not executeWithRetry(), the library repeats
                .assistantMessage());

        System.out.println(answer);
    }
}
