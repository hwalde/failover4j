# How it works

```text
call(…)
 └─ for every route, in your order
     ├─ blocked?  → next route
     ├─ run your lambda on a virtual thread, with a time limit
     ├─ worked?   → done
     └─ failed    → why?
         ├─ waiting may help      → wait, ask the same route again (twice at most)
         ├─ somebody else may help → leave the route out if it is to blame, next route
         └─ nobody can help        → throw the original exception
 └─ nobody answered
     ├─ ask the routes that are only cooling down once more
     ├─ patience set? → wait, start over
     └─ AllRoutesFailedException
```

The code follows this picture: [`Run`](../failover4j/src/main/java/de/entwicklertraining/failover4j/Run.java) is a single
call, [`Classifier`](../failover4j/src/main/java/de/entwicklertraining/failover4j/Classifier.java) answers "why?",
[`Health`](../failover4j/src/main/java/de/entwicklertraining/failover4j/Health.java) remembers.

## Decisions, and what they cost

**A route is any object, and the call is a lambda.** Earlier versions had a provider interface with an input and an output
type. Every use case needed a class for every provider, and every use case had its own memory of who was down. Now there is
a single instance for the whole application. The price: Failover4J does not know your request, so you have to tell it
how many tokens you expect, and it cannot translate parameters.

**Exceptions are read, not registered.** You do not have to tell the library which exception means what. The price is
reflection and a list of phrases that has to be maintained. If a provider changes its wording, the status still decides,
which is right most of the time.

**Two limits instead of one.** A limit per attempt without a total one means your user waits for the sum. A total one without
a limit per attempt means the first provider uses it up alone.

**An attempt that only got the rest of the total time does not count against the route.** It never had a fair chance.

**One failure is not an outage.** Under load one call in a thousand fails for no particular reason. If others got
their answer from the same route in the meantime, it stays available, and only the unlucky call moves on. With five failures in the last
twenty calls it is no accident any more (two, if your account or the model is the problem). If the provider names a time to
wait, that counts at once.

**The original exception for your own mistakes.** Your `catch (BadRequestException e)` keeps working. Because your code ran
on another thread, the place of the call is attached as a suppressed exception.

**`AllRoutesFailedException` has no default value next to it.** There is no `callOrElse(false)`, on purpose.

## What it deliberately does not do

- **Limits per second, or fair shares for your customers.** It counts requests and tokens per minute and route, that is all.
  For more use Resilience4j or Bucket4j inside the lambda.
- **Catching `Error`s.** An `OutOfMemoryError` or a `NoClassDefFoundError` is not a provider's failure, it reaches you directly.
- **Load balancing and routing by price or difficulty.** The order is yours. `withRoutes` changes it per task.
- **Continuing an answer in the middle of a stream.** Two models do not write one sentence.
- **Translating prompts between providers.** The adapters move options, that is all.
- **A gateway.** If several applications in several languages need the same, look at LiteLLM or OpenRouter.
