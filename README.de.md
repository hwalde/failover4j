<h1 align="center">Failover4J</h1>

<p align="center"><a href="README.md">English</a> · <a href="README.zh-CN.md">中文</a> · <b>Deutsch</b></p>

<h3 align="center">Failover ist eine <code>for</code>-Schleife.<br>Schwer ist das <i>Warum</i>.</h3>

<p align="center">Failover4J findet heraus, warum dein LLM-Aufruf gescheitert ist, und reagiert passend. Deinen Client behältst du.<br>
Java 21 · Kern ohne Abhängigkeiten · MIT</p>

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/images/failover-de-dark.svg">
  <img alt="Vier gescheiterte LLM-Aufrufe und wie Failover4J reagiert: 503, noch einmal fragen, dann wechseln. 429 ohne Guthaben, wechseln und eine Mail schicken. 200 mit unbrauchbarer Antwort, dem nächsten Modell sagen, was falsch war. 400, aufhören." src="docs/images/failover-de-light.svg">
</picture>

```java
Failover<String> models = Failover.of("deepseek/deepseek-v4-flash-0731", "openai/gpt-6-luna");

String answer = models.call(model -> ask(model, "Welche Flüge gehen heute nach München?"));
```

Eine *Route* ist ein Modell oder ein Anbieter, in der Form, die dein Code braucht. Hier ist es einfach ein Name. `ask` ist
dein Code. Darin steckt Spring AI, LangChain4j, OpenRouter4J, ein offizielles SDK oder ein einfacher `HttpClient`.
So aufgerufen bekommt Failover4J deine Anfrage nie zu sehen. Es schaut sich nur an, was zurückkommt.

Leg die Antwort zuerst in eine Variable. `System.out.println(models.call(...))` kompiliert nicht („reference to println is
ambiguous“): Java kann sich nicht zwischen `String` und `char[]` entscheiden.

