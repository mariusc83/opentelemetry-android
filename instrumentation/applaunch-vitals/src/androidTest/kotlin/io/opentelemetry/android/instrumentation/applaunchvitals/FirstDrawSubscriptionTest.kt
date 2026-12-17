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
    fun delayedWindowDeliversOnlyAfterPermittedDraw() = exerciseDraw("deliver")

    @Test
    fun cancellationDuringDrawSuppressesDelivery() = exerciseDraw("cancel")

    @Test
    fun destructionBeforeDrawSuppressesDelivery() = exerciseDraw("destroy")

    private fun exerciseDraw(mode: String) {
        withActivity { activity ->
            instrumentation.runOnMainSync {
                activity.prepareWindow()
                assertNotNull(activity.window.peekDecorView())
                assertFalse(activity.window.peekDecorView().isAttachedToWindow)
                activity.subscribe()
                activity.subscription.onResumed()
                activity.attachWindow()
                activity.cancelInDraw = mode == "cancel"
            }
            activity.vetoed.awaitMilestone("attached window reaches the closed pre-draw gate")
            instrumentation.runOnMainSync {
                assertTrue(activity.window.peekDecorView().isAttachedToWindow)
                assertTrue(activity.signals.isEmpty())
                if (mode == "destroy") {
                    activity.finish()
                    return@runOnMainSync
                }
                // Reattach while still gated, exercising retirement of the original observer.
                if (mode == "deliver") {
                    activity.windowManager.removeViewImmediate(activity.window.decorView)
                    activity.attachWindow()
                }
                activity.allowDraw = true
                activity.window.peekDecorView().invalidate()
            }
            if (mode == "destroy") {
                activity.destroyed.awaitMilestone("Activity destruction completes")
            } else {
                activity.drawn.awaitMilestone("fixture view draws after opening the gate")
            }
            if (mode != "deliver") {
                instrumentation.waitForIdleSync()
                instrumentation.runOnMainSync {
                    assertTrue(activity.signals.isEmpty())
                    assertEquals(0, activity.clockReads)
                }
                return
            }
            activity.delivered.awaitMilestone("first draw delivers the subscribed signal")
            activity.sentinel.awaitMilestone("ordinary sentinel runs")
            instrumentation.runOnMainSync {
                assertEquals(1, activity.signals.size)
                assertSame(activity.token, activity.signals.single().token)
                assertEquals(123L, activity.signals.single().drawEpochNs)
                assertEquals(-456L, activity.signals.single().drawNs)
                assertTrue(activity.events.indexOf("view") < activity.events.indexOf("nano"))
                assertTrue(activity.events.indexOf("nano") < activity.events.indexOf("epoch"))
                assertTrue(activity.events.indexOf("sink") < activity.events.indexOf("sentinel"))
                activity.fixtureView.invalidate()
            }
            activity.redrawn.awaitMilestone("another frame draws")
            instrumentation.waitForIdleSync()
            instrumentation.runOnMainSync {
                assertEquals(1, activity.signals.size)
            }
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
                assertTrue(activity.events.contains("traversal"))
                assertTrue(activity.events.indexOf("ready") < activity.events.indexOf("traversal"))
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
    val token = Any()
    val vetoed = CountDownLatch(1)
    val drawn = CountDownLatch(1)
    val delivered = CountDownLatch(1)
    var cancelInDraw = false
    var allowDraw = false
    var decorAbsentBeforeSubscription = false
    var decorAbsentAfterSubscription = false
    val probed = CountDownLatch(1)
    var decorAbsentAtResume = false
    var decorPresentAtProbe = false
    private val handler = Handler(Looper.getMainLooper())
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
                    handler.sendMessageAtFrontOfQueue(message)
                    // Front insertion places the subscription's absent-decor probe ahead of ours.
                    subscription.onResumed()
                    if (!decorAbsentAtResume) witnessReadiness()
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

    private fun witnessReadiness() {
        val decor = checkNotNull(window.peekDecorView())
        events.add("ready")
        decor.viewTreeObserver.addOnPreDrawListener {
            events.add("traversal")
            true
        }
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
                nanoTime = {
                    events.add("nano")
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
                    if (drawn.count == 0L) {
                        redrawn.countDown()
                    } else {
                        handler.post {
                            events.add("sentinel")
                            sentinel.countDown()
                        }
                    }
                    drawn.countDown()
                }
            }
        setContentView(fixtureView)
        var cancellationRegistered = false
        gate =
            ViewTreeObserver
                .OnPreDrawListener {
                    if (!allowDraw) vetoed.countDown()
                    if (allowDraw && cancelInDraw && !cancellationRegistered) {
                        cancellationRegistered = true
                        window.decorView.viewTreeObserver.addOnDrawListener { subscription.cancel() }
                    }
                    allowDraw
                }.also { window.decorView.viewTreeObserver.addOnPreDrawListener(it) }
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
