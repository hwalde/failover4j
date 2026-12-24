package de.entwicklertraining.failover4j.examples;

import de.entwicklertraining.failover4j.langchain4j.FailoverChatModel;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.openai.OpenAiChatModel;
import dev.langchain4j.service.AiServices;

/** The failover is a ChatModel itself. Everything that is built on top of it stays the way it is. */
public class LangChain4jExample {

    interface Assistant {
        String answer(String question);
    }

    public static void main(String[] args) {
        Assistant assistant = AiServices.create(Assistant.class, FailoverChatModel.of(
                model("deepseek/deepseek-v4-flash-0731"),
                model("openai/gpt-6-luna")));

        System.out.println(assistant.answer("Why is the sky blue? One sentence."));
    }

    static ChatModel model(String name) {
        return OpenAiChatModel.builder()
                .baseUrl("https://openrouter.ai/api/v1")
                .apiKey(System.getenv("OPENROUTER_API_KEY"))
                .modelName(name)
                .maxRetries(0)                              // the library repeats
                .build();
    }
}
