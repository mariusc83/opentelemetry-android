plugins {
    id("otel.android-library-conventions")
    id("otel.publish-conventions")
}

description = "OpenTelemetry Android app-launch vitals instrumentation"

android {
    namespace = "io.opentelemetry.android.instrumentation.applaunchvitals"
}

dependencies {
    implementation(project(":instrumentation:android-instrumentation"))
    implementation(project(":agent-api"))
    testImplementation(project(":core"))
    testImplementation(libs.junit.jupiter.params)
    testImplementation(libs.robolectric)
}
