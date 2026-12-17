/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.android.instrumentation.applaunchvitals

import io.mockk.every
import io.mockk.mockkConstructor
import io.mockk.unmockkConstructor
import io.mockk.verify
import io.opentelemetry.android.OpenTelemetryRum
import io.opentelemetry.android.RumBuilder
import io.opentelemetry.android.config.OtelRumConfig
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.ParameterizedRobolectricTestRunner.Parameters
import org.robolectric.RuntimeEnvironment

@RunWith(ParameterizedRobolectricTestRunner::class)
class AppLaunchVitalsInstrumentationTest(
    private val suppressed: Boolean,
) {
    @Test
    fun `discovery and lifecycle follow host suppression in fresh hosts`() {
        repeat(2) {
            val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
            var activeRum: OpenTelemetryRum? = null
            try {
                mockkConstructor(AppLaunchVitalsInstrumentation::class)
                every { anyConstructed<AppLaunchVitalsInstrumentation>().install(any(), any()) } answers { callOriginal() }
                every { anyConstructed<AppLaunchVitalsInstrumentation>().uninstall(any(), any()) } answers { callOriginal() }
                val context = RuntimeEnvironment.getApplication()
                val config =
                    OtelRumConfig()
                        .disableNetworkAttributes()
                        .disableScreenAttributes()
                        .setTracingDisabled()
                        .setLoggingDisabled()
                        .setMetricsDisabled()
                if (suppressed) config.suppressInstrumentation("applaunch-vitals")
                val builder = RumBuilder.builder(context, config)
                val providers = builder.instrumentationLoader.getAll().filter { it.name == "applaunch-vitals" }
                assertThat(providers).hasSize(1)
                assertThat(providers.single().javaClass.name)
                    .isEqualTo("io.opentelemetry.android.instrumentation.applaunchvitals.AppLaunchVitalsInstrumentation")
                verify(exactly = 0) { anyConstructed<AppLaunchVitalsInstrumentation>().install(any(), any()) }

                val rum = builder.build()
                activeRum = rum
                val expectedCalls = if (suppressed) 0 else 1
                verify(exactly = expectedCalls) { anyConstructed<AppLaunchVitalsInstrumentation>().install(any(), any()) }
                verify(exactly = expectedCalls) { anyConstructed<AppLaunchVitalsInstrumentation>().install(refEq(context), refEq(rum)) }
                verify(exactly = 0) { anyConstructed<AppLaunchVitalsInstrumentation>().uninstall(any(), any()) }

                rum.shutdown()
                activeRum = null
                verify(exactly = expectedCalls) { anyConstructed<AppLaunchVitalsInstrumentation>().install(any(), any()) }
                verify(exactly = expectedCalls) { anyConstructed<AppLaunchVitalsInstrumentation>().uninstall(any(), any()) }
                verify(exactly = expectedCalls) { anyConstructed<AppLaunchVitalsInstrumentation>().uninstall(refEq(context), refEq(rum)) }
            } finally {
                try {
                    activeRum?.shutdown()
                } finally {
                    Thread.setDefaultUncaughtExceptionHandler(previousHandler)
                    unmockkConstructor(AppLaunchVitalsInstrumentation::class)
                }
            }
        }
    }

    companion object {
        @JvmStatic
        @Parameters(name = "suppressed={0}")
        fun suppressionCases(): List<Array<Boolean>> = listOf(arrayOf(false), arrayOf(true))
    }
}
