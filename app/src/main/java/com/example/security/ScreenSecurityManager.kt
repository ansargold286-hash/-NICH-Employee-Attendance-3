package com.example.security

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.Window
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider

/**
 * Enforces Android FLAG_SECURE across all app activities, dialogs, overlays, and sensitive views
 * to block screenshots, MediaProjection screen recordings, screen mirroring/casting, and recent-apps
 * previews without interfering with TextureView-based CameraX previews.
 */
object ScreenSecurityManager {

    fun applySecureFlag(activity: Activity?) {
        applySecureFlag(activity?.window)
    }

    fun applySecureFlag(window: Window?) {
        if (window == null) return
        val flags = window.attributes?.flags ?: 0
        if ((flags and WindowManager.LayoutParams.FLAG_SECURE) == 0) {
            window.setFlags(
                WindowManager.LayoutParams.FLAG_SECURE,
                WindowManager.LayoutParams.FLAG_SECURE
            )
        }
    }

    fun isSecureFlagApplied(window: Window?): Boolean {
        val flags = window?.attributes?.flags ?: 0
        return (flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
    }

    tailrec fun findActivity(context: Context?): Activity? {
        return when (context) {
            is Activity -> context
            is ContextWrapper -> findActivity(context.baseContext)
            else -> null
        }
    }
}

@Composable
fun EnforceWindowSecureFlag() {
    val view = LocalView.current
    val context = LocalContext.current

    SideEffect {
        val dialogWindow = (view.parent as? DialogWindowProvider)?.window
        ScreenSecurityManager.applySecureFlag(dialogWindow)

        val viewActivityWindow = ScreenSecurityManager.findActivity(view.context)?.window
        ScreenSecurityManager.applySecureFlag(viewActivityWindow)

        val hostActivityWindow = ScreenSecurityManager.findActivity(context)?.window
        ScreenSecurityManager.applySecureFlag(hostActivityWindow)
    }
}
