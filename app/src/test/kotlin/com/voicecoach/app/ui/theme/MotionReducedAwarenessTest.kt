package com.voicecoach.app.ui.theme

import android.app.Application
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MotionReducedAwarenessTest {
    @Test
    fun readsAnimatorDurationScaleAndTreatsZeroAsReducedMotion() {
        val resolver = ApplicationProvider.getApplicationContext<Application>().contentResolver

        Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1.0f)
        assertFalse(isSystemReducedMotionEnabled(resolver))

        Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0.5f)
        assertFalse(isSystemReducedMotionEnabled(resolver))

        Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0.0f)
        assertTrue(isSystemReducedMotionEnabled(resolver))
    }

    @Test
    fun nonFiniteScaleFailsClosedToFalse() {
        val resolver = ApplicationProvider.getApplicationContext<Application>().contentResolver

        Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, Float.NaN)
        assertFalse(isSystemReducedMotionEnabled(resolver))
    }
}
