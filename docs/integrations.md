# Integrations

## One place that repeats

Most SDKs repeat failed calls on their own, and repetitions multiply: 4 attempts in Spring AI times 3 in Failover4J make
12 calls, and with a provider that hangs the switch comes minutes late. **Switch the retries of your client off.**

| Client | By default | Switch it off |
|---|---|---|
| Spring AI 2.1, OpenAI | 3 retries | `spring.ai.openai.chat.max-retries: 0` or `OpenAiChatOptions.builder().maxRetries(0)` |
| Spring AI 2.1, Anthropic | 2 retries | `spring.ai.anthropic.max-retries: 0` or `AnthropicChatOptions.builder().maxRetries(0)` |
| LangChain4j 1.26 | 2 retries | `.maxRetries(0)` on the model |
| openai-java, anthropic-java | 2 retries | `.maxRetries(0)` on the client |
| google-genai | 5 attempts | `HttpRetryOptions.builder().attempts(1)` |
| AWS SDK (Bedrock) | 3 attempts | `overrideConfiguration(c -> c.retryStrategy(r -> r.maxAttempts(1)))` |
| OpenRouter4J | none with `execute()` | do not use `executeWithRetry()` |

Measured in December 2026 with the versions this project tests against.

## Spring AI

```xml
<artifactId>failover4j-spring-ai</artifactId>
```

```java
@Bean
@Primary
ChatModel chatModel(OpenAiChatModel openAi, AnthropicChatModel anthropic) {
    return FailoverChatModel.of(openAi, anthropic);
}
```

You need the starters of both providers. Every `ChatClient.Builder` in your application uses the failover from now on. For settings of your own, pass a `Failover`:

```java
FailoverChatModel.of(Failover.<ChatModel>builder()
        .route("gpt", openAi)
        .route("claude", anthropic)
        .attemptTimeout(Duration.ofSeconds(30))
        .build())
    .withCheck(response -> UnusableAnswerException.throwIf(isNonsense(response), "nonsense"));
```

- **Options.** Every model keeps its defaults. What you set per request is applied on top: portable options such as
  `maxTokens` and tools for every model, options of a specific provider for models of that provider.
  **The model name of a request is ignored**, the route decides about it. You get a warning in the log, once per name and
  `FailoverChatModel`. Not for the name that `OpenAiChatOptions` contains by default (`gpt-5.4-mini` in Spring AI 2.1), because
  nobody can tell whether you have asked for it. Mind
  this if the failover is your `@Primary` model: a classifier that asks for a cheap model of its own would silently get the
  first route. Inject the model itself there, `OpenAiChatModel` for example, or give the task its own order with
  `FailoverChatModel.of(failover.withRoutes("cheap", "gpt"))`.
- **Who answered?** `response.getMetadata().get(FailoverChatModel.ROUTE)`
- **`withCheck`** rejects an answer. The next model gets to see the answer and your objection. Not for streams, your user
  has read them by then.
- **Streaming** switches until the first content or tool call arrives. An error after that reaches your subscriber.
- **Without Spring Boot** Maven may pick a `jackson-annotations` that is too old for Spring AI
  (`NoClassDefFoundError: …JsonSerializeAs`). Import the BOM of Jackson or Spring Boot.
- **Traces** continue, because Micrometer's context is carried over.
- **Structured output.** With `.entity(Ideas.class)` the JSON is parsed *behind* the model, so a `ChatModel` cannot notice
  that it is broken. Use the clients themselves as routes then, and broken JSON counts as an unusable answer:

```java
Failover<ChatClient> clients = Failover.of(ChatClient.create(openAi), ChatClient.create(anthropic));
Ideas ideas = clients.call(chat -> chat.prompt("Three ideas, please").call().entity(Ideas.class));
```

There are two things with similar names: `FailoverChatModel` *is* a `ChatModel` and goes wherever one goes. `Failover<T>` is
the core, works with any `T`, and has the method `call`.

## LangChain4j

```xml
<artifactId>failover4j-langchain4j</artifactId>
```

```java
ChatModel model = FailoverChatModel.of(openAi, anthropic);
StreamingChatModel streaming = FailoverStreamingChatModel.of(openAiStreaming, anthropicStreaming);
```

