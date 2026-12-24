<h1 align="center">Failover4J</h1>

<p align="center"><a href="README.md">English</a> · <b>中文</b> · <a href="README.de.md">Deutsch</a></p>

<h3 align="center">故障转移，不过是一个 <code>for</code> 循环。<br>难的是弄清楚调用<i>为什么</i>失败。</h3>

<p align="center">Failover4J 替你的 LLM 调用搞定难的那部分。你现有的客户端照用不误。<br>
Java 21 · 核心零依赖 · MIT</p>

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/images/failover-zh-dark.svg">
  <img alt="四次失败的 LLM 调用，以及 Failover4J 的应对：503，再试一次，然后切换；429 且余额不足，切换并发邮件通知；200 但答案没法用，告诉下一个模型哪里不对；400，停下。" src="docs/images/failover-zh-light.svg">
</picture>

```java
Failover<String> models = Failover.of("deepseek/deepseek-v4-flash-0731", "openai/gpt-6-luna");

String answer = models.call(model -> ask(model, "Which flights leave for Munich today?"));
```

*路由*（route）就是一个模型或一家服务商，写成你的代码需要的样子。这里它只是一个名字。`ask` 是你自己的代码，里面用 Spring AI、LangChain4j、OpenRouter4J、官方 SDK 还是原生 `HttpClient` 都行。这样调用时，Failover4J 根本看不到你的请求，只看返回了什么。

