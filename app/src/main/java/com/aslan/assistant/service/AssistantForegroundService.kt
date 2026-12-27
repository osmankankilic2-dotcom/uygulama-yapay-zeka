package com.aslan.assistant.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.aslan.assistant.R
import com.aslan.assistant.data.AppLogger
import com.aslan.assistant.data.AssistantRunState
import com.aslan.assistant.data.ServiceStateHolder
import com.aslan.assistant.ui.MainActivity
import com.aslan.assistant.util.ErrorNotifier

class AssistantForegroundService : Service() {

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                ServiceStateHolder.stopSession(this, announce = true)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_TOGGLE_PAUSE -> {
                ServiceStateHolder.togglePauseResume(this)
                return START_NOT_STICKY
            }
            ACTION_LISTEN -> {
                if (com.aslan.assistant.data.SettingsStore.triggerSettings.value.notificationListenEnabled) {
                    ServiceStateHolder.dispatchTriggerAction(
                        context = this,
                        action = com.aslan.assistant.trigger.TriggerAction.START,
                        source = "Bildirim Dinle eylemi"
                    )
                }
                return START_NOT_STICKY
            }
            else -> {
                val stateName = intent?.getStringExtra(EXTRA_RUN_STATE)
                val runState = runCatching { AssistantRunState.valueOf(stateName ?: "") }
                    .getOrDefault(ServiceStateHolder.runState.value)
                val detail = intent?.getStringExtra(EXTRA_DETAIL)
                    ?: ServiceStateHolder.statusDetail.value
                val requestMic = intent?.getBooleanExtra(EXTRA_USE_MIC_TYPE, false) ?: false

                promoteToForeground(runState, detail, requestMic)
                return START_STICKY
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        AppLogger.info("ForegroundService", "Ön plan oturum servisi kapatıldı.")
        super.onDestroy()
    }

    private fun promoteToForeground(
        runState: AssistantRunState,
        detail: String,
        requestMicType: Boolean
    ) {
        val notification = buildNotification(runState, detail)
        val fgsType = resolveForegroundServiceType(requestMicType)

        runCatching {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
        }.onFailure { err ->
            // Log warning without killing an active agent loop via fatal ERROR state
            AppLogger.warn("ForegroundService", "Ön plan bildirimi yükseltilemedi: ${err.message}")
            stopSelf()
        }
    }

    private fun resolveForegroundServiceType(requestMicType: Boolean): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return 0

        var type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }

        val hasMicPermission = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        if ((requestMicType || com.aslan.assistant.agent.AslanLiveController.isLiveActive.value) && hasMicPermission && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        }
        return type
    }

    private fun buildNotification(runState: AssistantRunState, detail: String): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            REQ_OPEN_APP,
            Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val listenPending = PendingIntent.getService(
            this,
            REQ_LISTEN,
            Intent(this, AssistantForegroundService::class.java).setAction(ACTION_LISTEN),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val pausePending = PendingIntent.getService(
            this,
            REQ_PAUSE,
            Intent(this, AssistantForegroundService::class.java).setAction(ACTION_TOGGLE_PAUSE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopPending = PendingIntent.getService(
            this,
            REQ_STOP,
            Intent(this, AssistantForegroundService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val pauseLabel = if (runState == AssistantRunState.PAUSED) {
            getString(R.string.fgs_action_resume)
        } else {
            getString(R.string.fgs_action_pause)
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
                    .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setContentTitle("Aslan AI • ${runState.displayLabel}")
            .setContentText(detail)
            .setStyle(NotificationCompat.BigTextStyle().bigText(detail))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppIntent)
            .addAction(0, getString(R.string.fgs_action_listen), listenPending)
            .addAction(0, pauseLabel, pausePending)
            .addAction(0, getString(R.string.fgs_action_stop), stopPending)
            .build()
    }

    private fun ensureNotificationChannel() {
        ensureChannels(this)
    }

    companion object {
        private const val CHANNEL_ID = "aslan_assistant_session"
        private const val RESULT_CHANNEL_ID = "aslan_assistant_results"
        private const val NOTIFICATION_ID = 1001
        private const val RESULT_NOTIFICATION_ID = 1002

        private const val REQ_OPEN_APP = 100
        private const val REQ_LISTEN = 101
        private const val REQ_PAUSE = 102
        private const val REQ_STOP = 103

        const val ACTION_START_OR_UPDATE = "com.aslan.assistant.action.START_OR_UPDATE"
        const val ACTION_LISTEN = "com.aslan.assistant.action.LISTEN"
        const val ACTION_TOGGLE_PAUSE = "com.aslan.assistant.action.TOGGLE_PAUSE"
        const val ACTION_STOP = "com.aslan.assistant.action.STOP"

        private const val EXTRA_RUN_STATE = "extra_run_state"
        private const val EXTRA_DETAIL = "extra_detail"
        private const val EXTRA_USE_MIC_TYPE = "extra_use_mic_type"

        private fun ensureChannels(context: Context) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (manager.getNotificationChannel(CHANNEL_ID) == null) {
                manager.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        context.getString(R.string.fgs_channel_name),
                        NotificationManager.IMPORTANCE_LOW
                    ).apply {
                        description = context.getString(R.string.fgs_channel_description)
                        setShowBadge(false)
                    }
                )
            }
            if (manager.getNotificationChannel(RESULT_CHANNEL_ID) == null) {
                manager.createNotificationChannel(
                    NotificationChannel(
                        RESULT_CHANNEL_ID,
                        "Aslan İşlem Sonuçları",
                        NotificationManager.IMPORTANCE_DEFAULT
                    ).apply {
                        description = "Aslan bir işlemi tamamladığında veya durduğunda anlık geri bildirim verir."
                    }
                )
            }
        }

        fun postResultFeedback(context: Context, title: String, message: String) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                return
            }
            try {
                ensureChannels(context)
                val openAppIntent = PendingIntent.getActivity(
                    context,
                    REQ_OPEN_APP,
                    Intent(context, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    },
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                val notif = NotificationCompat.Builder(context, RESULT_CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_notification)
                    .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                    .setContentTitle(title)
                    .setContentText(message)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(message))
                    .setAutoCancel(true)
                    .setContentIntent(openAppIntent)
                    .build()
                val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                manager.notify(RESULT_NOTIFICATION_ID, notif)
            } catch (_: Throwable) {
            }
        }

        fun startOrUpdate(
            context: Context,
            runState: AssistantRunState,
            detail: String,
            useMicrophoneType: Boolean
        ) {
            val intent = Intent(context, AssistantForegroundService::class.java).apply {
                action = ACTION_START_OR_UPDATE
                putExtra(EXTRA_RUN_STATE, runState.name)
                putExtra(EXTRA_DETAIL, detail)
                putExtra(EXTRA_USE_MIC_TYPE, useMicrophoneType)
            }
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (err: Throwable) {
                // On Android 12+, starting FGS from background may be blocked; log without killing agent loop
                AppLogger.warn("ForegroundService", "Ön plan servisi arka plandan başlatılamadı (oturum devam ediyor): ${err.message}")
            }
        }

        fun stop(context: Context) {
            try {
                context.stopService(Intent(context, AssistantForegroundService::class.java))
            } catch (_: Throwable) {
            }
        }
    }
}
