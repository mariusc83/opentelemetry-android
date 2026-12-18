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
        val results = mutableListOf<TtidMeasurement>()
        val deliveries = mutableListOf<(Long, Long) -> Unit>()
        val cancelled = mutableListOf<Any>()
        val coordinator =
            LaunchCoordinator(
                { 100L },
                { _, token, deliver ->
                    deliveries += { draw, epoch -> deliver(FirstDrawSignal(token, draw, epoch)) }
                    object : LaunchDraw {
                        override fun resume() {}

                        override fun cancel() {
                            cancelled += token
                        }
                    }
                },
                results::add,
                object : LaunchExpiry {
                    override fun post(
                        task: Runnable,
                        delayMs: Long,
                    ) = true

                    override fun cancel(task: Runnable) {}
                },
                { 200L },
            )
        val router = mockk<Activity>()
        val destination = mockk<Activity>()
        coordinator.created(router, 200)
        coordinator.destroyed(router, false)
        coordinator.created(destination, 300)
        deliveries.getOrNull(1)?.invoke(500, 987654)
        assertThat(results).containsExactly(TtidMeasurement(400, 987654, LaunchStartType.COLD))
        assertThat(cancelled).hasSize(2)
        deliveries.first()(450, 123456)
        assertThat(results).hasSize(1)
    }

    private class Fixture(
        process: Long? = 100L,
        filter: (Activity) -> Boolean = { true },
    ) {
        var now = 200L
        var reject = false
        val timers = mutableListOf<Runnable>()
        val delays = mutableListOf<Long>()
        val results = mutableListOf<TtidMeasurement>()
        val tokens = mutableListOf<Any>()
        val callbacks = mutableListOf<(FirstDrawSignal) -> Unit>()
        val cancelled = mutableListOf<Any>()
        var resumes = 0
        var onResult: () -> Unit = {}
        val coordinator =
            LaunchCoordinator(
                { process },
                { _, token, callback ->
                    tokens += token
                    callbacks += callback
                    object : LaunchDraw {
                        override fun resume() {
                            resumes++
                        }

                        override fun cancel() {
                            cancelled += token
                        }
                    }
                },
                {
                    results += it
                    onResult()
                },
                object : LaunchExpiry {
                    override fun post(
                        task: Runnable,
                        delayMs: Long,
                    ): Boolean {
                        timers += task
                        delays += delayMs
                        return !reject
                    }

                    override fun cancel(task: Runnable) {}
                },
                { now },
                filter,
            )

        fun activity(component: String = "Main"): Activity =
            mockk {
                val name = mockk<ComponentName>()
                every { name.flattenToString() } returns "test/$component"
                every { componentName } returns name
            }

        fun draw(
            index: Int = tokens.lastIndex,
            at: Long = now,
        ) {
            callbacks[index](FirstDrawSignal(tokens[index], at, 987654))
        }
    }

    @Test
    fun `process eligibility boundaries and independent relaunch`() {
        listOf(0L, 10_000_000_000L, 10_000_000_001L, -1L, null).forEach { age ->
            val f = Fixture(if (age == null) null else 100L)
            val created = if (age == null) 200L else 100L + age
            f.now = created
            val a = f.activity()
            f.coordinator.created(a, created)
            f.draw(at = created + 5)
            val cold = age != null && age in 0..10_000_000_000L
            assertThat(f.results).containsExactly(
                TtidMeasurement(
                    if (cold) age!! + 5 else 5,
                    987654,
                    if (cold) LaunchStartType.COLD else LaunchStartType.WARM,
                ),
            )
            f.coordinator.destroyed(a, false)
            f.coordinator.created(f.activity(), created + 10)
            f.draw(at = created + 15)
            assertThat(f.results.last()).isEqualTo(TtidMeasurement(5, 987654, LaunchStartType.WARM))
        }
        val excluded = mockk<Activity>()
        val f = Fixture(filter = { it !== excluded })
        f.coordinator.created(excluded, 150)
        f.coordinator.created(f.activity(), 200)
        f.draw(at = 300)
        assertThat(f.results.single().startType).isEqualTo(LaunchStartType.COLD)
    }

    @Test
    fun `overlapping candidates resolve with the first valid delivery`() {
        listOf(0, 1).forEach { winner ->
            val f = Fixture()
            f.coordinator.created(f.activity(), 200)
            f.coordinator.created(f.activity("Destination"), 300)
            f.draw(winner, 500)
            f.draw(1 - winner, 400)
            assertThat(f.results).containsExactly(TtidMeasurement(400, 987654, LaunchStartType.COLD))
            assertThat(f.cancelled).containsExactlyInAnyOrderElementsOf(f.tokens)
        }
    }

    @Test
    fun `draw bounds and signed wrap`() {
        listOf(-1L, 0L, 60_000_000_000L, 60_000_000_001L).forEach { duration ->
            val f = Fixture()
            f.coordinator.created(f.activity(), 200)
            f.draw(at = 100 + duration)
            assertThat(f.results).hasSize(if (duration in 0..60_000_000_000L) 1 else 0)
            if (duration < 0) {
                f.coordinator.created(f.activity("Next"), 300)
                f.draw(at = 400)
                assertThat(f.results.single().durationNs).isEqualTo(300)
            }
        }
        val f = Fixture(Long.MAX_VALUE - 10)
        f.now = Long.MAX_VALUE - 5
        f.coordinator.created(f.activity(), f.now)
        f.draw(at = Long.MIN_VALUE + 9)
        assertThat(f.results.single().durationNs).isEqualTo(20)
    }

    @Test
    fun `expiry rechecks boundary preserves deadline and rejects scheduling`() {
        val f = Fixture()
        val a = f.activity()
        f.coordinator.created(a, 200)
        val timer = f.timers.single()
        f.now = 1_000_000_100
        timer.run()
        assertThat(f.delays.last()).isEqualTo(59001)
        f.coordinator.destroyed(a, false)
        f.now = 59_000_000_100
        val b = f.activity("Destination")
        f.coordinator.created(b, f.now)
        assertThat(f.timers).hasSize(2)
        f.now = 60_000_000_100
        timer.run()
        assertThat(f.delays.last()).isEqualTo(1)
        f.now++
        timer.run()
        assertThat(f.cancelled).containsExactlyInAnyOrderElementsOf(f.tokens)
        f.coordinator.resumed(b)
        f.coordinator.destroyed(b, false)
        f.coordinator.created(f.activity(), f.now)
        timer.run()
        f.draw(0, f.now)
        assertThat(f.results).isEmpty()
        f.draw(at = f.now + 1)
        assertThat(f.results.single().startType).isEqualTo(LaunchStartType.WARM)
        listOf(false, true).forEach { reschedule ->
            val r = Fixture()
            r.reject = !reschedule
            r.coordinator.created(r.activity(), 200)
            if (reschedule) {
                r.reject = true
                r.timers.single().run()
            }
            assertThat(r.cancelled).containsExactlyElementsOf(r.tokens)
            r.draw(at = 300)
            assertThat(r.results).isEmpty()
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
        assertThat(f.resumes).isEqualTo(2)
        f.coordinator.destroyed(a, true)
        f.coordinator.destroyed(a, true)
        val b = f.activity()
        f.coordinator.created(b, 300)
        f.draw(0, 400)
        assertThat(f.results).isEmpty()
        f.onResult = {
            f.draw(at = 450)
            assertThat(f.cancelled).hasSize(2)
        }
        f.draw(at = 500)
        f.coordinator.resumed(b)
        f.coordinator.created(f.activity("Navigation"), 600)
        assertThat(f.tokens).hasSize(2)
        assertThat(f.results).hasSize(1)
        f.coordinator.shutdown()
        f.coordinator.shutdown()
        f.timers.forEach { it.run() }
        f.draw(at = 600)
        f.coordinator.created(f.activity(), 700)
        assertThat(f.results).hasSize(1)
        listOf(false, true).forEach { interleaved ->
            val r = Fixture()
            val original = r.activity()
            r.coordinator.created(original, 200)
            r.draw(at = 300)
            r.coordinator.destroyed(original, true)
            val replacement = r.activity(if (interleaved) "Other" else "Main")
            r.coordinator.created(replacement, 400)
            assertThat(r.tokens).hasSize(if (interleaved) 2 else 1)
            if (interleaved) r.draw(at = 450)
            r.coordinator.destroyed(replacement, false)
            r.coordinator.created(r.activity(), 500)
            assertThat(r.tokens).hasSize(if (interleaved) 3 else 2)
            r.draw(at = 550)
            assertThat(r.results.last()).isEqualTo(TtidMeasurement(50, 987654, LaunchStartType.WARM))
        }
    }

    @Test
    fun `shutdown pending and creation past deadline retire tokens`() {
        val f = Fixture()
        f.coordinator.created(f.activity(), 200)
        f.coordinator.shutdown()
        f.coordinator.shutdown()
        f.draw(at = 300)
        f.timers.forEach { it.run() }
        assertThat(f.cancelled).containsExactlyElementsOf(f.tokens)
        assertThat(f.results).isEmpty()
        val r = Fixture()
        r.coordinator.created(r.activity(), 200)
        r.now = 60_000_000_101
        r.coordinator.created(r.activity("Navigation"), r.now)
        r.draw(at = r.now)
        assertThat(r.tokens).hasSize(1)
        assertThat(r.cancelled).containsExactlyElementsOf(r.tokens)
        assertThat(r.results).isEmpty()
    }
}
