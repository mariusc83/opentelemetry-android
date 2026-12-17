/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.android.instrumentation.applaunchvitals

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

class ProcessStartClockTest {
    @ParameterizedTest(name = "{0}")
    @CsvSource(
        "valid projection, 9000000, 10, 12, 8000000, 6000000",
        "equal to provider, 0, 0, 0, 0, 0",
        "ten seconds before provider, 10000000000, 0, 0, 0, 0",
        "more than ten seconds before provider, 10000000001, 0, 0, 0, 10000000001",
        "after provider, 0, 0, 0, 1, 0",
        "negative nanoTime origin, -100, 1, 1, -101, -101",
        "nanoTime wrap, -9223372036854775807, 0, 0, 9223372036854775807, 9223372036854775807",
        "future process start, 1000100, 2, 1, 99, 1000100",
        "negative process start, 100, -1, 1, 2000099, 100",
        "uptime conversion overflow, 100, 0, 288230376151711744, 99, 100",
    )
    fun `projects a plausible process start or uses the provider`(
        scenario: String,
        fallback: Long,
        start: Long,
        uptime: Long,
        sample: Long,
        expected: Long,
    ) {
        assertThat(processStartNs(fallback, start, uptime, sample)).describedAs(scenario).isEqualTo(expected)
    }
}
