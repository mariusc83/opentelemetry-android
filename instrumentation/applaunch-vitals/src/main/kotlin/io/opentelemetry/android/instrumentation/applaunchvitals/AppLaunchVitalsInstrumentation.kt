/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.android.instrumentation.applaunchvitals

import android.content.Context
import com.google.auto.service.AutoService
import io.opentelemetry.android.OpenTelemetryRum
import io.opentelemetry.android.instrumentation.AndroidInstrumentation

@AutoService(AndroidInstrumentation::class)
internal class AppLaunchVitalsInstrumentation : AndroidInstrumentation {
    override val name: String = "applaunch-vitals"

    override fun install(
        context: Context,
        openTelemetryRum: OpenTelemetryRum,
    ) {}

    override fun uninstall(
        context: Context,
        openTelemetryRum: OpenTelemetryRum,
    ) {}
}
