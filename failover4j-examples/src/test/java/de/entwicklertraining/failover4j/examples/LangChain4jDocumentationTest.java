package de.entwicklertraining.failover4j.examples;

import de.entwicklertraining.failover4j.Failover;
import de.entwicklertraining.failover4j.UnusableAnswerException;
import de.entwicklertraining.failover4j.langchain4j.FailoverChatModel;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.service.V;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** The LangChain4j code from the README and docs/integrations.md. */
class LangChain4jDocumentationTest {

    private final List<String> asked = new ArrayList<>();
    private final ChatModel openAi = model("{\"ideas\": [\"one\", \"two\"]}");
    private final ChatModel anthropic = model("{\"ideas\": [\"one\", \"two\", \"three\"]}");

    private ChatModel model(String answer) {
        return new ChatModel() {
            @Override
            public ChatResponse doChat(ChatRequest request) {
                asked.add(request.messages().toString());
                return ChatResponse.builder().aiMessage(AiMessage.from(answer)).build();
            }
        };
    }

    record Ideas(List<String> ideas) {
    }

    interface Assistant {
        @dev.langchain4j.service.UserMessage("Three ideas for {{topic}}. {{hint}}")
        Ideas ideas(@V("topic") String topic, @V("hint") String hint);
    }

    @Test
    void structuredOutput() {
        Failover<Assistant> assistants = Failover.<Assistant>builder()
                .route("gpt", AiServices.create(Assistant.class, openAi))
                .route("claude", AiServices.create(Assistant.class, anthropic))
                .build();

        Ideas ideas = assistants.call((assistant, attempt) -> {
            Ideas answer = assistant.ideas("a flower shop", attempt.feedback().map(why -> "Not like this: " + why).orElse(""));
            UnusableAnswerException.throwIf(answer.ideas().size() != 3, "expected 3 ideas, got " + answer.ideas().size());
            return answer;
        });

        assertThat(ideas.ideas()).hasSize(3);
        assertThat(asked).hasSize(2);
        assertThat(asked.get(1)).contains("Not like this: expected 3 ideas, got 2");
    }

    @Test
    void check() {
        ChatModel model = FailoverChatModel.of(openAi, anthropic)
                .withCheck(response -> UnusableAnswerException.throwIf(!response.aiMessage().text().contains("three"), "expected 3 ideas"));

        assertThat(model.chat(UserMessage.from("Three ideas, please")).aiMessage().text()).contains("three");
        assertThat(asked.get(1)).contains("expected 3 ideas");
    }
}
