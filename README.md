# InputDestination stale-channel leak on Spring Framework 7.0+ context pause/resume

Minimal reproduction for a bug in `spring-cloud-stream-test-binder`'s `AbstractDestination`
(the shared base class of `InputDestination` and `OutputDestination`): Spring Framework
7.0 introduced support for pausing an inactive test `ApplicationContext` between test
classes instead of always fully closing it, and resuming it later when it's needed again.
When this pauses and later resumes a cached `@SpringBootTest` `ApplicationContext`, the
binder re-provisions every binding on resume
and calls `AbstractDestination#setChannel` again for each one — which unconditionally
*appends* the channel to an internal list instead of replacing the previous entry for
that same name. Each pause/resume cycle leaves one more stale entry behind.
`InputDestination#send(Message, String)` resolves the target channel by name via
`AbstractDestination#getChannelByName`, which returns the **first** match in that list —
so once stale duplicates pile up, a send can resolve to a channel that is no longer
correctly wired to the current consumer, silently losing the message with no exception
anywhere.

## Project layout

- `TestChannelBinderStaleBugApplication` — a trivial Spring Cloud Function `Consumer<String>`
  bound to `receive-in-0`, plus a `MessageLog` bean that records every payload the
  consumer function observes.
- `AbstractConsumerTest` — shared `@SpringBootTest` base: before sending, reflectively
  inspects `AbstractDestination`'s private `channels` list and logs how many entries
  exist for `receive-in-0.destination`; then sends exactly one message via
  `InputDestination` and asserts the consumer observed it exactly once.
- `FlavorA1Test` / `FlavorA2Test` / `FlavorA3Test` — three subclasses sharing the
  identical `@TestPropertySource(properties = "repro.context-flavor=A")`, so Spring's
  test-context cache treats all three as the **same** cached
  `MergedContextConfiguration`.
- `FlavorB1Test` / `FlavorB2Test` — two subclasses sharing a *different*
  `@TestPropertySource(properties = "repro.context-flavor=B")` value, forcing a
  **different** cached context.
- `src/test/resources/junit-platform.properties` forces `@Order`-based class ordering, so
  the test classes always run in this exact sequence: **A1, B1, A2, B2, A3**.

That ordering is the crux of the repro: every time execution moves from a flavor-A test
to a flavor-B test (or vice versa), Spring's test-context cache must switch the "active"
context — which, since 7.0.3, means the previously active context gets **paused**
(not destroyed) so it can be **resumed** later. Context A is paused after `FlavorA1Test`,
resumed for `FlavorA2Test`, paused again, resumed for `FlavorA3Test`, and so on.

## Expected result (bug reproduced)

```
./mvnw test
```

```
Tests run: 1, Failures: 0 -- FlavorA1Test   (fresh context, 1 channel entry)
Tests run: 1, Failures: 0 -- FlavorB1Test   (fresh context, 1 channel entry)
Tests run: 1, Failures: 0 -- FlavorA2Test   (context A resumed, now 2 channel entries)
Tests run: 1, Failures: 0 -- FlavorB2Test   (context B resumed, now 2 channel entries)
Tests run: 1, Failures: 0 -- FlavorA3Test   (context A resumed again, now 3 channel entries)

Tests run: 5, Failures: 0
```

All 5 tests pass, but the leak is visible directly in the logs — the same destination
name accumulating channel entries in `InputDestination` on every resume:

```
[FlavorA1Test] channel 'receive-in-0.destination' has 1 entrie(s) in InputDestination, 1 total channels registered
[FlavorB1Test] channel 'receive-in-0.destination' has 1 entrie(s) in InputDestination, 1 total channels registered
[FlavorA2Test] channel 'receive-in-0.destination' has 2 entrie(s) in InputDestination, 2 total channels registered    <- should be 1
[FlavorB2Test] channel 'receive-in-0.destination' has 2 entrie(s) in InputDestination, 2 total channels registered    <- should be 1
[FlavorA3Test] channel 'receive-in-0.destination' has 3 entrie(s) in InputDestination, 3 total channels registered    <- should be 1
```

In this minimal repro the accumulated duplicates happen to reference the same underlying
channel object, so no test fails here — but in a larger test suite with more bindings
and more context churn, the duplicate entries can point to genuinely different,
no-longer-wired channel instances, causing `InputDestination#send(...)` to silently
deliver to a dead channel and the consumer to never observe the message at all.

## Confirming the workaround

Disabling the pause feature (restoring the pre-7.0 always-fully-close behavior for
evicted/inactive test contexts) means each context generation gets its own fresh
`InputDestination`, so entries can no longer accumulate across resumes. The
`spring.test.context.cache.pause` property used to disable it below was only added in
Spring Framework 7.0.3 ([gh-36117](https://github.com/spring-projects/spring-framework/issues/36117)) --
on 7.0.0--7.0.2, pausing could not be disabled this way, though the leak itself would
still reproduce since pausing was unconditional on those versions.

```
./mvnw test -Dspring.test.context.cache.pause=never
```

```
[FlavorA1Test] channel 'receive-in-0.destination' has 1 entrie(s) in InputDestination, 1 total channels registered
[FlavorB1Test] channel 'receive-in-0.destination' has 1 entrie(s) in InputDestination, 1 total channels registered
[FlavorA2Test] channel 'receive-in-0.destination' has 1 entrie(s) in InputDestination, 1 total channels registered
[FlavorB2Test] channel 'receive-in-0.destination' has 1 entrie(s) in InputDestination, 1 total channels registered
[FlavorA3Test] channel 'receive-in-0.destination' has 1 entrie(s) in InputDestination, 1 total channels registered

Tests run: 5, Failures: 0
```

## Root cause

- `AbstractDestination#setChannel(SubscribableChannel)` always does
  `this.channels.add(...)`, with no check for an existing entry with the same bean name.
  `AbstractDestination#getChannelByName` then iterates the list front-to-back and returns
  the **first** match, which after any pause/resume cycle is the **oldest**, potentially
  stale, entry rather than the current one.
- `TestChannelBinderProvisioner#provisionConsumerDestination` calls
  `InputDestination#setChannel` every time a binding is provisioned — including every
  time the binder re-provisions bindings on context resume — with no deduplication on
  the caller side either.
- This was safe for years because, prior to Spring Framework 7.0, a test
  `ApplicationContext` had exactly two states: active, or fully destroyed. Destroying a
  context also discarded the channel bean and the `InputDestination`/`OutputDestination`
  beans together, so a stale entry could never survive past a single context's lifetime.
  Spring Framework 7.0 introduced a third state — paused-but-alive, kept around for
  cheap resumption — and `AbstractDestination` was never updated to drop entries that no
  longer correspond to a live context generation.

## Environment

- Spring Boot: 4.0.7
- Spring Cloud: 2026.0.0 (spring-cloud-stream 5.1.0, spring-cloud-stream-test-binder
  5.1.0, spring-cloud-function 5.1.0)
- Spring Framework: 7.0.8 (the leak requires Spring Framework 7.0+, which introduced
  context pausing; disabling pausing via `spring.test.context.cache.pause=never` to
  confirm the workaround requires 7.0.3+, which is when that property was added)
- JDK: 25
