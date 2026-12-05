package com.tabletalk.app.service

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
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.tabletalk.app.MainActivity
import com.tabletalk.app.R
import com.tabletalk.app.audio.NativeAudioEngine
import com.tabletalk.app.model.CaptureSource
import com.tabletalk.app.model.DspSettings
import com.tabletalk.app.network.AndroidWebRtcEngine
import com.tabletalk.app.network.SharedTableClient
import com.tabletalk.app.network.VoipMeshCoordinator

/**
 * Foreground Service keeping real-time Oboe voice amplification and Shared Table audio running
 * reliably even when the phone or tablet screen is turned off in the center of the table.
 */
class TableToneAudioService : Service() {

    inner class LocalBinder : Binder() {
        val service: TableToneAudioService get() = this@TableToneAudioService
    }

    private val binder = LocalBinder()
    lateinit var audioEngine: NativeAudioEngine
        private set
    lateinit var sharedTableClient: SharedTableClient
        private set
    lateinit var webRtcEngine: AndroidWebRtcEngine
        private set
    lateinit var voipCoordinator: VoipMeshCoordinator
        private set

    private var wakeLock: PowerManager.WakeLock? = null
    private var currentSettings: DspSettings = DspSettings()

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        audioEngine = NativeAudioEngine(applicationContext)
        sharedTableClient = SharedTableClient(
            jitterBuffer = audioEngine.remoteJitterBuffer,
            localSampleRateProvider = { audioEngine.telemetry.value.sampleRate },
        )
        webRtcEngine = AndroidWebRtcEngine(
            context = applicationContext,
            popNearEndTx = audioEngine::popVoipNearEndTx,
            pushFarEndRx = audioEngine::pushVoipFarEndBlock,
        )
        voipCoordinator = VoipMeshCoordinator(
            signaling = sharedTableClient,
            engineFactory = webRtcEngine,
        )
        sharedTableClient.voipSignalingListener = voipCoordinator
        webRtcEngine.onPeerAudioLevel = voipCoordinator::updatePeerAudioLevel
        webRtcEngine.onNetworkQualitySample = { sample ->
            val dec = voipCoordinator.reportNetworkQuality(sample)
            val state = voipCoordinator.state.value
            if (!dec.videoActive || state.audioOnlySaver || !state.localCameraEnabled) {
                webRtcEngine.setLocalCameraRunning(false)
            }
        }
        audioEngine.onBroadcastMonoFrame = { samples, frameCount, sampleRate, lowLatency ->
            sharedTableClient.broadcastMonoSamples(
                samples = samples,
                frameCount = frameCount,
                sampleRate = sampleRate,
                codec = currentSettings.streamCodec,
                lowLatencyFlag = lowLatency,
            )
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopAmplifier()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    fun updateSettings(settings: DspSettings) {
        currentSettings = settings
        audioEngine.updateSettings(settings)
        sharedTableClient.updateHeadphoneLabel(audioEngine.telemetry.value.activeOutputLabel)
        if (audioEngine.telemetry.value.isRunning) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIFICATION_ID, buildNotification(settings))
            sharedTableClient.updateHostSettings(settings, streamingActive = true)
        }
    }

    fun startAmplifier(settings: DspSettings) {
        currentSettings = settings
        audioEngine.updateSettings(settings)

        val hasMicPermission = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED

        // Fire OS 7 (API 28) passes 0; API 29 uses mediaPlayback; API 30+ requires permission check for microphone.
        val serviceType = when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> {
                if (hasMicPermission && settings.captureSource == CaptureSource.PHONE_MIC) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK or
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                } else {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                }
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            }
            else -> 0
        }

        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            buildNotification(settings),
            serviceType,
        )

        acquireWakeLock()
        audioEngine.start()
        sharedTableClient.updateHostSettings(settings, streamingActive = true)
    }

    fun stopAmplifier() {
        audioEngine.stop()
        sharedTableClient.updateHostSettings(currentSettings, streamingActive = false)
        releaseWakeLock()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        releaseWakeLock()
        voipCoordinator.leaveVoiceCall()
        webRtcEngine.release()
        sharedTableClient.release()
        audioEngine.release()
        super.onDestroy()
    }

    private fun acquireWakeLock() {
        if (wakeLock == null) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TableTalk::AudioDspWakeLock").apply {
                setReferenceCounted(false)
            }
        }
        if (wakeLock?.isHeld == false) {
            wakeLock?.acquire(4 * 60 * 60 * 1000L)
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let {
            if (it.isHeld) {
                runCatching { it.release() }
            }
        }
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "TableTalk Live Audio",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Keeps tabletop voice amplification running with the screen locked"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(settings: DspSettings): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, TableToneAudioService::class.java).apply {
                action = ACTION_STOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val inSign = if (settings.micGainDb > 0f) "+" else ""
        val subtitle = "${settings.processingMode.label} · In $inSign${"%.1f".format(settings.micGainDb)} dB · Boost +${"%.1f".format(settings.voiceGainDb)} dB"

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("TableTalk Active")
            .setContentText(subtitle)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setSilent(true)
            .addAction(0, "Stop", stopIntent)
            .build()
    }

    companion object {
        const val ACTION_STOP = "com.tabletalk.app.action.STOP_AUDIO"
        private const val CHANNEL_ID = "tabletalk_live_audio"
        private const val NOTIFICATION_ID = 1001
    }
}
