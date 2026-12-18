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
    private val processStartTimeNs: () -> Long?,
    private val observeFirstDraw: (Activity, Any, (FirstDrawSignal) -> Unit) -> LaunchDraw,
    private val deliverMeasurement: (TtidMeasurement) -> Unit,
    private val expiryScheduler: LaunchExpiry,
    private val monotonicTimeNs: () -> Long,
    private val isEligibleActivity: (Activity) -> Boolean = { true },
) : LaunchActivitySink {
    private inner class Pending(
        val start: Long,
        val type: LaunchStartType,
    ) {
        // Keep each Activity's token with its observer so retired or stale callbacks cannot win.
        val candidates = IdentityHashMap<Activity, Pair<Any, LaunchDraw>>()

        // Rechecking pending identity makes a queued timer inert after the launch is finished.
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
        if (closed || live.containsKey(activity) || !isEligibleActivity(activity)) return
        val replacing = replacement != null && replacement == activity.componentName.flattenToString()
        replacement = null
        val wasEmpty = live.isEmpty()
        live[activity] = true
        // Keep the original start when a router disappears before drawing; the next eligible
        // Activity becomes another candidate for the same launch.
        pending?.let { if (createdNs - it.start > LIMIT) finish(it) }
        val existing = pending
        val launch = existing ?: if (wasEmpty && !replacing) open(createdNs) else return
        val token = Any()
        launch.candidates[activity] = token to observeFirstDraw(activity, token, ::draw)
        if (existing == null) schedule(launch)
    }

    private fun open(createdNs: Long): Pending {
        val processStartNs = if (coldAvailable) processStartTimeNs() else null
        coldAvailable = false
        val launch =
            if (processStartNs != null && createdNs - processStartNs in 0..10_000_000_000L) {
                Pending(processStartNs, LaunchStartType.COLD)
            } else {
                Pending(createdNs, LaunchStartType.WARM)
            }
        pending = launch
        return launch
    }

    private fun schedule(launch: Pending) {
        expiryScheduler.cancel(launch.timer)
        val ageNs = monotonicTimeNs() - launch.start
        if (ageNs > LIMIT) {
            finish(launch)
            return
        }
        // Round up and recheck when fired so the deadline remains valid through exactly 60 seconds.
        val remainingNs = LIMIT - ageNs.coerceAtLeast(0)
        if (!expiryScheduler.post(launch.timer, remainingNs / 1_000_000 + 1)) finish(launch)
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
        // Suppress only the matching next creation; interleaved or abandoned recreations are
        // ambiguous, so this marker is intentionally a one-shot heuristic.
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
        // The first valid subscribed draw owns attribution, even if another Activity draws later.
        val durationNs = signal.drawNs - launch.start
        if (durationNs < 0) {
            launch.candidates
                .remove(candidate.key)
                ?.second
                ?.cancel()
            return
        }
        finish(launch)
        if (durationNs <= LIMIT) {
            deliverMeasurement(TtidMeasurement(durationNs, signal.drawEpochNs, launch.type))
        }
    }

    private fun finish(launch: Pending) {
        if (pending !== launch) return
        pending = null
        val draws = launch.candidates.values.map { it.second }
        launch.candidates.clear()
        expiryScheduler.cancel(launch.timer)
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
