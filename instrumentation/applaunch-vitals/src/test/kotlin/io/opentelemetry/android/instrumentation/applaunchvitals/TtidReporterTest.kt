/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.android.instrumentation.applaunchvitals

import io.opentelemetry.api.common.AttributeKey.longKey
import io.opentelemetry.api.common.AttributeKey.stringKey
import io.opentelemetry.api.common.Attributes
import io.opentelemetry.api.logs.Severity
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

class TtidReporterTest {
    @Test
    fun `encodes measurements and preserves ambient context`() {
        val exporter = InMemoryLogRecordExporter.create()
        val provider =
            SdkLoggerProvider
                .builder()
                .addLogRecordProcessor(SimpleLogRecordProcessor.create(exporter))
                .build()
        OpenTelemetrySdk.builder().setLoggerProvider(provider).build().use { sdk ->
            val reporter = TtidReporter(sdk)
            Context.root().makeCurrent().use {
                assertThat(exporter.finishedLogRecordItems).isEmpty()
                reporter.report(TtidMeasurement(350_000_000L, 1_797_501_600_350_000_000L, LaunchStartType.COLD))
                assertThat(exporter.finishedLogRecordItems).hasSize(1)
                reporter.report(TtidMeasurement(42_345_679L, 1_797_501_601_042_345_679L, LaunchStartType.WARM))
            }
            assertThat(exporter.finishedLogRecordItems).hasSize(2)
            exporter.finishedLogRecordItems.forEachIndexed { index, record ->
                assertThat(record.instrumentationScopeInfo.name)
                    .isEqualTo("io.opentelemetry.android.instrumentation.applaunchvitals")
                assertThat(record.eventName).isEqualTo("device.app.mobile.vital")
                assertThat(record.severity).isEqualTo(Severity.INFO)
                assertThat(record.spanContext.isValid).isFalse()
                assertThat(record.timestampEpochNanos).isEqualTo(
                    if (index == 0) 1_797_501_600_350_000_000L else 1_797_501_601_042_345_679L,
                )
                assertThat(record.attributes).isEqualTo(
                    Attributes.of(
                        stringKey("app.launch.vital.name"),
                        "ttid",
                        longKey("app.launch.vital.duration_ns"),
                        if (index == 0) 350_000_000L else 42_345_679L,
                        stringKey("start.type"),
                        if (index == 0) "cold" else "warm",
                    ),
                )
            }
            val parent =
                SpanContext.create(
                    "0123456789abcdef0123456789abcdef",
                    "0123456789abcdef",
                    TraceFlags.getSampled(),
                    TraceState.getDefault(),
                )
            Context.root().with(Span.wrap(parent)).makeCurrent().use {
                reporter.report(TtidMeasurement(1, 2, LaunchStartType.WARM))
            }
            assertThat(exporter.finishedLogRecordItems).hasSize(3)
            assertThat(exporter.finishedLogRecordItems.last().spanContext).isEqualTo(parent)
        }
    }
}
