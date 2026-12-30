package de.entwicklertraining.failover4j.langchain4j;

import de.entwicklertraining.failover4j.Attempt;
import de.entwicklertraining.failover4j.Failover;
import dev.langchain4j.model.chat.Capability;
import dev.langchain4j.model.chat.ChatRequestOptions;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.CompleteToolCall;
import dev.langchain4j.model.chat.response.PartialResponse;
import dev.langchain4j.model.chat.response.PartialResponseContext;
import dev.langchain4j.model.chat.response.PartialThinking;
import dev.langchain4j.model.chat.response.PartialThinkingContext;
import dev.langchain4j.model.chat.response.PartialToolCall;
import dev.langchain4j.model.chat.response.PartialToolCallContext;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.model.chat.response.StreamingHandle;

import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * A LangChain4j {@link StreamingChatModel} that asks the next model when one fails before the first token. After that
 * nobody can take over, because your user has already read half a sentence.
 *
 * <pre>{@code
 * StreamingChatModel model = FailoverStreamingChatModel.of(openAi, anthropic);
 * }</pre>
 *
 * <p>A model name in the request is ignored, the route decides about it, and a warning in the log says so.
 *
 * <p>There is no check for answers here: when a stream has ended, your user has already read it.
 *
 * <p>LangChain4j's experimental variant that returns a {@code Publisher} is not supported.
 */
public final class FailoverStreamingChatModel implements StreamingChatModel {

    private final Failover<StreamingChatModel> models;
    private final Set<String> ignoredModels = ConcurrentHashMap.newKeySet();

    private FailoverStreamingChatModel(Failover<StreamingChatModel> models) {
        this.models = Objects.requireNonNull(models, "models");
    }

    /** Models in order of preference, with default settings. Routes are named after the model. */
    public static FailoverStreamingChatModel of(StreamingChatModel first, StreamingChatModel... others) {
        return of(Routes.named(StreamingChatModel::defaultRequestParameters, first, others));
    }

    /** With settings of your own: {@code of(Failover.<StreamingChatModel>builder().route("gpt", gpt)....build())}. */
    public static FailoverStreamingChatModel of(Failover<StreamingChatModel> models) {
        return new FailoverStreamingChatModel(models);
    }

    /** For health pages and for blocking or resetting a route. */
    public Failover<StreamingChatModel> failover() {
        return models;
    }

    @Override
    public void chat(ChatRequest request, ChatRequestOptions options, StreamingChatResponseHandler handler) {
        Objects.requireNonNull(handler, "handler");
        Routes.warnIfTheModelIsIgnored(request, models.routes().get(0).defaultRequestParameters(), models, ignoredModels);
        AtomicBoolean cancelled = new AtomicBoolean();
        models.callAsync((model, attempt) -> {
            Relay relay = new Relay(handler, attempt, cancelled);
            ChatRequest adapted = Routes.withModelOf(model.defaultRequestParameters(), request);
            attempt.reserveTokens(Routes.estimate(adapted));
            model.chat(adapted, options, relay);
            return relay.await();
        }).whenComplete((response, error) -> {
            if (cancelled.get()) return;   // by the handler itself. LangChain4j does not call it any more then
            if (error != null) {
                handler.onError(error instanceof CompletionException && error.getCause() != null ? error.getCause() : error);
                return;
            }
            try {
                handler.onCompleteResponse(response);
            } catch (Exception e) {        // the same as without failover
                handler.onError(e);
            }
        });
    }

    @Override
    public void doChat(ChatRequest request, StreamingChatResponseHandler handler) {
        chat(request, ChatRequestOptions.EMPTY, handler);
    }

    /** Only what every model can do. Otherwise a feature would vanish exactly when the first model fails. */
    @Override
    public Set<Capability> supportedCapabilities() {
        return Routes.common(models, StreamingChatModel::supportedCapabilities);
    }

