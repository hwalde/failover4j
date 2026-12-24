package shop;

import de.entwicklertraining.failover4j.Failover;
import de.entwicklertraining.failover4j.springai.FailoverChatModel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.anthropic.AnthropicChatModel;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

import java.time.Duration;

import static de.entwicklertraining.failover4j.UnusableAnswerException.throwIf;

/** All there is to do. The rest of the application stays the way it was. */
@Configuration
class LlmConfiguration {

    private static final Logger LOG = LoggerFactory.getLogger(LlmConfiguration.class);

    /** A bean of its own, so that the health page can ask it how the providers are. */
    @Bean
    Failover<ChatModel> llm(OpenAiChatModel gpt, AnthropicChatModel claude) {     // from the two starters
        return Failover.<ChatModel>builder()
                .route("gpt", gpt)
                .route("claude", claude)
                .attemptTimeout(Duration.ofSeconds(15))     // somebody is looking at the screen
                .totalTimeout(Duration.ofSeconds(30))
                // Send a mail or a message here. Your users notice nothing, so you have to hear it from somebody.
                .onAlert(alert -> LOG.error("Please have a look: {}", alert.message()))
                .build();
    }

    /** @Primary: whoever wants a ChatModel or a ChatClient.Builder gets the one with the failover. */
    @Bean
    @Primary
    ChatModel chatModel(Failover<ChatModel> llm) {
        // The check is optional: if you do not like an answer, say why, and the next model gets to read it.
        // It works for /ask. Not for /stream, there your visitor has read the answer before you could check it.
        // Only be strict where it matters: if you reject the answers of all models, the visitor gets none.
        return FailoverChatModel.of(llm).withCheck(response -> {
            String text = response.getResult() == null ? null : response.getResult().getOutput().getText();
            if (text != null) throwIf(text.length() > 1000, "two sentences at most, this had " + text.length() + " letters");
        });
    }
}
