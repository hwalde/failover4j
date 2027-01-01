# Why a call failed

Everything Failover4J does follows from one question: who caused the problem?

- **The provider?** Wait or switch, and leave it out for a while, so that the next calls do not run into the same wall.
- **Your account?** Switch, and tell a human. Waiting does not refill your credit.
- **You?** Stop. No other provider can repair your request, and blocking one for it would take it away from everybody.
- **The answer?** Ask somebody else, and say what was wrong. The provider did its job, so nobody is blocked.

## The kinds

| `FailureKind` | Typical signs | Reaction | Route left out |
|---|---|---|---|
| `RATE_LIMITED` | `429`, OpenRouter's `402` with `in_flight_budget_exhausted` (too many requests at once for your credit) | `RETRY` | cooldown, or exactly as long as the provider says |
| `UNAVAILABLE` | `5xx`, `529`, `409`, `424`, connection refused, reset or unknown host | `RETRY` | cooldown |
| `TIMEOUT` | no answer in time, `408`, `504` | `NEXT_ROUTE` | cooldown |
| `TOO_SLOW` | median of the last five answers below your limit | (the answer was still good) | cooldown |
| `ACCOUNT` | `401`, `402`, `403`, `429` and `400` with a text about credit, quota or keys | `NEXT_ROUTE` | until fixed, plus alert |
| `MODEL_NOT_FOUND` | `404`, `410`, `400` with "not a valid model ID" and the like | `NEXT_ROUTE` | until fixed, plus alert |
| `CONTEXT_TOO_LONG` | `413`, `400` with "prompt is too long", `context_length_exceeded` | `NEXT_ROUTE` | no |
| `NOT_SUPPORTED` | "No endpoints found that support image input", "does not support tools", OpenRouter's `400` "Provider returned error" | `NEXT_ROUTE` | no |
| `REFUSED` | content filter, refusal, `400` and `403` with a text about usage policies | `NEXT_ROUTE` | no |
| `OWN_LIMIT` | [a limit you have set yourself](recipes.md#very-many-calls-count-yourself) is used up, the provider was not asked | `NEXT_ROUTE` | no |
| `UNUSABLE` | empty answer, OpenRouter4J's `ApiResponseUnusableException` unless its text names an error of the provider, an answer that is not the JSON, number, date or enum you expected, your `UnusableAnswerException` | `NEXT_ROUTE` | no, alert after three in a row |
| `BAD_REQUEST` | every other `4xx`, `NullPointerException` and friends in your lambda | `ABORT` | no |
| `CANCELLED` | the thread was interrupted, the future was cancelled, any exception named `CancellationException` | `ABORT` | no |
| `UNKNOWN` | nothing matched | `NEXT_ROUTE` | no |

**Retry** means twice more by default, with exponential backoff and full jitter (up to 2 s, then up to 4 s, at least
half a second). If the provider names a time, that time counts, up to an hour: then one call has a look. If it is longer than 5 seconds and another route is
free, nobody waits. If there is no other route, Failover4J waits up to 60 seconds for it.

**A timeout is not repeated** on the same route. It has already cost you the full time once.

**Cooldown** is one minute, and doubles every time the route fails again right after it, up to 15 minutes. When it is
over, a single call finds out whether the route works again. The others do not have to wait for it.

**Until fixed** means that a call checks every 15 minutes. Rejected calls cost nothing, and this way the route comes back
by itself after you topped up your credit. You get one alert per incident, not one per call. A `403` that says
nothing about keys or credit only affects its own route and not the others on the same account.

**If nobody answers at all** you get an alert as well, once per outage. Not if the question is the problem (refused,
too long, not supported, every answer rejected) or if only your own limits were in the way, that is no outage.

### One failure is not an outage

If other calls got their answer from the same route in the meantime, a single timeout or `503` does not block it. Otherwise
one unlucky call in a thousand would take a healthy provider away from the other 999. Five failures in the last twenty calls do
block it, or two if the key, the credit or the model is the problem. A `Retry-After` counts at once.

### A cooldown is a guess, not a verdict

If your own network is down for five seconds, every provider fails and every route starts to cool down. A strict library
would now refuse to work for a minute although everything is fine again. So before Failover4J gives up, it asks the
cooling routes once more, with every call. It does not do that for routes where it *knows* better: those with a problem in your account,
those that named a time themselves, and those you blocked by hand.

## How it recognises them

No SDK is a dependency. Failover4J walks through the whole chain of causes and reads what exceptions of HTTP clients have
in common: a status (`statusCode()`, `getStatusCode()`, `code()` ...), a body, headers. If there is nothing of the kind,
it looks for the status in the message. Then it decides in this order:

1. your own rules
2. answers that cannot be read: JSON, number, date, enum, unless an HTTP error or a broken connection is behind it
3. known phrases in the text, because they are more precise than the status
4. the status
5. the type of the exception

`Failure.of(exception)` shows you the result. Handy in a test, and to find out why something was not recognised:

```java
System.out.println(Failure.of(exception));
// RATE_LIMITED: HTTP 429 Rate limit reached for requests (retry after 20.0 s)
```

### Texts that lead you astray

| Provider | It says | It means |
|---|---|---|
| Gemini | `429` "You exceeded your current quota, please check your plan and billing details" | too many requests per minute, wait |
| OpenAI | `429` with the code `credit_balance_exhausted`, in older answers "You exceeded your current quota" with `insufficient_quota` | no money, waiting is pointless |
| OpenAI | `429` with a code like `project_spend_limit_exceeded` | a spend limit is reached, waiting is pointless |
| Anthropic | `400` "You have reached your specified API usage limits" | the spend limit you set yourself is reached, although 400 looks like your bug |
| Anthropic | `429` with `enforced_spend_limit_reached` | the monthly cap of your account is reached, not a rate limit |
| Anthropic | `400` "Your credit balance is too low" | no money. Users report this one, the documentation only lists `402` `billing_error` |
| Gemini | `400` "API key not valid" | wrong key, although 400 looks like your bug |
| Bedrock | "Too many tokens, please wait" | rate limit, not a long prompt |
| OpenRouter | `403` "Key limit exceeded" | the budget of the key is used up |
| OpenRouter | `400` "Provider returned error" | your request reached a provider, and that one rejected it. Another model may well accept it |
| OpenRouter | `200` with `"error"` in the body or `finish_reason: "error"` | the provider behind it failed |
| Any reasoning model | `200`, empty, finish reason `length` | it spent all output tokens on thinking, raise the limit |

`HttpFailureException.check(response)` covers the errors with status 200 for everyone who uses a plain `HttpClient`.

## Your own rules

```java
Failover.<String>builder()
        .classify(MaintenanceException.class, FailureKind.UNAVAILABLE)
        .classify(e -> String.valueOf(e.getMessage()).contains("tenant suspended") ? FailureKind.ACCOUNT : null)
        .on(FailureKind.REFUSED, Reaction.ABORT)            // a refusal shall be a refusal
        .on(FailureKind.UNUSABLE, Reaction.RETRY)           // ask the same model once more first
```

`on(FailureKind.BAD_REQUEST, Reaction.NEXT_ROUTE)` makes sense if your routes are very different models: some reject
parameters that others accept. The price is that a real bug of yours now fails at every provider before you hear of it.

With OpenRouter you rarely need it: if the provider behind the model says no ("Provider returned error"), the next model is asked
anyway. If OpenRouter itself rejects your request, the call ends as usual.
