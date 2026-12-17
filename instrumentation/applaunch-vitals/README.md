# App-launch Vitals

Status: development

This optional module provides the app-launch vitals instrumentation lifecycle shell.
It is discovered automatically when its artifact is present and is not bundled with
the Android Agent. Install and uninstall currently own no resources or callbacks.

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

None yet. This module does not measure launch timing, observe drawing, or emit
spans, logs or metrics. Existing startup and activity instrumentation is unchanged.

## Early process capture

Packaging this artifact starts a non-exported provider in the default application
process, even when SPI installation is suppressed or RUM is never built. It records
one process-local monotonic process-start estimate: projected process uptime on
API 24+ when plausible, otherwise provider-entry time. The value is unavailable
before publication or when the provider is removed, disabled, or absent from the
Activity process. No ordering relative to other providers is assumed.

An internal Activity adapter forwards creation, resume readiness and destruction facts
but is not yet registered by the instrumentation. A caller-owned first-draw subscription
waits for decor and attachment, rechecks at resume (with one bounded asynchronous
front-of-queue probe if decor is absent), and reports once after draw dispatch returns.
Delivery samples `System.nanoTime()` for durations and the host epoch clock for event
time. This is a main-thread draw proxy, not a presentation timestamp; ordering across
windows is unspecified. The owner cancels on Activity destruction or shutdown, which
suppresses pending delivery and queues listener removal independently of layout.
All subscription operations run on main. Classification and telemetry remain deferred. Provider overhead and packaged consumer startup are not measured.
