package de.entwicklertraining.failover4j.examples;

import de.entwicklertraining.failover4j.springai.FailoverChatModel;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;

/** The failover is a ChatModel itself. Everything that is built on top of it stays the way it is. */
public class SpringAiExample {

    public static void main(String[] args) {
        ChatClient chat = ChatClient.create(FailoverChatModel.of(
                model("deepseek/deepseek-v4-flash-0731"),
                model("openai/gpt-6-luna")));

        System.out.println(chat.prompt("Why is the sky blue? One sentence.").call().content());

        chat.prompt("And why is it red in the evening?").stream().content().doOnNext(System.out::print).blockLast();
    }

    static ChatModel model(String name) {
        return OpenAiChatModel.builder().options(OpenAiChatOptions.builder()
                .baseUrl("https://openrouter.ai/api/v1")
                .apiKey(System.getenv("OPENROUTER_API_KEY"))
                .model(name)
                .maxRetries(0)                              // the library repeats
                .build()).build();
    }
}
