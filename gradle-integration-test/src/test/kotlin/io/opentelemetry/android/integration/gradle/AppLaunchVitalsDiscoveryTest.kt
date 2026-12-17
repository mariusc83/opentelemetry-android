/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.android.integration.gradle

import org.gradle.testkit.runner.GradleRunner
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import java.nio.file.Path

class AppLaunchVitalsDiscoveryTest {
    @Test
    fun `published provider is optional on isolated consumer classpaths`(
        @TempDir tmp: Path,
    ) {
        for (present in listOf(false, true)) {
            val consumer = tmp.resolve("present-$present")
            File(property("fixtureSrcDir"), "applaunch-consumer").copyRecursively(consumer.toFile())
            val sdk = property("androidSdkDir")
            if (sdk.isNotBlank()) Files.writeString(consumer.resolve("local.properties"), "sdk.dir=$sdk\n")
            GradleRunner
                .create()
                .withProjectDir(consumer.toFile())
                .withGradleVersion(property("minSupportedGradle"))
                .withArguments(
                    "-PcatalogPath=${property("catalogPath")}",
                    "-PbomVersion=${property("bomVersion")}",
                    "-PminSdk=${property("minSdk")}",
                    "-PminCompileSdk=${property("minCompileSdk")}",
                    "-PexpectedPresent=$present",
                    "verifyAppRuntime",
                    "testDebugUnitTest",
                    "--tests",
                    "DiscoveryTest",
                    "--stacktrace",
                    "--no-configuration-cache",
                ).forwardOutput()
                .build()
        }
    }

    private fun property(name: String): String = requireNotNull(System.getProperty(name)) { "Missing system property $name" }
}
