/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.android.instrumentation.applaunchvitals

import android.util.Log
import io.opentelemetry.android.semconv.AppAttributes.APP_LAUNCH_VITAL_DURATION_NS_KEY
import io.opentelemetry.android.semconv.AppAttributes.APP_LAUNCH_VITAL_NAME_KEY
import io.opentelemetry.android.semconv.AppAttributes.AppLaunchVitalNameValues
import io.opentelemetry.android.semconv.StartAttributes.START_TYPE_KEY
import io.opentelemetry.android.semconv.StartAttributes.StartTypeValues
import io.opentelemetry.android.semconv.events.DeviceAppMobileVitalEvent.Companion.DEVICE_APP_MOBILE_VITAL_EVENT_NAME
import io.opentelemetry.api.OpenTelemetry
import io.opentelemetry.api.logs.Severity
import java.util.concurrent.TimeUnit

internal class TtidReporter(
    openTelemetry: OpenTelemetry,
) {
    private val logger = openTelemetry.logsBridge.get("io.opentelemetry.android.instrumentation.applaunchvitals")

    fun report(measurement: TtidMeasurement) {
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
            Log.w("AppLaunchVitals", "TTID reporting failed: ${exception.javaClass.name}")
        }
    }
}
