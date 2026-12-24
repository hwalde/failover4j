# Setting up Failover4J: a guide for coding agents

You are a coding agent, and somebody asked you to add failover to the LLM calls of a Java project. This guide tells you
what to look at, what to ask, and how to check your work. Read it completely before you change anything.

## 1. Look

1. **Java version.** Failover4J needs 21.
2. **Who talks to LLMs?** Search for `ChatModel`, `ChatClient`, `AiServices`, `OpenRouterClient`, `OpenAIClient`,
   `AnthropicClient`, `api.openai.com`, `openrouter.ai`, `/chat/completions`, `/v1/messages`.
3. **Which retries exist already?** `spring.ai.retry`, `maxRetries`, `executeWithRetry`, `@Retryable`, Resilience4j,
   loops written by hand. There must be exactly one place that repeats. See the table in
   [docs/integrations.md](docs/integrations.md#one-place-that-repeats).
4. **What happens in the `catch`?** Search for `return false`, `return null`, `Optional.empty()` and empty lists in catch
   blocks around LLM calls. There "nobody answered" turns into "no". Show these places to the user, they are bugs.
5. **Which calls have side effects?** Agent loops with tools must not be repeated as a whole. The failover belongs around
   the model.

## 2. Ask

Only what you cannot find out. Usually:

- Which models, in which order? Is there one that does not depend on the same account or gateway as the first?
- Is a human waiting for the answer? How long would they?
- Who gets the alert when a key is invalid or the credit is gone, and how?

## 3. Build

1. Add the dependency: `failover4j-spring-ai` for Spring AI, `failover4j-langchain4j` for LangChain4j, `failover4j` for
   everything else. If Maven cannot find version 0.1.0, it has not been released yet: clone the repository and run
   `mvn install -DskipTests`.
2. Create **one** instance for the application, as a bean or a singleton. Name the routes.
3. Set `account(...)` for routes that share a key.
4. Set `attemptTimeout` and `totalTimeout` according to the answers from step 2.
5. Connect `onAlert` with something a human reads.
6. Switch off the retries of the client.
7. Reject answers that cannot be used: `withCheck` on the adapters, `UnusableAnswerException` in a lambda. Repair first, be lenient, reject last.
8. Let `AllRoutesFailedException` reach a place that can say so honestly or try again later.

## 4. Check

- `failover.block("<first route>", Duration.ofMinutes(5))`, then use the application: the second route answers.
- A wrong key for the first route: the second one answers, exactly one alert arrives.
- A `400` of your own: the original exception arrives, `status()` shows every route as available.
- Count the requests for a `503` at the first route: three, not nine.

## Traps

- Do not create the `Failover` per request. It would forget everything it has learned.
- Do not use it for embeddings of *different* models. The vectors cannot be compared.
- Do not catch the `CancellationException` that `attempt.commit` throws.
- A lambda that returns `null` or blank text counts as unusable. If "nothing" is a valid result, return an `Optional`.
