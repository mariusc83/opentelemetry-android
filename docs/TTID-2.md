# TTID-2: Process-start clock and Activity lifecycle signals

## Outcome and scope

Give the future TTID coordinator a process-start estimate it can subtract from a first-draw
timestamp, plus the creation and destruction facts for each observed Activity instance.
Keep the clock, manifest provider and callback adapter in `:instrumentation:applaunch-vitals`.
TTID-3 owns draw observation, TTID-4 owns eligibility and cold/warm classification,
TTID-5 owns event encoding, and TTID-6 owns SPI installation, teardown and packaged
consumer verification. TTID-2 adds no telemetry, default-agent dependency, host API,
or change to existing startup and Activity instrumentation.

Size **S** covers the existing opt-in module. Its SPI shell and empty public API stay
unchanged. Existing activity spans time SDK startup, and the host Android clock includes
deep sleep. This module uses the sleep-excluding `System.nanoTime()` for duration inputs.
TTID-3 will separately sample the host's epoch clock at draw.
[Host clock](../core/src/main/java/io/opentelemetry/android/OtelAndroidClock.kt) ·
[Android clocks](https://developer.android.com/reference/android/os/SystemClock)

## Contract

### Process start

The provider takes `fallbackNs = System.nanoTime()` on entry to `onCreate()`. At API 24+
it reads `Process.getStartUptimeMillis()` and samples `SystemClock.uptimeMillis()` and
`System.nanoTime()` adjacently. Project the uptime age into the draw clock domain:

```text
ageMs = sampledUptimeMs - processStartUptimeMs
projectedNs = sampledNanoTime - ageMs * 1_000_000
providerGapNs = fallbackNs - projectedNs
```

Require `0 <= processStartUptimeMs <= sampledUptimeMs` and a representable conversion to
nanoseconds. Compare timestamps by signed differences of nearby readings, since raw
`nanoTime()` values may be negative and wrap. Accept only `0 <= providerGapNs <= 10_000_000_000`,
including both endpoints. Use `fallbackNs` on API 23 or if any validation fails. Keep
the API 24 call behind the platform guard. This bound compares process start with provider
startup. The Activity eligibility window belongs to TTID-4.

Publish a single immutable `Long?` in process-local memory, atomically on the first
successful provider initialization. Readers see either the chosen timestamp or `null`
before publication. Repeated initialization preserves the first value. Each new process
starts with empty memory. Treat `null` as unavailable if the provider is removed, disabled,
or absent from the Activity's process. Passing that absence to TTID-4 preserves its
authority over classification. Repeated reads can see a later publication. There is no
scheduled retry or install-time substitute.

### Manifest and authority

Declare an internal Kotlin `ProcessStartProvider` with the public JVM no-arg constructor
Android needs, under the module's implementation package. Use the fully qualified class
name and `${applicationId}.otel.applaunchvitals.process-start` authority. Set
`android:exported="false"` and `android:grantUriPermissions="false"`. Use the host's
default process and normal provider ordering, with no custom `android:process` or
`initOrder`. `onCreate()` publishes the estimate and returns success. Data access
methods reject calls with `UnsupportedOperationException`. The provider retains no Context
and performs no I/O, SDK initialization or callback registration.

Android starts the manifest component independently of SPI suppression, including in an
app that packages the artifact without building RUM. Suppression still controls SPI
installation. No code should rely on ordering relative to other providers, or on this
provider running in secondary or direct-boot contexts. The design relies on normal
application startup for early capture. [Provider manifest](https://developer.android.com/guide/topics/manifest/provider-element) ·
[Provider lifecycle](https://developer.android.com/reference/android/content/ContentProvider#onCreate()) ·
[Application lifecycle](https://developer.android.com/reference/android/app/Application#onCreate())

### Activity adapter

Implement `Application.ActivityLifecycleCallbacks` directly to avoid adding a dependency
on `services` for its `DefaultingActivityLifecycleCallbacks` helper. An internal sink
receives `created(activity, createdNs)` synchronously at `onActivityPreCreated` for API
29+ and at `onActivityCreated` for API 23–28. Guard the two entry points by SDK level so
the normal API 29+ callback pair produces one signal. `createdNs` is sampled at callback
entry from the same `System.nanoTime()` source. Below 29, creation is observed at the
Activity's `super.onCreate()` dispatch. Forward `destroyed(activity, changingConfigurations)`
from `onActivityDestroyed` on all supported APIs, reading `Activity.isChangingConfigurations`
at dispatch. Carry the Activity instance as identity and keep no Activity references in
the adapter. A configuration replacement has its own identity and creation signal.
[Activity callbacks](https://developer.android.com/reference/android/app/Application.ActivityLifecycleCallbacks) ·
[Configuration-change flag](https://developer.android.com/reference/android/app/Activity#isChangingConfigurations())

Android dispatches these callbacks on the main thread. The adapter does no queuing,
deduplication of manually replayed framework calls, or tracking that could affect a
future registration. The sink must return promptly and handle its own failures without
throwing into Activity dispatch. In this PR the adapter is exercised through a test-owned
registration. TTID-6 owns exactly one register/unregister pair per installed instance,
and must initialize before creation for first-launch coverage. No replay of earlier
activities or synthetic destruction on process death is available.

## Tradeoffs, compatibility and recovery

- Provider-only timing drops all pre-provider work. SPI install is later still. The API 24+
  projection recovers the earlier interval, while API 23 uses provider capture.
- **Failure and recovery.** An invalid projection still supplies the fallback and creates
  no app-facing error. The fallback can undercount by the interval before the provider
  runs. An absent provider supplies no process time. For unexpected absence, inspect the
  merged manifest for a removal, disabled component, or different process. If packaging
  causes a manifest conflict or launch regression, remove the optional artifact or roll
  back this change and restart the app process. SPI suppression cannot undo manifest startup.
  There is no schema, persisted state, or consumer code migration.
- **Resource estimate.** One extra provider instantiation on app startup, one process-local
  scalar, and a fixed number of in-process clock reads. The adapter adds one clock read
  per observed creation once wired. Projection has millisecond input granularity and
  scheduling skew between adjacent samples. The 10-second check is a plausibility bound,
  and supplies no sub-millisecond accuracy guarantee. If review hinges on manifest startup
  overhead, compare paired cold launches on one device with and without the provider,
  holding the application and host setup fixed. Provider cost has not been measured.

## Implementation and local acceptance

1. Add the controlled clock cases and the API 28/29 lifecycle tests in the module's
   `src/test/kotlin` tree. Confirm intended assertions fail against the missing behavior
   once the test seams compile. Reuse JUnit 5 for the clock matrix, JUnit 4/Robolectric
   and AssertJ for Android boundaries, and the module's existing dependencies.
2. Add the internal projection and one-time provider publication. Add the manifest and
   check the built component declaration and class. Isolate provider test state using
   the Robolectric sandbox or a fresh instance of the internal value holder. Keep the
   existing SPI shell intact.
3. Add the adapter, verify the observable callback facts via a real Robolectric Activity
   lifecycle, and update the module README for early capture, suppression, process limits
   and the absence of emitted telemetry. No changelog or upgrade-guide change is proposed
   for this internal step of the development feature.

| ID | Observable requirement and local evidence |
| --- | --- |
| AC1 | `ProcessStartClockTest` proves the projection used on API 24+ using a draw clock with a deliberately distinct uptime origin and verifies the equality and 10-second endpoints. Exercise a negative nanoTime origin and nearby samples across Long wrap. Test one nanosecond outside either bound, future process uptime, unrepresentable conversion, API 23 without invoking the platform uptime supplier, and stable projected process start as simulated wall and sleep-inclusive clocks advance. Rejected cases return the original provider value. |
| AC2 | `ProcessStartProviderTest` exercises Android-style provider construction and publication in Robolectric on SDKs 23 and 24, verifying unavailable state before capture and a stable first value after reinitialization with changed samples. Inspect the release AAR manifest for one named, non-exported provider, the authority placeholder and lack of URI grants or process override. Verify that `classes.jar` has its JVM no-arg constructor. This checks the library artifact. The merged, minified app boundary belongs to TTID-6. |
| AC3 | `LaunchActivityCallbacksTest` registers the adapter on Robolectric's Application and drives an Activity on SDKs 28 and 29. Use a fixture marker around `super.onCreate()` to distinguish phases and assert one creation with the same Activity identity and controlled monotonic time. Exercise normal destruction and configuration recreation, asserting false and true respectively on the destroyed instance, and a distinct creation identity for the replacement. Unregister the test callback in cleanup. If Robolectric cannot faithfully model the recreation flag, use a controlled flag on a fixture Activity for the adapter assertion and record that evidence limit. |
| AC4 | Run the existing SPI tests alongside the new cases. Inspect the diff and Android Agent runtime dependencies for continued opt-in, no SPI lifecycle wiring and no changes to existing telemetry. Verify the empty API baseline and run formatting and repository checks. |

Run with JDK 21+ and the repository's configured Android SDK.

```sh
./gradlew :instrumentation:applaunch-vitals:testDebugUnitTest --tests '*ProcessStartClockTest' --tests '*ProcessStartProviderTest' --tests '*LaunchActivityCallbacksTest'
./gradlew :instrumentation:applaunch-vitals:testDebugUnitTest :instrumentation:applaunch-vitals:assembleRelease
unzip -p instrumentation/applaunch-vitals/build/outputs/aar/applaunch-vitals-release.aar AndroidManifest.xml
./gradlew :android-agent:dependencies --configuration releaseRuntimeClasspath
./gradlew spotlessApply
./gradlew apiCheck check --stacktrace
```

Extract `classes.jar` from the final release AAR into a temporary directory. Run
`javap -classpath <path-to-classes.jar> <provider-class-from-manifest>` and inspect its
constructor. Resolve the AAR path from the assemble output if its filename differs.
Preserve the empty `.api` file. Record results against the implementation head. Robolectric
and AAR inspection do not establish device accuracy, Android package-manager ordering,
or minified startup. Real consumer validation remains in TTID-6.

## Research review

Independent research found no blocking design issue. AC1 now exercises a negative
clock origin and wraparound explicitly. AC2 now covers provider startup on SDKs 23
and 24 to exercise the platform guard. AC1 retains the project plan's requirement
to demonstrate that wall and sleep-inclusive clock changes leave the result unchanged.
Provider startup overhead and consumer packaging remain unverified.

## Approved scope and review

- Approved size S, AC1–AC4 and implementation scope.
- Approved the manifest startup side effect even under suppression, with default process
  and ordering. The approved result is nullable when the provider is unavailable, including
  API 24+ where the estimate otherwise lacks the agreed validation reference.
- Tier 3 applies because the manifest introduces automatic
  app-start execution, with two approvals and at least one day after the last significant
  update. Require independent Android instrumentation review of the clock domain, API
  guards, lifecycle boundary and manifest, plus CODEOWNERS and resolution of automated
  findings on the final candidate. Only a human merges. [Contributing](../CONTRIBUTING.md) ·
  [CODEOWNERS](../.github/CODEOWNERS)
