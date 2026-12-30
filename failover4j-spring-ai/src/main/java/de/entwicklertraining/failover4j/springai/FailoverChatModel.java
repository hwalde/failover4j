package de.entwicklertraining.failover4j.springai;

import de.entwicklertraining.failover4j.Attempt;
import de.entwicklertraining.failover4j.Failover;
import de.entwicklertraining.failover4j.UnusableAnswerException;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.DefaultToolCallingChatOptions;
import org.springframework.ai.model.tool.StructuredOutputChatOptions;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import reactor.core.publisher.Flux;
import reactor.core.publisher.FluxSink;
import reactor.util.context.ContextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * A Spring AI {@link ChatModel} that asks the next model when one fails. Use it wherever you use a {@code ChatModel}
 * today, for example in a {@code ChatClient}:
 *
 * <pre>{@code
 * ChatClient chat = ChatClient.create(FailoverChatModel.of(openAi, anthropic));
 * }</pre>
 *
 * <p>Every model keeps its own default options. What you set per request (temperature, tools, and so on) is applied on
 * top for whichever model is asked. The model name is the exception: the route decides about it, because
 * {@code gpt-6} means nothing to Anthropic. So do not send requests here that need a certain model, such as a cheap
 * classifier. They would silently get another one, and all you see is a warning in the log. This happens easily if this
 * is your {@code @Primary} bean. Inject the model itself in such places. There is no warning for the name that the options
 * of a provider contain by default, because nobody can tell whether you have asked for it.
 *
 * <p>Streaming switches until the first piece of the answer has arrived. After that nobody can take over.
 */
public final class FailoverChatModel implements ChatModel {

    /** In the metadata of every response: the name of the route that answered. */
    public static final String ROUTE = "failover4j.route";

    private final Failover<ChatModel> models;
    private final Consumer<ChatResponse> check;
    private final Set<String> ignoredModels = ConcurrentHashMap.newKeySet();

    private FailoverChatModel(Failover<ChatModel> models, Consumer<ChatResponse> check) {
        this.models = Objects.requireNonNull(models, "models");
        this.check = check;
    }

    /** Models in order of preference, with default settings. Routes are named after the model. */
    public static FailoverChatModel of(ChatModel first, ChatModel... others) {
        Failover.Builder<ChatModel> builder = Failover.builder();
        List<String> names = new ArrayList<>();
        List<ChatModel> all = new ArrayList<>(List.of(first));
        all.addAll(List.of(others));
        for (ChatModel model : all) {
            String base = nameOf(model);
            String name = base;
            for (int i = 2; names.contains(name); i++) name = base + "#" + i;
            names.add(name);
            builder.route(name, model);
        }
        return of(builder.build());
    }

    /** With settings of your own: {@code of(Failover.<ChatModel>builder().route("gpt", gpt)....build())}. */
    public static FailoverChatModel of(Failover<ChatModel> models) {
        return new FailoverChatModel(models, response -> { });
    }

    /**
     * Looks at every complete response. Throw an {@link UnusableAnswerException} to reject it and ask the next model,
     * which is told the message, so say what you expected and what you got. Empty and refused answers are rejected anyway. Does not apply to streams, because the user has already seen them.
     */
    public FailoverChatModel withCheck(Consumer<ChatResponse> check) {
        return new FailoverChatModel(models, this.check.andThen(check));
    }

    /** For health pages and for blocking or resetting a route. */
    public Failover<ChatModel> failover() {
        return models;
    }

    @Override
    public ChatResponse call(Prompt prompt) {
        warnIfTheModelIsIgnored(prompt);
        AtomicReference<Rejected> rejected = new AtomicReference<>();
        return models.call((model, attempt) -> {
            Prompt request = adapt(withFeedback(prompt, rejected.get()), model);
            attempt.reserveTokens(estimate(request));
            ChatResponse response = model.call(request);
            reportTokens(response, attempt);
            requireContent(response);
            try {
                check.accept(response);
            } catch (UnusableAnswerException e) {
                rejected.set(new Rejected(response.getResult().getOutput(), e.getMessage()));
                throw e;
            }
            return named(response, attempt);
        });
    }

