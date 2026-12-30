# Changelog

The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), the versions follow
[Semantic Versioning](https://semver.org). Before 1.0 a minor version may change the API, and this file says how.

## Unreleased

First version.

### Added

- `Failover`: asks the next route when one fails, and decides by the reason whether to repeat, switch or stop.
- Recognises the errors of OpenAI, Anthropic, Google, Mistral, DeepSeek, OpenRouter, Azure and Bedrock, whichever client
  delivers them.
- Limits of your own per route, `requestsPerMinute` and `tokensPerMinute`: reserve, call, settle.
- An alert and an event if nobody answers at all.
- Limits per attempt and in total, for silence in the middle of a stream, cooldowns, accounts shared by several routes, alerts, events, status.
- Streaming with `Attempt.commit()`, feedback for the next model with `Attempt.feedback()`.
- `failover4j-spring-ai`: `FailoverChatModel`, blocking and streaming.
- `failover4j-langchain4j`: `FailoverChatModel` and `FailoverStreamingChatModel`.
