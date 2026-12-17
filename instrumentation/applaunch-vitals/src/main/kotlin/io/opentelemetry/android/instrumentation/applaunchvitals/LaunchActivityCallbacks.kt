/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.android.instrumentation.applaunchvitals

import android.app.Activity
import android.app.Application
import android.os.Build
import android.os.Bundle

internal interface LaunchActivitySink {
    fun created(
        activity: Activity,
        createdNs: Long,
    )

    fun destroyed(
        activity: Activity,
        changingConfigurations: Boolean,
    )
}

internal class LaunchActivityCallbacks(
    private val sink: LaunchActivitySink,
    private val nanoTime: () -> Long = System::nanoTime,
) : Application.ActivityLifecycleCallbacks {
    override fun onActivityPreCreated(
        activity: Activity,
        savedInstanceState: Bundle?,
    ) {
        if (Build.VERSION.SDK_INT >= 29) sink.created(activity, nanoTime())
    }

    override fun onActivityCreated(
        activity: Activity,
        savedInstanceState: Bundle?,
    ) {
        if (Build.VERSION.SDK_INT < 29) sink.created(activity, nanoTime())
    }

    override fun onActivityDestroyed(activity: Activity) {
        sink.destroyed(activity, activity.isChangingConfigurations)
    }

    override fun onActivityStarted(activity: Activity) {}

    override fun onActivityResumed(activity: Activity) {}

    override fun onActivityPaused(activity: Activity) {}

    override fun onActivityStopped(activity: Activity) {}

    override fun onActivitySaveInstanceState(
        activity: Activity,
        outState: Bundle,
    ) {}
}
