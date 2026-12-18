# App-launch Vitals

Status: development

This optional module measures app-launch time to initial display (TTID).
It is discovered automatically when its artifact is present and is not bundled with
the Android Agent. Initialize the host in Application.onCreate before Activity creation.

## Installation

Add the artifact using the same version as your Android Agent:

```kotlin
implementation("io.opentelemetry.android.instrumentation:applaunch-vitals:LATEST_VERSION")
```

No bytecode weaving or manual provider registration is required.

## Configuration

Suppress it before initializing the agent using the existing DSL:

```kotlin
instrumentations {
    suppressing("applaunch-vitals")
}
```

Core users can call `OtelRumConfig.suppressInstrumentation("applaunch-vitals")`
before building RUM. Suppression skips install and uninstall; discovery still occurs.

## Telemetry

The internal `VitalsReporter.reportTtid` submits one INFO `device.app.mobile.vital` log per
completed measurement through the host Logs API, with `app.launch.vital.name=ttid`,
`app.launch.vital.duration_ns` as a Long, and `start.type=cold|warm`. The timestamp
is the epoch sample at queued delivery after draw dispatch; duration uses the
monotonic sample at that delivery. This is a draw-delivery proxy, not presentation
time. WARM includes the fallback when the first launch has no usable cold process
timestamp (missing, in the future, or over ten seconds before Activity creation).

The reporter takes a scoped host Logs logger, preserves ambient span context and also works without a span or
session. Synchronous host RuntimeExceptions produce a `java.util.logging` warning
without measurement values or exception messages; there is no retry or acknowledgement.
Host filtering, disabled Logs, export failure or process death can yield no exported
record. Check host Logs configuration and processor/exporter diagnostics; recovery
applies to future observations. Installed launches use the host Logs configuration.
Existing startup and activity instrumentation is unchanged.

## Early process capture

Packaging this artifact starts a non-exported provider in the default application
process, even when SPI installation is suppressed or RUM is never built. It records
one process-local monotonic process-start estimate: projected process uptime on
API 24+ when plausible, otherwise provider-entry time. The value is unavailable
before publication or when the provider is removed, disabled, or absent from the
Activity process. No ordering relative to other providers is assumed.

One registered Activity adapter forwards creation, resume readiness and destruction facts. A caller-owned first-draw subscription
waits for decor and attachment, rechecks at resume (with one bounded asynchronous
front-of-queue probe if decor is absent), and reports once after draw dispatch returns.
Delivery samples `System.nanoTime()` for durations and the host epoch clock for event
time. This is a main-thread draw proxy, not a presentation timestamp; ordering across
windows is unspecified. The owner cancels on Activity destruction or shutdown, which
suppresses pending delivery and queues listener removal independently of layout.
All subscription operations run on main. Provider overhead and packaged consumer startup
are not measured.

An internal launch coordinator resolves a scalar `TtidMeasurement` containing
monotonic duration, the accepted draw's epoch sample, and cold/warm classification.
It preserves the start across routing Activities, accepts the first valid delivery,
and expires pending launches strictly after 60 seconds. Its owner supplies the draw
subscription adapter, main-thread expiry scheduler, clocks and synchronous sink.
Cancellation invalidates tokens before notifying the installed reporter.

Attribution is limited by the lifecycle facts: a drawing router can win, an unrelated
Activity can inherit an abandoned pending launch, and a stopped live Activity can
prevent a warm launch. Rotation suppression matches only the next eligible creation's
component; abandoned and interleaved replacements can be misidentified. Installed lifecycle
replacement ordering and export validation require the remaining TTID-6 consumer checks.


## Shutdown

One installation/uninstallation per host and sequential fresh hosts are supported.
Registration is synchronous, including off-main initialization; earlier Activities are
not replayed. A missing Application warns and skips installation. Uninstall closes
callback/emission admission and unregisters before cleanup. Main-thread shutdown cancels
pending launches directly; off-main shutdown posts cleanup without waiting. Drain main
and later listener-removal turns before assuming physical observer retirement. A rejected
cleanup post warns once: admission stays closed but physical cleanup is not guaranteed.
An emission admitted before close may enter the reporter after SDK shutdown and be lost.
There is no blocking export acknowledgement or retry. Suppression skips callbacks but
leaves provider capture; removing the dependency and restarting also removes the provider.