    @Override
    public Flux<ChatResponse> stream(Prompt prompt) {
        warnIfTheModelIsIgnored(prompt);
        return Flux.deferContextual(context -> Flux.create(sink -> {
            CompletableFuture<Boolean> answer = models.callAsync((model, attempt) -> {
                Prompt request = adapt(prompt, model);
                attempt.reserveTokens(estimate(request));
                new Relay(sink, attempt).run(model.stream(request), context);
                return true;
            });
            sink.onDispose(() -> answer.cancel(true));
            answer.whenComplete((done, error) -> {
                if (error == null) sink.complete();
                else sink.error(error instanceof CompletionException && error.getCause() != null ? error.getCause() : error);
            });
        }));
    }

    /** Neutral on purpose: whatever is set in the options of a request then comes from you and not from a default. */
    @Override
    public ChatOptions getOptions() {
        return DefaultToolCallingChatOptions.builder().build();
    }

    @Override
    public String toString() {
        return "FailoverChatModel" + models.toString().substring("Failover".length());
    }

    // ---- request ----

    private void warnIfTheModelIsIgnored(Prompt prompt) {
        String wanted = modelOf(prompt.getOptions());
        if (wanted == null || wanted.equals(modelOf(models.routes().get(0).getOptions()))
                || isPreset(prompt.getOptions()) || !ignoredModels.add(wanted)) return;
        System.getLogger("de.entwicklertraining.failover4j").log(System.Logger.Level.WARNING,
                "The request asks for the model \"{0}\". That is ignored, because the routes "
                    + "decide: {1}. If you need exactly this model, call it directly. (Logged once per model name.)", wanted, models);
    }

    /** {@code OpenAiChatOptions.builder().temperature(0.1).build()} contains a model name that nobody has asked for. */
    private static boolean isPreset(ChatOptions options) {
        try {
            return options.getClass().getMethod("builder").invoke(null) instanceof ChatOptions.Builder<?> untouched
                    && options.getModel().equals(untouched.build().getModel());
        } catch (ReflectiveOperationException | RuntimeException e) {
            return false;
        }
    }

    private static String modelOf(ChatOptions options) {
        return options == null || options.getModel() == null || options.getModel().isBlank() ? null : options.getModel();
    }

    private record Rejected(AssistantMessage answer, String reason) {
    }

    /** The next model gets to see the answer and the objection, so that it does not have to guess. */
    private static Prompt withFeedback(Prompt prompt, Rejected rejected) {
        if (rejected == null) return prompt;
        List<Message> messages = new ArrayList<>(prompt.getInstructions());
        String answer = rejected.answer().getText();   // the text only: no tool calls without results, no foreign metadata
        if (answer != null && !answer.isBlank()) messages.add(new AssistantMessage(answer));
        messages.add(new UserMessage("That answer was rejected: " + rejected.reason() + ". Please answer again."));
        return prompt.mutate().messages(messages).build();
    }

    /** Rough on purpose. The real number corrects it afterwards. */
    private static long estimate(Prompt prompt) {
        ChatOptions options = prompt.getOptions();
        Integer answer = options == null ? null : options.getMaxTokens();
        return prompt.getContents().length() / 3 + (answer == null ? 500 : Math.min(answer, 2_000));
    }

    /** Every provider has its own options class. Hands each of them the options it understands. */
    private static Prompt adapt(Prompt prompt, ChatModel model) {
        ChatOptions wanted = prompt.getOptions();
        ChatOptions defaults = model.getOptions();
        if (wanted == null || defaults == null) return prompt;

        ChatOptions.Builder<?> options = defaults.mutate();
        if (wanted.getClass() == defaults.getClass()) {
            options.combineWith(wanted.mutate());
        } else {
            options.combineWith(portable(wanted));
            if (wanted instanceof StructuredOutputChatOptions structured && structured.getOutputSchema() != null
                    && options instanceof StructuredOutputChatOptions.Builder<?> target) {
                target.outputSchema(structured.getOutputSchema());
            }
        }
        options.model(defaults.getModel());
        return prompt.mutate().chatOptions(options.build()).build();
    }

