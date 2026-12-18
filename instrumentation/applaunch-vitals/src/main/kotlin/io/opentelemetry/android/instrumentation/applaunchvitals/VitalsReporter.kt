/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.android.instrumentation.applaunchvitals

import io.opentelemetry.android.semconv.AppAttributes.APP_LAUNCH_VITAL_DURATION_NS_KEY
import io.opentelemetry.android.semconv.AppAttributes.APP_LAUNCH_VITAL_NAME_KEY
import io.opentelemetry.android.semconv.AppAttributes.AppLaunchVitalNameValues
import io.opentelemetry.android.semconv.StartAttributes.START_TYPE_KEY
import io.opentelemetry.android.semconv.StartAttributes.StartTypeValues
import io.opentelemetry.android.semconv.events.DeviceAppMobileVitalEvent.Companion.DEVICE_APP_MOBILE_VITAL_EVENT_NAME
import io.opentelemetry.api.OpenTelemetry
import io.opentelemetry.api.logs.Logger
import io.opentelemetry.api.logs.Severity
import java.util.concurrent.TimeUnit
import java.util.logging.Logger as JulLogger

internal class VitalsReporter(
    private val logger: Logger,
    private val diagnosticLogger: JulLogger,
) {
    fun reportTtid(measurement: TtidMeasurement) {
        val startType =
            when (measurement.startType) {
                LaunchStartType.COLD -> StartTypeValues.COLD.value
                LaunchStartType.WARM -> StartTypeValues.WARM.value
            }
        try {
            logger
                .logRecordBuilder()
                .setEventName(DEVICE_APP_MOBILE_VITAL_EVENT_NAME)
                .setSeverity(Severity.INFO)
                .setTimestamp(measurement.firstDrawEpochNs, TimeUnit.NANOSECONDS)
                .setAttribute(APP_LAUNCH_VITAL_NAME_KEY, AppLaunchVitalNameValues.TTID.value)
                .setAttribute(APP_LAUNCH_VITAL_DURATION_NS_KEY, measurement.durationNs)
                .setAttribute(START_TYPE_KEY, startType)
                .emit()
        } catch (exception: RuntimeException) {
            try {
                diagnosticLogger.warning("TTID reporting failed: ${exception.javaClass.name}")
            } catch (_: RuntimeException) {
                // A host-installed logging handler can throw while publishing the warning.
            }
        }
    }

    companion object {
        fun create(openTelemetry: OpenTelemetry): VitalsReporter =
            VitalsReporter(
                logger = openTelemetry.logsBridge.get("io.opentelemetry.android.instrumentation.applaunchvitals"),
                diagnosticLogger = JulLogger.getLogger(VitalsReporter::class.java.name),
            )
    }
}
