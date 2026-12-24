package de.entwicklertraining.failover4j.examples;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.models.messages.MessageCreateParams;
import com.openai.client.OpenAIClient;
import com.openai.client.okhttp.OpenAIOkHttpClient;
import com.openai.models.chat.completions.ChatCompletionCreateParams;
import de.entwicklertraining.failover4j.Failover;

import java.util.stream.Collectors;

/*
 * THE SITUATION
 * You use the official SDKs, openai-java for GPT and anthropic-java for Claude. They have nothing in common: different
 * clients, different requests, different answers. How do you switch between them?
 *
 * With an interface of your own. It says what you need from a model, and each SDK gets a small adapter.
 *
 * WHAT YOU WILL SEE
 * One sentence about the sky.
 *
 * TRY IT (needs OPENROUTER_API_KEY, costs a fraction of a cent)
 *   mvn -q -pl failover4j-examples exec:java -Dexample=OfficialSdksExample
 */
public class OfficialSdksExample {

    /** What you need from a model. Add whatever your application needs, a system prompt for example. */
    interface Llm {
        String ask(String question);
    }

    public static void main(String[] args) {
        Failover<Llm> llm = Failover.<Llm>builder()
                .route("gpt", gpt("openai/gpt-6-luna"))
                .route("claude", claude("anthropic/claude-haiku-5.5"))
                .build();

        String answer = llm.call(model -> model.ask("Why is the sky blue? One sentence."));
        System.out.println(answer);
    }

    // Both go through OpenRouter, so that one key is enough for this example. Leave out baseUrl to ask OpenAI and
    // Anthropic directly, which is the better failover: then you do not depend on OpenRouter either.

    static Llm gpt(String model) {
        OpenAIClient client = OpenAIOkHttpClient.builder()
                .baseUrl("https://openrouter.ai/api/v1")
                .apiKey(System.getenv("OPENROUTER_API_KEY"))
                .maxRetries(0)                              // the library repeats
                .build();
        return question -> client.chat().completions()
                .create(ChatCompletionCreateParams.builder().model(model).addUserMessage(question).build())
                .choices().get(0).message().content().orElse("");
    }

    static Llm claude(String model) {
        AnthropicClient client = AnthropicOkHttpClient.builder()
                .baseUrl("https://openrouter.ai/api")
                .authToken(System.getenv("OPENROUTER_API_KEY"))     // directly at Anthropic: apiKey(...)
                .maxRetries(0)
                .build();
        return question -> client.messages()
                .create(MessageCreateParams.builder().model(model).maxTokens(1000).addUserMessage(question).build())
                .content().stream().flatMap(block -> block.text().stream()).map(text -> text.text())
                .collect(Collectors.joining());
    }
}
