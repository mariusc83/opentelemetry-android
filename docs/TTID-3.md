# TTID-3 Observe first draw per Activity window

Status: Proposed for approval. Size S. This is PR 3 of the app-launch vitals plan.
[Shared design](https://chatgpt.com/space/page_4b9ad776f8ac81919fc7bf44f44505a8)

## Outcome and scope

The launch coordinator will need a first-draw signal to tell when an eligible Activity
has drawn. The existing startup span ends around resume, which can occur before a window
is attached or ready to draw. Supply one internal signal per subscribed Activity window,
even when attachment or drawing is delayed. Destroying the Activity or shutting down
before delivery must suppress the signal and release the subscription.

Keep the observer and any lifecycle readiness hook in `instrumentation/applaunch-vitals`.
Limit this increment to the Activity's own window. Dialogs, earlier draws that occurred
before observation, framework-reported first frames, and display presentation are outside
the contract. Candidate selection, forwarding, launch expiry, duration and classification
belong to TTID-4. Event schema and encoding belong to TTID-5. SPI registration and
installation ownership, shutdown integration with RUM, and export belong to TTID-6.

## What exists today

- TTID-2's `LaunchActivityCallbacks` supplies creation via pre-create on API 29+ or
  create on API 23–28 and destruction on all supported APIs. Both the creation and
  process-start timestamps use the sleep-excluding `System.nanoTime()` domain. The
  SPI entry exists, with empty install and uninstall methods. [TTID-2](TTID-2.md) ·
  [Module documentation](../instrumentation/applaunch-vitals/README.md)
- The host exposes `OpenTelemetryRum.androidClock.now()` for epoch nanoseconds. Its
  monotonic method can use a different clock domain. The default `OtelAndroidClock`
  uses `SystemClock.elapsedRealtimeNanos()`, which includes deep sleep.
  [AndroidClock](../agent-api/src/main/java/io/opentelemetry/android/AndroidClock.kt) ·
  [OtelAndroidClock](../core/src/main/java/io/opentelemetry/android/OtelAndroidClock.kt)
- `peekDecorView()` can return null. AOSP's visible resume path can create the decor
  after Activity resume callbacks return, as seen on API 23 and API 29. Reading
  `getDecorView()` early can create the decor and affect window setup.
  [Window API](https://developer.android.com/reference/android/view/Window#peekDecorView()) ·
  [API 23 resume](https://github.com/aosp-mirror/platform_frameworks_base/blob/android-6.0.1_r1/core/java/android/app/ActivityThread.java#L2945) ·
  [API 29 resume](https://github.com/aosp-mirror/platform_frameworks_base/blob/android-10.0.0_r1/core/java/android/app/ActivityThread.java#L3985)
- `OnDrawListener` runs as the tree is about to draw. Android forbids adding or
  removing draw listeners during that dispatch. The existing slow-rendering listener
  uses `FrameMetrics` on API 24+ and deliberately excludes the first-draw frame.
  [OnDrawListener](https://developer.android.com/reference/android/view/ViewTreeObserver.OnDrawListener) ·
  [Slow rendering listener](../instrumentation/slowrendering/src/main/java/io/opentelemetry/android/instrumentation/slowrendering/PerActivityListener.kt)

## Proposed contract and lifecycle

The future owner gives an internal subscription the Activity window, an opaque candidate
token, the host `AndroidClock` and a sink. The subscription delivers a single immutable
value containing that exact token, `drawNs` from `System.nanoTime()` and `drawEpochNs`
from `AndroidClock.now()`. Both reads occur at the start of queued delivery after the
pending-state check. `drawNs` has an arbitrary signed origin and is for differences with
TTID-2 timestamps. `drawEpochNs` is for event time. The observer hands off the value
synchronously on the main thread. The sink must return promptly and contain its failures.

The caller owns one subscription per Activity window for that candidate and owns candidate
selection and retirement. A replacement Activity receives a fresh token. Resume and redraw
can advance an existing subscription but cannot create or reset one. The observer owns
the listeners and messages for its subscription. Test registration exercises these boundaries
in PR 3. No process-wide registry or production SPI wiring is needed here.

1. **Wait for decor.** Peek at subscription creation. While decor is absent, use a
   readiness signal from `LaunchActivityCallbacks.onActivityResumed` to recheck the same
   subscription. If still absent, queue at most one asynchronous front-of-queue probe
   for that resume dispatch so a standard window created in the remainder of the resume
   turn is visible before a subsequent traversal. A later resume can recheck an unresolved
   subscription. A window that stays decorless remains silent. Keep the existing creation
   timestamp and destruction callbacks intact. No callback replacement or recurring polling.
2. **Wait for attachment.** Once decor exists, subscribe to its attach state and check
   `isAttachedToWindow`. Register one draw listener on the live `ViewTreeObserver` of
   the attached decor. This avoids the pre-26 floating observer, which could lose a
   draw listener on attach. Track which observer owns the registration. If decor detaches
   before drawing, retire that registration and rearm on the next attachment using the
   current observer. Skip removal from a dead observer. Any removal deferred past
   reattachment targets the original listener, so it cannot remove the replacement.
3. **Queue one delivery.** The first valid `onDraw` claims the subscription and queues
   a single `Runnable` as an asynchronous `Message` with
   `Handler(Looper.getMainLooper()).sendMessageAtFrontOfQueue`. `Message.setAsynchronous`
   is available below the module's API 23 minimum. Later draw calls see pending or terminal
   state and do nothing. Delivery runs after dispatch returns, reads both clocks, marks
   the subscription complete and releases listeners before invoking the sink. This is a
   main-thread draw proxy whose timestamp includes the remainder of that main-thread turn.
   Later front-of-queue posts can overtake earlier ones. TTID-4 must use candidate identity
   to match a signal and treat draw chronology across subscriptions as unspecified.
   [Handler](https://developer.android.com/reference/android/os/Handler#sendMessageAtFrontOfQueue(android.os.Message)) ·
   [Message](https://developer.android.com/reference/android/os/Message#setAsynchronous(boolean)) ·
   [API 29 queue insertion](https://github.com/aosp-mirror/platform_frameworks_base/blob/android-10.0.0_r1/core/java/android/os/MessageQueue.java#L508)
4. **Cancel and release.** Destruction, including configuration replacement, cancels the
   matching subscription. Shutdown cancels every subscription owned by the caller.
   Cancellation marks the subscription terminal immediately on main, removes the exact
   pending probe and delivery callbacks, and is safe to repeat. It queues physical removal
   of any draw listener independently of delivery or layout because a caller may be inside
   another listener's draw callback. The cleanup targets the captured observer and listener.
   Release subscription references promptly and keep only what the queued cleanup needs.
   Stale callbacks stay inert. A claimed draw stays valid across detach until destruction,
   explicit cancellation or delivery. If enqueue fails, drop the sample, retire the
   subscription and run cleanup if the looper can still accept it.
   [API 29 draw dispatch guard](https://github.com/aosp-mirror/platform_frameworks_base/blob/android-10.0.0_r1/core/java/android/view/ViewTreeObserver.java#L673)

All lifecycle, attachment, draw, delivery and cancellation state belongs to the main
thread. A future off-main shutdown caller must marshal cancellation to main and define
shutdown completion after it runs. If main begins delivery first, cancellation cannot
retract the result. Process death can drop pending work. Missing decor, destruction and
cancellation yield no sample or app-facing error. There is no replay or retry after a
draw has been claimed. If a normal visible Activity is silent in later integration,
check that observation starts at creation and readiness is routed at resume, then use
the gated Activity test to isolate decor, attachment or draw. This internal increment
has no consumer migration, storage or runtime dependency change.

## Alternatives and research disposition

- **Adopt the shared plan's two clocks and asynchronous handoff.** The smallest viable
  baseline observes an already-attached decor with a one-shot draw listener and a
  cancellable queue message. It misses windows absent or unattached at creation. The
  readiness and attachment steps cover those cases with finite work per resume.
- **Reject synchronous delivery and pre-draw as a substitute.** Inline delivery runs
  inside draw dispatch and gives no cancellation interval after observation. A pre-draw
  callback can run for a traversal that another listener vetoes. Use pre-draw only to
  gate the fixture. A single synchronous decor lookup on resume can miss framework
  decor creation in the same turn. These are source-based constraints. No failed PR 3
  prototype or device run was supplied. [OnPreDrawListener](https://developer.android.com/reference/android/view/ViewTreeObserver.OnPreDrawListener)
- **Defer broader capture mechanisms.** Forcing decor creation can change the host's
  window setup. Retain the bounded resume probe over polling or Sentry's `Window.Callback`
  wrapper, which adds ownership and interoperability costs. Frame metrics would exclude
  API 23 and change the observation boundary. [Sentry 8.67.0](https://github.com/getsentry/sentry-java/blob/8.67.0/sentry-android-core/src/main/java/io/sentry/android/core/internal/util/FirstDrawDoneListener.java) ·
  [Frame metrics callback](https://developer.android.com/reference/android/view/Window.OnFrameMetricsAvailableListener)
- **Adopt attachment gating and cleanup independent of layout.** Firebase's attachment
  workaround supports waiting for a live, attached observer on API 23. Its global layout
  cleanup is insufficient when the window has no subsequent traversal. Adopt the queued
  cleanup used by Sentry with the registered observer/listener pair captured by this
  subscription. No new runtime dependency is needed. [Firebase draw listener](https://github.com/firebase/firebase-android-sdk/blob/master/firebase-perf/src/main/java/com/google/firebase/perf/util/FirstDrawDoneListener.java) ·
  [Sentry draw cleanup](https://github.com/getsentry/sentry-java/blob/8.67.0/sentry-android-core/src/main/java/io/sentry/android/core/internal/util/FirstDrawDoneListener.java#L103)
- **Preserve the two clock domains and leave cross-window ordering unspecified.** The
  research review confirmed that host monotonic time can include deep sleep and that
  front insertion permits later posts to overtake earlier ones. Keep epoch sampling
  independent and leave the render-to-delivery delay unmeasured. The future event can
  describe this timing as a main-thread draw proxy. [Android clocks](https://developer.android.com/reference/android/os/SystemClock)
- **Adapt the shared harness to the signal boundary.** Use a recording draw sink in
  PR 3. The shared `OpenTelemetryRumRule` observes emitted records and belongs with
  reporter or SDK integration coverage. Verify on device whether the post-resume probe
  sees framework-created decor before the fixture's first traversal on API 23 and API 29.
  If it misses, bring the ordering trace back to design before widening the readiness hook.

**Resource estimate.** Each pending window retains one subscription, one attachment
listener and at most one active draw listener. An unresolved resume can post one probe.
A claimed draw posts one delivery and reads two clocks. Cancellation may post one cleanup
for the active draw registration and scan the queue to remove pending callbacks. There is
no steady-state per-frame work after cleanup. The gap from `onDraw` to delivery depends on
the rest of traversal and queue scheduling. The device ordering test checks readiness.
PR 3 needs no startup benchmark unless it exposes a persistent listener or extra traversals.
The research estimate is two to four engineering days with API 23 and 29 emulators available,
mostly for the fixture and lifecycle coverage.

## Implementation and local acceptance

1. Add a test-only gated Activity and JUnit 4/AssertJ connected tests in the module's
   `src/androidTest/`. Use `AndroidJUnitRunner` and only the needed existing catalog
   dependencies, following [native-crash](../instrumentation/native-crash/build.gradle.kts).
   Keep the fixture in the test APK. Wire the adapter into a test-owned subscription and
   use controlled clock values. For standard resume, let the framework create decor
   without an early `setContentView`. Use a visibility gate for delayed attachment and
   a separate `OnPreDrawListener` gate for traversal. Use bounded waits for explicit
   milestones off main, release gates and unregister callbacks in test cleanup.
2. Start with the delayed-window test failing for missing delivery. Add the internal
   observer and readiness signal. Use the real Handler for queue ordering and in-dispatch
   cancellation. Use a focused controlled queue for destruction and shutdown routing,
   stale delivery and enqueue rejection. Keep listener cleanup observable and reuse the
   same Activity fixture and recording sink across the device cases.
3. Update the module README for the internal draw signal, its timing boundary and its
   cancellation semantics. No public guide, changelog entry or API dump is planned.

| ID | Observable requirement and local verification |
| --- | --- |
| AC1 | Verify readiness at separate milestones. For standard resume on API 23 and API 29, assert `peekDecorView()` is null before and after subscribing. On API 23 it remains null at the real application resume callback and becomes available to the bounded queued probe; on API 29 it is already available at that callback. Verify subscription readiness at the resume recheck or bounded queued probe before first traversal, then receive exactly one signal. In the gated attachment case, assert decor exists and `isAttachedToWindow` is false before explicitly attaching the Activity decor. After it attaches, verify a vetoed traversal still produces no signal. Open the draw gate and verify delivery on the first permitted draw. |
| AC2 | Verify timing and one-shot delivery on the real Handler. Record a fixture View's `onDraw(Canvas)` after tree-observer dispatch and queue an ordinary sentinel from an earlier draw listener in the same dispatch before the subscription queues delivery. Assert the fixture draw precedes both controlled clock reads, the sink receives the exact token and both expected nanosecond values on main, and delivery precedes the sentinel. Invalidate and redisplay the same window. Witness a further draw and verify there is still one signal and no owned draw or attach listener. |
| AC3 | Destroy a real gated Activity before first draw. Drain the queue and verify zero signals, no pending callbacks and release of its listeners. Reattach before the first draw in the delayed-window case to check that the old observer cannot report and the live one delivers once. |
| AC4 | Verify each cancellation or rejection boundary using the focused cases below. Every retired subscription ends with zero signals and zero clock reads. |
| AC5 | Existing module tests pass and `apiCheck` keeps the empty API baseline. Inspect the diff for unchanged SPI install and uninstall, default agent dependencies, and absence of emitted telemetry. Run repository formatting and checks. |

AC4 focused cases

- **Cancellation during draw dispatch.** On a real Activity, cancel from a fixture
  `OnDrawListener` that runs after the observer queues delivery. Verify listeners are
  removed once dispatch unwinds, without an exception or another layout pass.
- **Destruction and shutdown with pending delivery.** With delivery held in a controlled
  queue, destroy one candidate and verify other subscriptions remain active. Exercise
  shutdown with multiple pending subscriptions and verify they all retire. Check removal
  of the queued callbacks, repeat cancellation, and explicitly run a saved stale delivery
  to verify the terminal-state guard.
- **Enqueue rejection.** Have the controlled queue reject delivery while accepting
  cleanup. Verify the subscription retires, releases its listeners and posts no retry.

```sh
./gradlew :instrumentation:applaunch-vitals:connectedDebugAndroidTest
./gradlew :instrumentation:applaunch-vitals:testDebugUnitTest
./gradlew spotlessApply
./gradlew apiCheck check --stacktrace
```

Run the connected suite on an API 29 emulator, as in the repository's `connectedCheck`
job, and on an API 23 emulator for the minimum-SDK decor and queue path. Record the
results against the implementation commit. These checks cover Android window and main
queue behavior. They provide no measurement of presentation latency or export reliability.

## Approval and review

Before implementation, approve size S, AC1–AC5, the bounded resume probe, the first-draw
proxy sampled at delivery, and immediate cancellation with queued listener removal.
If the device gate invalidates the probe's readiness assumption, return to design with
the ordering trace before choosing a broader hook.
Request independent Android instrumentation review of the final candidate's window
ordering, clock domains and cancellation, and satisfy CODEOWNERS and automated review.
The proposed tier is Tier 2 for an internal, unwired increment. Only a human merges.
[Contributing](../CONTRIBUTING.md) · [CODEOWNERS](../.github/CODEOWNERS)

## Implementation and review checkpoint

The coordinator reported that both API 23 and API 29 reached the intended missing-delivery
assertion with the inert scaffold after the fixture view drew. Subsequent logs at the real
application resume callback showed `decorAbsent=true` on API 23 and `decorAbsent=false`
on API 29; both diagnostic probes reported decor present. The owner approved revised
AC1 (q3): readiness can occur at the resume recheck or bounded queued probe before first
traversal. The revised test retains both paths, verifies platform-specific callback
observations and expects one signal. The prior verified candidate is `c7d86953d2b6ba26d81e3da4e9da416f0fbdb90e`:
the coordinator's matching logs record module unit tests, repository `apiCheck`/`check`,
instrumentation APK assembly and four device cases passing on both API 23 and API 29.
Independent review identified evidence gaps in those tests, not a behavior change.

The implementation remains unwired. Focused tests cover clock/draw/sentinel ordering,
redraw one-shot behavior, detach/reattach stale registrations, real destruction before
draw, and pending-delivery destruction/shutdown routing. Rejection has a separate case;
accepted pending cancellation, stale delivery and idempotence share the lifecycle case.
Listener removal is asserted against captured registrations in unit coverage.
Review follow-up observes actual subscription queue operations through a
real `MainDrawQueue` delegate, requires delivery enqueue on the first permitted draw dispatch, and queues
the ordinary sentinel from a preceding listener in that same draw dispatch. Pre-draw
callbacks are not counted as draws because they can occur without a draw. It asserts pending delivery
inside cancellation, both clock counters and drained callbacks; focused unit evidence
asserts draw and attachment registration removal after completion and cancellation.
The coordinator verified this follow-up with formatting, repository `apiCheck`/`check`,
instrumentation APK assembly and all four strengthened device cases on each of API 23
and API 29 (`review-fix-03` logs). Independent re-review remains pending.
