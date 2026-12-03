package com.example

import android.app.Activity
import android.app.Application
import android.os.Bundle
import com.example.security.ScreenSecurityManager

class NichAttendanceApplication : Application() {

    private val secureWindowCallbacks = object : ActivityLifecycleCallbacks {
        override fun onActivityPreCreated(activity: Activity, savedInstanceState: Bundle?) {
            ScreenSecurityManager.applySecureFlag(activity)
        }

        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
            ScreenSecurityManager.applySecureFlag(activity)
        }

        override fun onActivityStarted(activity: Activity) {
            ScreenSecurityManager.applySecureFlag(activity)
        }

        override fun onActivityResumed(activity: Activity) {
            ScreenSecurityManager.applySecureFlag(activity)
        }

        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivityStopped(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) = Unit
    }

    override fun onCreate() {
        super.onCreate()
        registerActivityLifecycleCallbacks(secureWindowCallbacks)
    }
}
