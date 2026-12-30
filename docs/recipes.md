# Recipes

## Do not mistake "no answer" for "no"

```java
boolean isShop(String website) {
    try {
        return llm.call(model -> askWhetherShop(model, website));
    } catch (AllRoutesFailedException e) {
        queue.tryAgainLater(website, e.retryAfter().orElse(Duration.ofMinutes(5)));
        throw e;                       // never: return false
    }
}
```

With `return false` your data says "not a shop", and nobody will ever notice that no LLM looked at it.

## A batch: skip this input, or stop?

If nobody answers, there are two very different reasons. The providers are down, then the next input will not fare any better.
Or the models were there, and none of them could do anything with this one input. Then skip it and go on.

```java
static boolean onlyThisInput(AllRoutesFailedException e) {
    return e.failures().stream().allMatch(failed -> switch (failed.failure().kind()) {
        case UNUSABLE, REFUSED, CONTEXT_TOO_LONG, NOT_SUPPORTED -> true;
        default -> false;
    });
}
```

```java
int inARow = 0;
for (String website : websites) {
    try {
        save(website, llm.call(model -> askWhetherShop(model, website)));
        inARow = 0;
    } catch (AllRoutesFailedException e) {
        if (!onlyThisInput(e) || ++inARow == 5) throw e;     // an outage, or your prompt is to blame
        skipped.add(website);                                // write it down, it is not a "no"
    }
}
```

Five in a row are no coincidence any more: probably your prompt, your request or your own check is wrong. A `BAD_REQUEST` does not
get here at all, it ends the loop with its original exception.

## Repair, accept, reject, in this order

Every rejection costs another call. If you are too strict, switching becomes the normal case and you pay twice for almost
every answer.

```java
static List<String> parse(String answer) {
    String json = answer.replaceAll("(?s)^.*?(\\{.*}).*$", "$1");      // repair: cut off ```json
    JSONArray ideas = new JSONObject(json).optJSONArray("ideas");      // broken JSON is rejected by itself
    throwIf(ideas == null || ideas.length() < 3, "expected 3 ideas, got " + (ideas == null ? 0 : ideas.length()));
    return ideas.toList().stream().map(String::valueOf).limit(3).toList();   // accept: a fourth one does no harm
}
```

If *every* model is rejected for the same reason, the reason is probably you. It happened to me: a model was to sort the
links of a website, and suddenly all answers were rejected, whichever model gave them. My own list contained links without
an address. Failover4J says so in the exception when it sees that pattern.

## A favourite for every task

One instance, one memory, different orders:

```java
Failover<ChatModel> llm = ...;                                   // deepseek, claude, gpt
Failover<ChatModel> careful = llm.withRoutes("claude", "gpt");   // for contracts, without deepseek
```

What one learns, the other knows.

## A chat window

```java
.attemptTimeout(Duration.ofSeconds(15)).totalTimeout(Duration.ofSeconds(30)).retries(0)
```

## A job at night

```java
.patience(Duration.ofHours(1))
```

If nobody can answer right now but waiting may help, the call keeps trying for that long, with growing pauses. It does not
wait for things that waiting cannot repair, such as your own bad request. Every waiting call occupies its caller, so use
virtual threads or a small pool.

## Very many calls: count yourself

Every `429` costs you a round trip, and some providers count the rejected requests, too. So stay below the limit on your own:

```java
Failover<String> llm = Failover.<String>builder()
        .route("claude", claude, o -> o.requestsPerMinute(45).tokensPerMinute(40_000))    // a little below the real limit
        .route("gpt", gpt)
        .build();

llm.call((model, attempt) -> {
    attempt.reserveTokens(prompt.length() / 3 + 500);     // 1. reserve: a rough estimate of question and answer
    var answer = ask(model, prompt);                      // 2. call
    attempt.usedTokens(answer.usage().totalTokens());     // 3. settle: now you know the real number
    return answer.text();
});
```

If something does not fit into this minute, the next route is asked. If there is none, the call waits for the next minute, as
long as `totalTimeout` allows. The provider is not blocked for it. The adapters for Spring AI and LangChain4j do the three
steps for you, `tokensPerMinute` is all you need. Without `reserveTokens` only the requests are limited in advance.

The counters start again with every full minute. Many providers let their limit refill continuously instead, that is one
more reason to stay a little below it.

If you use a rate limiter of your own inside the lambda, tell Failover4J that the provider is not to blame:
`.classify(RequestNotPermitted.class, FailureKind.UNKNOWN)`.

## Keep Resilience4j, take only the diagnosis

```java
RetryConfig.custom()
        .retryOnException(e -> Failure.of(e).kind() == FailureKind.RATE_LIMITED || Failure.of(e).kind() == FailureKind.UNAVAILABLE)
        .build();
