import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application") version libs.versions.minSupportedAgp
    id("org.jetbrains.kotlin.android") version libs.versions.minSupportedKotlin
}

val pins = gradle.startParameter.projectProperties

android {
    namespace = "io.opentelemetry.android.minversions.consumer"
    compileSdk = pins.getValue("minCompileSdk").toInt()

    defaultConfig {
        applicationId = "io.opentelemetry.android.minversions.consumer"
        minSdk = pins.getValue("minSdk").toInt()
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
        isCoreLibraryDesugaringEnabled = true
    }

    lint {
        checkReleaseBuilds = false
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_1_8)
    }
}

val expectedPresent = providers.gradleProperty("expectedPresent").get().toBooleanStrict()

android.testOptions.unitTests.all {
    it.systemProperty("expectedPresent", expectedPresent.toString())
}

dependencies {
    implementation(platform("io.opentelemetry.android:opentelemetry-android-bom:${pins.getValue("bomVersion")}"))
    implementation("io.opentelemetry.android:android-agent")
    if (expectedPresent) {
        implementation("io.opentelemetry.android.instrumentation:applaunch-vitals:${pins.getValue("bomVersion")}")
    }
    testImplementation("io.opentelemetry.android:core")
    testImplementation("io.opentelemetry.android.instrumentation:android-instrumentation")
    testImplementation(libs.androidx.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.assertj.core)
    coreLibraryDesugaring(libs.desugarJdkLibs)
}

tasks.register("verifyAppRuntime") {
    doLast {
        val modules = configurations.getByName("debugRuntimeClasspath").incoming.resolutionResult
            .allComponents.mapNotNull { it.id as? org.gradle.api.artifacts.component.ModuleComponentIdentifier }
        val optional = modules.filter { it.group == "io.opentelemetry.android.instrumentation" && it.module == "applaunch-vitals" }
        check(optional.size == if (expectedPresent) 1 else 0) { "Unexpected app-launch runtime dependencies: $optional" }
        check(modules.any { it.group == "io.opentelemetry.android" && it.module == "android-agent" })
    }
}
