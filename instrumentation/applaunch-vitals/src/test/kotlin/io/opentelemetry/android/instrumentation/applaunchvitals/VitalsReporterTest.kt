/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.android.instrumentation.applaunchvitals

import io.mockk.confirmVerified
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.opentelemetry.api.common.AttributeKey
import io.opentelemetry.api.logs.LogRecordBuilder
import io.opentelemetry.api.logs.Logger
import io.opentelemetry.api.logs.Severity
import org.assertj.core.api.Assertions.assertThatCode
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.util.concurrent.TimeUnit
import java.util.logging.Handler
import java.util.logging.Level
import java.util.logging.Logger as JulLogger

internal class VitalsReporterTest {
    @ParameterizedTest
    @CsvSource("COLD, cold, 350000000", "WARM, warm, 42345679")
    fun `reports one measurement to the logger`(
        startType: LaunchStartType,
        expectedStartType: String,
        durationNs: Long,
    ) {
        val logger = mockk<Logger>()
        val record = recordBuilder()
        every { logger.logRecordBuilder() } returns record
        val timestampNs = 1_797_501_600_350_000_000L

        VitalsReporter(logger).reportTtid(TtidMeasurement(durationNs, timestampNs, startType))

        verify(exactly = 1) {
            logger.logRecordBuilder()
            record.setEventName("device.app.mobile.vital")
            record.setSeverity(Severity.INFO)
            record.setTimestamp(timestampNs, TimeUnit.NANOSECONDS)
            record.setAttribute(AttributeKey.stringKey("app.launch.vital.name"), "ttid")
            record.setAttribute(AttributeKey.longKey("app.launch.vital.duration_ns"), durationNs)
            record.setAttribute(AttributeKey.stringKey("start.type"), expectedStartType)
            record.emit()
        }
        confirmVerified(logger, record)
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `attempts one warning when emission fails without retrying`(handlerThrows: Boolean) {
        val record = recordBuilder()
        val logger = mockk<Logger>()
        every { logger.logRecordBuilder() } returns record
        every { record.emit() } throws IllegalStateException("private detail")

        val diagnostics = JulLogger.getLogger(VitalsReporter::class.java.name)
        val handler = mockk<Handler>(relaxUnitFun = true)
        if (handlerThrows) {
            every { handler.publish(any()) } throws IllegalStateException("handler failure")
        }
        diagnostics.addHandler(handler)
        try {
            val reporter = VitalsReporter(logger)
            assertThatCode {
                reporter.reportTtid(TtidMeasurement(350_000_000L, 123L, LaunchStartType.COLD))
            }.doesNotThrowAnyException()

            verify(exactly = 1) { record.emit() }
            verify(exactly = 1) {
                handler.publish(
                    match {
                        it.level == Level.WARNING &&
                            it.message == "TTID reporting failed: java.lang.IllegalStateException" &&
                            it.thrown == null
                    },
                )
            }
            confirmVerified(handler)
        } finally {
            diagnostics.removeHandler(handler)
        }
    }

    private fun recordBuilder(): LogRecordBuilder {
        val record = mockk<LogRecordBuilder>()
        every { record.setEventName(any()) } returns record
        every { record.setSeverity(any()) } returns record
        every { record.setTimestamp(any<Long>(), any()) } returns record
        every { record.setAttribute(any<AttributeKey<String>>(), any<String>()) } returns record
        every { record.setAttribute(any<AttributeKey<Long>>(), any<Long>()) } returns record
        every { record.emit() } returns Unit
        return record
    }
}
