# Configuration

`Failover.of(a, b, c)` uses the defaults below. For everything else there is a builder:

```java
Failover<ChatModel> llm = Failover.<ChatModel>builder()
        .route("deepseek", deepseek)
        .route("claude", claude, o -> o.account("anthropic").attemptTimeout(Duration.ofSeconds(60)))
        .build();
```

**Create it once and share it.** An instance is thread-safe and remembers which routes are down. If every service builds
its own, each of them has to find out for itself.

| Setting | Default | What it does |
|---|---|---|
| `route(name, target)` | | A way to an answer. The order is your order of preference. |
| `account(name)` *(per route)* | none | Routes with the same account are left out together if the key or the credit is the problem. |
| `requestsPerMinute(n)`, `tokensPerMinute(n)` *(per route)* | none | [Limits of your own](recipes.md#very-many-calls-count-yourself), so that the provider never has to say no. |
| `attemptTimeout(d)` | 2 min, at most half of `totalTimeout` | Limit for a single attempt, also per route. For streams: until the first token. |
| `silenceTimeout(d)` | none | For streams: how long the model may fall silent after the first token. |
| `totalTimeout(d)` | 5 min | Limit for all attempts and waits together. For streams: until the first token. |
| `retries(n)` | 2 | How often the same route is asked again if waiting may help. |
| `cooldown(first, max)` | 1 min, 15 min | How long a failing route is left out. Doubles with every relapse. |
| `recheckEvery(d)` | 15 min | How often a route that needs a human is tried again. |
| `patience(d)` | 0, do not wait | Keep trying for up to this long if nobody answers but waiting may help. For batch jobs. Comes on top of `totalTimeout`. |
| `minTokensPerSecond(n)` | off | Leaves out a route whose last five answers were slower (median). |
| `on(kind, reaction)` | see [failures](failures.md) | Changes the reaction to a kind of failure. |
| `classify(type, kind)`, `classify(rule)` | none | Your own rules for exceptions. |
| `onAlert(listener)` | logs only | A human has to act, or nobody answers at all. Once per incident, on a thread of its own. |
| `onEvent(listener)` | none | Everything that happens, on the calling thread. |
| `blockStore(store)` | in memory | Shares blocks between instances of your application. |
| `usageStore(store)` | in memory | Shares the counters for limits of your own. |
| `propagateContext(wrapper)` | Micrometer, if present | Carries thread-bound context over to the virtual threads. |
| `runInCallerThread()` | off | No threads of its own. Then nothing can stop a hanging call. |

## Which values fit you?

**Somebody is waiting for the answer.** Decide how long they will, and set `totalTimeout` to that. An `attemptTimeout`
of a third to a half leaves room for a second provider. `retries(1)` or `retries(0)` switches sooner.

**A job at night.** Keep the timeouts and add `patience(Duration.ofHours(1))`. If every provider is at its limit, the job
waits until one names a time that has come, or has a look now and then if none does.

**Reasoning models** may think for minutes without sending anything. Raise `attemptTimeout`, or stream: then only the time
until the first token counts.

## Threads

Your lambda runs on a virtual thread. There an interrupt ends a hanging HTTP call whichever client you use, even if it blocks
on an old-fashioned socket, and closes the connection.

**Before Java 24** a virtual thread that blocks inside of `synchronized` occupies a processor core. If a client of yours does that
and hangs, Failover4J runs the other calls on ordinary threads, so that a healthy provider is not taken for a dead one. That goes well
for up to 500 hanging calls at a time. The
SDKs of OpenAI, Anthropic, Google and AWS do not have that problem.

Thread-bound context does not follow automatically. That includes transactions and the security context of Spring. If Micrometer's `context-propagation` is on the classpath, everything
registered there does, and that includes traces. For a logging MDC:

```java
.propagateContext(work -> {
    Map<String, String> mdc = MDC.getCopyOfContextMap();
    return () -> {
        MDC.setContextMap(mdc == null ? Map.of() : mdc);
        work.run();
    };
})
```

`runInCallerThread()` avoids the question. In return a hanging call hangs until your client gives up, so pass
`attempt.timeLeft()` to it as a timeout.

## Logging

Failover4J logs to `System.Logger` with the name `de.entwicklertraining.failover4j`: a blocked route as `WARNING` (once, not
once per call), a route
that needs a human as `ERROR`, a recovery and every rejected answer with its reason as `INFO`. Spring Boot shows that without further ado. With plain SLF4J add
`org.slf4j:slf4j-jdk-platform-logging`.

The messages contain the error text of the provider, shortened to 300 characters. Your prompts are not logged, but some
providers quote parts of the request in their errors.