    @Override
    public String toString() {
        return "FailoverStreamingChatModel" + models.toString().substring("Failover".length());
    }

    /** Passes everything on to the user's handler, except for errors that another model may still make good. */
    private static final class Relay implements StreamingChatResponseHandler {

        private final StreamingChatResponseHandler target;
        private final Attempt attempt;
        private final AtomicBoolean cancelled;
        private final CompletableFuture<ChatResponse> end = new CompletableFuture<>();
        private volatile StreamingHandle handle;
        private volatile boolean begun;

        Relay(StreamingChatResponseHandler target, Attempt attempt, AtomicBoolean cancelled) {
            this.target = target;
            this.attempt = attempt;
            this.cancelled = cancelled;
        }

        ChatResponse await() throws Exception {
            try {
                return end.get();
            } catch (InterruptedException e) {
                stopPaying();
                throw e;
            } catch (ExecutionException e) {
                if (e.getCause() instanceof Error error) throw error;
                throw (Exception) e.getCause();
            }
        }

        /** Passes a piece on. If the user's handler fails, that is not the provider's fault. */
        private void pass(StreamingHandle handle, Attempt.Output output) {
            if (handle != null) this.handle = handle;
            try {
                attempt.commit(() -> {
                    begun = true;   // not before the commit, it fails if this attempt has been given up
                    output.write();
                });
            } catch (CancellationException e) {   // too late, another model is answering
                stopPaying();
                throw e;
            }
        }

        private void stopPaying() {
            if (handle != null) handle.cancel();
        }

        /** LangChain4j falls silent when the handler cancels, so somebody has to end the call. */
        private StreamingHandle watched(StreamingHandle original) {
            return new StreamingHandle() {
                @Override
                public void cancel() {
                    cancelled.set(true);
                    original.cancel();
                    end.completeExceptionally(new CancellationException("The handler cancelled the stream"));
                }

                @Override
                public boolean isCancelled() {
                    return original.isCancelled();
                }
            };
        }

        @Override
        public void onPartialResponse(String text) {
            if (!begun && text.isEmpty()) return;
            pass(null, () -> target.onPartialResponse(text));
        }

        @Override
        public void onPartialResponse(PartialResponse partial, PartialResponseContext context) {
            if (!begun && partial.text().isEmpty()) return;
            pass(context.streamingHandle(), () -> target.onPartialResponse(partial,
                    new PartialResponseContext(watched(context.streamingHandle()))));
        }

        @Override
        public void onPartialThinking(PartialThinking thinking) {
            pass(null, () -> target.onPartialThinking(thinking));
        }

        @Override
        public void onPartialThinking(PartialThinking thinking, PartialThinkingContext context) {
            pass(context.streamingHandle(), () -> target.onPartialThinking(thinking,
                    new PartialThinkingContext(watched(context.streamingHandle()))));
        }

        @Override
        public void onPartialToolCall(PartialToolCall call) {
            pass(null, () -> target.onPartialToolCall(call));
        }

        @Override
        public void onPartialToolCall(PartialToolCall call, PartialToolCallContext context) {
            pass(context.streamingHandle(), () -> target.onPartialToolCall(call,
                    new PartialToolCallContext(watched(context.streamingHandle()))));
        }

        @Override
        public void onCompleteToolCall(CompleteToolCall call) {
            pass(null, () -> target.onCompleteToolCall(call));
        }

        @Override
        public void onUnmappedRawEvent(Object event) {
            if (begun) target.onUnmappedRawEvent(event);
        }

        @Override
        public void onCompleteResponse(ChatResponse response) {
            try {
                if (!begun) Routes.requireContent(response);
                Routes.reportTokens(response, attempt);
                end.complete(response);
            } catch (RuntimeException e) {
                end.completeExceptionally(e);
            }
        }

        @Override
        public void onError(Throwable error) {
            end.completeExceptionally(error);
        }
    }
}
