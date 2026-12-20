/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.android.instrumentation.applaunchvitals

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Handler
import android.view.View
import android.view.ViewTreeObserver
import android.view.Window
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.slot
import io.mockk.unmockkAll
import io.mockk.verify
import io.opentelemetry.android.AndroidClock
import io.opentelemetry.android.OpenTelemetryRum
import org.assertj.core.api.Assertions.assertThat
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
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

    @After
    fun releaseMocks() = unmockkAll()

    @Test
    fun `installed forwarding delivers once and physically retires observers and expiry`() {
        with(InstalledWindow()) {
            create()
            assertThat(timers).hasSize(1)
            callbacks.captured.onActivityResumed(activity)
            draws.single().onDraw()
            drain()
            draws.single().onDraw()
            callbacks.captured.onActivityResumed(activity)
            drain()
            verify(exactly = 1) { anyConstructed<VitalsReporter>().reportTtid(any()) }
            assertRetired()
            close()
        }
    }

    @Test
    fun `copied lifecycle callbacks cannot mutate a pending subscription before cleanup`() {
        with(InstalledWindow()) {
            every { window.peekDecorView() } returns null
            create()
            onWorker { close() }
            val fresh = mockk<Activity>(relaxed = true)
            callbacks.captured.onActivityCreated(fresh, null)
            verify(exactly = 0) { fresh.window }
            every { window.peekDecorView() } returns view
            callbacks.captured.onActivityResumed(activity)
            verify(exactly = 1) { window.peekDecorView() }
            callbacks.captured.onActivityDestroyed(activity)
            verify(exactly = 0) { anyConstructed<MainDrawQueue>().remove(any()) }
            assertThat(timers).hasSize(1)
            cleanups.removeAt(0).run()
            drain()
            assertThat(timers).isEmpty()
            assertThat(tasks).isEmpty()
            verify(exactly = 0) { view.addOnAttachStateChangeListener(any()) }
            verify(exactly = 0) { anyConstructed<VitalsReporter>().reportTtid(any()) }
        }
    }

    @Test
    fun `main and worker close retire queued draw and expiry after main drains`() {
        for (offMain in listOf(false, true)) {
            with(InstalledWindow()) {
                create()
                draws.single().onDraw()
                val delivery = tasks.single()
                val expiry = timers.single()
                if (offMain) {
                    onWorker { close() }
                    assertThat(timers).hasSize(1)
                    verify(exactly = 0) { view.removeOnAttachStateChangeListener(any()) }
                    cleanups.removeAt(0).run()
                } else {
                    close()
                }
                drain()
                delivery.run()
                expiry.run()
                callbacks.captured.onActivityResumed(activity)
                create()
                assertRetired()
                verify(exactly = 0) { anyConstructed<VitalsReporter>().reportTtid(any()) }
                verify(exactly = 1) { application.unregisterActivityLifecycleCallbacks(callbacks.captured) }
            }
            unmockkAll()
        }
    }

    @Test
    fun `installed destruction cancels queued draw and shutdown retires remaining expiry`() {
        with(InstalledWindow()) {
            create()
            draws.single().onDraw()
            callbacks.captured.onActivityDestroyed(activity)
            drain()
            verify(exactly = 1) { observer.removeOnDrawListener(draws.single()) }
            close()
            assertRetired()
            verify(exactly = 0) { anyConstructed<VitalsReporter>().reportTtid(any()) }
        }
    }

    @Test
    fun `emission admission permits reporting across close but rejects admission after close`() {
        for (closeFirst in listOf(false, true)) {
            with(InstalledWindow()) {
                every { anyConstructed<VitalsReporter>().reportTtid(any()) } answers {
                    onWorker { close() }
                    callOriginal()
                }
                create()
                draws.single().onDraw()
                if (closeFirst) onWorker { close() }
                tasks.removeAt(0).run()
                assertThat(cleanups).hasSize(1)
                verify(exactly = if (closeFirst) 0 else 1) { anyConstructed<VitalsReporter>().reportTtid(any()) }
                cleanups.removeAt(0).run()
                drain()
                assertRetired()
            }
            unmockkAll()
        }
    }

    @Test
    fun `rejected expiry retires immediately while rejected shutdown closes and warns once`() {
        with(InstalledWindow()) {
            every { anyConstructed<Handler>().postDelayed(any<Runnable>(), any<Long>()) } returns false
            create()
            drain()
            assertRetired()
            close()
        }
        with(InstalledWindow()) {
            create()
            every { anyConstructed<Handler>().post(any<Runnable>()) } returns false
            onWorker {
                close()
                close()
            }
            assertThat(timers).hasSize(1)
            verify(exactly = 0) { observer.removeOnDrawListener(any()) }
            create()
            callbacks.captured.onActivityResumed(activity)
            draws.single().onDraw()
            drain()
            verify(exactly = 0) { anyConstructed<VitalsReporter>().reportTtid(any()) }
            verify(exactly = 1) { application.unregisterActivityLifecycleCallbacks(callbacks.captured) }
            assertThat(ShadowLog.getLogsForTag("AppLaunchVitals").count { it.msg.contains("cleanup rejected") }).isEqualTo(1)
            callbacks.captured.onActivityDestroyed(activity)
        }
    }

    @Test
    fun `owner is published before synchronous registration and missing Application skips`() {
        val instrumentation = AppLaunchVitalsInstrumentation()
        val rum = mockk<OpenTelemetryRum>(relaxed = true)
        val application = mockk<Application>(relaxed = true)
        every { application.registerActivityLifecycleCallbacks(any()) } answers {
            onWorker { instrumentation.uninstall(application, rum) }
        }
        instrumentation.install(application, rum)
        verify(exactly = 1) { application.unregisterActivityLifecycleCallbacks(any()) }
        every { application.registerActivityLifecycleCallbacks(any()) } answers {}
        val other = mockk<OpenTelemetryRum>(relaxed = true)
        instrumentation.install(application, rum)
        instrumentation.install(application, other)
        instrumentation.uninstall(application, other)
        verify(exactly = 2) { application.registerActivityLifecycleCallbacks(any()) }
        verify(exactly = 1) { application.unregisterActivityLifecycleCallbacks(any()) }
        instrumentation.uninstall(application, rum)
        verify(exactly = 2) { application.unregisterActivityLifecycleCallbacks(any()) }
        instrumentation.install(application, other)
        verify(exactly = 3) { application.registerActivityLifecycleCallbacks(any()) }
        instrumentation.uninstall(application, other)
        verify(exactly = 3) { application.unregisterActivityLifecycleCallbacks(any()) }
        val context = mockk<Context>()
        every { context.applicationContext } returns context
        instrumentation.install(context, rum)
        instrumentation.uninstall(context, rum)
        assertThat(ShadowLog.getLogsForTag("AppLaunchVitals").any { it.msg.contains("without an Application") }).isTrue()
    }

    private class InstalledWindow : DrawingWindow() {
        val application = mockk<Application>(relaxed = true)
        val callbacks = slot<Application.ActivityLifecycleCallbacks>()
        val activity = mockk<Activity>(relaxed = true)
        val timers = mutableListOf<Runnable>()
        val cleanups = mutableListOf<Runnable>()
        private val rum = mockk<OpenTelemetryRum>(relaxed = true)
        private val instrumentation = AppLaunchVitalsInstrumentation()

        init {
            mockkConstructor(Handler::class, MainDrawQueue::class, VitalsReporter::class)
            every { anyConstructed<MainDrawQueue>().post(any()) } answers { tasks.add(firstArg()) }
            every { anyConstructed<MainDrawQueue>().remove(any()) } answers {
                tasks.remove(firstArg<Runnable>())
                Unit
            }
            every { anyConstructed<Handler>().postDelayed(any<Runnable>(), any<Long>()) } answers { timers.add(firstArg()) }
            every { anyConstructed<Handler>().removeCallbacks(any<Runnable>()) } answers {
                timers.remove(firstArg<Runnable>())
                Unit
            }
            every { anyConstructed<Handler>().post(any<Runnable>()) } answers { cleanups.add(firstArg()) }
            every { anyConstructed<VitalsReporter>().reportTtid(any()) } answers {}
            every { activity.window } returns window
            every { application.registerActivityLifecycleCallbacks(capture(callbacks)) } answers {}
            onWorker { instrumentation.install(application, rum) }
            verify(exactly = 0) { window.peekDecorView() }
        }

        fun create() {
            callbacks.captured.onActivityCreated(activity, null)
        }

        fun close() = instrumentation.uninstall(application, rum)

        fun assertRetired() {
            assertThat(timers).isEmpty()
            assertThat(tasks).isEmpty()
            verify(exactly = 1) { observer.removeOnDrawListener(draws.single()) }
            verify(exactly = 1) { view.removeOnAttachStateChangeListener(attachment.captured) }
        }
    }

    private open class DrawingWindow : PendingQueue() {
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

private fun onWorker(block: () -> Unit) {
    val task = FutureTask { block() }
    Thread(task).start()
    task.get(5, TimeUnit.SECONDS)
}
