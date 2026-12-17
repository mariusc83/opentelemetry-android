/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.android.instrumentation.applaunchvitals

import android.os.Build
import android.os.Process
import android.os.SystemClock
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystem
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 24])
class ProcessStartProviderTest {
    @Test
    @Config(instrumentedPackages = ["io.opentelemetry.android.instrumentation.applaunchvitals"])
    fun `framework construction publishes once without RUM`() {
        assertThat(ProcessStartTime.nanos).isNull()
        val entry = ShadowSystem.nanoTime()
        val provider = Robolectric.buildContentProvider(ProcessStartProvider::class.java).create().get()
        val first = ProcessStartTime.nanos
        assertThat(first).isNotNull()
        if (Build.VERSION.SDK_INT == 23) assertThat(first).isEqualTo(entry)
        ShadowSystemClock.advanceBy(Duration.ofSeconds(11))
        assertThat(provider.onCreate()).isTrue()
        assertThat(ProcessStartTime.nanos).isEqualTo(first)
    }

    @Test
    @Config(sdk = [24])
    fun `process start stays stable as wall time advances and elapsed time includes sleep`() {
        val elapsedBefore = SystemClock.elapsedRealtime()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
        ShadowSystemClock.simulateDeepSleep(Duration.ofMinutes(1))

        assertThat(SystemClock.elapsedRealtime() - elapsedBefore).isEqualTo(61_000)
        val uptime = SystemClock.uptimeMillis()
        assertThat(System.currentTimeMillis()).isNotEqualTo(uptime)
        val ageNs = (uptime - Process.getStartUptimeMillis()) * 1_000_000
        val before = System.nanoTime()
        Robolectric.buildContentProvider(ProcessStartProvider::class.java).create()
        assertThat(ProcessStartTime.nanos).isBetween(before - ageNs, System.nanoTime() - ageNs)
    }
}
