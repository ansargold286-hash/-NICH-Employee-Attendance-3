package com.example.data.update

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import com.example.BuildConfig
import com.example.MainActivity
import com.example.R
import java.util.Calendar
import java.util.TimeZone
import kotlin.math.max

data class UpdateCycleEvaluation(
    val isMandatoryReinstallDue: Boolean,
    val installAnchorMillis: Long,
    val nextTriggerMidnightMillis: Long,
    val daysElapsedSinceInstall: Int,
    val wasFreshInstallReset: Boolean
)

class MandatoryUpdateCycleManager(
    context: Context,
    private val nowProvider: () -> Long = { System.currentTimeMillis() },
    private val timeZoneProvider: () -> TimeZone = { TimeZone.getDefault() },
    private val packageInstallTimeProvider: (() -> Long)? = null,
    private val currentVersionCodeProvider: () -> Int = { BuildConfig.VERSION_CODE }
) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun evaluateAndSyncCycle(): UpdateCycleEvaluation {
        val nowMs = nowProvider()
        val timeZone = timeZoneProvider()
        val currentVersionCode = currentVersionCodeProvider()
        val packageInstallTimeMs = (packageInstallTimeProvider?.invoke() ?: readPackageInstallTimeMs())
            .takeIf { it > 0L } ?: nowMs

        val trackedInstallMs = prefs.getLong(KEY_TRACKED_INSTALL_TIME_MS, 0L)
        val trackedVersionCode = prefs.getInt(KEY_TRACKED_VERSION_CODE, -1)
        val storedMandatoryDueSince = prefs.getLong(KEY_MANDATORY_DUE_SINCE_MS, 0L)

        val detectedNewInstallation = trackedInstallMs <= 0L ||
            packageInstallTimeMs > (trackedInstallMs + INSTALL_DRIFT_TOLERANCE_MS) ||
            (trackedVersionCode > 0 && trackedVersionCode != currentVersionCode)

        val effectiveAnchorMs = if (detectedNewInstallation) {
            prefs.edit {
                putLong(KEY_TRACKED_INSTALL_TIME_MS, packageInstallTimeMs)
                putInt(KEY_TRACKED_VERSION_CODE, currentVersionCode)
                remove(KEY_MANDATORY_DUE_SINCE_MS)
                putLong(KEY_LAST_NOTIFICATION_SHOWN_MS, 0L)
            }
            cancelMandatoryUpdateNotification()
            packageInstallTimeMs
        } else {
            trackedInstallMs
        }

        val nextTriggerMidnightMs = computeNextMidnight15DayTriggerMillis(
            installTimeMs = effectiveAnchorMs,
            timeZone = timeZone
        )

        val isDueByClock = nowMs >= nextTriggerMidnightMs
        val isDuePersisted = !detectedNewInstallation && storedMandatoryDueSince > 0L
        val isDue = isDueByClock || isDuePersisted

        if (isDue && storedMandatoryDueSince <= 0L) {
            prefs.edit { putLong(KEY_MANDATORY_DUE_SINCE_MS, nowMs) }
        }

        val elapsedDays = ((nowMs - effectiveAnchorMs).coerceAtLeast(0L) / MILLIS_PER_DAY).toInt()
        return UpdateCycleEvaluation(
            isMandatoryReinstallDue = isDue,
            installAnchorMillis = effectiveAnchorMs,
            nextTriggerMidnightMillis = nextTriggerMidnightMs,
            daysElapsedSinceInstall = elapsedDays,
            wasFreshInstallReset = detectedNewInstallation
        )
    }

    fun resetCycleForFreshInstall(installTimeMs: Long = nowProvider()) {
        val safeInstallMs = if (installTimeMs > 0L) installTimeMs else System.currentTimeMillis()
        prefs.edit {
            putLong(KEY_TRACKED_INSTALL_TIME_MS, safeInstallMs)
            putInt(KEY_TRACKED_VERSION_CODE, currentVersionCodeProvider())
            remove(KEY_MANDATORY_DUE_SINCE_MS)
            putLong(KEY_LAST_NOTIFICATION_SHOWN_MS, 0L)
        }
        cancelMandatoryUpdateNotification()
        scheduleNextMidnightAlarm()
    }

    fun scheduleNextMidnightAlarm(): Long {
        val evaluation = evaluateAndSyncCycle()
        val triggerAtMs = if (evaluation.isMandatoryReinstallDue) {
            // Re-post midnight reminder at next 12:00 AM if user still has old app installed
            computeNextImmediateMidnightMillis(nowProvider(), timeZoneProvider())
        } else {
            evaluation.nextTriggerMidnightMillis
        }

        runCatching {
            val alarmManager = appContext.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return triggerAtMs
            val intent = Intent(appContext, UpdateReminderReceiver::class.java).apply {
                action = ACTION_FIFTEEN_DAY_UPDATE_ALARM
            }
            val pendingIntent = PendingIntent.getBroadcast(
                appContext,
                REQUEST_CODE_ALARM,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            alarmManager.cancel(pendingIntent)

            val canScheduleExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
                alarmManager.canScheduleExactAlarms()
            if (canScheduleExact) {
                alarmManager.setExactAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    triggerAtMs,
                    pendingIntent
                )
            } else {
                alarmManager.setAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    triggerAtMs,
                    pendingIntent
                )
            }
        }
        return triggerAtMs
    }

    fun showMandatoryUpdateNotification(forceRepost: Boolean = false): Boolean {
        if (!hasPostNotificationPermission()) return false
        val nowMs = nowProvider()
        val lastShown = prefs.getLong(KEY_LAST_NOTIFICATION_SHOWN_MS, 0L)
        if (!forceRepost && lastShown > 0L && (nowMs - lastShown) < NOTIFICATION_COOLDOWN_MS) {
            return false
        }

        return runCatching {
            ensureNotificationChannel()
            val openAppIntent = Intent(appContext, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_MANDATORY_UPDATE_PROMPT, true)
            }
            val openAppPendingIntent = PendingIntent.getActivity(
                appContext,
                REQUEST_CODE_CONTENT,
                openAppIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val openStoreIntent = buildStoreUpdateIntent()
            val openStorePendingIntent = PendingIntent.getActivity(
                appContext,
                REQUEST_CODE_STORE_ACTION,
                openStoreIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val title = appContext.getString(R.string.mandatory_update_notification_title)
            val body = appContext.getString(R.string.mandatory_update_notification_body)
            val cta = appContext.getString(R.string.mandatory_update_cta)

            val notification = NotificationCompat.Builder(appContext, NOTIFICATION_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_system_update_notify)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
                .setDefaults(NotificationCompat.DEFAULT_ALL)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setOngoing(true)
                .setAutoCancel(false)
                .setContentIntent(openAppPendingIntent)
                .addAction(0, cta, openStorePendingIntent)
                .build()

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(
                    appContext,
                    Manifest.permission.POST_NOTIFICATIONS
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                return@runCatching false
            }
            NotificationManagerCompat.from(appContext).notify(NOTIFICATION_ID, notification)
            prefs.edit { putLong(KEY_LAST_NOTIFICATION_SHOWN_MS, nowMs) }
            true
        }.getOrDefault(false)
    }

    fun cancelMandatoryUpdateNotification() {
        runCatching {
            NotificationManagerCompat.from(appContext).cancel(NOTIFICATION_ID)
        }
    }

    fun buildStoreUpdateIntent(): Intent {
        return Intent(
            Intent.ACTION_VIEW,
            Uri.parse(GithubUpdateManager.AS_PLUS_STORE_URL)
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    private fun hasPostNotificationPermission(): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val existing = manager.getNotificationChannel(NOTIFICATION_CHANNEL_ID)
            if (existing == null) {
                val channel = NotificationChannel(
                    NOTIFICATION_CHANNEL_ID,
                    appContext.getString(R.string.mandatory_update_notification_channel_name),
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = appContext.getString(R.string.mandatory_update_notification_channel_desc)
                    enableVibration(true)
                    setShowBadge(true)
                }
                manager.createNotificationChannel(channel)
            }
        }
    }

    private fun readPackageInstallTimeMs(): Long {
        return runCatching {
            val pm = appContext.packageManager
            val pkgInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(
                    appContext.packageName,
                    PackageManager.PackageInfoFlags.of(0L)
                )
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(appContext.packageName, 0)
            }
            max(pkgInfo.firstInstallTime, pkgInfo.lastUpdateTime)
        }.getOrDefault(0L)
    }

    companion object {
        private const val PREFS_NAME = "nich_update_cycle"
        private const val KEY_TRACKED_INSTALL_TIME_MS = "tracked_install_timestamp_ms"
        private const val KEY_TRACKED_VERSION_CODE = "tracked_version_code"
        private const val KEY_MANDATORY_DUE_SINCE_MS = "mandatory_due_since_ms"
        private const val KEY_LAST_NOTIFICATION_SHOWN_MS = "last_notification_shown_ms"

        const val NOTIFICATION_CHANNEL_ID = "nich_mandatory_update_alerts"
        const val NOTIFICATION_ID = 3015
        const val CYCLE_DAYS = 15
        const val ACTION_FIFTEEN_DAY_UPDATE_ALARM = "com.example.action.FIFTEEN_DAY_UPDATE_ALARM"
        const val EXTRA_MANDATORY_UPDATE_PROMPT = "extra_mandatory_update_prompt"

        private const val REQUEST_CODE_ALARM = 4015
        private const val REQUEST_CODE_CONTENT = 4016
        private const val REQUEST_CODE_STORE_ACTION = 4017
        private const val INSTALL_DRIFT_TOLERANCE_MS = 60_000L
        private const val MILLIS_PER_DAY = 24L * 60L * 60L * 1000L
        private const val NOTIFICATION_COOLDOWN_MS = 12L * 60L * 60L * 1000L

        /**
         * Computes 12:00:00.000 AM (local midnight) exactly 15 calendar days after [installTimeMs].
         */
        fun computeNextMidnight15DayTriggerMillis(
            installTimeMs: Long,
            timeZone: TimeZone = TimeZone.getDefault()
        ): Long {
            val cal = Calendar.getInstance(timeZone).apply {
                timeInMillis = installTimeMs
                add(Calendar.DAY_OF_YEAR, CYCLE_DAYS)
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            return cal.timeInMillis
        }

        fun computeNextImmediateMidnightMillis(
            nowMs: Long,
            timeZone: TimeZone = TimeZone.getDefault()
        ): Long {
            val cal = Calendar.getInstance(timeZone).apply {
                timeInMillis = nowMs
                add(Calendar.DAY_OF_YEAR, 1)
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            return cal.timeInMillis
        }
    }
}

class UpdateReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val manager = MandatoryUpdateCycleManager(context)
        when (action) {
            Intent.ACTION_MY_PACKAGE_REPLACED -> {
                manager.resetCycleForFreshInstall()
            }

            Intent.ACTION_BOOT_COMPLETED,
            MandatoryUpdateCycleManager.ACTION_FIFTEEN_DAY_UPDATE_ALARM -> {
                val evaluation = manager.evaluateAndSyncCycle()
                if (evaluation.isMandatoryReinstallDue) {
                    manager.showMandatoryUpdateNotification(
                        forceRepost = action == MandatoryUpdateCycleManager.ACTION_FIFTEEN_DAY_UPDATE_ALARM
                    )
                }
                manager.scheduleNextMidnightAlarm()
            }
        }
    }
}
