/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.android.instrumentation.applaunchvitals

import android.os.Handler
import android.os.Looper
import android.os.Message
import android.view.View
import android.view.ViewTreeObserver
import android.view.Window
import io.opentelemetry.android.AndroidClock

internal data class FirstDrawSignal(
    val token: Any,
    val drawNs: Long,
    val drawEpochNs: Long,
)

internal interface DrawQueue {
    fun post(task: Runnable): Boolean

    fun remove(task: Runnable)
}

internal class MainDrawQueue : DrawQueue {
    private val handler = Handler(Looper.getMainLooper())

    override fun post(task: Runnable): Boolean =
        handler.sendMessageAtFrontOfQueue(Message.obtain(handler, task).apply { isAsynchronous = true })

    override fun remove(task: Runnable) {
        handler.removeCallbacks(task)
    }
}

// All entry points and callbacks are confined to main. The owner cancels on destruction/shutdown.
internal class FirstDrawSubscription(
    window: Window,
    token: Any,
    clock: AndroidClock,
    sink: (FirstDrawSignal) -> Unit,
    private val queue: DrawQueue = MainDrawQueue(),
    private val nanoTime: () -> Long = System::nanoTime,
) {
    private var window: Window? = window
    private var token: Any? = token
    private var clock: AndroidClock? = clock
    private var sink: ((FirstDrawSignal) -> Unit)? = sink
    private var decor: View? = null
    private var registration: Pair<ViewTreeObserver, ViewTreeObserver.OnDrawListener>? = null
    private var generation = 0
    private var terminal = false
    private var pending = false
    private var probePending = false
    private val probe =
        Runnable {
            probePending = false
            findDecor()
        }
    private val delivery =
        Runnable {
            if (pending && !terminal) {
                val signal = FirstDrawSignal(checkNotNull(token), nanoTime(), checkNotNull(clock).now())
                val receiver = sink
                cancel()
                receiver?.invoke(signal)
            }
        }
    private val attachment =
        object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) {
                arm(view)
            }

            override fun onViewDetachedFromWindow(view: View) {
                retireRegistration()
            }
        }

    init {
        findDecor()
    }

    fun onResumed() {
        findDecor()
        if (!terminal && decor == null && !probePending) {
            probePending = true
            if (!queue.post(probe)) cancel()
        }
    }

    private fun findDecor() {
        if (terminal || pending || decor != null) return
        val view = window?.peekDecorView() ?: return
        decor = view
        view.addOnAttachStateChangeListener(attachment)
        if (view.isAttachedToWindow) arm(view)
    }

    private fun arm(view: View) {
        if (terminal || pending || registration != null) return
        val observer = view.viewTreeObserver
        if (!observer.isAlive) return
        val currentGeneration = ++generation
        val listener =
            ViewTreeObserver.OnDrawListener {
                if (terminal || pending) return@OnDrawListener
                if (registration?.first === observer && generation == currentGeneration) {
                    pending = true
                    if (!queue.post(delivery)) cancel()
                }
            }
        registration = observer to listener
        observer.addOnDrawListener(listener)
    }

    private fun retireRegistration() {
        val (observer, listener) = registration ?: return
        registration = null
        generation++
        // A caller can cancel inside another draw listener. Never remove during dispatch.
        queue.post(Runnable { if (observer.isAlive) observer.removeOnDrawListener(listener) })
    }

    fun cancel() {
        if (terminal) return
        terminal = true
        pending = false
        queue.remove(probe)
        queue.remove(delivery)
        retireRegistration()
        decor?.removeOnAttachStateChangeListener(attachment)
        decor = null
        window = null
        token = null
        clock = null
        sink = null
    }
}
