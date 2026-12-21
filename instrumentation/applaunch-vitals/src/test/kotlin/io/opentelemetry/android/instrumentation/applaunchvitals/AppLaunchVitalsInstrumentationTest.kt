/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.android.instrumentation.applaunchvitals

import android.app.Application
import android.content.Context
import io.mockk.every
import io.mockk.mockkConstructor
import io.mockk.unmockkConstructor
import io.mockk.verify
import io.opentelemetry.android.OpenTelemetryRum
import io.opentelemetry.android.OpenTelemetryRumBuilder
import io.opentelemetry.android.RumBuilder
import io.opentelemetry.android.config.OtelRumConfig
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.ParameterizedRobolectricTestRunner.Parameters
import org.robolectric.RuntimeEnvironment
import org.robolectric.util.ReflectionHelpers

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
                observeProviderLifecycle()
                val context = RuntimeEnvironment.getApplication()
                val builder = RumBuilder.builder(context, hostConfig())
                val expectedCalls = if (suppressed) 0 else 1
                assertProviderDiscovered(builder)
                verify(exactly = 0) { anyConstructed<AppLaunchVitalsInstrumentation>().install(any(), any()) }

                val rum = builder.build()
                activeRum = rum

                assertInstallCalls(context, rum, expectedCalls)
                assertThat(launchCallbacks(context)).hasSize(expectedCalls)
                verify(exactly = 0) { anyConstructed<AppLaunchVitalsInstrumentation>().uninstall(any(), any()) }

                rum.shutdown()
                activeRum = null

                assertInstallCalls(context, rum, expectedCalls)
                assertUninstallCalls(context, rum, expectedCalls)
                assertThat(launchCallbacks(context)).isEmpty()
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

    private fun launchCallbacks(application: Application): List<LaunchActivityCallbacks> =
        ReflectionHelpers
            .getField<ArrayList<Application.ActivityLifecycleCallbacks>>(application, "mActivityLifecycleCallbacks")
            .filterIsInstance<LaunchActivityCallbacks>()

    private fun observeProviderLifecycle() {
        mockkConstructor(AppLaunchVitalsInstrumentation::class)
        every { anyConstructed<AppLaunchVitalsInstrumentation>().install(any(), any()) } answers { callOriginal() }
        every { anyConstructed<AppLaunchVitalsInstrumentation>().uninstall(any(), any()) } answers { callOriginal() }
    }

    private fun hostConfig(): OtelRumConfig {
        val config =
            OtelRumConfig()
                .disableNetworkAttributes()
                .disableScreenAttributes()
                .setTracingDisabled()
                .setLoggingDisabled()
                .setMetricsDisabled()
        if (suppressed) config.suppressInstrumentation("applaunch-vitals")
        return config
    }

    private fun assertProviderDiscovered(builder: OpenTelemetryRumBuilder) {
        val providers = builder.instrumentationLoader.getAll().filter { it.name == "applaunch-vitals" }
        assertThat(providers).hasSize(1)
        assertThat(providers.single().javaClass.name)
            .isEqualTo("io.opentelemetry.android.instrumentation.applaunchvitals.AppLaunchVitalsInstrumentation")
    }

    private fun assertInstallCalls(
        context: Context,
        rum: OpenTelemetryRum,
        expectedCalls: Int,
    ) {
        verify(exactly = expectedCalls) { anyConstructed<AppLaunchVitalsInstrumentation>().install(any(), any()) }
        verify(exactly = expectedCalls) { anyConstructed<AppLaunchVitalsInstrumentation>().install(refEq(context), refEq(rum)) }
    }

    private fun assertUninstallCalls(
        context: Context,
        rum: OpenTelemetryRum,
        expectedCalls: Int,
    ) {
        verify(exactly = expectedCalls) { anyConstructed<AppLaunchVitalsInstrumentation>().uninstall(any(), any()) }
        verify(exactly = expectedCalls) { anyConstructed<AppLaunchVitalsInstrumentation>().uninstall(refEq(context), refEq(rum)) }
    }

    companion object {
        @JvmStatic
        @Parameters(name = "suppressed={0}")
        fun suppressionCases(): List<Array<Boolean>> = listOf(arrayOf(false), arrayOf(true))
    }
}
