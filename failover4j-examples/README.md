# Examples

Every example is one file. At the top it says which situation it is about and how to use it, mostly also what you will see. The
code below is explained step by step, and you can copy it.

## Before you start

You need JDK 21 and Maven. Run this once in the folder of the project:

```bash
mvn -q -pl failover4j-examples -am install -DskipTests
```

## 1. The tour: what do you do if …?

No key, no network, no costs. A few lines at the end of each file play the provider, everything above is the code you
would write. Lines that start with `[log]` are what Failover4J writes into your log.

```bash
mvn -q -pl failover4j-examples exec:java -Dexample=situations.WhenYourApiKeyExpired
```

If you have time for three, take the ones in bold.

Two things that surprise people at first:

- **Put the answer into a variable.** `String answer = llm.call(model -> ...);` always works. Directly inside of
  `System.out.println(...)` the compiler does not know which type you mean, and you have to write `llm.<String>call(...)`.
- **You do not have to throw anything yourself.** The pretend providers throw an `HttpFailureException`. In your application
  your client throws its own exceptions, and Failover4J understands them. Only Java's `HttpClient` needs
  `HttpFailureException.check(response)`.

| Your situation | Example | What you learn |
|---|---|---|
| The provider is down | [**WhenTheProviderIsDown**](src/main/java/de/entwicklertraining/failover4j/examples/situations/WhenTheProviderIsDown.java) | routes, retries, and how a provider comes back |
| Your API key has expired | [**WhenYourApiKeyExpired**](src/main/java/de/entwicklertraining/failover4j/examples/situations/WhenYourApiKeyExpired.java) | how you hear about it although your users notice nothing |
| You do not like the answer | [**WhenYouDoNotLikeTheAnswer**](src/main/java/de/entwicklertraining/failover4j/examples/situations/WhenYouDoNotLikeTheAnswer.java) | rejecting an answer and telling the next model why |
| You do not like it, but cannot say why | [WhenTheAnswerIsBoring](src/main/java/de/entwicklertraining/failover4j/examples/situations/WhenTheAnswerIsBoring.java) | a second model as the judge |
| You have only one provider | [WhenYouHaveOnlyOneProvider](src/main/java/de/entwicklertraining/failover4j/examples/situations/WhenYouHaveOnlyOneProvider.java) | what works without a second one |
| Your credit is used up | [WhenTheCreditIsGone](src/main/java/de/entwicklertraining/failover4j/examples/situations/WhenTheCreditIsGone.java) | two models that share one account |
| Too many requests | [WhenYouHitTheRateLimit](src/main/java/de/entwicklertraining/failover4j/examples/situations/WhenYouHitTheRateLimit.java) | when waiting is worth it, and when it is not |
| The provider says nothing at all | [WhenTheProviderHangs](src/main/java/de/entwicklertraining/failover4j/examples/situations/WhenTheProviderHangs.java) | time limits |
| The answers come drop by drop | [WhenTheModelIsTooSlow](src/main/java/de/entwicklertraining/failover4j/examples/situations/WhenTheModelIsTooSlow.java) | a minimum speed |
| Your model has been switched off | [WhenTheModelIsRetired](src/main/java/de/entwicklertraining/failover4j/examples/situations/WhenTheModelIsRetired.java) | alerts for things only you can fix |
| The conversation is too long | [WhenTheConversationIsTooLong](src/main/java/de/entwicklertraining/failover4j/examples/situations/WhenTheConversationIsTooLong.java) | a model with a larger window, and shortening |
| The model does not want to answer | [WhenTheModelRefuses](src/main/java/de/entwicklertraining/failover4j/examples/situations/WhenTheModelRefuses.java) | recognising a polite no |
| The stream breaks in the middle | [WhenTheStreamBreaks](src/main/java/de/entwicklertraining/failover4j/examples/situations/WhenTheStreamBreaks.java) | why nobody can take over after the first word |
| You have a bug in your request | [WhenYourRequestIsWrong](src/main/java/de/entwicklertraining/failover4j/examples/situations/WhenYourRequestIsWrong.java) | the one case in which nobody switches |
| Nobody answers | [WhenNobodyAnswers](src/main/java/de/entwicklertraining/failover4j/examples/situations/WhenNobodyAnswers.java) | why `return false` is the most expensive answer |
| Failover4J does not know your exception | [WhenFailover4JGetsItWrong](src/main/java/de/entwicklertraining/failover4j/examples/situations/WhenFailover4JGetsItWrong.java) | rules of your own |

## 2. With your client

These ask real models. One key of [OpenRouter](https://openrouter.ai) is enough for all of them, and a run costs a fraction
of a cent.

```bash
export OPENROUTER_API_KEY=...
mvn -q -pl failover4j-examples exec:java -Dexample=SpringAiExample
```

| You use | Start here | Then |
|---|---|---|
| Spring Boot | [a small application](../failover4j-example-spring-boot/src/main/java/shop/ShopApplication.java) with chat, stream, health page and a test | |
| Spring AI | [SpringAiExample](src/main/java/de/entwicklertraining/failover4j/examples/SpringAiExample.java) | [tools](src/main/java/de/entwicklertraining/failover4j/examples/SpringAiToolsExample.java), [objects instead of text](src/main/java/de/entwicklertraining/failover4j/examples/SpringAiStructuredExample.java) |
| LangChain4j | [LangChain4jExample](src/main/java/de/entwicklertraining/failover4j/examples/LangChain4jExample.java) | [memory and tools](src/main/java/de/entwicklertraining/failover4j/examples/LangChain4jAgentExample.java) |
| OpenRouter4J | [OpenRouter4JExample](src/main/java/de/entwicklertraining/failover4j/examples/OpenRouter4JExample.java) | [JSON](src/main/java/de/entwicklertraining/failover4j/examples/IdeasExample.java) |
| openai-java, anthropic-java | [OfficialSdksExample](src/main/java/de/entwicklertraining/failover4j/examples/OfficialSdksExample.java) | |
| No SDK | [PlainJavaExample](src/main/java/de/entwicklertraining/failover4j/examples/PlainJavaExample.java) | [streaming](src/main/java/de/entwicklertraining/failover4j/examples/StreamingExample.java) |

## 3. For a certain task

| You want to | Example |
|---|---|
| go through a thousand texts at night | [BatchExample](src/main/java/de/entwicklertraining/failover4j/examples/BatchExample.java) |
| let a cheap model do the easy things and a good one the rest | [FavouritesExample](src/main/java/de/entwicklertraining/failover4j/examples/FavouritesExample.java) |
| send pictures, although your favourite model cannot see | [ImageExample](src/main/java/de/entwicklertraining/failover4j/examples/ImageExample.java) |
| find out whether your failover works before you need it | [FireDrillExample](src/main/java/de/entwicklertraining/failover4j/examples/FireDrillExample.java) |
| share what is blocked between several servers | [JdbcBlockStore](src/main/java/de/entwicklertraining/failover4j/examples/JdbcBlockStore.java) |

Is your situation missing? Tell me in an [issue](https://github.com/hwalde/failover4j/issues), and it will get an example.