    private static ChatOptions.Builder<?> portable(ChatOptions wanted) {
        ToolCallingChatOptions.Builder<?> portable = DefaultToolCallingChatOptions.builder();
        portable.temperature(wanted.getTemperature())
                .maxTokens(wanted.getMaxTokens())
                .topP(wanted.getTopP())
                .topK(wanted.getTopK())
                .stopSequences(wanted.getStopSequences())
                .frequencyPenalty(wanted.getFrequencyPenalty())
                .presencePenalty(wanted.getPresencePenalty());
        if (wanted instanceof ToolCallingChatOptions tools) {
            portable.toolCallbacks(tools.getToolCallbacks()).toolContext(tools.getToolContext());
        }
        return portable;
    }

    // ---- response ----

    private static void requireContent(ChatResponse response) {
        Generation generation = response == null ? null : response.getResult();
        if (generation == null) throw new UnusableAnswerException("the response contained no answer");
        if (hasContent(generation)) return;

        String reason = String.valueOf(generation.getMetadata().getFinishReason()).toLowerCase(Locale.ROOT);
        if (generation.getOutput().getMetadata().get("refusal") instanceof String refusal && !refusal.isBlank()) {
            throw UnusableAnswerException.refusal(refusal);
        }
        if (reason.contains("content_filter") || reason.contains("refusal") || reason.contains("safety")) {
            throw UnusableAnswerException.refusal("the model refused to answer (finish reason: " + reason + ")");
        }
        throw new UnusableAnswerException(reason.contains("length") || reason.contains("max_tokens")
                ? "the answer was empty because the model used up all output tokens before writing it. Raise maxTokens"
                : "the answer was empty (finish reason: " + reason + ")");
    }

    private static boolean hasContent(Generation generation) {
        AssistantMessage message = generation.getOutput();
        return message.getText() != null && !message.getText().isBlank()
                || message.hasToolCalls()
                || !message.getMedia().isEmpty();
    }

    private static ChatResponse named(ChatResponse response, Attempt attempt) {
        return ChatResponse.builder().from(response).metadata(ROUTE, attempt.route()).build();
    }

    private static void reportTokens(ChatResponse response, Attempt attempt) {
        Usage usage = response == null ? null : response.getMetadata().getUsage();
        if (usage == null) return;
        if (usage.getCompletionTokens() != null) attempt.outputTokens(usage.getCompletionTokens());
        if (usage.getTotalTokens() != null && usage.getTotalTokens() > 0) attempt.usedTokens(usage.getTotalTokens());
    }

    private static String nameOf(ChatModel model) {
        String name = modelOf(model.getOptions());
        return name == null ? model.getClass().getSimpleName() : name;
    }

    /** Passes a stream on. Holds back everything before the first piece of content, in case the next model has to do it. */
    private static final class Relay {
        private final FluxSink<ChatResponse> sink;
        private final Attempt attempt;
        private final List<ChatResponse> held = new ArrayList<>();
        private boolean begun;

        Relay(FluxSink<ChatResponse> sink, Attempt attempt) {
            this.sink = sink;
            this.attempt = attempt;
        }

        void run(Flux<ChatResponse> stream, ContextView context) {
            stream.doOnNext(this::next).contextWrite(context).blockLast();
            if (begun) return;
            // The last chunk often contains nothing but the token count. The reason stands in the one before.
            ChatResponse last = null;
            for (ChatResponse chunk : held) if (chunk.getResult() != null) last = chunk;
            requireContent(last);
        }

        private void next(ChatResponse original) {
            ChatResponse chunk = named(original, attempt);
            reportTokens(chunk, attempt);
            if (!begun && !isBeginning(chunk)) {
                held.add(chunk);
                return;
            }
            attempt.commit(() -> {
                if (!begun) held.forEach(sink::next);
                begun = true;
                sink.next(chunk);
            });
        }

        private static boolean isBeginning(ChatResponse chunk) {
            return chunk.getResults().stream().anyMatch(generation -> {
                String text = generation.getOutput().getText();
                return text != null && !text.isEmpty() || hasContent(generation)
                        || generation.getOutput().getMetadata().get("reasoningContent") instanceof String thought
                        && !thought.isEmpty();
            });
        }
    }
}
