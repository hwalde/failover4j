# Changelog

The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), the versions follow
[Semantic Versioning](https://semver.org). Before 1.0 a minor version may change the API, and this file says how.

## Unreleased

## 0.1.0 - 2026-12-30

First version.

### Added

- `Failover`: asks the next route when one fails, and decides by the reason whether to repeat, switch or stop.
- Recognises the errors of OpenAI, Anthropic, Google, Mistral, DeepSeek, OpenRouter, Azure and Bedrock, whichever client
  delivers them.
- Cancellations and useless answers of other libraries are recognised by the name of the exception, for example those of
  CancellationToken4J and api-base (OpenRouter4J). An api-base `429` of type `Quota` is an account problem, not a rate limit.
- OpenRouter's `400` "Provider returned error" asks the next model (`NOT_SUPPORTED`) instead of ending the call: the request was
  rejected by the provider behind the model, and another model may accept it.
- OpenRouter's `402` with `in_flight_budget_exhausted` is a rate limit, not an empty account: too much of your credit is
  tied up in running requests, and the answer says how long to wait.
- `FailoverEvent.Blocked` says why, with `reason()`.
- The adapters warn in the log if a request asks for a model of its own, because the routes decide about that.
- `patience(Duration.ZERO)` switches waiting off.
- Limits of your own per route, `requestsPerMinute` and `tokensPerMinute`: reserve, call, settle.
- An alert and an event if nobody answers at all.
- Limits per attempt and in total, for silence in the middle of a stream, cooldowns, accounts shared by several routes, alerts, events, status.
- Streaming with `Attempt.commit()`, feedback for the next model with `Attempt.feedback()`.
- `failover4j-spring-ai`: `FailoverChatModel`, blocking and streaming.
- `failover4j-langchain4j`: `FailoverChatModel` and `FailoverStreamingChatModel`.
