# TTID-1: Opt-in app-launch vitals packaging

User-approved design: **M**, AC1–AC6, Tier 3. Baseline:
`5521ea507b53098b9846be8acd487501748192b3`. Coordinator-managed Waypoint:
`558a05c1-3686-4da4-becd-ad5c0c185c71` (Build and Test).
Original approved document SHA256:
`e3ab92a14e917ed92c7629652f314051426a3be41cd3262c3a57217eab72cdc3`.
This condensed contract preserves the approved scope; execution history stays in run artifacts.

## Contract and architecture

Add only `:instrumentation:applaunch-vitals`, automatically included by existing settings.
Use existing Android-library/KSP/AutoService and publishing conventions, thermal-style
opt-in packaging, and coordinates
`io.opentelemetry.android.instrumentation:applaunch-vitals:<project-version>`
with the conventional alpha/snapshot suffix. No separate version or default-agent dependency.
Production dependencies: implementation-only android-instrumentation and agent-api.

Internal `AppLaunchVitalsInstrumentation` has a JVM zero-argument constructor,
AutoService registration and name `applaunch-vitals`. Install/uninstall are resource-free.
The existing real loader and builders own discovery, suppression, installation and shutdown.
No alternate loader, manual service descriptor, production counters, test hooks, broad keep
rules, public API, manifest initializer, singleton, callbacks, timing, draw observation,
coordination or telemetry reporting. Existing startup/activity telemetry stays unchanged.
TTID-2 through TTID-6 retain those later responsibilities, including minified discovery.
One build/shutdown per fresh host is covered; repeated shutdown idempotence is not promised.

## Acceptance and verification

| ID | Required local evidence |
| --- | --- |
| AC1 | Automatic module inclusion, release AAR and conventional POM; inspect resolved dependencies and exact generated SPI entry in classes.jar. No settings/convention edits or new third-party dependencies. |
| AC2 | Present published-artifact consumer discovers exactly one named provider through builder.instrumentationLoader.getAll(), with the exact implementation class name. No direct construction/registration. |
| AC3 | Separate absent consumer discovers zero, Class.forName fails, and application runtime graph rooted in android-agent excludes the optional module. |
| AC4 | Real SPI provider receives exactly one install at build, zero uninstall before shutdown, one uninstall after; context/RUM identity matches. Repeat in another fresh host. |
| AC5 | Exact-name suppression before build preserves discovery but skips both lifecycle calls, including shutdown. |
| AC6 | Empty public API; no initializer/callbacks/emission/default opt-in. README accurate; focused tests, dedicated consumer task, formatting, apiCheck and full check pass. |

## Research decisions and test sequence

1. Start with module scaffold and name-only real-loader assertion; require expected 1,
   actual 0 assertion failure before provider coding. Environment errors do not count.
2. Add internal provider. Prove generated SPI, loading and constructor interception
   before fixtures. A visibility/interception limitation returns to coordinator; never
   expose API or add production observation hooks to compensate.
3. One parameterized Robolectric/JUnit 4 lifecycle test uses MockK constructor call-through,
   AssertJ, exact counts and identity matchers. Reset interception between fresh hosts,
   shut down on failure and restore the uncaught-exception handler. Disable signals and
   network/screen attributes to isolate services/exporters without a live endpoint.
4. One TestKit runner copies a minimal pinned consumer into separate temporary builds
   for absent/present classpaths. Both use published android-agent plus **testImplementation
   core and android-instrumentation**, since agent implementation dependencies do not
   expose these APIs. Only present adds the optional application dependency. Check the
   application runtime graph separately from the augmented test graph. Forward the explicit
   expected-presence property into the test JVM; suppression cannot simulate absence.
5. Reuse consumer tooling/catalog/repository pins, explicitly configure JUnit 4/Robolectric.
   Complementary class filters isolate appLaunchVitalsDiscoveryTest and
   minSupportedVersionsTest; inspect each selected test report. Keep check independent
   of Maven Local. CI invokes the dedicated task after publication.

Coordinator-confirmed red: tests=1, failures=1, errors=0, expected 1 but was 0
(`run/coordinator-red-i1-sdk.log` and XML). Coordinator-confirmed module milestone:
2 cases, 0 failures; assembleRelease and apiCheck succeeded, generated baseline empty,
release classes.jar has the exact provider SPI entry (`run/coordinator-module-i3.log`
and XML). Packaged consumer present/absent cases and runtime graphs passed, as did
spotlessApply, publication, apiCheck and full check --stacktrace. The consumer task
selected only its runner; a test dry run confirmed the minimum-version task selects
only its original runner. CI and human review remain pending.

## Commands, review and recovery

Use JDK 21+ for repository Gradle, installed Android SDK and consumer JDK from catalog.
Run focused module test, assembleRelease, generatePomFileForMavenPublication;
then publishToMavenLocal and :gradle-integration-test:appLaunchVitalsDiscoveryTest.
Verify both task selection reports; run spotlessApply, apiCheck and full check --stacktrace.
Capture exact candidate head and results. Preserve signing policy and hooks.

Tier 3: two approvals and at least one day after the last significant update; independent
Android approver review of each candidate, plus requested build/publishing expertise.
Resolve automated findings; only a human merges. Public API need or substantive growth
beyond ~500 lines returns to coordinator (API would require Tier 4/SIG review).
Recovery: remove optional dependency or suppress before build; constructor remains
side-effect-free. Existing loader/install error semantics remain unchanged. No migration,
resources, concurrency protocol or measured performance claim is introduced.
