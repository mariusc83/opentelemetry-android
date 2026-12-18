# TTID-4 Resolve TTID in the launch coordinator

Proposed for approval. Size **M**, with an estimated 280–430 changed implementation
and test lines in `instrumentation/applaunch-vitals`. This is PR 4 of the
[shared TTID design](https://chatgpt.com/space/page_4b9ad776f8ac81919fc7bf44f44505a8).

## Outcome and scope

Resolve one time-to-initial-display (TTID) measurement for each eligible launch that
reaches a valid first draw. A routing Activity that disappears before drawing can hand
off the launch to its destination. The destination supplies the draw timestamps, and
the launch keeps its original start and cold/warm classification.

This increment adds an internal coordinator with a recording sink in tests. TTID-5
owns event encoding and semantic conventions. TTID-6 owns real callback registration,
SPI lifetime and shutdown wiring, packaged consumer tests and export. Hot starts,
framework-reported first frames, pre-install draw capture, and changes to existing
startup and Activity spans are outside PR 4.

## What exists today

- `ProcessStartTime.nanos` publishes a nullable process-local start estimate. On API
  24+ the provider projects uptime into `System.nanoTime()` with a 10-second
  plausibility bound. API 23 uses provider-entry time. The coordinator's 10-second
  eligibility window is a separate comparison between Activity creation and the
  published estimate. An absent provider can leave the estimate unavailable.
  [TTID-2](TTID-2.md) · [ProcessStartProvider.kt](../instrumentation/applaunch-vitals/src/main/kotlin/io/opentelemetry/android/instrumentation/applaunchvitals/ProcessStartProvider.kt)
- `LaunchActivityCallbacks` supplies creation at pre-create on API 29+ and create on
  API 23–28, resume for readiness, and destruction with `isChangingConfigurations`.
  It supplies no foreground transition, destination or replacement identity. The
  existing `AppStart` span is tied to instrumentation startup and ends around resume.
  [LaunchActivityCallbacks.kt](../instrumentation/applaunch-vitals/src/main/kotlin/io/opentelemetry/android/instrumentation/applaunchvitals/LaunchActivityCallbacks.kt) ·
  [AppStartupTimer.kt](../instrumentation/activity/src/main/java/io/opentelemetry/android/instrumentation/activity/startup/AppStartupTimer.kt) ·
  [ActivityTracer.kt](../instrumentation/activity/src/main/java/io/opentelemetry/android/instrumentation/activity/ActivityTracer.kt)
- `FirstDrawSubscription` owns one window observation and delivers a one-shot
  `FirstDrawSignal(token, drawNs, drawEpochNs)` on main. The existing API 23 device
  evidence showed decor absent during resume, so preserve the bounded readiness probe.
  Queued delivery can be cancelled and front-of-queue insertion leaves cross-window
  ordering unspecified. These are TTID-3 constraints. The SPI shell still registers
  no callbacks and there is no prior coordinator implementation in this checkout.
  [TTID-3](TTID-3.md) · [FirstDrawSubscription.kt](../instrumentation/applaunch-vitals/src/main/kotlin/io/opentelemetry/android/instrumentation/applaunchvitals/FirstDrawSubscription.kt)

## Proposed contract

An internal `LaunchCoordinator` consumes the existing `LaunchActivitySink` callbacks
and `FirstDrawSignal`. Its collaborators are the nullable process timestamp reader,
an internal Activity predicate, a draw-subscription factory with resume and cancel
operations, a monotonic clock and delayed expiry scheduler, and a synchronous
measurement sink. Use the existing `FirstDrawSubscription` operations for the draw
boundary. Keep the seams internal and exercise them with fakes. A future installer
will supply the real adapters. Propose admitting every Activity instance seen by
the adapter in its application process by default, with the predicate evaluated once
at creation. Creation is observed before window readiness and can include a router
that never attaches. The eligibility test does not require decor, focus or task-root
status. An excluded Activity contributes neither a live identity nor a candidate.

The coordinator owns all launch state on the main thread. Track live eligible Activities
by instance identity through destruction. Keep one pending launch with a frozen
`startNs` and `startType`, one expiry callback and active draw candidates. Use a fresh
opaque token for each subscription. Keep launch identity for expiry callbacks, and
match draw tokens only against candidates of the current pending launch. The draw
observer retains authority over window readiness, listener cleanup and the two clock
reads. The coordinator hands off one immutable internal value with three fields:

| Field | Contract |
| --- | --- |
| `durationNs: Long` | `drawNs - startNs`, in `0..60_000_000_000` inclusive. Compute signed differences of nearby monotonic readings in the `System.nanoTime()` domain, including across `Long` wrap. |
| `firstDrawEpochNs: Long` | Copy the accepted signal's `drawEpochNs` verbatim. It is the host epoch-clock sample at delivery. |
| `startType` | Internal enum with `COLD` and `WARM`. The classification comes from opening the pending launch. |

`TtidMeasurement` carries scalar values only. TTID-5 can encode them without Activity
references, timing policy, wall-clock subtraction or another clock read.

### State transitions

| Input | Coordinator behavior |
| --- | --- |
| First qualifying creation with no pending launch or live eligible Activity | Consume the coordinator's one cold opportunity. If process start is available and `createdNs - processStartNs` is in `0..10_000_000_000` inclusive, open cold with the process timestamp. Otherwise open warm with `createdNs`, including when the estimate is missing or ahead of creation. Once consumed, later independent launches are warm even within ten seconds of process start. |
| Additional eligible creation during a pending launch | Add a candidate to the same launch and leave its start, classification and expiry unchanged. This covers the destination being created on either side of router destruction. If both subscriptions are live, the first valid delivery wins. With live eligible Activities and no pending launch, track the creation without subscribing. This excludes navigation after a launch and returning to an existing instance. |
| Resume or destroy | Resume only advances the matching subscription's decor probe. Destroy removes the live identity and retires its candidate before cancelling the subscription. If the last candidate is destroyed before valid delivery, keep the pending launch until another eligible creation or expiry. Unknown or repeated destroys and repeated creates of a live instance have no effect. |
| Configuration destruction | Cancel the old subscription as on any destruction. Remember the most recent configuration-destroyed eligible component through the next eligible creation. An immediately following eligible creation of the same component is a replacement, including when the live set was empty. While a launch is pending it may complete that launch with a fresh token. With no pending launch it cannot start one. Consume the marker on that creation or on an intervening different eligible creation. |
| First-draw delivery | Ignore a token outside the current launch before consulting its timestamps. A negative duration drops and retires that candidate, leaving other or later candidates eligible until expiry. A duration above 60 seconds expires the launch. For a valid duration, clear pending state, invalidate its tokens and cancel remaining subscriptions and expiry before handing the result to the sink. Duplicates and stale callbacks stay inert even during a reentrant sink call. |
| Expiry or shutdown | Expiry clears the pending launch and cancels all its candidates, even when no Activity draws. Keep live identities on expiry so a delayed resume or navigation cannot start a second launch. A later eligible creation after the live set becomes empty can open warm. Shutdown is terminal and idempotent on main, clearing live identities, the replacement marker and all pending work. |

### Timing and failure behavior

Measure the 60-second limit from the selected start, even for cold and forwarded
launches. Check pending age at eligible creation before adding a new candidate and
check duration against the matching draw's sampled `drawNs`. The delayed expiry
callback rechecks elapsed monotonic time and the launch identity. Schedule for the
first representable scheduler tick strictly beyond 60 seconds, rounding delay up for
a millisecond scheduler. If a wake arrives early or at equality, reschedule only the
remaining interval. This keeps the upper endpoint valid and avoids retaining a stalled
window indefinitely. Callbacks are serialized on main, so a completed expiry cannot
be undone by a queued draw. Timer rejection retires the launch and its subscriptions
without retry. Other launches can proceed on later qualifying creation.

Rotation matching is deliberately limited to the next eligible creation and component
identity. The current adapter has no exact replacement identifier. If a replacement
never arrives, a subsequent creation of the same component can be suppressed once.
Interleaved components can also hide a replacement. Review this heuristic before
implementation and check real replacement ordering in TTID-6. More precise matching
would require an additional lifecycle fact, whose reliability would need evidence.

Dropped measurements produce no app-facing error. The sink is a prompt, non-throwing
handoff contract. A completed launch is never retried, including if a future sink
fails; TTID-5 owns containment at the reporter boundary. Main-thread shutdown finishes after invalidating tokens and requesting cancellation.
The observer may remove the listener on a subsequent main-queue turn. Process death discards all pending state. There is no
persistence or migration. For a missing measurement in later integration, reproduce
the signal sequence and check eligibility, creation timing, candidate cancellation and
whether the accepted draw would exceed the limit. Use the existing gated-window test
if the lifecycle trace reaches resume without a draw signal.

## Alternatives and evidence

- Measuring each new Activity from creation to first draw is the smallest baseline.
  It measures warm creation but would lose the process start on routing handoffs and
  count ordinary navigation. One pending launch with frozen start and token-scoped
  candidates accounts for both. Tracking only one window until its destruction would
  miss a destination that draws before that callback. Observing overlapping candidates
  during the pending launch covers this ordering without choosing a window by timestamp.
- Expiry only on lifecycle and draw input would use less machinery but leave an idle
  subscription attached until another signal or shutdown. One deadline per launch is
  enough to release it. Reuse the established clocks and window observer. The existing
  resume span and a synchronous decor lookup cannot supply the needed draw boundary.
- The shared design sets the classification and duration limits and the three-field
  handoff. This proposal supplies policy for overlapping draws, expiry cleanup and
  rotation where that design leaves details open. The research review confirmed the attribution limits below.

**Resource estimate.** One pending launch, one delayed callback, one live identity per
eligible Activity, and at most one draw subscription per candidate. Cancellation work
is proportional to concurrent candidates and uses the existing listener cleanup. No
polling, blocking I/O or new dependency is planned. Counts in the fake-signal tests
verify bounded scheduling and release. A separate benchmark is unnecessary for this
unwired increment. If real wiring exposes persistent subscriptions or unusual overlap,
measure live observers and main-queue work during that scenario in TTID-6.

## Research decisions

- Keep first-valid delivery. A router that draws first can win. If a router
  disappears without drawing, the next eligible Activity can inherit the pending
  start even if it is unrelated. A stopped eligible instance can prevent a new
  warm launch while it remains live. The adapter supplies no destination or
  foreground identity. Cold and warm describe this detector's classification.
  [Android startup behavior](https://developer.android.com/topic/performance/issues/launch-time)
- Keep the one-creation rotation heuristic for PR 4, subject to approval. Add
  coverage for an interleaved Activity consuming the marker and an abandoned
  replacement suppressing a later same-component launch once. Validate real
  replacement ordering in TTID-6.
  [Android configuration changes](https://developer.android.com/guide/topics/resources/runtime-changes)
- Adopt immediate invalidation and cancellation requests with deferred physical
  listener removal. Cancelled callbacks cannot deliver. The timer guarantees
  cleanup when main can run, and its delay can stretch during deep sleep. Queue
  scans also contribute to cancellation cost.
  [Android Handler](https://developer.android.com/reference/android/os/Handler)
  [Android draw listener removal](https://developer.android.com/reference/android/view/ViewTreeObserver#removeOnDrawListener(android.view.ViewTreeObserver.OnDrawListener))

## Implementation and local acceptance

1. Start with `LaunchCoordinatorTest` and the minimum internal scaffold needed to
   compile it. Use fake lifecycle and draw inputs, a controlled monotonic clock and
   scheduler, and a recording sink. Feed a cold router, destroy it before draw, create
   the destination, deliver its draw, then replay a saved router callback. Require the
   first run to reach the intended missing or incorrect measurement assertion.
2. Implement eligibility, start selection, candidate ownership and one-shot delivery.
   Add deadline, rotation and shutdown handling. Use targeted JUnit 5 table cases and
   AssertJ for boundary checks, with MockK Activity identities where needed. Drive the
   expiry callback and replays explicitly, with no sleeps or exporter fixture.
3. Update the module README for the coordinator and its internal measurement contract.
   Keep the development-stage README's telemetry status accurate. No changelog or
   upgrade-guide update is proposed for this unwired increment.

| ID | Observable requirement and local evidence |
| --- | --- |
| AC1 | The first fake-signal test records exactly `TtidMeasurement(destinationDrawNs - processStartNs, destinationDrawEpochNs, COLD)`. Use distinct process, router-create, destination-create, destination-draw and epoch values. Assert the router subscription was cancelled and its saved callback has no effect after completion. Add the overlap ordering in both directions before router destruction and verify cancellation of the losing subscription. Exercise an abandoned router followed by an eligible Activity and verify the pending start is reused within the deadline. |
| AC2 | Table-drive first eligible creation at ages `0`, `10s`, `10s + 1ns`, `-1ns` and with no process estimate. Assert exact start arithmetic and type. Include a filtered creation before the eligible one, and an independent warm relaunch after all tracked Activities are destroyed, still within ten seconds of process start. |
| AC3 | For matching draws, verify `-1ns`, `0`, `60s` and `60s + 1ns` relative to the selected start, using a distinct epoch value. Include nearby readings across signed `Long` wrap. Check that forwarding near expiry does not reset the deadline. Fire expiry at the boundary and after it, verify cancellation even with no draw, and observe a subsequent warm launch. A stale draw and stale expiry callback must leave that new pending launch intact. Exercise an early wake and verify the remaining delay. Check that rejection of either initial scheduling or rescheduling clears pending state and requests cancellation. |
| AC4 | Destroy with configuration change before draw and complete the same pending launch through its replacement. Rotate directly after completion and observe no new launch. Exercise an intervening different component, which consumes the marker, and an abandoned replacement, which suppresses a later same-component creation once. Resume a live Activity repeatedly and verify it only advances an existing subscription, with no new launch after completion or expiry. While a live Activity remains after completion, ordinary navigation cannot create another measurement. |
| AC5 | Replay a retired token while its successor is pending, then duplicate the winning draw. Assert zero results before the winning delivery and one afterward. Replay draw and timer callbacks after idempotent shutdown. Verify cancellation requests and cleared state before sink notification by having the recording sink synchronously replay the winning token. |
| AC6 | Run the focused and module tests, repository formatting and `apiCheck`/`check`. Inspect the candidate diff for the empty public API baseline and absence of SPI registration changes, new dependencies, default-agent wiring and telemetry. The module README describes the internal handoff. |

Run with JDK 21+ and the repository Android SDK. Record results against the implementation
commit, including the first failing assertion. TTID-3 supplies the existing Android
observer coverage. Device routing, SPI shutdown and live export checks belong to TTID-6.

```sh
./gradlew :instrumentation:applaunch-vitals:testDebugUnitTest --tests '*LaunchCoordinatorTest'
./gradlew :instrumentation:applaunch-vitals:testDebugUnitTest
./gradlew spotlessApply
./gradlew apiCheck check --stacktrace
```

## Approval and review

Before implementation, approve size M, AC1–AC6 and the proposed scope, including the attribution and rotation limits. Confirm the
default Activity predicate, the empty-live-set rule for new warm launches, first-valid
delivery across overlapping candidates, the same-component rotation heuristic and the
active expiry policy with inclusive limits. Confirm that TTID-5 can consume the three
measurement fields directly. The design plus the estimated 280–430 implementation and test lines could exceed
the repository's roughly 500-line PR limit. Check the combined diff early. If needed,
bring back a smaller design artifact or a split for approval while keeping coverage
of distinct failure paths.

Propose Tier 3 for the launch state and lifecycle policy, with two approvals and at
least one day after the last significant update. Require fresh independent Android
instrumentation review on each changed candidate head, focused on eligibility and
rotation, token ownership, cancellation and both clock domains. Satisfy CODEOWNERS
and resolve automated review threads. Only a human merges.
[Contributing](../CONTRIBUTING.md) · [CODEOWNERS](../.github/CODEOWNERS)
