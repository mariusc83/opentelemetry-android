# TTID-1: Opt-in app-launch vitals packaging

User-approved simplified scope: a resource-free instrumentation shell with module-level
real-discovery and lifecycle verification. Published-consumer fixtures, TestKit task
changes and CI wiring are excluded. Packaged-consumer and minified discovery proof
moves to TTID-6 integration; module tests do not establish that artifact boundary.

## Contract

Add `:instrumentation:applaunch-vitals`, automatically included by existing settings.
Use existing Android-library, KSP/AutoService and publishing conventions, following
thermal-style opt-in packaging. Coordinates are
`io.opentelemetry.android.instrumentation:applaunch-vitals:<project-version>` with
the conventional alpha/snapshot suffix. Production dependencies are implementation-only
android-instrumentation and agent-api. Keep it out of the default agent dependencies.

Internal `AppLaunchVitalsInstrumentation` has a JVM zero-argument constructor,
AutoService registration and name `applaunch-vitals`. Install/uninstall own no resources.
Existing loader/builders own discovery, suppression, installation and shutdown.
No alternate loader, manual service descriptor, production counters, test hooks, broad
keep rules, public API, manifest initializer, singleton, callbacks, timing, draw observation,
coordination or telemetry reporting. Existing startup/activity telemetry stays unchanged.
One build/shutdown per fresh host is covered; repeated shutdown idempotence is not promised.

## Revised acceptance and verification

| ID | Required evidence |
| --- | --- |
| AC1 | Automatic module inclusion, release AAR and conventional POM; inspect resolved dependencies and exact generated SPI entry in classes.jar. No settings/convention edits or new third-party dependencies. |
| AC2 | Module test discovers exactly one named provider through the real builder.instrumentationLoader.getAll(), with the exact implementation class name. No direct construction/registration. Published-consumer discovery is deferred to TTID-6. |
| AC3 | Source/dependency inspection confirms no default-agent opt-in. Separate absent-consumer classloading and runtime-graph proof are deferred to TTID-6. Suppression is not absence proof. |
| AC4 | Real SPI provider receives exactly one install at build, zero uninstall before shutdown, one uninstall after; context/RUM identity matches. Repeat in another fresh host. |
| AC5 | Exact-name suppression before build preserves discovery but skips both lifecycle calls, including shutdown. |
| AC6 | Empty public API; no initializer/callbacks/emission/default opt-in. README accurate; focused tests, formatting, apiCheck and full check pass. |

## Test and implementation decisions

The provider-free scaffold first requires an assertion failure (expected 1, actual 0);
environment failures do not count. Use an internal provider and generated SPI; never
promote implementation visibility or add production observation hooks to satisfy tests.

One parameterized Robolectric/JUnit 4 lifecycle test uses MockK constructor call-through,
AssertJ, exact counts and identity matchers. Reset interception between fresh hosts,
shut down on failure and restore the uncaught-exception handler. Disable signals and
network/screen attributes to isolate services/exporters without a live endpoint.
Preserve the generated empty API baseline. No build or test infrastructure changes
outside the module are needed for this simplified scope.

TTID-6 must verify present/absent published classpaths and minified loading. Any future
consumer test using builder/loader APIs needs explicit test dependencies on published
core and android-instrumentation: agent implementation dependencies do not expose them.
Check application runtime dependencies separately from augmented test classpaths.

## Validation and review

With JDK 21+ and an installed Android SDK, run:

```sh
./gradlew :instrumentation:applaunch-vitals:testDebugUnitTest
./gradlew :instrumentation:applaunch-vitals:assembleRelease :instrumentation:applaunch-vitals:generatePomFileForMavenPublication
./gradlew spotlessApply
./gradlew apiCheck check --stacktrace
```

Inspect generated SPI metadata, AAR/POM and default-agent dependencies. Record commands,
exact candidate head and results in review evidence; earlier results do not replace
verification of the revised candidate. No device or live telemetry endpoint is required.

Follow CONTRIBUTING and CODEOWNERS for the final scope: established instrumentation
without public API or build-infrastructure changes falls under Tier 2 (one approval).
Each candidate still requires independent Android instrumentation review and resolution
of automated findings. Only a human merges. Public API need requires a separate decision
and Tier 4/SIG review; substantive scope growth must be reviewed before implementation.

Recovery: remove the optional dependency or suppress before build. Construction stays
side-effect-free; existing loader/install error semantics remain unchanged. No migration,
resources, concurrency protocol or measured performance claim is introduced.
