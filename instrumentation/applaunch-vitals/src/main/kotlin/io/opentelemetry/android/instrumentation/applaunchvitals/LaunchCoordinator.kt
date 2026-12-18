/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.android.instrumentation.applaunchvitals

import android.app.Activity
import java.util.IdentityHashMap

internal enum class LaunchStartType { COLD, WARM }

internal data class TtidMeasurement(
    val durationNs: Long,
    val firstDrawEpochNs: Long,
    val startType: LaunchStartType,
)

internal interface LaunchDraw {
    fun resume()

    fun cancel()
}

internal interface LaunchExpiry {
    fun post(
        task: Runnable,
        delayMs: Long,
    ): Boolean

    fun cancel(task: Runnable)
}

// All lifecycle, timer and draw entry points are confined to main.
internal class LaunchCoordinator(
    private val processStart: () -> Long?,
    private val subscribe: (Activity, Any, (FirstDrawSignal) -> Unit) -> LaunchDraw,
    private val sink: (TtidMeasurement) -> Unit,
    private val expiry: LaunchExpiry,
    private val nanoTime: () -> Long,
    private val eligible: (Activity) -> Boolean = { true },
) : LaunchActivitySink {
    private inner class Pending(
        val start: Long,
        val type: LaunchStartType,
    ) {
        val candidates = IdentityHashMap<Activity, Pair<Any, LaunchDraw>>()
        val timer = Runnable { if (pending === this) schedule(this) }
    }

    private val live = IdentityHashMap<Activity, Boolean>()
    private var pending: Pending? = null
    private var coldAvailable = true
    private var replacement: String? = null
    private var closed = false

    override fun created(
        activity: Activity,
        createdNs: Long,
    ) {
        if (closed || live.containsKey(activity) || !eligible(activity)) return
        val replacing = replacement != null && replacement == activity.componentName.flattenToString()
        replacement = null
        val wasEmpty = live.isEmpty()
        live[activity] = true
        pending?.let { if (createdNs - it.start > LIMIT) finish(it) }
        val existing = pending
        val launch = existing ?: if (wasEmpty && !replacing) open(createdNs) else return
        val token = Any()
        launch.candidates[activity] = token to subscribe(activity, token, ::draw)
        if (existing == null) schedule(launch)
    }

    private fun open(createdNs: Long): Pending {
        val process = if (coldAvailable) processStart() else null
        coldAvailable = false
        val launch =
            if (process != null && createdNs - process in 0..10_000_000_000L) {
                Pending(process, LaunchStartType.COLD)
            } else {
                Pending(createdNs, LaunchStartType.WARM)
            }
        pending = launch
        return launch
    }

    private fun schedule(launch: Pending) {
        expiry.cancel(launch.timer)
        val age = nanoTime() - launch.start
        if (age > LIMIT) {
            finish(launch)
            return
        }
        val remaining = LIMIT - age.coerceAtLeast(0)
        if (!expiry.post(launch.timer, remaining / 1_000_000 + 1)) finish(launch)
    }

    override fun resumed(activity: Activity) {
        pending
            ?.candidates
            ?.get(activity)
            ?.second
            ?.resume()
    }

    override fun destroyed(
        activity: Activity,
        changingConfigurations: Boolean,
    ) {
        if (closed || live.remove(activity) == null) return
        if (changingConfigurations) replacement = activity.componentName.flattenToString()
        pending
            ?.candidates
            ?.remove(activity)
            ?.second
            ?.cancel()
    }

    private fun draw(signal: FirstDrawSignal) {
        val launch = pending ?: return
        val candidate = launch.candidates.entries.firstOrNull { it.value.first === signal.token } ?: return
        val duration = signal.drawNs - launch.start
        if (duration < 0) {
            launch.candidates
                .remove(candidate.key)
                ?.second
                ?.cancel()
            return
        }
        finish(launch)
        if (duration <= LIMIT) sink(TtidMeasurement(duration, signal.drawEpochNs, launch.type))
    }

    private fun finish(launch: Pending) {
        if (pending !== launch) return
        pending = null
        val draws = launch.candidates.values.map { it.second }
        launch.candidates.clear()
        expiry.cancel(launch.timer)
        draws.forEach { it.cancel() }
    }

    fun shutdown() {
        closed = true
        live.clear()
        replacement = null
        pending?.let(::finish)
    }

    private companion object {
        const val LIMIT = 60_000_000_000L
    }
}
