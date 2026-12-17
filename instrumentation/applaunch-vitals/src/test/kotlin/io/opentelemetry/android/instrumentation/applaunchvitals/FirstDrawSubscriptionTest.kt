/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.android.instrumentation.applaunchvitals

import android.app.Activity
import android.view.View
import android.view.ViewTreeObserver
import android.view.Window
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import io.opentelemetry.android.AndroidClock
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class FirstDrawSubscriptionTest {
    @Test
    fun `rejected delivery retires without sampling or retry`() {
        with(DrawingWindow()) {
            var posts = 0
            every { queue.post(any()) } answers {
                posts++
                if (posts == 1) false else tasks.add(firstArg())
            }
            val clock = mockk<AndroidClock>()
            val nanoTime = mockk<() -> Long>()
            val sink = mockk<(FirstDrawSignal) -> Unit>()
            val subscription = FirstDrawSubscription(window, Any(), clock, sink, queue, nanoTime)
            draws.single().onDraw()
            drain()
            draws.single().onDraw()
            verify(exactly = 0) { clock.now() }
            verify(exactly = 0) { nanoTime.invoke() }
            verify(exactly = 0) { sink.invoke(any()) }
            verify(exactly = 1) { observer.removeOnDrawListener(draws.single()) }
            verify(exactly = 1) { view.removeOnAttachStateChangeListener(any()) }
            assertThat(posts).isEqualTo(2)
        }
    }

    @Test
    fun `test owner routes destruction selectively and shutdown to every remaining subscription`() {
        val pending = PendingQueue()
        val tasks = pending.tasks
        val queue = pending.queue
        val subscriptions = mutableMapOf<Activity, FirstDrawSubscription>()
        val callbacks =
            LaunchActivityCallbacks(
                object : LaunchActivitySink {
                    override fun created(
                        activity: Activity,
                        createdNs: Long,
                    ) {}

                    override fun destroyed(
                        activity: Activity,
                        changingConfigurations: Boolean,
                    ) {
                        subscriptions.remove(activity)?.cancel()
                    }
                },
            )
        val activities = List(3) { mockk<Activity>(relaxed = true) }
        val clock = mockk<AndroidClock>()
        val sink = mockk<(FirstDrawSignal) -> Unit>()
        val nanoTime = mockk<() -> Long>()
        val stale = mutableListOf<Runnable>()
        val observers = mutableListOf<ViewTreeObserver>()
        val views = mutableListOf<View>()
        activities.forEach { activity ->
            with(DrawingWindow()) {
                observers.add(observer)
                views.add(view)
                subscriptions[activity] = FirstDrawSubscription(window, Any(), clock, sink, queue, nanoTime)
                draws.single().onDraw()
                stale.add(tasks.last())
            }
        }
        assertThat(tasks).hasSize(3)
        callbacks.onActivityDestroyed(activities.first())
        assertThat(tasks).doesNotContain(stale.first()).contains(stale[1], stale[2])
        subscriptions.values.forEach {
            it.cancel()
            it.cancel()
        }
        assertThat(tasks).doesNotContainAnyElementsOf(stale)
        stale.forEach { it.run() }
        pending.drain()
        verify(exactly = 0) { clock.now() }
        verify(exactly = 0) { nanoTime.invoke() }
        verify(exactly = 0) { sink.invoke(any()) }
        observers.forEach { observer -> verify(exactly = 1) { observer.removeOnDrawListener(any()) } }
        views.forEach { view -> verify(exactly = 1) { view.removeOnAttachStateChangeListener(any()) } }
        assertThat(tasks).isEmpty()
    }

    @Test
    fun `reattachment makes old draw callback inert and removes only its registration`() {
        with(DrawingWindow()) {
            val subscription = FirstDrawSubscription(window, Any(), mockk(), {}, queue)
            attachment.captured.onViewDetachedFromWindow(view)
            attachment.captured.onViewAttachedToWindow(view)
            assertThat(draws).hasSize(2)
            tasks.removeAt(0).run()
            verify(exactly = 1) { observer.removeOnDrawListener(draws.first()) }
            verify(exactly = 0) { observer.removeOnDrawListener(draws.last()) }
            draws.first().onDraw()
            assertThat(tasks).isEmpty()
            draws.last().onDraw()
            assertThat(tasks).hasSize(1)
            subscription.cancel()
            drain()
            verify(exactly = 1) { observer.removeOnDrawListener(draws.last()) }
        }
    }

    @Test
    fun `delivered subscription retires both registrations and ignores later draws`() {
        with(DrawingWindow()) {
            val clock = mockk<AndroidClock>()
            every { clock.now() } returns 123L
            val nanoTime = mockk<() -> Long>()
            every { nanoTime.invoke() } returns -456L
            val sink = mockk<(FirstDrawSignal) -> Unit>(relaxed = true)
            val token = Any()
            FirstDrawSubscription(window, token, clock, sink, queue, nanoTime)
            draws.single().onDraw()
            assertThat(tasks).hasSize(1)
            drain()
            verify(exactly = 1) { sink.invoke(FirstDrawSignal(token, -456L, 123L)) }
            verify(exactly = 1) { clock.now() }
            verify(exactly = 1) { nanoTime.invoke() }
            verify(exactly = 1) { observer.removeOnDrawListener(draws.single()) }
            verify(exactly = 1) { view.removeOnAttachStateChangeListener(attachment.captured) }
            draws.single().onDraw()
            assertThat(tasks).isEmpty()
        }
    }

    @Test
    fun `absent decor has one bounded probe per resume and cancellation removes it`() {
        val window = mockk<Window>()
        every { window.peekDecorView() } returns null
        val pending = PendingQueue()
        val tasks = pending.tasks
        val queue = pending.queue
        val subscription = FirstDrawSubscription(window, Any(), mockk(), {}, queue)
        subscription.onResumed()
        subscription.onResumed()
        assertThat(tasks).hasSize(1)
        tasks.removeAt(0).run()
        assertThat(tasks).isEmpty()
        subscription.onResumed()
        assertThat(tasks).hasSize(1)
        subscription.cancel()
        assertThat(tasks).isEmpty()
    }

    private class DrawingWindow : PendingQueue() {
        val window = mockk<Window>()
        val view = mockk<View>(relaxed = true)
        val observer = mockk<ViewTreeObserver>(relaxed = true)
        val draws = mutableListOf<ViewTreeObserver.OnDrawListener>()
        val attachment = slot<View.OnAttachStateChangeListener>()

        init {
            every { window.peekDecorView() } returns view
            every { view.isAttachedToWindow } returns true
            every { view.viewTreeObserver } returns observer
            every { observer.isAlive } returns true
            every { view.addOnAttachStateChangeListener(capture(attachment)) } answers {}
            every { observer.addOnDrawListener(capture(draws)) } answers {}
        }
    }

    private open class PendingQueue {
        val tasks = mutableListOf<Runnable>()
        val queue = mockk<DrawQueue>()

        fun drain() {
            while (tasks.isNotEmpty()) tasks.removeAt(0).run()
        }

        init {
            every { queue.post(any()) } answers { tasks.add(firstArg()) }
            every { queue.remove(any()) } answers {
                tasks.remove(firstArg<Runnable>())
                Unit
            }
        }
    }
}
