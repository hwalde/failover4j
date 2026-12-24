package de.entwicklertraining.failover4j.examples;

import de.entwicklertraining.failover4j.Failover;
import de.entwicklertraining.openrouter4j.OpenRouterClient;

/** With OpenRouter4J a route is simply the name of the model. */
public class OpenRouter4JExample {

    public static void main(String[] args) {
        OpenRouterClient client = new OpenRouterClient();   // reads OPENROUTER_API_KEY
        Failover<String> models = Failover.of("deepseek/deepseek-v4-flash-0731", "openai/gpt-6-luna");

        String answer = models.call(model -> client.chat().completion()
                .model(model)
                .addMessage("user", "Why is the sky blue? One sentence.")
                .execute()                                  // not executeWithRetry(), the library repeats
                .assistantMessage());

        System.out.println(answer);
    }
}