**[看它以七种方式失败，无需密钥 →](#七种失败方式无需密钥)**

## 这个循环，你多半也写过

```java
for (var model : models) {
    try { return ask(model, prompt); } catch (Exception e) { log.warn("next one", e); }
}
```

服务商宕机那天，它确实管用。然后，其他日子来了：

- **`429`，于是你等。** 可这个 429 的意思是“余额已用完”。等到过年也没用。
- **`400`，于是你切换。** 其实是你的参数拼错了。现在三家服务商都拒绝了它，日志里看起来却像是三家全宕机了。
- **`200`，于是你很开心。** JSON 写到一半就断了。
- **十分钟，什么动静都没有。** 这是 OpenAI 和 Anthropic SDK 的默认超时时间。
- **切换了，但没人发现。** 密钥三周前就过期了。你是从那个昂贵备用模型的账单上知道的。

这些情况全都落进同一个 `catch` 块，而每一种需要的应对都不一样。这个库的全部思路就是：**先问为什么，再做反应。**

## 什么情况，怎么处理

| 出了什么问题 | 表现 | Failover4J 怎么做 | 该路由是否暂停使用？ |
|---|---|---|---|
| 触发限流 | `429` | 按 `Retry-After` 等待；如果要等 5 秒以上，就切换 | 短暂停用 |
| 服务商宕机 | `500`、`503`、`529`、连接中断 | 再试两次，每次多等一会儿，然后切换 | 1 分钟，逐次翻倍，最长 15 分钟 |
| 服务商卡死 | 没有任何响应 | 中断调用，切换 | 1 分钟，逐次翻倍，最长 15 分钟 |
| 服务商太慢 | `200`，总算来了 | 测量每秒 token 数 *（需手动开启）* | 1 分钟，逐次翻倍，最长 15 分钟 |
| 你在服务商那里的账户有问题 | `401`、`402`、`403`，以及余额不足的 `429` | 立即切换，并**通知你一次** | 直到修复为止，每 15 分钟检查一次 |
| 模型已下线 | `404`、“not a valid model ID” | 立即切换，并**通知你一次** | 直到修复为止，每 15 分钟检查一次 |
| 对话太长 | `400`、`413` | 试下一个模型，它的上下文窗口也许更大 | 否 |
| 模型做不到 | 不支持工具、不支持图片 | 试下一个模型 | 否 |
| 模型拒绝回答 | 内容过滤 | 试下一个模型 | 否 |
| 答案没法用 | `200`，但内容为空、JSON 损坏，或没通过你自己的检查 | 告诉下一个模型哪里不对 | 否 |
| **你的请求写错了** | `400` | **停下**，并抛出你原本的异常 | 否 |

通知默认是日志里的一条 `ERROR`。用 `onAlert` 可以把它变成邮件，或者任何你会看的东西。

最后一行比看上去更重要。如果因为你自己的笔误就把某家服务商屏蔽掉，那你的其他所有用户也都用不了它了。

光看状态码分不清这些情况，所以 Failover4J 还会读错误文本。Anthropic 用 `400` 表示余额用完。Gemini 用 `400` 表示密钥错误，而它普通的每分钟限流写的却是“You exceeded your current quota, please check your plan and billing details”，听着像是没钱了，其实不是。
[全部失败原因及识别方式 →](docs/failures.md)（英文）

## 七种失败方式，无需密钥

你需要 JDK 21 和 Maven。演示里的服务商都是模拟的：不联网，不要密钥，不花钱。第一次构建会下载依赖。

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

## 遇到这些情况，你怎么办？

十六种情况，每种一个文件：可以读，无需密钥就能运行，也可以直接复制。比如：

- [服务商宕机了？](failover4j-examples/src/main/java/de/entwicklertraining/failover4j/examples/situations/WhenTheProviderIsDown.java)再试一次，切换，等它恢复后再切回来。
- [你的 API 密钥过期了？](failover4j-examples/src/main/java/de/entwicklertraining/failover4j/examples/situations/WhenYourApiKeyExpired.java)你的用户毫无察觉。那谁来告诉你？
- [你不喜欢这个答案？](failover4j-examples/src/main/java/de/entwicklertraining/failover4j/examples/situations/WhenYouDoNotLikeTheAnswer.java)拒收它，并告诉下一个模型原因。
- [你的余额用完了？](failover4j-examples/src/main/java/de/entwicklertraining/failover4j/examples/situations/WhenTheCreditIsGone.java)看起来像“请求过多”，但等待没有用。
- [流在一句话中间断了？](failover4j-examples/src/main/java/de/entwicklertraining/failover4j/examples/situations/WhenTheStreamBreaks.java)你的用户已经读了一半。
- [谁都没有回答？](failover4j-examples/src/main/java/de/entwicklertraining/failover4j/examples/situations/WhenNobodyAnswers.java)无论如何，不要 `return false`。

```bash
mvn -q -pl failover4j-examples exec:java -Dexample=situations.WhenYourApiKeyExpired
```

[全部示例，包括 Spring Boot、工具、图片和夜间任务 →](failover4j-examples/README.md)（英文）

## 搭配你现有的技术栈

> Failover4J 尚未发布到 Maven Central。首次发布之前，在本地检出的代码里执行 `mvn install -DskipTests` 会把 `0.1.0` 版本装进你的本地仓库。

```xml
<dependency>
    <groupId>de.entwicklertraining</groupId>
    <artifactId>failover4j</artifactId>          <!-- 或 failover4j-spring-ai、failover4j-langchain4j -->
    <version>0.1.0</version>
</dependency>
```

**Spring AI。** 故障转移*本身就是*一个 `ChatModel`。你的 `ChatClient`、工具、advisor 和流式输出都保持原样。

```java
ChatClient chat = ChatClient.create(FailoverChatModel.of(openAi, anthropic));
```

在 Spring Boot 里，加上两家服务商各自的 starter：

```java
@Bean
@Primary
ChatModel chatModel(OpenAiChatModel openAi, AnthropicChatModel anthropic) {
    return FailoverChatModel.of(Failover.<ChatModel>builder()
            .route("gpt", openAi)
            .route("claude", anthropic)
            .attemptTimeout(Duration.ofSeconds(15))    // 默认是 2 分钟
            .totalTimeout(Duration.ofSeconds(30))
            .build());
}
```

```yaml
spring.ai.openai.chat.max-retries: 0                   # 重试由 Failover4J 负责
spring.ai.anthropic.max-retries: 0
```

从现在起，你注入的每个 `ChatClient.Builder` 都有了后备。

**LangChain4j。** 故障转移*本身就是*一个 `ChatModel`，另外也有 `StreamingChatModel`。

```java
Assistant assistant = AiServices.create(Assistant.class, FailoverChatModel.of(openAi, anthropic));
```

**OpenRouter4J。** 路由就是模型名。

```java
String answer = models.call(model -> client.chat().completion()
        .model(model).addMessage("user", question).execute().assistantMessage());
```

**不用 SDK。** 路由是你自己定义的 record，只需一次调用，就能把失败的响应变成 Failover4J 看得懂的异常。

```java
String json = llm.call(endpoint -> HttpFailureException.check(http.send(request(endpoint), ofString())).body());
```

**openai-java、anthropic-java、google-genai、AWS Bedrock。** 直接在 lambda 里调用即可。

> **请关掉你的客户端自带的重试**，多数情况下是 `maxRetries(0)`。否则次数会相乘：那边 4 次乘以这边 3 次就是 12 次，而你的用户得全部等完。

[全部集成方式，以及这个开关在哪里 →](docs/integrations.md)（英文）

## 一行不够用的时候

```java
Failover<ChatModel> llm = Failover.<ChatModel>builder()
        .route("deepseek", deepseek, o -> o.account("openrouter"))
        .route("haiku", haiku, o -> o.account("openrouter"))     // 同一个密钥：一个没余额，两个都没余额
        .route("claude", claude)                                 // 再加一个能顶替 OpenRouter 的
        .attemptTimeout(Duration.ofSeconds(20))                  // 单次尝试
        .totalTimeout(Duration.ofSeconds(45))                    // 所有尝试加起来
        .onAlert(alert -> mail.send("me@example.com", alert.message()))
        .build();
```

**拒收答案，并告诉下一个模型原因。** 用 `ChatModel` 适配器只需一行，原因会附加到下一次请求里：

```java
ChatModel model = FailoverChatModel.of(openAi, anthropic)
        .withCheck(response -> UnusableAnswerException.throwIf(count(response) != 3, "expected 3 ideas"));
```

直接使用 `Failover` 时，原因放在哪里由你决定：

```java
List<String> ideas = models.call((model, attempt) -> {
    var answer = parse(ask(model, prompt + attempt.feedback().map(why -> "\nNot like this: " + why).orElse("")));
    UnusableAnswerException.throwIf(answer.size() != 3, "expected 3 ideas, got " + answer.size());
    return answer;
});
```

**流式输出。** 第一个 token 出来之前，谁都可以接手。之后就谁也不行了，因为你的用户已经读了半句话。`commit` 标记的就是这一刻。已被放弃的模型迟来的 token，绝不会漏到用户那里；用户关掉浏览器，也不会算到服务商头上。

```java
models.call((model, attempt) -> stream(model, prompt, token -> attempt.commit(() -> print(token))));
```

**随时掌握状况。** `llm.status()` 用于健康检查页面，`onEvent` 用于指标；如果谁都没能回答，还有一个异常把来龙去脉全告诉你：

```text
AllRoutesFailedException: No route answered within 3.3 s:
  deepseek  UNAVAILABLE: HTTP 500 Internal error (2 times)
  claude    ACCOUNT: HTTP 401 invalid x-api-key
  gpt       UNAVAILABLE: HTTP 500 Internal error (2 times)
```

[全部设置及默认值 →](docs/configuration.md)（英文） · [实用示例：批处理任务、指标、集群共享状态、测试你的故障转移 →](docs/recipes.md)（英文）

## 它从哪里来，以及怎样验证

这是我的第三次尝试。第一版跑在我自己的一个应用里，那里有 25 处不同的地方要调用 LLM，它至今仍在运行。上面那张表，大部分都是它教给我的。第二版想做到面面俱到：数据库、集群级限流、分词器、思考预算的 schema。我一直没把它做完。

所以这一版只做一件事，做得怎么样，你可以自己查：

- **200 多个测试**，每次 push 都会运行，不调用任何一家服务商。凡是与时间有关的地方，用的都是模拟时钟。
- **蜂拥而至。** 200 个调用同时打向一台会限流、卡死、崩溃、胡说八道的服务器：每个调用都拿到了答案，而你最多收到一次通知。
- **真实的 SDK，真实的失败。** openai-java、anthropic-java、google-genai、Bedrock 和 OpenRouter4J 会连上一台按指令捣乱的服务器：每个 SDK 十种失败，每一种都必须识别出来。Spring AI 和 LangChain4j 也是同等待遇，包括中途断掉的流。
- **真实的服务商。** 有一个可选的在线测试，会把错误的密钥发给 OpenAI、DeepSeek、Mistral 和 Google，把已失效的模型名发给 OpenRouter。跑一次花费不到一美分。
- **小到可以通读。** 从 [`Run.java`](failover4j/src/main/java/de/entwicklertraining/failover4j/Run.java) 看起，那就是那个循环。

话虽如此，它仍是 0.1.0 版。1.0 之前 API 还可能变动，变了会写在[更新日志](CHANGELOG.md)里。

## 你可能想问

**为什么不用 Resilience4j 或 Failsafe？** 它们很好，只是对 LLM 一无所知。在它们眼里，429 就是 429。上面那张表得由你自己来写，而且每家服务商都要写一遍。如果你已经有一套用得顺手的 Resilience4j 配置，那就只拿走诊断部分：`Failure.of(exception).kind()` 可以单独使用。如果你需要客户端限流器，就把它们的放在 lambda *里面*用，配合得很好。

**LangChain4j 不是自带故障转移路由吗？** 有，在社区仓库里，目前是 beta。截至 2026 年 12 月（[文档](https://github.com/langchain4j/langchain4j/blob/main/docs/docs/integrations/model-router/model-router.md)），它遇到任何错误都会让模型进入冷却，包括你自己写错的请求，而且它说不出失败的原因。如果你只用 LangChain4j，而这对你已经够了，那就用它。

**OpenRouter 已经在替我切换服务商了。** 没错，而且你应该用这个功能。只是，当你在 OpenRouter 的余额用完时，谁来顶替 OpenRouter？

**我的工具会被执行两次吗？** 只要像上面的示例那样，把故障转移包在*模型*外面，就不会。如果包在整个智能体循环外面，第二次尝试就会把循环从头再跑一遍，工具也不例外。

**那 embedding 呢？** 只能在提供*同一个*模型的服务商之间切换。不同模型的向量无法相互比较，而且不会有任何异常提醒你。

[它刻意不做的事 →](docs/how-it-works.md#what-it-deliberately-does-not-do)（英文）

## 让你的智能体来接入

> *“阅读 github.com/hwalde/failover4j 里的 [SETUP_WITH_AGENT.md](SETUP_WITH_AGENT.md)，给我们的 LLM 调用加上故障转移。”*

这份指南是写给编码智能体的。它会让智能体找出你已有的重试逻辑，以及 `catch` 块里的每一处 `return false`。LLM 没有回答，不等于它说了“不”；藏着这个 bug 的项目，多得出人意料。

## 参与贡献

Failover4J 判断错了的错误信息，是你能发给我的最有价值的东西。把它贴到 [issue](https://github.com/hwalde/failover4j/issues) 里，它就会变成一个测试用例。其余内容见 [CONTRIBUTING.md](CONTRIBUTING.md)。

[MIT](LICENSE) · 作者 [Herbert Walde](https://entwickler-training.de)，教 Java 开发者用 LLM 构建应用。作者的其他项目：[OpenRouter4J](https://github.com/hwalde/OpenRouter4J)、[Freilauf](https://github.com/hwalde/freilauf)。
