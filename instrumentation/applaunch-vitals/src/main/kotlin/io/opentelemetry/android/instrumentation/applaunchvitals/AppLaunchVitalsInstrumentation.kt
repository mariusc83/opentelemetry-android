/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.android.instrumentation.applaunchvitals

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.google.auto.service.AutoService
import io.opentelemetry.android.OpenTelemetryRum
import io.opentelemetry.android.instrumentation.AndroidInstrumentation
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

@AutoService(AndroidInstrumentation::class)
internal class AppLaunchVitalsInstrumentation : AndroidInstrumentation {
    private val owner = AtomicReference<Installation?>()

    override val name: String = "applaunch-vitals"

    override fun install(
        context: Context,
        openTelemetryRum: OpenTelemetryRum,
    ) {
        val application = context as? Application ?: context.applicationContext as? Application
        if (application == null) {
            Log.w(TAG, "Cannot install app-launch vitals without an Application")
            return
        }
        val installation = Installation(application, openTelemetryRum)
        if (owner.compareAndSet(null, installation)) {
            application.registerActivityLifecycleCallbacks(installation.callbacks)
        } else {
            Log.w(TAG, "App-launch vitals already installed; skipping duplicate installation")
        }
    }

    override fun uninstall(
        context: Context,
        openTelemetryRum: OpenTelemetryRum,
    ) {
        val installation = owner.get() ?: return
        if (installation.rum === openTelemetryRum && owner.compareAndSet(installation, null)) installation.close()
    }

    private class Installation(
        private val application: Application,
        val rum: OpenTelemetryRum,
    ) {
        private val closed = AtomicBoolean()
        private val handler = Handler(Looper.getMainLooper())
        private val reporter = VitalsReporter.create(rum.openTelemetry)
        private val coordinator =
            LaunchCoordinator(
                processStartTimeNs = { ProcessStartTime.nanos },
                observeFirstDraw = { activity, token, sink ->
                    val subscription = FirstDrawSubscription(activity.window, token, rum.androidClock, sink)
                    object : LaunchDraw {
                        override fun resume() = subscription.onResumed()

                        override fun cancel() = subscription.cancel()
                    }
                },
                deliverMeasurement = { if (!closed.get()) reporter.reportTtid(it) },
                expiryScheduler =
                    object : LaunchExpiry {
                        override fun post(
                            task: Runnable,
                            delayMs: Long,
                        ): Boolean = handler.postDelayed(task, delayMs)

                        override fun cancel(task: Runnable) = handler.removeCallbacks(task)
                    },
                monotonicTimeNs = System::nanoTime,
            )
        val callbacks =
            LaunchActivityCallbacks(
                object : LaunchActivitySink {
                    override fun created(
                        activity: Activity,
                        createdNs: Long,
                    ) {
                        if (!closed.get()) coordinator.created(activity, createdNs)
                    }

                    override fun resumed(activity: Activity) {
                        if (!closed.get()) coordinator.resumed(activity)
                    }

                    override fun destroyed(
                        activity: Activity,
                        changingConfigurations: Boolean,
                    ) {
                        if (!closed.get()) coordinator.destroyed(activity, changingConfigurations)
                    }
                },
            )

        fun close() {
            closed.set(true)
            application.unregisterActivityLifecycleCallbacks(callbacks)
            if (Looper.myLooper() == Looper.getMainLooper()) {
                coordinator.shutdown()
            } else if (!handler.post { coordinator.shutdown() }) {
                Log.w(TAG, "App-launch vitals cleanup rejected; main-thread resources may remain")
            }
        }
    }

    private companion object {
        const val TAG = "AppLaunchVitals"
    }
}
