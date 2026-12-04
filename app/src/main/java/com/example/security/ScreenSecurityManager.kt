package com.example.security

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.Window
import android.view.WindowManager

/**
 * Ensures screenshots and screen capture remain allowed across all app activities,
 * dialogs, overlays, and views by ensuring WindowManager.LayoutParams.FLAG_SECURE is cleared.
 */
object ScreenSecurityManager {

    fun clearSecureFlag(activity: Activity?) {
        clearSecureFlag(activity?.window)
    }

    fun clearSecureFlag(window: Window?) {
        if (window == null) return
        val flags = window.attributes?.flags ?: 0
        if ((flags and WindowManager.LayoutParams.FLAG_SECURE) != 0) {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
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
