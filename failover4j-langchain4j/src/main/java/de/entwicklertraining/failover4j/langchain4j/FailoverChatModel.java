package de.entwicklertraining.failover4j.langchain4j;

import de.entwicklertraining.failover4j.Attempt;
import de.entwicklertraining.failover4j.Failover;
import de.entwicklertraining.failover4j.UnusableAnswerException;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.Capability;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.ChatRequestOptions;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * A LangChain4j {@link ChatModel} that asks the next model when one fails. Use it wherever you use a {@code ChatModel}
 * today, for example in {@code AiServices}:
 *
 * <pre>{@code
 * Assistant assistant = AiServices.create(Assistant.class, FailoverChatModel.of(openAi, anthropic));
 * }</pre>
 *
 * <p>Default parameters and listeners of the model that is asked apply. A model name in the request is ignored, the
 * route decides about it, and a warning in the log says so. If a request needs a certain model, call that model directly.
 */
public final class FailoverChatModel implements ChatModel {

    private final Failover<ChatModel> models;
    private final Consumer<ChatResponse> check;
    private final Set<String> ignoredModels = ConcurrentHashMap.newKeySet();

    private FailoverChatModel(Failover<ChatModel> models, Consumer<ChatResponse> check) {
        this.models = Objects.requireNonNull(models, "models");
        this.check = check;
    }

    /** Models in order of preference, with default settings. Routes are named after the model. */
    public static FailoverChatModel of(ChatModel first, ChatModel... others) {
        return of(Routes.named(ChatModel::defaultRequestParameters, first, others));
    }

    /** With settings of your own: {@code of(Failover.<ChatModel>builder().route("gpt", gpt)....build())}. */
    public static FailoverChatModel of(Failover<ChatModel> models) {
        return new FailoverChatModel(models, response -> { });
    }

    /**
     * Looks at every response. Throw an {@link UnusableAnswerException} to reject it and ask the next model, which is
     * told the message, so say what you expected and what you got. Empty and refused answers are rejected anyway.
     */
    public FailoverChatModel withCheck(Consumer<ChatResponse> check) {
        return new FailoverChatModel(models, this.check.andThen(check));
    }

    /** For health pages and for blocking or resetting a route. */
    public Failover<ChatModel> failover() {
        return models;
    }

    @Override
    public ChatResponse chat(ChatRequest request, ChatRequestOptions options) {
        warnIfTheModelIsIgnored(request);
        AtomicReference<Rejected> rejected = new AtomicReference<>();
        return models.call((model, attempt) -> ask(model, request, options, attempt, rejected));
    }

    @Override
    public ChatResponse doChat(ChatRequest request) {
        return chat(request, ChatRequestOptions.EMPTY);
    }

    /** Works for every model, even if it has no asynchronous API itself. */
    @Override
    public CompletableFuture<ChatResponse> chatAsync(ChatRequest request, ChatRequestOptions options) {
        warnIfTheModelIsIgnored(request);
        AtomicReference<Rejected> rejected = new AtomicReference<>();
        return models.callAsync((model, attempt) -> ask(model, request, options, attempt, rejected));
    }

    @Override
    public CompletableFuture<ChatResponse> doChatAsync(ChatRequest request) {
        return chatAsync(request, ChatRequestOptions.EMPTY);
    }

    private void warnIfTheModelIsIgnored(ChatRequest request) {
        Routes.warnIfTheModelIsIgnored(request, models.routes().get(0).defaultRequestParameters(), models, ignoredModels);
    }

    private ChatResponse ask(ChatModel model, ChatRequest request, ChatRequestOptions options,
                             Attempt attempt, AtomicReference<Rejected> rejected) {
        ChatRequest adapted = Routes.withModelOf(model.defaultRequestParameters(), withFeedback(request, rejected.get()));
        attempt.reserveTokens(Routes.estimate(adapted));
        ChatResponse response = model.chat(adapted, options);
        Routes.reportTokens(response, attempt);
        Routes.requireContent(response);
        try {
            check.accept(response);
        } catch (UnusableAnswerException e) {
            rejected.set(new Rejected(response.aiMessage().text(), e.getMessage()));
            throw e;
        }
        return response;
    }

    private record Rejected(String answer, String reason) {
    }

    /** The next model gets to see the answer and the objection, so that it does not have to guess. */
    private static ChatRequest withFeedback(ChatRequest request, Rejected rejected) {
        if (rejected == null) return request;
        List<ChatMessage> messages = new ArrayList<>(request.messages());
        if (rejected.answer() != null && !rejected.answer().isBlank()) messages.add(AiMessage.from(rejected.answer()));
        messages.add(UserMessage.from("That answer was rejected: " + rejected.reason() + ". Please answer again."));
        return ChatRequest.builder().messages(messages).parameters(request.parameters()).build();
    }

    /** Only what every model can do. Otherwise a feature would vanish exactly when the first model fails. */
    @Override
    public Set<Capability> supportedCapabilities() {
        return Routes.common(models, ChatModel::supportedCapabilities);
    }

    @Override
    public String toString() {
        return "FailoverChatModel" + models.toString().substring("Failover".length());
    }
}
