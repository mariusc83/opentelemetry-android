/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.android.instrumentation.applaunchvitals

/**
 * Projects process start onto the sleep-excluding [System.nanoTime] clock used for first draw.
 * [startUptimeMs] and [uptimeMs] are boot-relative milliseconds. [sampledNs] is the nanoTime
 * reading taken next to [uptimeMs]. [fallbackNs] is the earlier provider-entry nanoTime reading.
 *
 * Subtracting the uptime age avoids comparing the clocks' different origins. Keep the provider
 * reading if the projection is later than provider entry or more than ten seconds earlier.
 */
internal fun processStartNs(
    fallbackNs: Long,
    startUptimeMs: Long,
    uptimeMs: Long,
    sampledNs: Long,
): Long {
    if (startUptimeMs < 0 || startUptimeMs > uptimeMs) return fallbackNs
    val age = uptimeMs - startUptimeMs
    if (age > Long.MAX_VALUE / 1_000_000) return fallbackNs
    // Subtraction deliberately wraps: nanoTime has an arbitrary signed origin.
    val projected = sampledNs - age * 1_000_000
    return if (fallbackNs - projected in 0..10_000_000_000L) projected else fallbackNs
}
