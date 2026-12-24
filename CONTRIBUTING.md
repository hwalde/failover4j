# Contributing to Failover4J

**Issues and pull requests are welcome**, and you do not have to ask first.

## The most useful contribution

An error of a provider that Failover4J misunderstands. Open an issue with the exception (its class, its message, the
status) and what it really meant. Please remove keys and prompts first. It becomes a line in
[`FailureTest`](failover4j/src/test/java/de/entwicklertraining/failover4j/FailureTest.java).

## Building

JDK 21 or newer and Maven:

```bash
mvn -T 4 verify                         # everything, no network needed after the download, about 20 seconds
FAILOVER4J_LIVE=true mvn verify         # also asks real models. Needs OPENROUTER_API_KEY, costs less than a cent
```

## Ground rules

- **The core has no dependencies.** Not even SLF4J. Micrometer's `context-propagation` is optional, and has to stay so.
- **New behaviour comes with a test** that fails without it. Decisions are tested with a faked clock in `FailoverTest`,
  threads with short real times in `ThreadsTest`, SDKs in `failover4j-sdk-tests`.
- **A new setting has to earn its place.** Could a lambda, a rule or a listener do it already? Then write a recipe.
- **The project language is English.** The three READMEs belong together: `README.md` is the reference, `README.de.md` and
  `README.zh-CN.md` follow.
- **The animation** is generated: change [`make_animation.py`](docs/images/make_animation.py), not the SVG files.
