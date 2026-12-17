/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.android.instrumentation.applaunchvitals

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
@Config(sdk = [23, 24], instrumentedPackages = ["io.opentelemetry.android.instrumentation.applaunchvitals"])
class ProcessStartProviderTest {
    @Test
    fun `framework construction publishes once without RUM`() {
        assertThat(ProcessStartTime.nanos).isNull()
        val provider = Robolectric.buildContentProvider(ProcessStartProvider::class.java).create().get()
        val first = ProcessStartTime.nanos
        assertThat(first).isNotNull()
        ProcessStartTime.publish(first!! + 1)
        assertThat(provider.onCreate()).isTrue()
        assertThat(ProcessStartTime.nanos).isEqualTo(first)
    }

    @Test
    @Config(sdk = [24])
    fun `process start stays stable as wall time advances and elapsed time includes sleep`() {
        val expected = ShadowSystem.nanoTime() - (SystemClock.uptimeMillis() - Process.getStartUptimeMillis()) * 1_000_000
        val wallTime = ShadowSystem.currentTimeMillis()
        val elapsedTime = SystemClock.elapsedRealtime()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
        ShadowSystemClock.simulateDeepSleep(Duration.ofMinutes(1))

        assertThat(ShadowSystem.currentTimeMillis() - wallTime).isEqualTo(1_000)
        assertThat(SystemClock.elapsedRealtime() - elapsedTime).isEqualTo(61_000)
        Robolectric.buildContentProvider(ProcessStartProvider::class.java).create()
        assertThat(ProcessStartTime.nanos).isEqualTo(expected)
    }
}
