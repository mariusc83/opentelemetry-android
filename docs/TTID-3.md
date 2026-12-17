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
   the attached decor. Track which observer owns the registration. If decor detaches before
   drawing, retire that registration and rearm on the next attachment using the current
   observer. Skip removal from a dead observer. Any removal deferred past reattachment
   targets the original listener, so it cannot remove the replacement registration.
3. **Queue one delivery.** The first valid `onDraw` claims the subscription and queues
   a single `Runnable` as an asynchronous `Message` with
   `Handler(Looper.getMainLooper()).sendMessageAtFrontOfQueue`. `Message.setAsynchronous`
   is available below the module's API 23 minimum. Later draw calls see pending or terminal
   state and do nothing. Delivery runs after dispatch returns, reads both clocks, marks
   the subscription complete and releases listeners before invoking the sink. This is a
   main-thread draw proxy whose timestamp includes the remainder of that main-thread turn.
   [Handler](https://developer.android.com/reference/android/os/Handler#sendMessageAtFrontOfQueue(android.os.Message)) ·
   [Message](https://developer.android.com/reference/android/os/Message#setAsynchronous(boolean))
4. **Cancel and release.** Destruction, including configuration replacement, cancels the
   matching subscription. Shutdown cancels every subscription owned by the caller. Cancel
   idempotently on main: mark terminal first, remove the exact pending probe and delivery
   callbacks, release listeners and references, and guard entry points against stale work.
   Draw-listener removal stays outside draw dispatch, including cancellation initiated
   by another draw callback. Defer physical removal when needed while keeping cancellation
   immediate and retaining only what cleanup needs. A draw already claimed stays valid
   across detach until destruction, explicit cancellation or delivery. If enqueue fails,
   drop the sample, retire the subscription and clean up where the main looper still runs.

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
  window setup. Polling indefinitely or wrapping `Window.Callback` adds work or competes
  with app code. Frame metrics would exclude API 23 and change the observation boundary.
- **Adapt the shared harness to the signal boundary.** Use a recording draw sink in
  PR 3. The shared `OpenTelemetryRumRule` observes emitted records and belongs with
  reporter or SDK integration coverage. Verify on device whether the post-resume probe
  sees framework-created decor before the fixture's first traversal on API 23 and API 29.
  If it misses, bring the ordering trace back to design before widening the readiness hook.

**Resource estimate.** Each pending window retains one subscription, one attachment
listener and at most one active draw listener. An unresolved resume can post one probe.
A claimed draw posts one delivery and reads two clocks. Removing a pending callback can
scan the main queue during cancellation. There is no steady-state per-frame work after
cleanup. The gap from `onDraw` to delivery depends on the rest of traversal and queue
scheduling. It has not been measured. The ordering test resolves the readiness uncertainty.
PR 3 needs no startup benchmark unless it exposes a persistent listener or extra traversals.

## Implementation and local acceptance

1. Add a test-only gated Activity and JUnit 4/AssertJ connected tests in the module's
   `src/androidTest/`. Use `AndroidJUnitRunner` and only the needed existing catalog
   dependencies, following [native-crash](../instrumentation/native-crash/build.gradle.kts).
   Keep the fixture in the test APK. Wire the adapter into a test-owned subscription and
   use controlled clock values. Use a visibility gate for attachment and a separate
   `OnPreDrawListener` gate for traversal. Use bounded waits for explicit milestones
   off main, release gates and unregister callbacks in test cleanup.
2. Start with the delayed-window test failing for missing delivery. Add the internal
   observer and readiness signal. Exercise the cancellation gap deterministically by
   holding the posted delivery in a controllable queue seam if needed. Cancel on main,
   check callback removal, then explicitly run the saved stale runnable to verify the
   state guard. Keep at least one device case on the real Handler path.
3. Update the module README for the internal draw signal, its timing boundary and its
   cancellation semantics. No public guide, changelog entry or API dump is planned.

| ID | Observable requirement and local verification |
| --- | --- |
| AC1 | Subscribe before decor is available and verify a peek does not create it. Exercise standard framework creation during resume and a window whose visibility delays attachment. Verify silence while unattached and while an attached traversal is vetoed. Open the gates and record exactly one draw. On API 23 and API 29, verify the readiness probe can observe framework-created decor in time. |
| AC2 | On the real Handler path, record a fixture draw marker, the sink invocation and an ordinary main-queue sentinel pending from that draw turn. Assert marker, delivery, sentinel order. Use distinct controlled clocks with reads observable after draw dispatch and compare the exact token and both nanosecond values. Invalidate and redisplay the same window and verify a subsequent draw occurs, with one delivered signal in total and no owned draw or attach registration left. |
| AC3 | Destroy a real gated Activity before first draw. Drain the queue and verify zero signals, no pending callbacks and release of its listeners. Reattach before the first draw in the delayed-window case to check that the old observer cannot report and the live one delivers once. |
| AC4 | When a draw has queued delivery, cancel before it runs through both the matching destruction and owner shutdown paths. Verify that pending work is removed, an explicitly run stale delivery reads neither clock nor calls the sink, and listeners are released. Repeat cancellation to establish idempotence. |
| AC5 | Existing module tests pass and `apiCheck` keeps the empty API baseline. Inspect the diff for unchanged SPI install and uninstall, default agent dependencies, and absence of emitted telemetry. Run repository formatting and checks. |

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

Before implementation, approve size S, AC1–AC5 and the readiness strategy, including
the bounded resume probe and the first-draw proxy sampled at delivery. No separate
product choice is needed unless the device test invalidates that readiness assumption.
Request independent Android instrumentation review of the final candidate's window
ordering, clock domains and cancellation, and satisfy CODEOWNERS and automated review.
The proposed tier is Tier 2 for an internal, unwired increment. Only a human merges.
[Contributing](../CONTRIBUTING.md) · [CODEOWNERS](../.github/CODEOWNERS)
