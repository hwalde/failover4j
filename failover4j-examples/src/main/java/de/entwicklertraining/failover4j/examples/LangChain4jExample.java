package de.entwicklertraining.failover4j.examples;

import de.entwicklertraining.failover4j.langchain4j.FailoverChatModel;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.openai.OpenAiChatModel;
import dev.langchain4j.service.AiServices;

/*
 * THE SITUATION
 * You have a LangChain4j application with an AI service, and it works. Now it should survive an outage of your provider.
 *
 * WHAT YOU WILL SEE
 * One sentence about the sky.
 *
 * TRY IT (needs OPENROUTER_API_KEY, costs a fraction of a cent)
 *   mvn -q -pl failover4j-examples exec:java -Dexample=LangChain4jExample
 */
public class LangChain4jExample {

    interface Assistant {
        String answer(String question);
    }

    public static void main(String[] args) {
        // FailoverChatModel is a ChatModel, like the two inside. So it fits wherever you have one today.
        Assistant assistant = AiServices.create(Assistant.class, FailoverChatModel.of(
                model("deepseek/deepseek-v4-flash-0731"),
                model("openai/gpt-6-luna")));

        // Nothing changes from here on.
        System.out.println(assistant.answer("Why is the sky blue? One sentence."));
    }

    static ChatModel model(String name) {
        return OpenAiChatModel.builder()
                .baseUrl("https://openrouter.ai/api/v1")
                .apiKey(System.getenv("OPENROUTER_API_KEY"))
                .modelName(name)
                .maxRetries(0)                              // Failover4J repeats, otherwise it multiplies
                .build();
    }
}
