plugins {
    id("otel.android-library-conventions")
    id("otel.publish-conventions")
}

description = "OpenTelemetry Android app-launch vitals instrumentation"

android {
    namespace = "io.opentelemetry.android.instrumentation.applaunchvitals"
    defaultConfig {
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
}

dependencies {
    implementation(project(":instrumentation:android-instrumentation"))
    implementation(project(":agent-api"))
    implementation(project(":common"))
    implementation(project(":semconv"))
    testImplementation(project(":core"))
    testImplementation(libs.junit.jupiter.params)
    testImplementation(libs.robolectric)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.junit)
}
