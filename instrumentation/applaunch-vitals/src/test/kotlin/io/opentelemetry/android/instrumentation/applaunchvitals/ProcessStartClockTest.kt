/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.android.instrumentation.applaunchvitals

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class ProcessStartClockTest {
    @Test
    fun `projection validates signed differences and conversion bounds`() {
        data class Case(
            val fallback: Long,
            val start: Long,
            val uptime: Long,
            val sample: Long,
            val expected: Long,
        )
        val cases =
            listOf(
                Case(9_000_000, 10, 12, 8_000_000, 6_000_000),
                Case(0, 0, 0, 0, 0),
                Case(10_000_000_000, 0, 0, 0, 0),
                Case(10_000_000_001, 0, 0, 0, 10_000_000_001),
                Case(0, 0, 0, 1, 0),
                Case(-100, 1, 1, -101, -101),
                Case(Long.MIN_VALUE + 1, 0, 0, Long.MAX_VALUE, Long.MAX_VALUE),
                Case(100, 2, 1, 99, 100),
                Case(100, -1, 1, 99, 100),
                Case(100, 0, Long.MAX_VALUE, 99, 100),
            )
        cases.forEach { tc ->
            assertThat(processStartNs(tc.fallback, tc.start, tc.uptime, tc.sample))
                .describedAs(tc.toString())
                .isEqualTo(tc.expected)
        }
    }
}
