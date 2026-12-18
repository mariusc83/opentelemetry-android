/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.android.instrumentation.applaunchvitals

import android.app.Activity
import android.app.Application
import android.os.Build
import android.os.Bundle
import androidx.annotation.MainThread

@MainThread
internal interface LaunchActivitySink {
    fun created(
        activity: Activity,
        createdNs: Long,
    )

    fun resumed(activity: Activity) {}

    fun destroyed(
        activity: Activity,
        changingConfigurations: Boolean,
    )
}

internal class LaunchActivityCallbacks(
    private val sink: LaunchActivitySink,
    private val nanoTime: () -> Long = System::nanoTime,
) : Application.ActivityLifecycleCallbacks {
    // API 29 added pre-create, which captures time before Activity.onCreate runs.
    // Older versions first notify us when the Activity calls super.onCreate.
    // Use only one of these callbacks per API level so each Activity reports creation once.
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

    override fun onActivityResumed(activity: Activity) {
        sink.resumed(activity)
    }

    override fun onActivityPaused(activity: Activity) {}

    override fun onActivityStopped(activity: Activity) {}

    override fun onActivitySaveInstanceState(
        activity: Activity,
        outState: Bundle,
    ) {}
}