**[Sieh dir sieben Arten zu scheitern an, ohne Schlüssel →](#sieben-arten-zu-scheitern-ohne-schlüssel)**

## Diese Schleife hast du wahrscheinlich schon selbst geschrieben

```java
for (var model : models) {
    try { return ask(model, prompt); } catch (Exception e) { log.warn("nächster", e); }
}
```

An dem Tag, an dem ein Anbieter ausfällt, funktioniert sie. Dann kommen die anderen Tage:

- **`429`, und du wartest.** Nur hieß dieser 429 „kein Guthaben mehr“. Da kannst du bis Weihnachten warten.
- **`400`, und du wechselst.** In deinem Parameter war ein Tippfehler. Jetzt haben ihn drei Anbieter abgelehnt, und im Log
  sieht es aus, als wären alle drei ausgefallen.
- **`200`, und du freust dich.** Das JSON hört in der Mitte auf.
- **Zehn Minuten lang gar nichts.** Das ist das voreingestellte Zeitlimit der SDKs von OpenAI und Anthropic.
- **Es wurde gewechselt, und niemand hat es gemerkt.** Der Schlüssel ist seit drei Wochen abgelaufen. Du erfährst es aus der
  Rechnung des teuren Ersatzmodells.

Alles landet im selben `catch`-Block, und jedes Mal wäre eine andere Reaktion richtig. Das ist die ganze Idee dieser
Library: **Erst fragen, warum. Dann reagieren.**

## Was wann passiert

| Was ist schiefgegangen? | Wie sieht es aus? | Was tut Failover4J? | Wird die Route gesperrt? |
|---|---|---|---|
| Limit erreicht | `429` | wartet so lange, wie `Retry-After` sagt, oder wechselt, wenn das mehr als 5 s sind | kurz |
| Anbieter gestört | `500`, `503`, `529`, Verbindung weg | fragt noch zweimal und wartet jedes Mal etwas länger, dann wechselt es | 1 min, verdoppelt sich bis 15 |
| Anbieter hängt | nichts | bricht den Aufruf ab und wechselt | 1 min, verdoppelt sich bis 15 |
| Anbieter zu langsam | `200`, irgendwann | misst die Tokens pro Sekunde *(auf Wunsch)* | 1 min, verdoppelt sich bis 15 |
| Dein Konto beim Anbieter | `401`, `402`, `403` und `429` ohne Guthaben | wechselt sofort und **gibt dir einmal Bescheid** | bis behoben, prüft alle 15 min |
| Modell abgeschaltet | `404`, „not a valid model ID“ | wechselt sofort und **gibt dir einmal Bescheid** | bis behoben, prüft alle 15 min |
| Chatverlauf zu lang | `400`, `413` | fragt das nächste Modell, vielleicht passt bei ihm mehr hinein | nein |
| Modell kann es nicht | keine Tools, keine Bilder | fragt das nächste Modell | nein |
| Modell weigert sich | Inhaltsfilter | fragt das nächste Modell | nein |
| Antwort taugt nichts | `200`, leer, kaputtes JSON, deine eigene Prüfung | sagt dem nächsten Modell, was falsch war | nein |
| **Deine Anfrage ist falsch** | `400` | **hört auf** und wirft deine ursprüngliche Exception | nein |

Der Bescheid steht als `ERROR` in deinem Log. Mit `onAlert` wird eine Mail daraus oder was immer du liest. Du
bekommst ihn auch, wenn gar niemand mehr antwortet.

Die letzte Zeile ist wichtiger, als sie aussieht. Sperrst du einen Anbieter wegen deines eigenen Tippfehlers, fehlt er auch
allen anderen Benutzern.

Am Statuscode allein erkennst du diese Fälle nicht. Deshalb liest Failover4J auch den Text. Anthropic meldet ein leeres
Guthaben als `400`. Gemini meldet einen falschen Schlüssel als `400`, und sein ganz normales Limit pro Minute heißt dort „You
exceeded your current quota, please check your plan and billing details“. Das klingt nach leerem Konto und ist keins.
[Alle Gründe und woran sie erkannt werden (englisch) →](docs/failures.md)

## Sieben Arten zu scheitern, ohne Schlüssel

Du brauchst JDK 21 und Maven. Die Demo spielt die Anbieter nur nach: kein Netz, kein Schlüssel, keine Kosten. Der erste Build
lädt die Abhängigkeiten herunter.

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

## Was machst du, wenn …?

Drei Beispiele für den Anfang. Jedes ist eine Datei, die sich selbst erklärt, ohne Schlüssel läuft und die du kopieren kannst:

- [… der Anbieter ausfällt?](failover4j-examples/src/main/java/de/entwicklertraining/failover4j/examples/situations/WhenTheProviderIsDown.java) Noch einmal versuchen, wechseln und zurückkommen, wenn es vorbei ist.
- [… dein API-Key abgelaufen ist?](failover4j-examples/src/main/java/de/entwicklertraining/failover4j/examples/situations/WhenYourApiKeyExpired.java) Deine Nutzer merken nichts. Wer sagt es dann dir?
- [… dir die Antwort nicht gefällt?](failover4j-examples/src/main/java/de/entwicklertraining/failover4j/examples/situations/WhenYouDoNotLikeTheAnswer.java) Ablehnen und dem nächsten Modell sagen, warum.

```bash
mvn -q -pl failover4j-examples exec:java -Dexample=situations.WhenYourApiKeyExpired
```

[Etwas anderes? Finde deine Situation oder deinen Client (englisch) →](failover4j-examples/README.md)

## Mit dem, was du schon hast

> Failover4J liegt noch nicht auf Maven Central. Bis zum ersten Release bringt `mvn install -DskipTests` in
> einem Checkout die Version `0.1.0` in dein lokales Repository.

```xml
<dependency>
    <groupId>de.entwicklertraining</groupId>
    <artifactId>failover4j</artifactId>          <!-- oder failover4j-spring-ai, failover4j-langchain4j -->
    <version>0.1.0</version>
</dependency>
```

**Spring AI.** Das Failover *ist* ein `ChatModel`. Dein `ChatClient`, Tools, Advisors und Streaming bleiben, wie sie sind.

```java
ChatClient chat = ChatClient.create(FailoverChatModel.of(openAi, anthropic));
```

In Spring Boot, mit den Startern beider Anbieter:

```java
@Bean
@Primary
ChatModel chatModel(OpenAiChatModel openAi, AnthropicChatModel anthropic) {
    return FailoverChatModel.of(Failover.<ChatModel>builder()
            .route("gpt", openAi)
            .route("claude", anthropic)
            .attemptTimeout(Duration.ofSeconds(15))    // voreingestellt sind 2 Minuten
            .totalTimeout(Duration.ofSeconds(30))
            .build());
}
```

```yaml
spring.ai.openai.chat.max-retries: 0                   # das macht schon Failover4J
spring.ai.anthropic.max-retries: 0
```

Jeder `ChatClient.Builder`, den du dir geben lässt, hat jetzt einen Ersatz in der Hinterhand. Über das Modell entscheiden die
Routen: Ein Modellname in der Anfrage wird ignoriert, mit einer Warnung im Log. Braucht eine Stelle ein bestimmtes Modell, lass
dir dort zum Beispiel das `OpenAiChatModel` geben.

**LangChain4j.** Das Failover *ist* ein `ChatModel`, und ein `StreamingChatModel` gibt es auch.

```java
Assistant assistant = AiServices.create(Assistant.class, FailoverChatModel.of(openAi, anthropic));
```

**OpenRouter4J.** Die Route ist der Name des Modells.

```java
String answer = models.call(model -> client.chat().completion()
        .model(model).addMessage("user", question).execute().assistantMessage());
```

**Ohne SDK.** Die Route ist ein eigenes Record, und ein einziger Aufruf macht aus einer schlechten Antwort eine Exception, die
Failover4J versteht.

```java
String json = llm.call(endpoint -> HttpFailureException.check(http.send(request(endpoint), ofString())).body());
```

**openai-java, anthropic-java, google-genai, AWS Bedrock.** Einfach im Lambda aufrufen.

> **Schalte die Wiederholungen deines Clients ab**, meistens mit `maxRetries(0)`. Sonst multiplizieren sie sich:
> 4 Versuche dort mal 3 hier sind 12, und dein Nutzer wartet auf alle.

[Alle Anbindungen, und wo dieser Schalter sitzt (englisch) →](docs/integrations.md)

## Wenn eine Zeile nicht reicht

```java
Failover<ChatModel> llm = Failover.<ChatModel>builder()
        .route("deepseek", deepseek, o -> o.account("openrouter"))
        .route("haiku", haiku, o -> o.account("openrouter"))     // gleicher Schlüssel: Guthaben leer heißt für beide leer
        .route("claude", claude)                                 // und jemand, der OpenRouter ersetzen kann
        .attemptTimeout(Duration.ofSeconds(20))                  // ein einzelner Versuch
        .totalTimeout(Duration.ofSeconds(45))                    // alle zusammen
        .onAlert(alert -> mail.send("ich@example.com", alert.message()))
        .build();
```

**Eine Antwort ablehnen und dem nächsten Modell sagen, warum.** Mit den `ChatModel`-Adaptern reicht eine Zeile. Das
nächste Modell bekommt die Antwort und deinen Einwand zu sehen:

```java
ChatModel model = FailoverChatModel.of(openAi, anthropic)
        .withCheck(response -> UnusableAnswerException.throwIf(count(response) != 3, "erwartet 3 Ideen"));
```

Mit `Failover` selbst entscheidest du, wo der Grund steht:

```java
List<String> ideas = models.call((model, attempt) -> {
    var answer = parse(ask(model, prompt + attempt.feedback().map(why -> "\nSo nicht: " + why).orElse("")));
    UnusableAnswerException.throwIf(answer.size() != 3, "erwartet 3 Ideen, erhalten " + answer.size());
    return answer;
});
```

**Streamen.** Bis zum ersten Token darf jeder einspringen. Danach kann es niemand mehr, denn dein Benutzer hat schon einen
halben Satz gelesen. `commit` markiert diesen Moment. Verspätete Tokens eines Modells, das schon aufgegeben wurde, kommen nie
durch, und schließt dein Benutzer den Browser, bekommt nicht der Anbieter die Schuld.

```java
models.call((model, attempt) -> stream(model, prompt, token -> attempt.commit(() -> print(token))));
```

**Wissen, was los ist.** `llm.status()` für deine Statusseite, `onEvent` für deine Metriken und eine Exception, die dir alles
erzählt, wenn niemand antwortet:

```text
AllRoutesFailedException: No route answered within 3.3 s:
  deepseek  UNAVAILABLE: HTTP 500 Internal error (2 times)
  claude    ACCOUNT: HTTP 401 invalid x-api-key
  gpt       UNAVAILABLE: HTTP 500 Internal error (2 times)
```

[Alle Einstellungen mit ihren Vorgaben (englisch) →](docs/configuration.md) · [Rezepte: Batch-Jobs, Metriken, gemeinsamer
Zustand im Cluster, Failover testen (englisch) →](docs/recipes.md)

## Woher es kommt, und wie du es nachprüfst

Das hier ist mein dritter Anlauf. Der erste läuft bis heute in einer Anwendung von mir, die an 25 verschiedenen Stellen ein
LLM fragt. Von ihm stammt der größte Teil der Tabelle oben. Der zweite wollte alles können: Datenbank, Rate-Limits für den
ganzen Cluster, Tokenizer, ein Schema für Thinking-Budgets. Fertig geworden ist er nie.

Diese Version macht nur eine Sache, und wie gut, kannst du nachprüfen:

- **Mehr als 200 Tests** laufen bei jedem Push, ohne einen einzigen Anbieter zu fragen. Wo Zeit eine Rolle spielt, läuft
  eine simulierte Uhr.
- **Ein Sturm.** 2.000 Aufrufer gleichzeitig bei jedem Build, während zwei von drei Anbietern mehrmals pro Sekunde wechseln
  zwischen ausgefallen, überlastet, stumm, gesperrt und Unsinn. Der dritte ist gesund, also darf höchstens einer von
  10.000 Aufrufen ohne Antwort bleiben. Mit 10.000 Aufrufern auf einem Laptop waren es fünf von fast zwei Millionen.
- **Echte SDKs, die wirklich scheitern.** openai-java, anthropic-java, google-genai, Bedrock und OpenRouter4J laufen gegen
  einen Server, der auf Kommando Fehler liefert: je zehn Arten, und jede muss erkannt werden. Spring AI und LangChain4j werden
  genauso geprüft, samt Streams, die mittendrin abreißen.
- **Echte Anbieter.** Ein Live-Test, den du einschalten kannst, schickt falsche Schlüssel an OpenAI, DeepSeek, Mistral und
  Google und tote Modellnamen an OpenRouter. Ein Durchlauf kostet weniger als einen Cent.
- **Klein genug zum Lesen.** Fang mit
  [`Run.java`](failover4j/src/main/java/de/entwicklertraining/failover4j/Run.java) an, das ist die Schleife.

Es bleibt trotzdem Version 0.1.0. Bis 1.0 kann sich die API noch ändern, und das [Changelog](CHANGELOG.md) sagt dir dann, wie.

## Was du dich vielleicht fragst

**Warum nicht Resilience4j oder Failsafe?** Beide sind gut, und beide wissen nichts über LLMs. Für sie ist ein 429 ein 429. Die
Tabelle oben müsstest du selbst schreiben, für jeden Anbieter. Hast du mit Resilience4j schon etwas, das dir gefällt, nimm nur
die Diagnose: `Failure.of(exception).kind()` funktioniert auch allein. Anfragen und Tokens pro Minute zählt Failover4J
selbst mit, für alles Feinere nimm sie *im* Lambda.

**LangChain4j hat doch selbst einen Failover-Router?** Ja, als Beta im Community-Repository. Stand Dezember 2026
([Dokumentation](https://github.com/langchain4j/langchain4j/blob/main/docs/docs/integrations/model-router/model-router.md)) sperrt er ein Modell nach jedem Fehler, auch nach deiner eigenen falschen Anfrage, und warum etwas gescheitert ist, unterscheidet er nicht.
Wenn du nur LangChain4j benutzt und dir das reicht, nimm ihn.

**OpenRouter wechselt doch schon für mich.** Stimmt, und das solltest du nutzen. Nur: Wer ersetzt OpenRouter, wenn dort dein
Guthaben leer ist?

**Laufen meine Tools dann doppelt?** Nicht, wenn das Failover um das *Modell* liegt, wie in den Beispielen oben. Legst du es um
eine ganze Agentenschleife, beginnt ein zweiter Versuch wieder von vorn, samt Tools.

**Und Embeddings?** Wechsle nur zwischen Anbietern *desselben* Modells. Vektoren verschiedener Modelle kann man nicht
vergleichen, und keine Exception sagt es dir.

[Was es absichtlich nicht tut (englisch) →](docs/how-it-works.md#what-it-deliberately-does-not-do)

## Lass es deinen Agenten einbauen

> *„Lies [SETUP_WITH_AGENT.md](SETUP_WITH_AGENT.md) in github.com/hwalde/failover4j und baue Failover in unsere LLM-Aufrufe
> ein.“*

Die Anleitung ist für Coding-Agenten geschrieben. Sie lässt deinen Agenten nach Wiederholungen suchen, die es schon gibt, und
nach jedem `return false` in einem `catch`-Block. Ein LLM, das nicht geantwortet hat, hat nicht „Nein“ gesagt. Dieser Fehler
steckt in erstaunlich vielen Projekten.

## Mitmachen

Am meisten hilfst du mir mit einer Fehlermeldung, die Failover4J falsch versteht. Kopier sie in ein
[Issue](https://github.com/hwalde/failover4j/issues), dann wird ein Testfall daraus. Der Rest steht in
[CONTRIBUTING.md](CONTRIBUTING.md) (englisch).

[MIT](LICENSE) · von [Herbert Walde](https://entwickler-training.de), der Java-Entwicklern beibringt, mit LLMs zu bauen. Seine
anderen Projekte: [OpenRouter4J](https://github.com/hwalde/OpenRouter4J),
[Freilauf](https://github.com/hwalde/freilauf).
