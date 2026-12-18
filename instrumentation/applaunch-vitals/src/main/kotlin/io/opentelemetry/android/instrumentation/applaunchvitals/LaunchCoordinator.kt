/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.android.instrumentation.applaunchvitals

import android.app.Activity
import androidx.annotation.MainThread
import java.util.IdentityHashMap

internal enum class LaunchStartType { COLD, WARM }

internal data class TtidMeasurement(
    val durationNs: Long,
    val firstDrawEpochNs: Long,
    val startType: LaunchStartType,
)

@MainThread
internal interface LaunchDraw {
    fun resume()

    fun cancel()
}

@MainThread
internal interface LaunchExpiry {
    fun post(
        task: Runnable,
        delayMs: Long,
    ): Boolean

    fun cancel(task: Runnable)
}

// Collaborators deliver lifecycle, timer and draw callbacks on main.
@MainThread
internal class LaunchCoordinator(
    private val processStartTimeNs: () -> Long?,
    private val observeFirstDraw: (Activity, Any, (FirstDrawSignal) -> Unit) -> LaunchDraw,
    private val deliverMeasurement: (TtidMeasurement) -> Unit,
    private val expiryScheduler: LaunchExpiry,
    private val monotonicTimeNs: () -> Long,
    private val isEligibleActivity: (Activity) -> Boolean = { true },
) : LaunchActivitySink {
    private class Candidate(
        val token: Any,
        val draw: LaunchDraw,
    )

    private inner class Pending(
        val startNs: Long,
        val startType: LaunchStartType,
    ) {
        // Keep each Activity's token with its observer so retired or stale callbacks cannot win.
        val candidates = IdentityHashMap<Activity, Candidate>()

        // Rechecking pending identity makes a queued timer inert after the launch is finished.
        val timer = Runnable { if (pending === this) scheduleExpiry(this) }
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
        val replacing = replacement?.let { it == activity.componentName.flattenToString() } == true
        replacement = null
        val wasEmpty = live.isEmpty()
        live[activity] = true
        // Keep the original start when a router disappears before drawing; the next eligible
        // Activity becomes another candidate for the same launch.
        expirePastDeadline(createdNs)
        val existing = pending
        if (existing == null && (!wasEmpty || replacing)) return
        val launch = existing ?: open(createdNs)
        val token = Any()
        launch.candidates[activity] = Candidate(token, observeFirstDraw(activity, token, ::draw))
        if (existing == null) scheduleExpiry(launch)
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

    private fun expirePastDeadline(nowNs: Long) {
        val launch = pending ?: return
        if (nowNs - launch.startNs > MAX_LAUNCH_NS) finish(launch)
    }

    private fun scheduleExpiry(launch: Pending) {
        expiryScheduler.cancel(launch.timer)
        val elapsedNs = (monotonicTimeNs() - launch.startNs).coerceAtLeast(0)
        val remainingNs = MAX_LAUNCH_NS - elapsedNs
        // Schedule the first whole millisecond strictly past the inclusive deadline.
        if (remainingNs < 0 || !expiryScheduler.post(launch.timer, remainingNs / NANOS_PER_MILLI + 1)) finish(launch)
    }

    override fun resumed(activity: Activity) {
        pending
            ?.candidates
            ?.get(activity)
            ?.draw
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
            ?.draw
            ?.cancel()
    }

    private fun draw(signal: FirstDrawSignal) {
        val launch = pending ?: return
        val candidate = launch.candidates.entries.firstOrNull { it.value.token === signal.token } ?: return
        // The first valid subscribed draw owns attribution, even if another Activity draws later.
        val durationNs = signal.drawNs - launch.startNs
        if (durationNs < 0) {
            launch.candidates
                .remove(candidate.key)
                ?.draw
                ?.cancel()
            return
        }
        finish(launch)
        if (durationNs <= MAX_LAUNCH_NS) {
            deliverMeasurement(TtidMeasurement(durationNs, signal.drawEpochNs, launch.startType))
        }
    }

    private fun finish(launch: Pending) {
        if (pending !== launch) return
        pending = null
        val draws = launch.candidates.values.map { it.draw }
        launch.candidates.clear()
        expiryScheduler.cancel(launch.timer)
        draws.forEach { it.cancel() }
    }

    // The installer must marshal off-main shutdown requests to main before calling this.
    fun shutdown() {
        closed = true
        live.clear()
        replacement = null
        pending?.let(::finish)
    }

    private companion object {
        const val MAX_LAUNCH_NS = 60_000_000_000L
        const val NANOS_PER_MILLI = 1_000_000L
    }
}
