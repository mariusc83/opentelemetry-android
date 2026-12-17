/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.android.instrumentation.applaunchvitals

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Process
import android.os.SystemClock
import androidx.annotation.RequiresApi
import java.util.concurrent.atomic.AtomicReference

internal object ProcessStartTime {
    private val timestamp = AtomicReference<Long?>()
    val nanos: Long? get() = timestamp.get()

    fun publish(value: Long) {
        timestamp.compareAndSet(null, value)
    }
}

internal class ProcessStartProvider : ContentProvider() {
    override fun onCreate(): Boolean {
        val fallback = System.nanoTime()
        val start =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                val startUptimeMs = processStartUptimeMillis()
                val uptimeMs = SystemClock.uptimeMillis()
                processStartNs(fallback, startUptimeMs, uptimeMs, System.nanoTime())
            } else {
                fallback
            }
        ProcessStartTime.publish(start)
        return true
    }

    @RequiresApi(Build.VERSION_CODES.N)
    private fun processStartUptimeMillis(): Long = Process.getStartUptimeMillis()

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor = throw UnsupportedOperationException()

    override fun getType(uri: Uri): String = throw UnsupportedOperationException()

    override fun insert(
        uri: Uri,
        values: ContentValues?,
    ): Uri = throw UnsupportedOperationException()

    override fun delete(
        uri: Uri,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = throw UnsupportedOperationException()

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = throw UnsupportedOperationException()
}
