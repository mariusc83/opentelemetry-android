/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.android.instrumentation.applaunchvitals

import io.opentelemetry.api.trace.Span
import io.opentelemetry.api.trace.SpanContext
import io.opentelemetry.api.trace.TraceFlags
import io.opentelemetry.api.trace.TraceState
import io.opentelemetry.context.Context
import io.opentelemetry.sdk.OpenTelemetrySdk
import io.opentelemetry.sdk.logs.SdkLoggerProvider
import io.opentelemetry.sdk.logs.export.SimpleLogRecordProcessor
import io.opentelemetry.sdk.testing.exporter.InMemoryLogRecordExporter
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class VitalsReporterSdkTest {
    @Test
    fun `uses the host logger scope and ambient span context`() {
        val exporter = InMemoryLogRecordExporter.create()
        val provider = SdkLoggerProvider.builder().addLogRecordProcessor(SimpleLogRecordProcessor.create(exporter)).build()
        OpenTelemetrySdk.builder().setLoggerProvider(provider).build().use { sdk ->
            val reporter = VitalsReporter.create(sdk)
            val measurement = TtidMeasurement(350_000_000L, 1_797_501_600_350_000_000L, LaunchStartType.COLD)
            Context.root().makeCurrent().use { reporter.reportTtid(measurement) }
            val record = exporter.finishedLogRecordItems.single()
            assertThat(record.instrumentationScopeInfo.name)
                .isEqualTo("io.opentelemetry.android.instrumentation.applaunchvitals")
            assertThat(record.spanContext.isValid).isFalse()

            val parent =
                SpanContext.create(
                    "0123456789abcdef0123456789abcdef",
                    "0123456789abcdef",
                    TraceFlags.getSampled(),
                    TraceState.getDefault(),
                )
            Context
                .root()
                .with(Span.wrap(parent))
                .makeCurrent()
                .use { reporter.reportTtid(measurement) }
            assertThat(exporter.finishedLogRecordItems).hasSize(2)
            assertThat(exporter.finishedLogRecordItems.last().spanContext).isEqualTo(parent)
        }
    }
}
