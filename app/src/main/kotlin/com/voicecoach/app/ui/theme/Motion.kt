package com.voicecoach.app.ui.theme

import android.content.ContentResolver
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext

val LocalReducedMotion = compositionLocalOf { false }

/**
 * Reads [Settings.Global.ANIMATOR_DURATION_SCALE] safely, failing closed to `false` if unavailable.
 * Returns `true` when system animations are disabled (`<= 0f`).
 */
fun isSystemReducedMotionEnabled(contentResolver: ContentResolver): Boolean {
    return runCatching {
        val scale = Settings.Global.getFloat(
            contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1.0f,
        )
        scale.isFinite() && scale <= 0.0f
    }.getOrDefault(false)
}

@Composable
fun rememberReducedMotion(): Boolean {
    val context = LocalContext.current
    val contentResolver = context.contentResolver
    var reducedMotion by remember(contentResolver) {
        mutableStateOf(isSystemReducedMotionEnabled(contentResolver))
    }

    DisposableEffect(contentResolver) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                val updated = isSystemReducedMotionEnabled(contentResolver)
                if (updated != reducedMotion) {
                    reducedMotion = updated
                }
            }
        }
        val registered = runCatching {
            val uri = Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE)
            if (uri != null) {
                contentResolver.registerContentObserver(uri, false, observer)
                true
            } else {
                false
            }
        }.getOrDefault(false)

        onDispose {
            if (registered) {
                runCatching { contentResolver.unregisterContentObserver(observer) }
            }
        }
    }

    return reducedMotion
}
