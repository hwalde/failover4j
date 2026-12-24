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
import java.util.concurrent.ExecutionException;

/**
 * A LangChain4j {@link StreamingChatModel} that asks the next model when one fails before the first token. After that
 * nobody can take over, because your user has already read half a sentence.
 *
 * <pre>{@code
 * StreamingChatModel model = FailoverStreamingChatModel.of(openAi, anthropic);
 * }</pre>
 */
public final class FailoverStreamingChatModel implements StreamingChatModel {

    private final Failover<StreamingChatModel> models;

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
        models.callAsync((model, attempt) -> {
            Relay relay = new Relay(handler, attempt);
            model.chat(Routes.withModelOf(model.defaultRequestParameters(), request), options, relay);
            return relay.await();
        }).whenComplete((response, error) -> {
            if (error == null) handler.onCompleteResponse(response);
            else handler.onError(error instanceof CompletionException && error.getCause() != null ? error.getCause() : error);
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
        private final CompletableFuture<ChatResponse> end = new CompletableFuture<>();
        private volatile StreamingHandle handle;
        private volatile boolean begun;

        Relay(StreamingChatResponseHandler target, Attempt attempt) {
            this.target = target;
            this.attempt = attempt;
        }

        ChatResponse await() throws Exception {
            try {
                return end.get();
            } catch (InterruptedException e) {
                if (handle != null) handle.cancel();
                throw e;
            } catch (ExecutionException e) {
                if (e.getCause() instanceof Error error) throw error;
                throw (Exception) e.getCause();
            }
        }

        private void begin(StreamingHandle handle) {
            this.handle = handle;
            try {
                attempt.commit();
                begun = true;
            } catch (CancellationException e) {   // too late, another model is answering. Stop paying for this one.
                if (handle != null) handle.cancel();
                throw e;
            }
        }

        @Override
        public void onPartialResponse(String text) {
            if (!begun && text.isEmpty()) return;
            begin(handle);
            target.onPartialResponse(text);
        }

        @Override
        public void onPartialResponse(PartialResponse partial, PartialResponseContext context) {
            if (!begun && partial.text().isEmpty()) return;
            begin(context.streamingHandle());
            target.onPartialResponse(partial, context);
        }

        @Override
        public void onPartialThinking(PartialThinking thinking) {
            begin(handle);
            target.onPartialThinking(thinking);
        }

        @Override
        public void onPartialThinking(PartialThinking thinking, PartialThinkingContext context) {
            begin(context.streamingHandle());
            target.onPartialThinking(thinking, context);
        }

        @Override
        public void onPartialToolCall(PartialToolCall call) {
            begin(handle);
            target.onPartialToolCall(call);
        }

        @Override
        public void onPartialToolCall(PartialToolCall call, PartialToolCallContext context) {
            begin(context.streamingHandle());
            target.onPartialToolCall(call, context);
        }

        @Override
        public void onCompleteToolCall(CompleteToolCall call) {
            begin(handle);
            target.onCompleteToolCall(call);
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
