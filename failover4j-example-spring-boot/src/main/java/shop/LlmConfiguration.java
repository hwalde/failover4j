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
        return FailoverChatModel.of(llm);
    }
}
