/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.android.instrumentation.applaunchvitals

import android.app.Activity
import android.content.Intent
import android.graphics.Canvas
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.util.Log
import android.view.View
import android.view.ViewTreeObserver
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.opentelemetry.android.AndroidClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class FirstDrawSubscriptionTest {
    @Test
    fun delayedWindowDeliversOnlyAfterPermittedDraw() {
        withActivity { activity ->
            prepareGatedWindow(activity)
            activity.vetoed.awaitMilestone("attached window reaches the closed pre-draw gate")
            instrumentation.runOnMainSync {
                assertTrue(activity.window.peekDecorView().isAttachedToWindow)
                assertTrue(activity.signals.isEmpty())
                // Reattach while still gated, exercising retirement of the original observer.
                activity.windowManager.removeViewImmediate(activity.window.decorView)
                activity.attachWindow()
                activity.allowDraw = true
                activity.window.peekDecorView().invalidate()
            }
            activity.drawn.awaitMilestone("fixture view draws after opening the gate")
            activity.delivered.awaitMilestone("first draw delivers the subscribed signal")
            activity.sentinel.awaitMilestone("ordinary sentinel runs")
            instrumentation.runOnMainSync {
                assertEquals(1, activity.signals.size)
                assertSame(activity.token, activity.signals.single().token)
                assertEquals(123L, activity.signals.single().drawEpochNs)
                assertEquals(-456L, activity.signals.single().drawNs)
                activity.assertOrder("draw:1", "sentinel-post", "enqueue:1", "view", "nano", "epoch", "sink", "sentinel")
                activity.fixtureView.invalidate()
            }
            activity.redrawn.awaitMilestone("another frame draws")
            instrumentation.waitForIdleSync()
            instrumentation.runOnMainSync {
                assertEquals(1, activity.signals.size)
                assertEquals(1, activity.clockReads)
                assertEquals(1, activity.nanoReads)
                activity.assertRetired()
            }
        }
    }

    @Test
    fun cancellationDuringDrawSuppressesDelivery() {
        withActivity { activity ->
            prepareGatedWindow(activity, cancelInDraw = true)
            activity.vetoed.awaitMilestone("attached window reaches the closed pre-draw gate")
            instrumentation.runOnMainSync {
                assertTrue(activity.window.peekDecorView().isAttachedToWindow)
                assertTrue(activity.signals.isEmpty())
                activity.allowDraw = true
                activity.window.peekDecorView().invalidate()
            }
            activity.drawn.awaitMilestone("fixture view draws after opening the gate")
            instrumentation.waitForIdleSync()
            instrumentation.runOnMainSync {
                assertTrue(activity.signals.isEmpty())
                assertEquals(0, activity.clockReads)
                assertEquals(0, activity.nanoReads)
                assertTrue(activity.cancellationObservedEnqueue)
                assertEquals(1, activity.pendingAtCancellation)
                assertTrue(activity.cancellationReached)
                activity.assertRetired()
            }
        }
    }

    @Test
    fun destructionBeforeDrawSuppressesDelivery() {
        withActivity { activity ->
            prepareGatedWindow(activity)
            activity.vetoed.awaitMilestone("attached window reaches the closed pre-draw gate")
            instrumentation.runOnMainSync {
                assertTrue(activity.window.peekDecorView().isAttachedToWindow)
                assertTrue(activity.signals.isEmpty())
                activity.finish()
            }
            activity.destroyed.awaitMilestone("Activity destruction completes")
            instrumentation.waitForIdleSync()
            instrumentation.runOnMainSync {
                assertTrue(activity.signals.isEmpty())
                assertEquals(0, activity.clockReads)
                assertEquals(0, activity.nanoReads)
                activity.assertRetired()
            }
        }
    }

    private fun prepareGatedWindow(
        activity: GatedDrawActivity,
        cancelInDraw: Boolean = false,
    ) {
        instrumentation.runOnMainSync {
            activity.prepareWindow()
            assertNotNull(activity.window.peekDecorView())
            assertFalse(activity.window.peekDecorView().isAttachedToWindow)
            activity.subscribe()
            activity.subscription.onResumed()
            activity.attachWindow()
            activity.cancelInDraw = cancelInDraw
        }
    }

    @Test
    fun standardResumeReadinessPrecedesTraversal() {
        withActivity(standardResume = true) { activity ->
            activity.probed.awaitMilestone("post-resume probe runs")
            activity.delivered.awaitMilestone("standard window delivers")
            instrumentation.runOnMainSync {
                assertTrue(activity.decorAbsentBeforeSubscription)
                assertTrue(activity.decorAbsentAfterSubscription)
                assertEquals(Build.VERSION.SDK_INT < 29, activity.decorAbsentAtResume)
                assertTrue(activity.decorPresentAtProbe)
                assertEquals(1, activity.signals.size)
                activity.assertOrder("witness-ready", "draw:1", "enqueue:1", "nano", "epoch", "sink")
                if (activity.decorAbsentAtResume) {
                    activity.assertOrder("witness-ready", "run:0", "draw:1", "enqueue:1")
                }
                activity.assertRetired()
            }
        }
    }

    private fun CountDownLatch.awaitMilestone(message: String) {
        assertTrue(message, await(5, TimeUnit.SECONDS))
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private inline fun withActivity(
        standardResume: Boolean = false,
        block: (GatedDrawActivity) -> Unit,
    ) {
        val activity =
            instrumentation.startActivitySync(
                Intent(instrumentation.context, GatedDrawActivity::class.java)
                    .putExtra("standardResume", standardResume)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            ) as GatedDrawActivity
        try {
            block(activity)
        } finally {
            instrumentation.runOnMainSync {
                activity.release()
                activity.finish()
            }
            instrumentation.waitForIdleSync()
        }
    }
}

class GatedDrawActivity : Activity() {
    internal lateinit var subscription: FirstDrawSubscription
    internal val signals = mutableListOf<FirstDrawSignal>()
    val events = mutableListOf<String>()
    lateinit var fixtureView: View
    val sentinel = CountDownLatch(1)
    val redrawn = CountDownLatch(1)
    val destroyed = CountDownLatch(1)
    var clockReads = 0
    var nanoReads = 0
    private var frame = 0
    private var inTraversal = false
    private val queued = mutableMapOf<Runnable, Runnable>()
    private val mainQueue = MainDrawQueue()
    val token = Any()
    val vetoed = CountDownLatch(1)
    val drawn = CountDownLatch(1)
    val delivered = CountDownLatch(1)
    var cancelInDraw = false
    var cancellationReached = false
    var cancellationObservedEnqueue = false
    var pendingAtCancellation = 0
    private var cancellationRegistration: Pair<ViewTreeObserver, ViewTreeObserver.OnDrawListener>? = null
    var allowDraw = false
    var decorAbsentBeforeSubscription = false
    var decorAbsentAfterSubscription = false
    val probed = CountDownLatch(1)
    var decorAbsentAtResume = false
    var decorPresentAtProbe = false
    private val handler = Handler(Looper.getMainLooper())
    private val queue =
        object : DrawQueue {
            override fun post(task: Runnable): Boolean {
                events.add("enqueue:$frame")
                if (inTraversal) events.add("draw-enqueue")
                val wrapper =
                    Runnable {
                        queued.remove(task)
                        events.add("run:$frame")
                        task.run()
                    }
                queued[task] = wrapper
                return mainQueue.post(wrapper).also { if (!it) queued.remove(task) }
            }

            override fun remove(task: Runnable) {
                queued.remove(task)?.let { mainQueue.remove(it) }
            }
        }

    fun assertRetired() {
        assertTrue("no pending subscription callbacks", queued.isEmpty())
    }

    private val probe =
        Runnable {
            decorPresentAtProbe = window.peekDecorView() != null
            if (decorAbsentAtResume) witnessReadiness()
            Log.i("TTID-3", "probe: decorPresent=$decorPresentAtProbe")
            probed.countDown()
        }
    private val callbacks =
        LaunchActivityCallbacks(
            object : LaunchActivitySink {
                override fun created(
                    activity: Activity,
                    createdNs: Long,
                ) {}

                override fun resumed(activity: Activity) {
                    if (activity !== this@GatedDrawActivity || !::subscription.isInitialized) return
                    decorAbsentAtResume = window.peekDecorView() == null
                    Log.i("TTID-3", "resume: decorAbsent=$decorAbsentAtResume")
                    val message = Message.obtain(handler, probe)
                    message.isAsynchronous = true
                    if (!decorAbsentAtResume) witnessReadiness()
                    subscription.onResumed()
                    // Install the witness before the subscription's bounded probe arms on attach.
                    handler.sendMessageAtFrontOfQueue(message)
                }

                override fun destroyed(
                    activity: Activity,
                    changingConfigurations: Boolean,
                ) {
                    if (activity === this@GatedDrawActivity && ::subscription.isInitialized) subscription.cancel()
                }
            },
        )
    private var gate: ViewTreeObserver.OnPreDrawListener? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        application.registerActivityLifecycleCallbacks(callbacks)
        if (!intent.getBooleanExtra("standardResume", false)) return
        decorAbsentBeforeSubscription = window.peekDecorView() == null
        subscribe()
        decorAbsentAfterSubscription = window.peekDecorView() == null
    }

    private var witness: Pair<ViewTreeObserver, ViewTreeObserver.OnDrawListener>? = null
    private val witnessAttachment =
        object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) {
                armWitness(view)
            }

            override fun onViewDetachedFromWindow(view: View) {
                removeWitness()
            }
        }

    private fun witnessReadiness() {
        val decor = checkNotNull(window.peekDecorView())
        decor.addOnAttachStateChangeListener(witnessAttachment)
        if (decor.isAttachedToWindow) armWitness(decor)
        events.add("witness-ready")
    }

    private fun armWitness(view: View) {
        val observer = view.viewTreeObserver
        val listener =
            ViewTreeObserver.OnDrawListener {
                frame++
                inTraversal = true
                events.add("draw:$frame")
                if (frame == 1) {
                    events.add("sentinel-post")
                    handler.post {
                        events.add("sentinel")
                        sentinel.countDown()
                    }
                }
            }
        witness = observer to listener
        observer.addOnDrawListener(listener)
    }

    private fun removeWitness() {
        witness?.let { (observer, listener) -> if (observer.isAlive) observer.removeOnDrawListener(listener) }
        witness = null
    }

    fun assertOrder(vararg ordered: String) {
        val indices = ordered.map { events.indexOf(it) }
        assertTrue(
            "Expected ${ordered.toList()}; API=${Build.VERSION.SDK_INT}, trace=$events",
            indices.all { it >= 0 } && indices.zipWithNext().all { (a, b) -> a < b },
        )
    }

    fun subscribe() {
        subscription =
            FirstDrawSubscription(
                window,
                token,
                object : AndroidClock {
                    override fun now(): Long {
                        events.add("epoch")
                        clockReads++
                        return 123L
                    }

                    override fun nanoTime(): Long = error("Host monotonic clock must not be used")
                },
                sink = {
                    assertSame(Looper.getMainLooper(), Looper.myLooper())
                    events.add("sink")
                    signals.add(it)
                    delivered.countDown()
                },
                queue = queue,
                nanoTime = {
                    events.add("nano")
                    nanoReads++
                    -456L
                },
            )
    }

    fun prepareWindow() {
        // Visibility does not prevent framework attachment. Retire that root explicitly
        // before installing the fixture view or subscribing to the Activity's own window.
        windowManager.removeViewImmediate(window.decorView)
        fixtureView =
            object : View(this) {
                override fun onDraw(canvas: Canvas) {
                    super.onDraw(canvas)
                    events.add("view")
                    inTraversal = false
                    if (drawn.count == 0L) {
                        redrawn.countDown()
                    }
                    drawn.countDown()
                }
            }
        setContentView(fixtureView)
        witnessReadiness()
        var traversalWitnessed = false
        gate =
            ViewTreeObserver
                .OnPreDrawListener {
                    if (!allowDraw) vetoed.countDown()
                    if (allowDraw && !traversalWitnessed) {
                        traversalWitnessed = true
                        if (cancelInDraw) installCancellationListener()
                    }
                    allowDraw
                }.also { window.decorView.viewTreeObserver.addOnPreDrawListener(it) }
    }

    private fun installCancellationListener() {
        val observer = window.decorView.viewTreeObserver
        var fired = false
        val listener =
            ViewTreeObserver.OnDrawListener {
                if (!fired) {
                    fired = true
                    events.add("cancel-pending:${queued.size}")
                    cancellationObservedEnqueue = events.contains("draw-enqueue")
                    pendingAtCancellation = queued.size
                    subscription.cancel()
                    cancellationReached = true
                }
            }
        cancellationRegistration = observer to listener
        observer.addOnDrawListener(listener)
    }

    fun attachWindow() {
        gate?.let {
            window.decorView.viewTreeObserver.removeOnPreDrawListener(it)
            window.decorView.viewTreeObserver.addOnPreDrawListener(it)
        }
        windowManager.addView(window.decorView, window.attributes)
    }

    fun release() {
        allowDraw = true
        window.peekDecorView()?.removeOnAttachStateChangeListener(witnessAttachment)
        removeWitness()
        cancellationRegistration?.let { (observer, listener) ->
            if (observer.isAlive) observer.removeOnDrawListener(listener)
        }
        cancellationRegistration = null
        application.unregisterActivityLifecycleCallbacks(callbacks)
        handler.removeCallbacks(probe)
        if (::subscription.isInitialized) subscription.cancel()
        val observer = window.peekDecorView()?.viewTreeObserver
        gate?.let { if (observer != null && observer.isAlive) observer.removeOnPreDrawListener(it) }
        gate = null
    }

    override fun onDestroy() {
        super.onDestroy()
        release()
        destroyed.countDown()
    }
}
