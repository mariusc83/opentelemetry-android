/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.android.instrumentation.applaunchvitals

import android.app.Activity
import android.os.Build
import android.os.Bundle
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 29])
class LaunchActivityCallbacksTest {
    @Test
    fun `registered callbacks preserve identity and destruction facts`() {
        val application = RuntimeEnvironment.getApplication()
        val sink = mockk<LaunchActivitySink>(relaxed = true)
        every { sink.created(any(), any()) } answers {
            assertThat(firstArg<FixtureActivity>().beforeSuper).isEqualTo(Build.VERSION.SDK_INT < 29)
        }
        val callbacks = LaunchActivityCallbacks(sink) { 123L }
        application.registerActivityLifecycleCallbacks(callbacks)
        try {
            val controller = Robolectric.buildActivity(FixtureActivity::class.java).setup()
            val activity = controller.get()
            verify(exactly = 1) { sink.created(refEq(activity), 123L) }
            controller.pause().stop().destroy()
            verify(exactly = 1) { sink.destroyed(refEq(activity), false) }

            val changing = Robolectric.buildActivity(FixtureActivity::class.java).setup()
            changing.get().changing = true
            changing.pause().stop().destroy()
            verify(exactly = 1) { sink.destroyed(refEq(changing.get()), true) }
            val replacement = Robolectric.buildActivity(FixtureActivity::class.java).setup()
            verify(exactly = 1) { sink.created(refEq(replacement.get()), 123L) }
            replacement.pause().stop().destroy()
        } finally {
            application.unregisterActivityLifecycleCallbacks(callbacks)
        }
    }

    class FixtureActivity : Activity() {
        var changing = false
        var beforeSuper = false

        override fun isChangingConfigurations(): Boolean = changing

        override fun onCreate(savedInstanceState: Bundle?) {
            beforeSuper = true
            super.onCreate(savedInstanceState)
            beforeSuper = false
        }
    }
}
