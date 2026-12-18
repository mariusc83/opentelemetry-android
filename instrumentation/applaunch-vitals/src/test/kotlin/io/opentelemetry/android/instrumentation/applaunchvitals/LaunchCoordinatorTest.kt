/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.android.instrumentation.applaunchvitals

import android.app.Activity
import android.content.ComponentName
import io.mockk.every
import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class LaunchCoordinatorTest {
    @Test
    fun `cold router hands start to destination and retired delivery stays inert`() {
        val fixture = Fixture()
        val routerActivity = fixture.activity("Router")
        fixture.coordinator.created(routerActivity, 200)
        fixture.coordinator.destroyed(routerActivity, false)
        fixture.coordinator.created(fixture.activity("Destination"), 300)
        fixture.draw(callbackIndex = 1, drawTimeNs = 500)
        assertThat(fixture.measurements)
            .containsExactly(TtidMeasurement(400, 987654, LaunchStartType.COLD))
        assertThat(fixture.cancelledTokens).containsExactlyElementsOf(fixture.drawTokens)
        // The router's saved callback cannot replace the destination's accepted draw.
        fixture.draw(callbackIndex = 0, drawTimeNs = 450, epochTimeNs = 123456)
        assertThat(fixture.measurements).hasSize(1)
    }

    private class Fixture(
        processStartNs: Long? = 100L,
        isActivityEligible: (Activity) -> Boolean = { true },
    ) {
        var nowNs = 200L
        var rejectSchedule = false
        val expiryTasks = mutableListOf<Runnable>()
        val scheduledExpiryTasks = mutableSetOf<Runnable>()
        val postedDelaysMs = mutableListOf<Long>()
        val measurements = mutableListOf<TtidMeasurement>()
        val drawTokens = mutableListOf<Any>()
        val drawCallbacks = mutableListOf<(FirstDrawSignal) -> Unit>()
        val cancelledTokens = mutableListOf<Any>()
        var resumeCount = 0
        var onMeasurement: () -> Unit = {}
        val coordinator =
            LaunchCoordinator(
                { processStartNs },
                { _, token, callback ->
                    drawTokens += token
                    drawCallbacks += callback
                    object : LaunchDraw {
                        override fun resume() {
                            resumeCount++
                        }

                        override fun cancel() {
                            cancelledTokens += token
                        }
                    }
                },
                {
                    measurements += it
                    onMeasurement()
                },
                object : LaunchExpiry {
                    override fun post(
                        task: Runnable,
                        delayMs: Long,
                    ): Boolean {
                        expiryTasks += task
                        postedDelaysMs += delayMs
                        return !rejectSchedule && scheduledExpiryTasks.add(task)
                    }

                    override fun cancel(task: Runnable) {
                        scheduledExpiryTasks.remove(task)
                    }
                },
                { nowNs },
                isActivityEligible,
            )

        fun activity(componentClassName: String = "Main"): Activity =
            mockk {
                val name = mockk<ComponentName>()
                every { name.flattenToString() } returns "test/$componentClassName"
                every { componentName } returns name
            }

        fun draw(
            callbackIndex: Int = drawTokens.lastIndex,
            drawTimeNs: Long = nowNs,
            epochTimeNs: Long = 987654,
        ) {
            drawCallbacks[callbackIndex](
                FirstDrawSignal(drawTokens[callbackIndex], drawTimeNs, epochTimeNs),
            )
        }
    }

    @Test
    fun `process eligibility boundaries and independent relaunch`() {
        listOf(0L, 10_000_000_000L, 10_000_000_001L, -1L, null).forEach { processAgeNs ->
            val fixture = Fixture(if (processAgeNs == null) null else 100L)
            val createdNs = if (processAgeNs == null) 200L else 100L + processAgeNs
            fixture.nowNs = createdNs
            val firstActivity = fixture.activity()
            fixture.coordinator.created(firstActivity, createdNs)
            fixture.draw(drawTimeNs = createdNs + 5)
            val isColdLaunch = processAgeNs != null && processAgeNs in 0..10_000_000_000L
            assertThat(fixture.measurements).containsExactly(
                TtidMeasurement(
                    if (isColdLaunch) processAgeNs!! + 5 else 5,
                    987654,
                    if (isColdLaunch) LaunchStartType.COLD else LaunchStartType.WARM,
                ),
            )
            fixture.coordinator.destroyed(firstActivity, false)
            fixture.coordinator.created(fixture.activity(), createdNs + 10)
            fixture.draw(drawTimeNs = createdNs + 15)
            assertThat(fixture.measurements.last())
                .isEqualTo(TtidMeasurement(5, 987654, LaunchStartType.WARM))
        }
        val excluded = mockk<Activity>()
        val fixture = Fixture(isActivityEligible = { it !== excluded })
        fixture.coordinator.created(excluded, 150)
        fixture.coordinator.created(fixture.activity(), 200)
        fixture.draw(drawTimeNs = 300)
        assertThat(fixture.measurements.single().startType).isEqualTo(LaunchStartType.COLD)
    }

    @Test
    fun `overlapping candidates resolve with the first valid delivery`() {
        listOf(0, 1).forEach { winningCallbackIndex ->
            val fixture = Fixture()
            fixture.coordinator.created(fixture.activity(), 200)
            fixture.coordinator.created(fixture.activity("Destination"), 300)
            fixture.draw(callbackIndex = winningCallbackIndex, drawTimeNs = 500)
            fixture.draw(callbackIndex = 1 - winningCallbackIndex, drawTimeNs = 400)
            assertThat(fixture.measurements)
                .containsExactly(TtidMeasurement(400, 987654, LaunchStartType.COLD))
            assertThat(fixture.cancelledTokens)
                .containsExactlyInAnyOrderElementsOf(fixture.drawTokens)
        }
    }

    @Test
    fun `draw bounds and signed wrap`() {
        listOf(-1L, 0L, 60_000_000_000L, 60_000_000_001L).forEach { durationNs ->
            val fixture = Fixture()
            fixture.coordinator.created(fixture.activity(), 200)
            fixture.coordinator.created(fixture.activity("Next"), 250)
            fixture.draw(callbackIndex = 0, drawTimeNs = 100 + durationNs)
            assertThat(fixture.measurements).hasSize(if (durationNs in 0..60_000_000_000L) 1 else 0)
            when {
                durationNs < 0 -> {
                    assertThat(fixture.cancelledTokens).containsExactly(fixture.drawTokens[0])
                    fixture.draw(callbackIndex = 1, drawTimeNs = 400)
                    assertThat(fixture.measurements.single().durationNs).isEqualTo(300)
                }

                durationNs > 60_000_000_000L -> {
                    assertThat(fixture.cancelledTokens)
                        .containsExactlyInAnyOrderElementsOf(fixture.drawTokens)
                    fixture.draw(callbackIndex = 1, drawTimeNs = 400)
                    assertThat(fixture.measurements).isEmpty()
                }
            }
        }
        val f = Fixture(Long.MAX_VALUE - 10)
        f.nowNs = Long.MAX_VALUE - 5
        f.coordinator.created(f.activity(), f.nowNs)
        f.draw(drawTimeNs = Long.MIN_VALUE + 9)
        assertThat(f.measurements.single().durationNs).isEqualTo(20)
    }

    @Test
    fun `expiry rechecks boundary preserves deadline and rejects scheduling`() {
        val f = Fixture()
        val a = f.activity()
        f.coordinator.created(a, 200)
        val timer = f.expiryTasks.single()
        f.nowNs = 1_000_000_100
        // An early timer wakeup reschedules against the original start, preserving its deadline.
        timer.run()
        assertThat(f.postedDelaysMs.last()).isEqualTo(59001)
        f.coordinator.destroyed(a, false)
        f.nowNs = 59_000_000_100
        val b = f.activity("Destination")
        f.coordinator.created(b, f.nowNs)
        assertThat(f.expiryTasks).hasSize(2)
        f.nowNs = 60_000_000_100
        timer.run()
        // The exact deadline is still valid; the next wakeup retires the launch after it.
        assertThat(f.postedDelaysMs.last()).isEqualTo(1)
        f.nowNs++
        timer.run()
        assertThat(f.cancelledTokens).containsExactlyInAnyOrderElementsOf(f.drawTokens)
        f.coordinator.resumed(b)
        assertThat(f.resumeCount).isZero()
        val navigation = f.activity("Navigation")
        f.coordinator.created(navigation, f.nowNs)
        assertThat(f.drawTokens).hasSize(2)
        f.coordinator.destroyed(b, false)
        f.coordinator.destroyed(navigation, false)
        f.coordinator.created(f.activity(), f.nowNs)
        timer.run()
        f.draw(callbackIndex = 0, drawTimeNs = f.nowNs)
        assertThat(f.measurements).isEmpty()
        f.draw(drawTimeNs = f.nowNs + 1)
        assertThat(f.measurements.single().startType).isEqualTo(LaunchStartType.WARM)
        listOf(false, true).forEach { reschedule ->
            val r = Fixture()
            r.rejectSchedule = !reschedule
            r.coordinator.created(r.activity(), 200)
            if (reschedule) {
                r.rejectSchedule = true
                r.expiryTasks.single().run()
            }
            assertThat(r.cancelledTokens).containsExactlyElementsOf(r.drawTokens)
            r.draw(drawTimeNs = 300)
            assertThat(r.measurements).isEmpty()
        }
    }

    @Test
    fun `rotation marker navigation and repeated callbacks`() {
        val f = Fixture()
        val a = f.activity()
        f.coordinator.created(a, 200)
        f.coordinator.created(a, 201)
        f.coordinator.resumed(a)
        f.coordinator.resumed(a)
        assertThat(f.resumeCount).isEqualTo(2)
        f.coordinator.destroyed(a, true)
        f.coordinator.destroyed(a, true)
        val b = f.activity()
        f.coordinator.created(b, 300)
        f.draw(callbackIndex = 0, drawTimeNs = 400)
        assertThat(f.measurements).isEmpty()
        f.onMeasurement = {
            assertThat(f.scheduledExpiryTasks).isEmpty()
            f.draw(drawTimeNs = 450)
            assertThat(f.cancelledTokens).hasSize(2)
        }
        f.draw(drawTimeNs = 500)
        f.coordinator.resumed(b)
        f.coordinator.created(f.activity("Navigation"), 600)
        assertThat(f.drawTokens).hasSize(2)
        assertThat(f.measurements).hasSize(1)
        f.coordinator.shutdown()
        f.coordinator.shutdown()
        f.expiryTasks.forEach { it.run() }
        f.draw(drawTimeNs = 600)
        f.coordinator.created(f.activity(), 700)
        assertThat(f.measurements).hasSize(1)
        listOf(false, true).forEach { interleaved ->
            val r = Fixture()
            val original = r.activity()
            r.coordinator.created(original, 200)
            r.draw(drawTimeNs = 300)
            r.coordinator.destroyed(original, true)
            val replacement = r.activity(if (interleaved) "Other" else "Main")
            r.coordinator.created(replacement, 400)
            assertThat(r.drawTokens).hasSize(if (interleaved) 2 else 1)
            if (interleaved) r.draw(drawTimeNs = 450)
            r.coordinator.destroyed(replacement, false)
            r.coordinator.created(r.activity(), 500)
            assertThat(r.drawTokens).hasSize(if (interleaved) 3 else 2)
            r.draw(drawTimeNs = 550)
            assertThat(r.measurements.last()).isEqualTo(TtidMeasurement(50, 987654, LaunchStartType.WARM))
        }
    }

    @Test
    fun `shutdown pending and creation past deadline retire tokens`() {
        val f = Fixture()
        f.coordinator.created(f.activity(), 200)
        f.coordinator.shutdown()
        f.coordinator.shutdown()
        assertThat(f.scheduledExpiryTasks).isEmpty()
        f.draw(drawTimeNs = 300)
        f.expiryTasks.forEach { it.run() }
        assertThat(f.cancelledTokens).containsExactlyElementsOf(f.drawTokens)
        assertThat(f.measurements).isEmpty()
        val r = Fixture()
        r.coordinator.created(r.activity(), 200)
        r.nowNs = 60_000_000_101
        r.coordinator.created(r.activity("Navigation"), r.nowNs)
        r.draw(drawTimeNs = r.nowNs)
        assertThat(r.drawTokens).hasSize(1)
        assertThat(r.cancelledTokens).containsExactlyElementsOf(r.drawTokens)
        assertThat(r.measurements).isEmpty()
    }
}
