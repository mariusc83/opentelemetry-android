/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

import io.opentelemetry.android.RumBuilder
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class DiscoveryTest {
    @Test
    fun discoversOnlyWhenPackaged() {
        val expected = System.getProperty("expectedPresent").toBooleanStrict()
        val builder = RumBuilder.builder(RuntimeEnvironment.getApplication())
        val providers = builder.instrumentationLoader.getAll().filter { it.name == "applaunch-vitals" }
        val className = "io.opentelemetry.android.instrumentation.applaunchvitals.AppLaunchVitalsInstrumentation"
        assertThat(providers).hasSize(if (expected) 1 else 0)
        if (expected) {
            assertThat(providers.single().javaClass.name).isEqualTo(className)
        } else {
            assertThatThrownBy { Class.forName(className) }.isInstanceOf(ClassNotFoundException::class.java)
        }
    }
}
