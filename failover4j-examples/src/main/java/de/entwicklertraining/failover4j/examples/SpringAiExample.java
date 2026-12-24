package de.entwicklertraining.failover4j.examples;

import de.entwicklertraining.failover4j.springai.FailoverChatModel;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;

/*
 * THE SITUATION
 * You have a Spring AI application, and it works. Now it should survive an outage of your provider, without you having to
 * touch the places where it asks the model.
 *
 * WHAT YOU WILL SEE
 * One sentence about the sky at once, and one about the evening, piece by piece.
 *
 * TRY IT (needs OPENROUTER_API_KEY, costs a fraction of a cent)
 *   mvn -q -pl failover4j-examples exec:java -Dexample=SpringAiExample
 */
public class SpringAiExample {

    public static void main(String[] args) {
        // FailoverChatModel is a ChatModel, like the two inside. So it fits wherever you have one today.
        // In Spring Boot you would make it a @Primary bean, see failover4j-example-spring-boot.
        ChatClient chat = ChatClient.create(FailoverChatModel.of(
                model("deepseek/deepseek-v4-flash-0731"),
                model("openai/gpt-6-luna")));

        // Nothing changes from here on.
        System.out.println(chat.prompt("Why is the sky blue? One sentence.").call().content());

        // Streams switch as well, as long as your user has not seen the first word.
        chat.prompt("And why is it red in the evening?").stream().content().doOnNext(System.out::print).blockLast();
    }

    static ChatModel model(String name) {
        return OpenAiChatModel.builder().options(OpenAiChatOptions.builder()
                .baseUrl("https://openrouter.ai/api/v1")
                .apiKey(System.getenv("OPENROUTER_API_KEY"))
                .model(name)
                .maxRetries(0)                              // Failover4J repeats, otherwise it multiplies
                .build()).build();
    }
}