- Defaults and listeners of the model that is asked apply. A model name in the request is ignored, with a warning in the log.
- `supportedCapabilities()` returns what *all* models can do. Otherwise JSON schema would vanish exactly when the first
  model fails.
- The experimental variant of `StreamingChatModel` that returns a `Publisher` is not supported.
- `chatAsync` works for every model, even if it has no asynchronous API itself.
- `withCheck(...)` rejects an answer, and the next model gets to see it with your objection, as with Spring AI. Not for streams.
- When a streaming model is given up before its first token, LangChain4j offers no way to close the connection. It ends with the
  first token that arrives too late, or with the timeout of your client.
- LangChain4j drops the response headers, so a `Retry-After` header is lost. A time in the text of the error is found.

**Structured output.** `AiServices` parse the JSON *behind* the model, so a `ChatModel` cannot notice that something is missing.
Use one assistant per model as a route instead:

```java
interface Assistant {
    @UserMessage("Three ideas for {{topic}}. {{hint}}")
    Ideas ideas(@V("topic") String topic, @V("hint") String hint);
}

Failover<Assistant> assistants = Failover.<Assistant>builder()
        .route("gpt", AiServices.create(Assistant.class, openAi))
        .route("claude", AiServices.create(Assistant.class, anthropic))
        .build();

Ideas ideas = assistants.call((assistant, attempt) -> {
    Ideas answer = assistant.ideas("a flower shop", attempt.feedback().map(why -> "Not like this: " + why).orElse(""));
    UnusableAnswerException.throwIf(answer.ideas().size() != 3, "expected 3 ideas, got " + answer.ideas().size());
    return answer;
});
```

If your assistant has tools with side effects, a second attempt runs them again.

## OpenRouter4J

```java
Failover<String> models = Failover.of("deepseek/deepseek-v4-flash-0731", "openai/gpt-6-luna");
String answer = models.call(model -> client.chat().completion()
        .model(model).addMessage("user", question).execute().assistantMessage());
```

To stop a call from outside, with a `CancellationToken` for example, see [the recipe](recipes.md#cancelled-from-outside).

**When you stream**, `execute()` throws if OpenRouter answers with an error status. Once the stream is open it no longer
does, not even before the first token. So ask for errors at the end of the lambda (tested with OpenRouter4J 2.1.0):

- **The connection breaks off.** Only `onError` of your handler hears of it. Keep the error and rethrow it.
- **OpenRouter sends an error inside the stream**, for example because the provider went away. With tools,
  `execute().throwOnError()` throws it. In a chat without tools it can get lost: the answer just ends early
  or is empty. Reject at least the empty one with `UnusableAnswerException.throwIf(...)`. With `messages()` and
  `responses()` it arrives in `onData` as JSON with an `error`.

## Official SDKs

```java
Failover<Supplier<String>> llm = Failover.<Supplier<String>>builder()
        .route("gpt", () -> askOpenAi(prompt))
        .route("claude", () -> askAnthropic(prompt))
        .build();
```

That is fine for a single prompt. To use the same instance everywhere, which you should, make the route an interface of
your own:

```java
interface Llm { String ask(String prompt); }

Failover<Llm> llm = Failover.<Llm>builder()
        .route("gpt", prompt -> openAi.chat().completions().create(/* ... */).choices().get(0).message().content().orElse(""))
        .route("claude", prompt -> /* anthropic.messages().create(...) */)
        .build();

String answer = llm.call(model -> model.ask("Why is the sky blue?"));
```

An empty answer counts as unusable, so `orElse("")` is all you need for a missing one.

## Plain `java.net.http.HttpClient`

`HttpClient` does not throw on a `429`. `HttpFailureException.check(response)` does, with status, body and headers. It
also catches the errors that OpenRouter reports with status 200. A complete example:
[`PlainJavaExample`](../failover4j-examples/src/main/java/de/entwicklertraining/failover4j/examples/PlainJavaExample.java).

## Kotlin, Quarkus, Micronaut, Jakarta EE

The core is a plain Java library without dependencies. Create a singleton and use it.

## GraalVM native image

The core reads exceptions by reflection. In a native image the methods have to be registered. If you do not do that,
Failover4J still finds the status in most messages. For the rest, `classify(...)` is explicit and works without reflection.
