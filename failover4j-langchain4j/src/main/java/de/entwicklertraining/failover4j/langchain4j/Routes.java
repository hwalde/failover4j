package de.entwicklertraining.failover4j.langchain4j;

import de.entwicklertraining.failover4j.Attempt;
import de.entwicklertraining.failover4j.Failover;
import de.entwicklertraining.failover4j.UnusableAnswerException;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.Capability;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ChatRequestParameters;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.FinishReason;
import dev.langchain4j.model.output.TokenUsage;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

/** What both models have in common. */
final class Routes {

    private Routes() {
    }

    @SafeVarargs
    static <M> Failover<M> named(Function<M, ChatRequestParameters> parameters, M first, M... others) {
        Failover.Builder<M> builder = Failover.builder();
        List<M> all = new ArrayList<>(List.of(first));
        all.addAll(List.of(others));
        Set<String> taken = new HashSet<>();
        for (M model : all) {
            ChatRequestParameters defaults = parameters.apply(model);
            String modelName = defaults == null ? null : defaults.modelName();
            String base = modelName == null || modelName.isBlank() ? model.getClass().getSimpleName() : modelName;
            String name = base;
            for (int i = 2; !taken.add(name); i++) name = base + "#" + i;
            builder.route(name, model);
        }
        return builder.build();
    }

    /** "gpt-6" means nothing to Anthropic, so the route's own model name wins over the one in the request. */
    static ChatRequest withModelOf(ChatRequestParameters defaults, ChatRequest request) {
        if (request.modelName() == null || defaults == null || defaults.modelName() == null
                || defaults.modelName().equals(request.modelName())) return request;
        ChatRequestParameters modelOnly = ChatRequestParameters.builder().modelName(defaults.modelName()).build();
        return ChatRequest.builder()
                .messages(request.messages())
                .parameters(request.parameters().overrideWith(modelOnly))
                .build();
    }

    /** @param ignored the names that have been warned about already */
    static void warnIfTheModelIsIgnored(ChatRequest request, ChatRequestParameters first, Failover<?> models, Set<String> ignored) {
        String wanted = request.modelName();
        if (wanted == null || wanted.isBlank() || first != null && wanted.equals(first.modelName()) || !ignored.add(wanted)) return;
        System.getLogger("de.entwicklertraining.failover4j").log(System.Logger.Level.WARNING,
                "The request asks for the model \"{0}\". That is ignored, because the routes "
                    + "decide: {1}. If you need exactly this model, call it directly. (Logged once per model name.)", wanted, models);
    }

    static void requireContent(ChatResponse response) {
        AiMessage message = response == null ? null : response.aiMessage();
        if (message == null) throw new UnusableAnswerException("the response contained no answer");
        if (message.text() != null && !message.text().isBlank() || message.hasToolExecutionRequests()
                || !message.images().isEmpty()) return;
        FinishReason reason = response.finishReason();
        if (reason == FinishReason.CONTENT_FILTER) {
            throw UnusableAnswerException.refusal("the model refused to answer (finish reason: content_filter)");
        }
        throw new UnusableAnswerException(reason == FinishReason.LENGTH
                ? "the answer was empty because the model used up all output tokens before writing it. "
                + "Raise maxOutputTokens"
                : "the answer was empty (finish reason: " + reason + ")");
    }

    static void reportTokens(ChatResponse response, Attempt attempt) {
        TokenUsage usage = response == null ? null : response.tokenUsage();
        if (usage == null) return;
        if (usage.outputTokenCount() != null) attempt.outputTokens(usage.outputTokenCount());
        if (usage.totalTokenCount() != null && usage.totalTokenCount() > 0) attempt.usedTokens(usage.totalTokenCount());
    }

    /** Rough on purpose. The real number corrects it afterwards. */
    static long estimate(ChatRequest request) {
        long letters = request.messages().stream().mapToLong(message -> message.toString().length()).sum();
        Integer answer = request.maxOutputTokens();
        return letters / 3 + (answer == null ? 500 : Math.min(answer, 2_000));
    }

    static <M> Set<Capability> common(Failover<M> models, Function<M, Set<Capability>> capabilities) {
        Set<Capability> common = null;
        for (M model : models.routes()) {
            if (common == null) common = new HashSet<>(capabilities.apply(model));
            else common.retainAll(capabilities.apply(model));
        }
        return common == null ? Set.of() : common;
    }
}
