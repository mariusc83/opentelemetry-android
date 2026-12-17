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
