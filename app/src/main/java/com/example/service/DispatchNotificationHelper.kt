package com.example.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.data.AmbulanceStatus
import com.example.data.AssignedMission

object DispatchNotificationHelper {
    const val CHANNEL_DUTY_STATUS = "pulseshield_duty_status"
    const val CHANNEL_URGENT_DISPATCH = "pulseshield_urgent_dispatch_v2"

    const val NOTIFICATION_ID_DUTY = 19901
    const val NOTIFICATION_ID_URGENT_DISPATCH = 19902

    const val EXTRA_OPEN_DISPATCH = "extra_open_dispatch"
    const val EXTRA_AUTO_ACCEPT_PATIENT_ID = "extra_auto_accept_patient_id"

    private const val COLOR_EMERGENCY_RED = 0xFFDC2626.toInt()
    private const val COLOR_DUTY_BLUE = 0xFF007AFF.toInt()
    private val URGENT_VIBRATION_PATTERN = longArrayOf(0L, 400L, 180L, 400L, 180L, 600L)

    fun hasNotificationPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun ensureChannelsCreated(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: return

        val dutyChannel = NotificationChannel(
            CHANNEL_DUTY_STATUS,
            context.getString(R.string.notif_channel_duty_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = context.getString(R.string.notif_channel_duty_desc)
            setShowBadge(false)
            enableVibration(false)
            setSound(null, null)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }

        val alarmSound = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()

        val dispatchChannel = NotificationChannel(
            CHANNEL_URGENT_DISPATCH,
            context.getString(R.string.notif_channel_dispatch_name),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = context.getString(R.string.notif_channel_dispatch_desc)
            enableLights(true)
            lightColor = COLOR_EMERGENCY_RED
            enableVibration(true)
            vibrationPattern = URGENT_VIBRATION_PATTERN
            setSound(alarmSound, audioAttributes)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            setBypassDnd(true)
        }

        manager.createNotificationChannel(dutyChannel)
        manager.createNotificationChannel(dispatchChannel)
    }

    fun buildDutyNotification(
        context: Context,
        unitId: String,
        status: AmbulanceStatus,
        activeMission: AssignedMission?
    ): Notification {
        ensureChannelsCreated(context)

        val openAppIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPendingIntent = PendingIntent.getActivity(
            context,
            101,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val isInTrip = status == AmbulanceStatus.IN_TRIP || activeMission != null
        val title = if (isInTrip) {
            context.getString(R.string.notif_duty_title_trip, unitId)
        } else {
            context.getString(R.string.notif_duty_title_free, unitId)
        }
        val body = if (isInTrip && activeMission != null) {
            "${activeMission.emergencyType} • ${activeMission.patientName}"
        } else if (isInTrip) {
            context.getString(R.string.notif_duty_body_trip)
        } else {
            context.getString(R.string.notif_duty_body_free)
        }

        val builder = NotificationCompat.Builder(context, CHANNEL_DUTY_STATUS)
            .setSmallIcon(R.drawable.ic_stat_pulseshield)
            .setContentTitle(title)
            .setContentText(body)
            .setColor(if (isInTrip) COLOR_EMERGENCY_RED else COLOR_DUTY_BLUE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(contentPendingIntent)

        // Allow quick Go Offline directly from the shade only when not locked to an active mission
        if (!isInTrip) {
            val goOfflineIntent = Intent(context, DriverDutyService::class.java).apply {
                action = DriverDutyService.ACTION_GO_OFFLINE
            }
            val goOfflinePending = PendingIntent.getService(
                context,
                102,
                goOfflineIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(
                0,
                context.getString(R.string.notif_action_go_offline),
                goOfflinePending
            )
        }

        return builder.build()
    }

    fun showUrgentDispatchNotification(
        context: Context,
        unitId: String,
        mission: AssignedMission
    ) {
        if (!hasNotificationPermission(context)) return
        ensureChannelsCreated(context)

        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_DISPATCH, true)
        }
        val openPendingIntent = PendingIntent.getActivity(
            context,
            201,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val acceptIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_DISPATCH, true)
            putExtra(EXTRA_AUTO_ACCEPT_PATIENT_ID, mission.patientId)
        }
        val acceptPendingIntent = PendingIntent.getActivity(
            context,
            202,
            acceptIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val title = context.getString(R.string.notif_dispatch_title, unitId)
        val summary = context.getString(
            R.string.notif_dispatch_body,
            mission.emergencyType,
            mission.patientName
        )
        val expandedDetails = buildString {
            append(mission.emergencyType)
            append(" — ")
            append(mission.patientName)
            if (!mission.severity.isNullOrBlank()) {
                append("\nPriority: ${mission.severity}")
            }
            if (!mission.notes.isNullOrBlank()) {
                append("\n${mission.notes}")
            }
            append("\nTap Accept & Start to take this 1990 hire immediately.")
        }

        val alarmSound = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)

        val notification = NotificationCompat.Builder(context, CHANNEL_URGENT_DISPATCH)
            .setSmallIcon(R.drawable.ic_stat_pulseshield)
            .setContentTitle(title)
            .setContentText(summary)
            .setStyle(NotificationCompat.BigTextStyle().bigText(expandedDetails))
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setColor(COLOR_EMERGENCY_RED)
            .setColorized(true)
            .setOngoing(true)
            .setAutoCancel(false)
            .setVibrate(URGENT_VIBRATION_PATTERN)
            .setSound(alarmSound)
            .setContentIntent(openPendingIntent)
            .addAction(
                0,
                context.getString(R.string.notif_action_accept_hire),
                acceptPendingIntent
            )
            .addAction(
                0,
                context.getString(R.string.notif_action_open_dispatch),
                openPendingIntent
            )
            .build()

        runCatching {
            NotificationManagerCompat.from(context).notify(
                NOTIFICATION_ID_URGENT_DISPATCH,
                notification
            )
        }
    }

    fun cancelUrgentDispatchNotification(context: Context) {
        runCatching {
            NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID_URGENT_DISPATCH)
        }
    }
}
