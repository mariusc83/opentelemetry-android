/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.android.instrumentation.applaunchvitals

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.opentelemetry.android.common.RumConstants.OTEL_RUM_LOG_TAG
import io.opentelemetry.api.logs.LogRecordBuilder
import io.opentelemetry.api.logs.Logger
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowLog

@RunWith(RobolectricTestRunner::class)
class VitalsReporterFailureTest {
    @Test
    fun `host failure is contained without retry and later calls still work`() {
        val builder = mockk<LogRecordBuilder>(relaxed = true)
        val logger = mockk<Logger>()
        every { logger.logRecordBuilder() } returns builder
        every { builder.setEventName(any()) } returns builder
        every { builder.setSeverity(any()) } returns builder
        every { builder.setTimestamp(any<Long>(), any()) } returns builder
        every { builder.setAttribute(any<io.opentelemetry.api.common.AttributeKey<String>>(), any<String>()) } returns builder
        every { builder.setAttribute(any<io.opentelemetry.api.common.AttributeKey<Long>>(), any<Long>()) } returns builder
        every { builder.emit() } throws IllegalStateException("private detail")
        val reporter = VitalsReporter(logger)
        val measurement = TtidMeasurement(350_000_000L, 123L, LaunchStartType.COLD)

        assertThatCode { reporter.reportTtid(measurement) }.doesNotThrowAnyException()
        verify(exactly = 1) { builder.emit() }
        val warning = ShadowLog.getLogsForTag(OTEL_RUM_LOG_TAG).last()
        assertThat(warning.msg)
            .contains("TTID reporting", "IllegalStateException")
            .doesNotContain("private detail", "350000000", "123")
        assertThat(warning.throwable).isNull()

        every { builder.emit() } returns Unit
        reporter.reportTtid(measurement)
        verify(exactly = 2) { builder.emit() }
        every { builder.emit() } throws AssertionError("fatal")
        assertThatThrownBy { reporter.reportTtid(measurement) }.isInstanceOf(AssertionError::class.java)
        verify(exactly = 3) { builder.emit() }
    }

    @Test
    fun `contains failure to obtain a log record builder`() {
        val logger = mockk<Logger>()
        every { logger.logRecordBuilder() } throws IllegalStateException("builder unavailable")

        assertThatCode {
            VitalsReporter(logger).reportTtid(TtidMeasurement(350_000_000L, 123L, LaunchStartType.COLD))
        }.doesNotThrowAnyException()
        verify(exactly = 1) { logger.logRecordBuilder() }
    }
}
