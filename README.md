<h1 align="center">Failover4J</h1>

<p align="center"><b>English</b> · <a href="README.zh-CN.md">中文</a> · <a href="README.de.md">Deutsch</a></p>

<h3 align="center">Failover is a <code>for</code> loop.<br>Knowing <i>why</i> the call failed is the hard part.</h3>

<p align="center">Failover4J does the hard part for your LLM calls. You keep the client you already have.<br>
Java 21 · a core without dependencies · MIT</p>

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/images/failover-en-dark.svg">
  <img alt="Four failed LLM calls and how Failover4J reacts: 503, ask again, then switch. 429 without credit, switch and send a mail. 200 with a useless answer, tell the next model what was wrong. 400, stop." src="docs/images/failover-en-light.svg">
</picture>

```java
Failover<String> models = Failover.of("deepseek/deepseek-v4-flash-0731", "openai/gpt-6-luna");

String answer = models.call(model -> ask(model, "Which flights leave for Munich today?"));
```

A *route* is a model or a provider, in whatever form your code needs it. Here it is just a name. `ask` is your code. It can use Spring AI, LangChain4j, OpenRouter4J, an official SDK or a plain `HttpClient`.
Called like this, Failover4J never sees your request. It only looks at what comes back.

**[Watch it fail in seven ways, without a key →](#seven-ways-to-fail-without-a-key)**

## You have probably written this loop yourself

```java
for (var model : models) {
    try { return ask(model, prompt); } catch (Exception e) { log.warn("next one", e); }
}
```

It works on the day a provider goes down. Then come the other days:

- **`429`, and you wait.** Except that this 429 meant "no credits remaining". You could wait until Christmas.
- **`400`, and you switch.** Your parameter had a typo, so now three providers have rejected it, and in the log it looks
  as if all of them were down.
- **`200`, and you are happy.** The JSON stops in the middle.
- **Nothing at all, for ten minutes.** That is the default timeout of the OpenAI and Anthropic SDKs.
- **It switched, and nobody noticed.** The key expired three weeks ago. You find out from the invoice of the expensive
  fallback.

All of these end up in the same `catch` block, and every one of them needs a different reaction. That is the whole idea
behind this library: **ask why first, then react.**

## What happens when

| What went wrong | How it looks | What Failover4J does | Route left out? |
|---|---|---|---|
| Rate limit | `429` | waits as long as `Retry-After` says, or switches if that takes longer than 5 s | briefly |
| Provider down | `500`, `503`, `529`, connection lost | asks twice more, waiting a little longer each time, then switches | 1 min, doubling up to 15 |
| Provider hangs | nothing | interrupts the call, switches | 1 min, doubling up to 15 |
| Provider too slow | `200`, eventually | measures tokens per second *(opt-in)* | 1 min, doubling up to 15 |
| Your account there | `401`, `402`, `403`, and `429` without credit | switches at once, **alerts you once** | until fixed, checks every 15 min |
| Model retired | `404`, "not a valid model ID" | switches at once, **alerts you once** | until fixed, checks every 15 min |
| Conversation too long | `400`, `413` | tries the next model, its window may be larger | no |
| Model cannot do it | no tools, no images | tries the next model | no |
| Model refuses | content filter | tries the next model | no |
| Answer useless | `200`, empty, broken JSON, your own check | tells the next model what was wrong | no |
| **Your request is wrong** | `400` | **stops** and throws your original exception | no |

The alert is an `ERROR` in your log. `onAlert` turns it into a mail or whatever you read.

The last row matters more than it looks. If you block a provider because of your own typo, it is gone for all your other
users, too.

The status code alone cannot tell these apart, so Failover4J reads the text as well. Anthropic reports an empty wallet
as `400`. Gemini reports a wrong key as `400`, and its ordinary per-minute limit as "You exceeded your current quota,
please check your plan and billing details", which sounds like an empty wallet and is none.
[All reasons and how they are recognised →](docs/failures.md)

## Seven ways to fail, without a key

You need JDK 21 and Maven. The demo only plays the providers: no network, no key, no costs. The first build downloads the
dependencies.

```bash
git clone https://github.com/hwalde/failover4j.git && cd failover4j
mvn -q -pl failover4j-examples -am install -DskipTests
mvn -q -pl failover4j-examples exec:java
```

```text
3. Also a 429, but the money is gone: waiting is pointless, a human has to know
  ✗  deepseek  ACCOUNT: HTTP 429 You have no credits remaining.
  ⏸  deepseek  left out for 900 s
  ✉  mail to you: LLM route "deepseek" needs you. ACCOUNT: HTTP 429 You have no credits remaining. …
  ✓  claude    answered
```

## What do you do if …?

Fourteen situations, each in one file that you can read, run without a key, and copy. For example:

- [… the provider is down?](failover4j-examples/src/main/java/de/entwicklertraining/failover4j/examples/situations/WhenTheProviderIsDown.java) Try again, switch, and come back when it is over.
- [… your API key has expired?](failover4j-examples/src/main/java/de/entwicklertraining/failover4j/examples/situations/WhenYourApiKeyExpired.java) Your users notice nothing. So who tells you?
- [… you do not like the answer?](failover4j-examples/src/main/java/de/entwicklertraining/failover4j/examples/situations/WhenYouDoNotLikeTheAnswer.java) Reject it, and tell the next model why.
- [… your credit is used up?](failover4j-examples/src/main/java/de/entwicklertraining/failover4j/examples/situations/WhenTheCreditIsGone.java) It looks like "too many requests", and waiting does not help.
- [… the stream breaks in the middle of a sentence?](failover4j-examples/src/main/java/de/entwicklertraining/failover4j/examples/situations/WhenTheStreamBreaks.java) Your user has already read half of it.
- [… nobody answers?](failover4j-examples/src/main/java/de/entwicklertraining/failover4j/examples/situations/WhenNobodyAnswers.java) Whatever you do, do not `return false`.

```bash
mvn -q -pl failover4j-examples exec:java -Dexample=situations.WhenYourApiKeyExpired
```

[All examples, also for Spring Boot, tools, pictures and jobs at night →](failover4j-examples/README.md)

## Use it with what you have

> Failover4J is not on Maven Central yet. Until the first release, `mvn install -DskipTests` in a checkout puts version `0.1.0` into
> your local repository.

```xml
<dependency>
    <groupId>de.entwicklertraining</groupId>
    <artifactId>failover4j</artifactId>          <!-- or failover4j-spring-ai, failover4j-langchain4j -->
    <version>0.1.0</version>
</dependency>
```

**Spring AI.** The failover *is* a `ChatModel`. Your `ChatClient`, tools, advisors and streaming stay as they are.

```java
ChatClient chat = ChatClient.create(FailoverChatModel.of(openAi, anthropic));
```

In Spring Boot, with the starters of both providers:

```java
@Bean
@Primary
ChatModel chatModel(OpenAiChatModel openAi, AnthropicChatModel anthropic) {
    return FailoverChatModel.of(Failover.<ChatModel>builder()
            .route("gpt", openAi)
            .route("claude", anthropic)
            .attemptTimeout(Duration.ofSeconds(15))    // the default is 2 minutes
            .totalTimeout(Duration.ofSeconds(30))
            .build());
}
```

```yaml
spring.ai.openai.chat.max-retries: 0                   # Failover4J does that already
spring.ai.anthropic.max-retries: 0
```

Every `ChatClient.Builder` you inject now has a fallback.

**LangChain4j.** The failover *is* a `ChatModel`, and there is a `StreamingChatModel`, too.

```java
Assistant assistant = AiServices.create(Assistant.class, FailoverChatModel.of(openAi, anthropic));
```

**OpenRouter4J.** The route is the name of the model.

```java
String answer = models.call(model -> client.chat().completion()
        .model(model).addMessage("user", question).execute().assistantMessage());
```

**No SDK.** The route is a record of your own, and one call turns a bad response into an exception that Failover4J
understands.

```java
String json = llm.call(endpoint -> HttpFailureException.check(http.send(request(endpoint), ofString())).body());
```

**openai-java, anthropic-java, google-genai, AWS Bedrock.** Just call them inside the lambda.

> **Switch off the retries of your client**, for most of them with `maxRetries(0)`. Otherwise they multiply:
> 4 attempts there times 3 here make 12, and your user waits for all of them.

[Every integration, and where to find that switch →](docs/integrations.md)

## When one line is not enough

```java
Failover<ChatModel> llm = Failover.<ChatModel>builder()
        .route("deepseek", deepseek, o -> o.account("openrouter"))
        .route("haiku", haiku, o -> o.account("openrouter"))     // same key: no credit for one, no credit for both
        .route("claude", claude)                                 // and somebody who can replace OpenRouter
        .attemptTimeout(Duration.ofSeconds(20))                  // a single attempt
        .totalTimeout(Duration.ofSeconds(45))                    // all of them together
        .onAlert(alert -> mail.send("me@example.com", alert.message()))
        .build();
```

**Reject an answer, and tell the next model why.** With the `ChatModel` adapters it takes one line, and the reason is
appended to the next request:

```java
ChatModel model = FailoverChatModel.of(openAi, anthropic)
        .withCheck(response -> UnusableAnswerException.throwIf(count(response) != 3, "expected 3 ideas"));
```

With `Failover` itself you decide where the reason goes:

```java
List<String> ideas = models.call((model, attempt) -> {
    var answer = parse(ask(model, prompt + attempt.feedback().map(why -> "\nNot like this: " + why).orElse("")));
    UnusableAnswerException.throwIf(answer.size() != 3, "expected 3 ideas, got " + answer.size());
    return answer;
});
```

**Stream.** Until the first token anybody may take over. After that nobody can, because your user has already read half
a sentence. `commit` marks that moment. Late tokens of a model that was given up never get through, and if your user closes
the browser, the provider does not get the blame.

```java
models.call((model, attempt) -> stream(model, prompt, token -> attempt.commit(() -> print(token))));
```

**Know what is going on.** `llm.status()` for your health page, `onEvent` for your metrics, and an exception that tells
you the whole story if nobody answers:

```text
AllRoutesFailedException: No route answered within 3.3 s:
  deepseek  UNAVAILABLE: HTTP 500 Internal error (2 times)
  claude    ACCOUNT: HTTP 401 invalid x-api-key
  gpt       UNAVAILABLE: HTTP 500 Internal error (2 times)
```

[All settings with their defaults →](docs/configuration.md) · [Recipes: batch jobs, metrics, shared state in a cluster,
testing your failover →](docs/recipes.md)

## Where it comes from, and how to check it

This is my third attempt. The first one has been running in an application of mine with 25 different places that ask an
LLM, and it still does. It taught me most of the table above. The second one wanted to be complete: a database,
cluster-wide rate limits, tokenizers, a schema for thinking budgets. I never finished it.

So this one does a single job, and you can check how well:

- **More than 200 tests** run on every push, without calling a single provider. Where time matters, the clock is faked.
- **A crowd.** 200 calls at once against a server that limits, hangs, breaks and talks nonsense: all of them get their
  answer, and you get one alert at most.
- **Real SDKs, really failing.** openai-java, anthropic-java, google-genai, Bedrock and OpenRouter4J run against a
  server that misbehaves on command: ten kinds of failure each, and every one has to be recognised. Spring AI and
  LangChain4j get the same treatment, including streams that break off in the middle.
- **Real providers.** An optional live test sends wrong keys to OpenAI, DeepSeek, Mistral and Google and dead model
  names to OpenRouter. A run costs less than a cent.
- **Small enough to read.** Start with [`Run.java`](failover4j/src/main/java/de/entwicklertraining/failover4j/Run.java),
  that is the loop.

It is version 0.1.0 all the same. The API may still change before 1.0, and the [changelog](CHANGELOG.md) will say so.

## Questions you may have

**Why not Resilience4j or Failsafe?** They are good, and they know nothing about LLMs. For them a 429 is a 429. You
would have to write the table above yourself, for every provider. If you already have a setup with Resilience4j that you
like, take only the diagnosis: `Failure.of(exception).kind()` works on its own. If you want a client-side rate limiter, use theirs
*inside* the lambda, that fits nicely.

**LangChain4j has a failover router of its own, doesn't it?** Yes, in beta, in the community repository. As of December
2026 ([documentation](https://github.com/langchain4j/langchain4j/blob/main/docs/docs/integrations/model-router/model-router.md)) it puts a model on cooldown after any error, including your own bad request, and it cannot tell why something
failed. If you use nothing but LangChain4j and that is enough for you, take it.

**OpenRouter switches providers for me already.** It does, and you should use that. Who replaces OpenRouter, though,
when your credit there is gone?

**Will it run my tools twice?** Not if you put the failover around the *model*, as in the examples above. Put it around
a whole agent loop and a second attempt starts the loop from the beginning, tools included.

**What about embeddings?** Only switch between providers of the *same* model. Vectors of different models cannot be
compared, and no exception will tell you.

[What it deliberately does not do →](docs/how-it-works.md#what-it-deliberately-does-not-do)

## Let your agent set it up

> *"Read [SETUP_WITH_AGENT.md](SETUP_WITH_AGENT.md) in github.com/hwalde/failover4j and add failover to our LLM calls."*

The guide is written for coding agents. It makes them look for the retries you already have, and for every
`return false` in a `catch` block. An LLM that did not answer has not said "no", and that bug hides in a surprising
number of projects.

## Contributing

An error message that Failover4J gets wrong is the most valuable thing you can send me. Paste it into an
[issue](https://github.com/hwalde/failover4j/issues), it becomes a test case.
[CONTRIBUTING.md](CONTRIBUTING.md) has the rest.

[MIT](LICENSE) · made by [Herbert Walde](https://entwickler-training.de), who teaches Java developers to build with
LLMs. More from him: [OpenRouter4J](https://github.com/hwalde/OpenRouter4J),
[Freilauf](https://github.com/hwalde/freilauf).