```

`Failure.of(exception)` works without a `Failover` and tells an empty wallet from a rate limit.

## Streaming with any client

```java
llm.call((model, attempt) -> {
    StringBuilder text = new StringBuilder();
    client.stream(model, prompt, token -> {
        attempt.commit(() -> page.append(token));   // from now on this model has to finish it
        text.append(token);
    });
    return text.toString();            // return when the stream has ended, not before
});
```

If `page.append` fails because the user has closed the browser, the call ends with that exception and the provider is not
blocked for it. `attempt.commit()` without an argument does the same without that protection.

`commit` throws a `CancellationException` if the attempt has been given up in the meantime. Let it pass, it stops the
late stream before its tokens get mixed up with the new answer.

After the first token the time limits no longer apply. Against a stream that falls silent in the middle of a sentence there is
`.silenceTimeout(Duration.ofSeconds(30))`. It needs a `commit` for every piece, as above.

## Cancelled from outside

A user presses *Stop*, or your application has a `CancellationToken` (CancellationToken4J, the one OpenRouter4J uses). Cancel
the future, that is all:

```java
CompletableFuture<String> answer = models.callAsync(model -> client.chat().completion()
        .model(model).addMessage("user", question).execute().assistantMessage());
token.onCancelled(t -> answer.cancel(true));
return answer.join();
```

This stops the running request as well as the waiting between two attempts, and works with every client. No further model is
asked, no route is blocked. `join()` then throws a `java.util.concurrent.CancellationException`. Every other failure arrives as
the cause of a `CompletionException`. The token keeps the callback until it is cancelled, so use one token per job, not one
for the whole application.

`onCancelled` never fires for tokens made with `fromSupplier(...)` or `fromCompletableFuture(...)`, because those only answer when
asked. For them, call `models.call(...)` and
pass the token to the request with `.setCancelToken(token)`. That ends the running request with an exception of the client,
and Failover4J does not ask the next model. Only a wait between two attempts is not cut short.

## Tell the user that you are switching

The lambda runs once per attempt and knows which one it is. So a hint in the chat needs no event:

```java
String answer = llm.call((model, attempt) -> {
    if (attempt.number() > 1) chat.hint("That did not work, now asking " + attempt.route() + " …");
    return ask(model, question);
});
```

An attempt can also be a repetition on the same route. Compare `attempt.route()` with the previous one if you only want to
announce a change. Routes that are blocked at the moment are left out without an attempt. Who answered in the end, and what
went wrong before, is in `llm.callForResult(...)`. The events of `onEvent` are for metrics: they do not say which call
they belong to.

## Leave out slow providers

```java
Failover<Endpoint> llm = Failover.<Endpoint>builder().route(...).minTokensPerSecond(15).build();

llm.call((endpoint, attempt) -> {
    var answer = ask(endpoint, prompt);
    attempt.outputTokens(answer.usage().outputTokens());
    return answer.text();
});
```

The Spring AI and LangChain4j adapters report the tokens for you. The time includes thinking, so choose a lower limit
for reasoning models.

## Metrics with Micrometer

```java
.onEvent(event -> {
    switch (event) {
        case FailoverEvent.Succeeded e -> registry.timer("llm.call", "route", e.route()).record(e.duration());
        case FailoverEvent.Failed e -> registry.counter("llm.failure", "route", e.route(),
                "kind", e.failure().kind().name()).increment();
        case FailoverEvent.Blocked e -> registry.counter("llm.blocked", "route", e.route()).increment();
        case FailoverEvent.Recovered e -> { }
        case FailoverEvent.NobodyAnswered e -> registry.counter("llm.unanswered").increment();
    }
})
```

## A health page

```java
@GetMapping("/health/llm")
List<RouteStatus> llm() {
    return failover.status();
}
```

After you topped up the credit: `failover.reset("openai")`. Or wait, within 15 minutes Failover4J notices by itself.

## Several instances of your application

Blocks are kept in memory, so each instance learns on its own. Usually that is good enough. If not, implement
`BlockStore`: three methods. [`JdbcBlockStore`](../failover4j-examples/src/main/java/de/entwicklertraining/failover4j/examples/JdbcBlockStore.java)
does it with a table and is tested, copy it. A broken store never takes your calls down, it is treated as empty.
Failover4J reads and then writes, without a lock. If a call fails in the very moment in which you block a route by hand, the
call may win, so look at `status()` afterwards.
An instance that has sent an alert reports the next incident once it has had an answer from that route in between.

Give your store a short timeout of its own. A good call looks into it once per route and once per account, and nothing can
stop it there.

The limits of a provider apply to all your instances together. So if you use `requestsPerMinute` or `tokensPerMinute`, count
in a shared place. With Redis (Jedis):

```java
.usageStore((key, minute, amount) -> {
    String counter = "llm:" + key + ":" + minute.getEpochSecond();
    long sum = jedis.incrBy(counter, amount);
    jedis.expire(counter, 300);
    return sum;
})
```

## Test your failover before you need it

Block a route by hand and use your application. That is the whole fire drill:

```java
failover.block("openai", Duration.ofMinutes(5));
```

In a unit test, the lambda is the provider:

```java
@Test
void answersEvenIfTheFirstProviderIsDown() {
    var llm = Failover.<String>builder().route("a").route("b").retries(0).build();
    String answer = llm.call(route -> {
        if (route.equals("a")) throw new HttpFailureException(503, "down", null);
        return "ok";
    });
    assertEquals("ok", answer);
}
```

## Conversations that change the model

The next model gets the same messages, including tool calls and answers of its predecessor. That usually works. What does
not travel are signed or encrypted thinking blocks: some models insist on their own. If a conversation contains them,
remove them before you ask another provider.
