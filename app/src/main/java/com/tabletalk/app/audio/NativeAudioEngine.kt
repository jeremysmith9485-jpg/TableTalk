package com.tabletalk.app.audio

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.tabletalk.app.model.AncCalibrationResult
import com.tabletalk.app.model.AudioFidelityMode
import com.tabletalk.app.model.AudioTelemetry
import com.tabletalk.app.model.BtRouteProfile
import com.tabletalk.app.model.CaptureSource
import com.tabletalk.app.model.DspSettings
import com.tabletalk.app.model.LoopbackResult
import com.tabletalk.app.model.ProcessingMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Coordinates TableTalk's native C++ Oboe full-duplex audio engine, real Bluetooth SCO/LE routing,
 * hardware burst & latency inspection, and acoustic loopback calibration.
 */
class NativeAudioEngine(private val context: Context) {

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val fftAnalyzer = FftAnalyzer()
    private val loopbackTester = LoopbackTester(context)
    val remoteJitterBuffer = RemoteJitterBuffer()

    private val _telemetry = MutableStateFlow(
        AudioTelemetry(deviceProfileLabel = detectDeviceProfileLabel()),
    )
    val telemetry: StateFlow<AudioTelemetry> = _telemetry.asStateFlow()

    private val settingsRef = AtomicReference(DspSettings())
    private val running = AtomicBoolean(false)
    private val scoConnected = AtomicBoolean(false)
    private val forceDefaultMic = AtomicBoolean(false)
    private val activeMicDeviceId = AtomicInteger(0)
    private val activeOutDeviceId = AtomicInteger(0)
    private val activeOutIsUsb = AtomicBoolean(false)

    private val lifecycleExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "TableTalkLifecycle")
    }
    private val generationCounter = AtomicInteger(0)
    private var monitorThread: Thread? = null

    @Volatile
    private var stickyNotice: String? = null

    @Volatile
    var onBroadcastMonoFrame: ((samples: FloatArray, frameCount: Int, sampleRate: Int, lowLatency: Boolean) -> Unit)? = null

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            refreshDeviceSnapshot()
            restartIfRouteChanged()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            refreshDeviceSnapshot()
            restartIfRouteChanged()
        }

        private fun restartIfRouteChanged() {
            if (!running.get()) return
            val settings = settingsRef.get()
            val outInfo = detectOutputDevice(settings)
            val routeChanged = outInfo.preferredDeviceId != activeOutDeviceId.get() ||
                outInfo.isUsb != activeOutIsUsb.get() ||
                settings.btRouteProfile == BtRouteProfile.SCO_VOICE
            if (routeChanged) {
                val gen = generationCounter.incrementAndGet()
                lifecycleExecutor.execute {
                    if (generationCounter.get() == gen && running.get()) {
                        stopInternal()
                        startInternal(settingsRef.get())
                    }
                }
            }
        }
    }

    init {
        audioManager.registerAudioDeviceCallback(deviceCallback, null)
        refreshDeviceSnapshot()
    }

    fun release() {
        stop()
        runCatching { audioManager.unregisterAudioDeviceCallback(deviceCallback) }
        lifecycleExecutor.shutdownNow()
    }

    fun updateSettings(newSettings: DspSettings) {
        val previous = settingsRef.getAndSet(newSettings)
        val scoChanged = (previous.btRouteProfile == BtRouteProfile.SCO_VOICE) !=
            (newSettings.btRouteProfile == BtRouteProfile.SCO_VOICE)
        val karaokeChanged = (previous.processingMode == ProcessingMode.KARAOKE) !=
            (newSettings.processingMode == ProcessingMode.KARAOKE)
        val spatializerChanged = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S_V2 &&
            previous.bypassSpatializer != newSettings.bypassSpatializer
        val structuralChange =
            previous.captureSource != newSettings.captureSource ||
                previous.sampleRateOverride != newSettings.sampleRateOverride ||
                previous.micCaptureProfile != newSettings.micCaptureProfile ||
                previous.voipActive != newSettings.voipActive ||
                scoChanged ||
                karaokeChanged ||
                spatializerChanged

        val bufferChange =
            previous.bufferProfile != newSettings.bufferProfile ||
                previous.manualBufferFrames != newSettings.manualBufferFrames ||
                previous.lockMinimumBuffer != newSettings.lockMinimumBuffer

        if (previous.captureSource != newSettings.captureSource) {
            forceDefaultMic.set(false)
        }

        val outInfo = detectOutputDevice(newSettings)
        if (running.get()) {
            if (structuralChange) {
                val gen = generationCounter.incrementAndGet()
                lifecycleExecutor.execute {
                    if (generationCounter.get() == gen && running.get()) {
                        stopInternal()
                        startInternal(newSettings)
                    }
                }
            } else {
                if (bufferChange) {
                    OboeNativeBridge.setBufferConfig(
                        bufferProfile = newSettings.bufferProfile.ordinal,
                        manualBufferFrames = newSettings.manualBufferFrames,
                        lockMinimumBuffer = newSettings.lockMinimumBuffer,
                    )
                }
                pushParamsToOboe(newSettings, outInfo)
            }
        }
        refreshDeviceSnapshot()
    }

    fun start() {
        val gen = generationCounter.incrementAndGet()
        lifecycleExecutor.execute {
            if (generationCounter.get() == gen && !running.get()) {
                forceDefaultMic.set(false)
                stickyNotice = null
                startInternal(settingsRef.get())
            }
        }
    }

    fun pushVoipFarEndBlock(samples: FloatArray, count: Int) {
        if (count > 0 && running.get()) {
            OboeNativeBridge.pushVoipFarEndBlock(samples, count)
        }
    }

    fun popVoipNearEndTx(outArray: FloatArray, maxCount: Int): Int =
        if (running.get() && maxCount > 0) {
            OboeNativeBridge.popVoipNearEndTx(outArray, maxCount)
        } else {
            0
        }

    fun stop() {
        val gen = generationCounter.incrementAndGet()
        lifecycleExecutor.execute {
            if (generationCounter.get() == gen) {
                stopInternal()
                val snapshot = _telemetry.value
                _telemetry.value = snapshot.copy(
                    isRunning = false,
                    inputDb = -85f,
                    outputDb = -85f,
                    gateAttenuationDb = 0f,
                    ancLockDb = 0f,
                    compGainReductionDb = 0f,
                    isClipping = false,
                    spectrumBars = List(44) { 0f },
                )
            }
        }
    }

    private fun startInternal(settings: DspSettings) {
        if (settings.captureSource == CaptureSource.PHONE_MIC) {
            val hasMic = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO,
            ) == PackageManager.PERMISSION_GRANTED
            if (!hasMic) {
                _telemetry.value = _telemetry.value.copy(
                    isRunning = false,
                    lastError = "Microphone permission is required for Phone / Tablet Mic capture.",
                )
                return
            }
        }

        val outInfo = detectOutputDevice(settings)
        val scoActive = applyAudioRouting(settings, outInfo)
        scoConnected.set(scoActive)

        val micDevice = if (forceDefaultMic.get()) null else findPreferredBuiltInMic()
        activeMicDeviceId.set(micDevice?.id ?: 0)
        activeOutDeviceId.set(outInfo.preferredDeviceId)
        activeOutIsUsb.set(outInfo.isUsb)
        val preferUnprocessedMic =
            settings.micCaptureProfile == com.tabletalk.app.model.MicCaptureProfile.TABLETOP_PURE &&
                supportsUnprocessedMic()

        val effectiveRate = resolveTargetSampleRate(settings, outInfo, scoActive)
        val feedbackGuardActive =
            settings.captureSource == CaptureSource.PHONE_MIC &&
                !outInfo.isHeadphones &&
                !settings.feedbackGuardOverride

        fftAnalyzer.reset()

        val started = OboeNativeBridge.start(
            sampleRateOverride = effectiveRate,
            bufferProfile = settings.bufferProfile.ordinal,
            manualBufferFrames = settings.manualBufferFrames,
            lockMinimumBuffer = settings.lockMinimumBuffer,
            bypassSpatializer = settings.bypassSpatializer,
            useVoiceCommUsage = scoActive,
            isBluetoothOutput = outInfo.isBluetooth,
            isUsbOutput = outInfo.isUsb,
            preferUnprocessedMic = preferUnprocessedMic,
            preferredMicDeviceId = micDevice?.id ?: 0,
            preferredOutDeviceId = if (scoActive || outInfo.isUsb) outInfo.preferredDeviceId else 0,
            captureSource = settings.captureSource.ordinal,
            processingMode = settings.processingMode.ordinal,
            fidelityMode = settings.fidelityMode.ordinal,
            micCaptureProfile = settings.micCaptureProfile.ordinal,
            micGainDb = settings.micGainDb,
            voiceGainDb = settings.voiceGainDb,
            noiseReductionPercent = settings.noiseReductionPercent,
            compressorPercent = settings.compressorPercent,
            wdrcEnabled = settings.wdrcEnabled,
            stereoBalancePercent = settings.stereoBalancePercent,
            eqGains = settings.eqGains.toFloatArray(),
            perEarEqEnabled = settings.perEarEqEnabled,
            rightEqGains = settings.rightEqGains.toFloatArray(),
            btKeepAwakeCarrier = settings.btKeepAwakeCarrier,
            zeroBacklogDrain = settings.zeroBacklogDrain,
            feedbackGuardActive = feedbackGuardActive,
            scoMode = scoActive,
            ancEnabled = settings.ancEnabled,
            ancMode = settings.ancMode.ordinal,
            ancStrengthPercent = settings.ancStrengthPercent,
            ancDelayMs = settings.ancDelayMs,
            ancPhaseDeg = settings.ancPhaseDeg,
            ancCutoffHz = settings.ancCutoffHz,
            ancMuteVoice = settings.ancMuteVoice,
            ancCalibrated = settings.ancCalibrated,
            ancSecondaryIr = settings.ancSecondaryIr.toFloatArray(),
            neuralVoiceLock = settings.neuralVoiceLock,
            beamformingEnabled = settings.beamformingEnabled,
            voipActive = settings.voipActive,
            speakerphoneAecEnabled = settings.voipActive && settings.voipAecMode.resolveSpeakerphoneAec(outInfo.isHeadphones),
            voipMixGainDb = settings.voipMixGainDb,
            voipLocalMonitorEnabled = settings.voipLocalMonitorEnabled,
        )

        if (!started) {
            clearAudioRouting()
            scoConnected.set(false)
            _telemetry.value = _telemetry.value.copy(
                isRunning = false,
                lastError = "Unable to open low-latency Oboe audio stream on this device.",
            )
            return
        }

        running.set(true)
        _telemetry.value = _telemetry.value.copy(isRunning = true, lastError = stickyNotice)
        monitorThread = Thread(::monitorLoop, "TableTalkTelemetry").apply { start() }
    }

    private fun stopInternal() {
        running.set(false)
        OboeNativeBridge.stop()
        monitorThread?.let { t ->
            if (t !== Thread.currentThread()) {
                runCatching { t.join(600) }
            }
        }
        monitorThread = null
        clearAudioRouting()
        scoConnected.set(false)
    }

    private fun pushParamsToOboe(settings: DspSettings, outInfo: OutputRouteInfo) {
        val feedbackGuardActive =
            settings.captureSource == CaptureSource.PHONE_MIC &&
                !outInfo.isHeadphones &&
                !settings.feedbackGuardOverride
        OboeNativeBridge.updateParams(
            captureSource = settings.captureSource.ordinal,
            processingMode = settings.processingMode.ordinal,
            fidelityMode = settings.fidelityMode.ordinal,
            micCaptureProfile = settings.micCaptureProfile.ordinal,
            micGainDb = settings.micGainDb,
            voiceGainDb = settings.voiceGainDb,
            noiseReductionPercent = settings.noiseReductionPercent,
            compressorPercent = settings.compressorPercent,
            wdrcEnabled = settings.wdrcEnabled,
            stereoBalancePercent = settings.stereoBalancePercent,
            eqGains = settings.eqGains.toFloatArray(),
            perEarEqEnabled = settings.perEarEqEnabled,
            rightEqGains = settings.rightEqGains.toFloatArray(),
            btKeepAwakeCarrier = settings.btKeepAwakeCarrier,
            zeroBacklogDrain = settings.zeroBacklogDrain,
            feedbackGuardActive = feedbackGuardActive,
            scoMode = scoConnected.get(),
            ancEnabled = settings.ancEnabled,
            ancMode = settings.ancMode.ordinal,
            ancStrengthPercent = settings.ancStrengthPercent,
            ancDelayMs = settings.ancDelayMs,
            ancPhaseDeg = settings.ancPhaseDeg,
            ancCutoffHz = settings.ancCutoffHz,
            ancMuteVoice = settings.ancMuteVoice,
            ancCalibrated = settings.ancCalibrated,
            ancSecondaryIr = settings.ancSecondaryIr.toFloatArray(),
            neuralVoiceLock = settings.neuralVoiceLock,
            beamformingEnabled = settings.beamformingEnabled,
            voipActive = settings.voipActive,
            speakerphoneAecEnabled = settings.voipActive && settings.voipAecMode.resolveSpeakerphoneAec(outInfo.isHeadphones),
            voipMixGainDb = settings.voipMixGainDb,
            voipLocalMonitorEnabled = settings.voipLocalMonitorEnabled,
        )
    }

    private fun monitorLoop() {
        val visScratch = FloatArray(1024)
        val remoteScratch = FloatArray(1024)
        var ticksWithZeroMic = 0

        while (running.get()) {
            val liveSettings = settingsRef.get()
            if (liveSettings.captureSource == CaptureSource.REMOTE_TABLE && remoteJitterBuffer.available() > 0) {
                val popped = remoteJitterBuffer.popBlock(remoteScratch, minOf(1024, remoteJitterBuffer.available()))
                if (popped > 0) {
                    OboeNativeBridge.pushRemoteAudio(remoteScratch, popped)
                }
            }

            val nativeTel = OboeNativeBridge.readTelemetry()
            if (nativeTel.needsRestart && running.get()) {
                val gen = generationCounter.incrementAndGet()
                lifecycleExecutor.execute {
                    if (generationCounter.get() == gen && running.get()) {
                        stopInternal()
                        startInternal(settingsRef.get())
                    }
                }
                return
            }

            // Watchdog: if an explicit mic ID produces zero callbacks for ~1.2 s on Fire HD 8, fall back to default mic ID
            if (liveSettings.captureSource == CaptureSource.PHONE_MIC &&
                nativeTel.isRunning &&
                activeMicDeviceId.get() > 0
            ) {
                if (nativeTel.inputCallbacks == 0) {
                    ticksWithZeroMic++
                    if (ticksWithZeroMic >= 43) {
                        ticksWithZeroMic = 0
                        forceDefaultMic.set(true)
                        val gen = generationCounter.incrementAndGet()
                        lifecycleExecutor.execute {
                            if (generationCounter.get() == gen && running.get()) {
                                stopInternal()
                                startInternal(settingsRef.get())
                            }
                        }
                        return
                    }
                } else {
                    ticksWithZeroMic = 0
                }
            } else {
                ticksWithZeroMic = 0
            }

            val drained = OboeNativeBridge.drainOutputMono(visScratch, visScratch.size)
            if (drained > 0) {
                onBroadcastMonoFrame?.invoke(
                    visScratch,
                    drained,
                    nativeTel.sampleRate,
                    liveSettings.processingMode != ProcessingMode.DEEP_DENOISE,
                )
            }
            val bars = if (drained > 0) {
                fftAnalyzer.analyze(visScratch, drained, nativeTel.sampleRate)
            } else {
                _telemetry.value.spectrumBars
            }

            val outInfo = detectOutputDevice(liveSettings)
            val baseMicLabel = findPreferredBuiltInMic()?.productName?.toString()?.ifBlank { null }
                ?: "Built-in Tabletop Mic"
            val resolvedMicLabel = if (nativeTel.unprocessedMicUsed) "$baseMicLabel · Unprocessed" else baseMicLabel
            val est = estimateLatency(
                settings = liveSettings,
                sampleRate = nativeTel.sampleRate,
                bufferFrames = nativeTel.bufferSizeInFrames,
                burstFrames = nativeTel.framesPerBurst,
                hwMeasuredMs = nativeTel.measuredHwLatencyMs,
                outInfo = outInfo,
            )

            val streamType = activeVolumeStream()
            val curVol = audioManager.getStreamVolume(streamType)
            val maxVol = max(1, audioManager.getStreamMaxVolume(streamType))

            _telemetry.value = _telemetry.value.copy(
                isRunning = nativeTel.isRunning,
                inputDb = nativeTel.inputDb,
                outputDb = nativeTel.outputDb,
                gateAttenuationDb = nativeTel.gateAttenuationDb,
                noiseFloorDb = nativeTel.noiseFloorDb,
                ancLockDb = nativeTel.ancLockDb,
                compGainReductionDb = nativeTel.compGainReductionDb,
                aecErleDb = nativeTel.aecErleDb,
                aecDoubleTalk = nativeTel.aecDoubleTalk,
                voipAecActive = liveSettings.voipActive && liveSettings.voipAecMode.resolveSpeakerphoneAec(outInfo.isHeadphones),
                totalLatencyMs = est.totalMs,
                dspQuantumMs = est.dspQuantumMs,
                outputBufferMs = est.outputBufferMs,
                wirelessLinkMs = est.wirelessLinkMs,
                sampleRate = nativeTel.sampleRate,
                bufferFrames = nativeTel.bufferSizeInFrames,
                hardwareBurstFrames = nativeTel.framesPerBurst,
                measuredHwLatencyMs = nativeTel.measuredHwLatencyMs,
                audioBackendLabel = nativeTel.backendLabel,
                underrunCount = nativeTel.xRunCount,
                isClipping = nativeTel.isClipping,
                headphonesConnected = outInfo.isHeadphones,
                isHighLagClassicA2dp = outInfo.isClassicA2dp,
                feedbackGuardClamped = nativeTel.feedbackGuardClamped,
                activeOutputLabel = outInfo.label,
                activeMicLabel = resolvedMicLabel,
                mediaVolumePercent = ((curVol.toFloat() / maxVol) * 100f).roundToInt(),
                spectrumBars = bars,
                lastError = stickyNotice,
            )

            runCatching { Thread.sleep(28) }
        }
    }

    fun playTestChime() {
        if (running.get()) {
            OboeNativeBridge.triggerChime()
        } else {
            Thread {
                val chime = ChimeSynthesizer()
                val sr = 48000
                val total = (sr * 1.25f).toInt()
                val mono = FloatArray(total)
                chime.trigger()
                chime.mixInto(mono, total, sr)
                val stereo = ShortArray(total * 2)
                for (i in 0 until total) {
                    val s = (mono[i].coerceIn(-0.98f, 0.98f) * 32767f).toInt().toShort()
                    stereo[i * 2] = s
                    stereo[i * 2 + 1] = s
                }
                val minBytes = android.media.AudioTrack.getMinBufferSize(
                    sr,
                    android.media.AudioFormat.CHANNEL_OUT_STEREO,
                    android.media.AudioFormat.ENCODING_PCM_16BIT,
                )
                val track = android.media.AudioTrack.Builder()
                    .setAudioAttributes(
                        android.media.AudioAttributes.Builder()
                            .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build(),
                    )
                    .setAudioFormat(
                        android.media.AudioFormat.Builder()
                            .setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(sr)
                            .setChannelMask(android.media.AudioFormat.CHANNEL_OUT_STEREO)
                            .build(),
                    )
                    .setBufferSizeInBytes(max(minBytes, total * 4))
                    .setTransferMode(android.media.AudioTrack.MODE_STATIC)
                    .build()
                runCatching {
                    track.write(stereo, 0, stereo.size)
                    track.play()
                    Thread.sleep(1300)
                    track.stop()
                }
                runCatching { track.release() }
            }.start()
        }
    }

    fun startLoopbackMeasurement(onResult: (Result<LoopbackResult>) -> Unit) {
        if (_telemetry.value.loopbackRunning) return
        val wasRunning = running.get()

        _telemetry.value = _telemetry.value.copy(loopbackRunning = true, lastError = null)
        lifecycleExecutor.execute {
            if (wasRunning) stopInternal()

            val settings = settingsRef.get()
            val outInfo = detectOutputDevice(settings)
            val sr = resolveTargetSampleRate(settings, outInfo, false).takeIf { it > 0 } ?: 48000
            val bufFrames = settings.manualBufferFrames.takeIf { it > 0 } ?: settings.bufferProfile.defaultFrames
            val micDevice = findPreferredBuiltInMic()

            val res = loopbackTester.measureOnce(
                sampleRate = sr,
                bufferFrames = bufFrames,
                bufferProfile = settings.bufferProfile,
                routeLabel = outInfo.label,
                preferredMic = micDevice,
                bypassSpatializer = settings.bypassSpatializer,
            )
            _telemetry.value = _telemetry.value.copy(
                loopbackRunning = false,
                lastLoopbackResult = res.getOrNull() ?: _telemetry.value.lastLoopbackResult,
                lastError = res.exceptionOrNull()?.message,
            )
            onResult(res)
            if (wasRunning) startInternal(settingsRef.get())
        }
    }

    fun startAncCalibration(onResult: (Result<AncCalibrationResult>) -> Unit) {
        if (_telemetry.value.ancCalibrationRunning || _telemetry.value.loopbackRunning) return
        val wasRunning = running.get()

        _telemetry.value = _telemetry.value.copy(ancCalibrationRunning = true, lastError = null)
        lifecycleExecutor.execute {
            if (wasRunning) stopInternal()

            val settings = settingsRef.get()
            val outInfo = detectOutputDevice(settings)
            val sr = resolveTargetSampleRate(settings, outInfo, false).takeIf { it > 0 } ?: 48000
            val bufFrames = settings.manualBufferFrames.takeIf { it > 0 } ?: settings.bufferProfile.defaultFrames
            val micDevice = findPreferredBuiltInMic()

            val res = loopbackTester.calibrateAncOnce(
                sampleRate = sr,
                bufferFrames = bufFrames,
                preferredMic = micDevice,
                bypassSpatializer = settings.bypassSpatializer,
                ancCutoffHz = settings.ancCutoffHz,
            )
            _telemetry.value = _telemetry.value.copy(
                ancCalibrationRunning = false,
                lastAncConfidence = res.getOrNull()?.confidence ?: _telemetry.value.lastAncConfidence,
                lastError = res.exceptionOrNull()?.message,
            )
            onResult(res)
            if (wasRunning) startInternal(settingsRef.get())
        }
    }

    fun raiseMediaVolumeTo65() {
        val streamType = activeVolumeStream()
        val maxVol = audioManager.getStreamMaxVolume(streamType)
        val target = (maxVol * 0.65f).roundToInt().coerceIn(1, maxVol)
        audioManager.setStreamVolume(streamType, target, 0)
        refreshDeviceSnapshot()
    }

    fun setMediaVolumePercent(percent: Int) {
        val streamType = activeVolumeStream()
        val maxVol = audioManager.getStreamMaxVolume(streamType)
        val target = ((percent.coerceIn(0, 100) / 100f) * maxVol).roundToInt().coerceIn(0, maxVol)
        audioManager.setStreamVolume(streamType, target, 0)
        refreshDeviceSnapshot()
    }

    private fun activeVolumeStream(): Int =
        if (scoConnected.get()) AudioManager.STREAM_VOICE_CALL else AudioManager.STREAM_MUSIC

    fun refreshDeviceSnapshot() {
        val settings = settingsRef.get()
        val outInfo = detectOutputDevice(settings)
        val micDevice = findPreferredBuiltInMic()
        val micLabel = micDevice?.productName?.toString()?.ifBlank { null } ?: "Built-in Tabletop Mic"
        val streamType = activeVolumeStream()
        val curVol = audioManager.getStreamVolume(streamType)
        val maxVol = max(1, audioManager.getStreamMaxVolume(streamType))
        val volPercent = ((curVol.toFloat() / maxVol) * 100f).roundToInt()

        val nativeSr = audioManager.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull() ?: 48000
        val nativeBurst = audioManager.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER)?.toIntOrNull() ?: 96
        val sr = resolveTargetSampleRate(settings, outInfo, scoConnected.get()).takeIf { it > 0 } ?: nativeSr
        val frames = settings.manualBufferFrames.takeIf { it > 0 } ?: when (settings.bufferProfile.ordinal) {
            0 -> nativeBurst
            1 -> nativeBurst * 2
            else -> nativeBurst * 4
        }
        val est = estimateLatency(
            settings = settings,
            sampleRate = sr,
            bufferFrames = frames,
            burstFrames = nativeBurst,
            hwMeasuredMs = null,
            outInfo = outInfo,
        )

        _telemetry.value = _telemetry.value.copy(
            headphonesConnected = outInfo.isHeadphones,
            isHighLagClassicA2dp = outInfo.isClassicA2dp,
            activeOutputLabel = outInfo.label,
            activeMicLabel = micLabel,
            mediaVolumePercent = volPercent,
            sampleRate = sr,
            bufferFrames = frames,
            hardwareBurstFrames = nativeBurst,
            dspQuantumMs = est.dspQuantumMs,
            outputBufferMs = est.outputBufferMs,
            wirelessLinkMs = est.wirelessLinkMs,
            totalLatencyMs = est.totalMs,
        )
    }

    private fun supportsUnprocessedMic(): Boolean {
        return runCatching {
            audioManager.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED)
                .equals("true", ignoreCase = true)
        }.getOrDefault(false)
    }

    /**
     * Requests Bluetooth SCO voice channel if requested and waits briefly for async handshake.
     * Keeps LE Audio / GMAP headsets on Usage::Game + MODE_NORMAL to preserve LC3 low-latency CIS links.
     */
    private fun applyAudioRouting(settings: DspSettings, outInfo: OutputRouteInfo): Boolean {
        stickyNotice = null
        if (outInfo.isLeAudio) {
            clearAudioRouting()
            if (settings.btRouteProfile == BtRouteProfile.SCO_VOICE) {
                stickyNotice = "LE Audio detected — using low-latency LC3 / GMAP (Usage::Game) instead of Classic SCO."
            }
            return false
        }
        if (settings.btRouteProfile != BtRouteProfile.SCO_VOICE || !outInfo.isBluetooth) {
            clearAudioRouting()
            return false
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val sco = audioManager.availableCommunicationDevices.firstOrNull {
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
            }
            if (sco != null) {
                audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
                val ok = runCatching { audioManager.setCommunicationDevice(sco) }.getOrDefault(false)
                if (ok) {
                    runCatching { Thread.sleep(150) }
                    return true
                }
            }
            clearAudioRouting()
            stickyNotice = "Bluetooth headset declined SCO voice mode; kept standard audio active."
            return false
        }

        // Fire OS 7 / 8 (API 26–30): startBluetoothSco() completes asynchronously via broadcast
        val latch = CountDownLatch(1)
        val connected = AtomicBoolean(false)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                val state = intent?.getIntExtra(AudioManager.EXTRA_SCO_AUDIO_STATE, -1) ?: -1
                if (state == AudioManager.SCO_AUDIO_STATE_CONNECTED) {
                    connected.set(true)
                    latch.countDown()
                } else if (state == AudioManager.SCO_AUDIO_STATE_ERROR) {
                    latch.countDown()
                }
            }
        }

        return try {
            @Suppress("DEPRECATION")
            val filter = IntentFilter(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                context.registerReceiver(receiver, filter)
            }
            audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
            @Suppress("DEPRECATION")
            audioManager.isBluetoothScoOn = true
            @Suppress("DEPRECATION")
            audioManager.startBluetoothSco()

            latch.await(1500, TimeUnit.MILLISECONDS)
            if (connected.get()) {
                runCatching { Thread.sleep(150) }
                true
            } else {
                clearAudioRouting()
                stickyNotice = "BT SCO did not connect on this headset; using standard Bluetooth audio instead."
                false
            }
        } catch (_: Throwable) {
            clearAudioRouting()
            stickyNotice = "BT SCO unavailable on this headset; using standard Bluetooth audio."
            false
        } finally {
            runCatching { context.unregisterReceiver(receiver) }
        }
    }

    private fun clearAudioRouting() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { audioManager.clearCommunicationDevice() }
        } else {
            @Suppress("DEPRECATION")
            runCatching {
                audioManager.stopBluetoothSco()
                audioManager.isBluetoothScoOn = false
            }
        }
        runCatching { audioManager.mode = AudioManager.MODE_NORMAL }
    }

    private data class OutputRouteInfo(
        val isHeadphones: Boolean,
        val isBluetooth: Boolean,
        val isWired: Boolean,
        val isUsb: Boolean = false,
        val isClassicA2dp: Boolean,
        val isLeAudio: Boolean = false,
        val preferredDeviceId: Int,
        val label: String,
    )

    private fun detectOutputDevice(settings: DspSettings): OutputRouteInfo {
        val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        val wired = outputs.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                it.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_USB_DEVICE
        }
        if (wired != null) {
            val isUsb = wired.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                wired.type == AudioDeviceInfo.TYPE_USB_DEVICE
            val name = wired.productName?.toString()?.trim().orEmpty()
            val suffix = if (isUsb) "USB-C" else "Wired"
            val fallbackLabel = if (isUsb) "USB-C Headphones" else "Wired Headphones"
            return OutputRouteInfo(
                isHeadphones = true,
                isBluetooth = false,
                isWired = true,
                isUsb = isUsb,
                isClassicA2dp = false,
                preferredDeviceId = wired.id,
                label = if (name.isNotEmpty()) "$name ($suffix)" else fallbackLabel,
            )
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val ble = outputs.firstOrNull { dev ->
                dev.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                    dev.type == AudioDeviceInfo.TYPE_BLE_SPEAKER ||
                    (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        dev.type == AudioDeviceInfo.TYPE_BLE_BROADCAST)
            }
            if (ble != null) {
                val name = ble.productName?.toString()?.trim().orEmpty()
                return OutputRouteInfo(
                    isHeadphones = true,
                    isBluetooth = true,
                    isWired = false,
                    isClassicA2dp = false,
                    isLeAudio = true,
                    preferredDeviceId = ble.id,
                    label = if (name.isNotEmpty()) "$name (LE Audio GMAP)" else "LE Audio (GMAP)",
                )
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val hearing = outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_HEARING_AID }
            if (hearing != null) {
                val name = hearing.productName?.toString()?.trim().orEmpty()
                return OutputRouteInfo(
                    isHeadphones = true,
                    isBluetooth = true,
                    isWired = false,
                    isClassicA2dp = false,
                    preferredDeviceId = hearing.id,
                    label = if (name.isNotEmpty()) "$name (Hearing Aid)" else "Hearing Aid",
                )
            }
        }

        val sco = outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
        val a2dp = outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }

        if (settings.btRouteProfile == BtRouteProfile.SCO_VOICE && scoConnected.get() && (sco != null || a2dp != null)) {
            val dev = sco ?: a2dp!!
            val name = dev.productName?.toString()?.trim().orEmpty()
            return OutputRouteInfo(
                isHeadphones = true,
                isBluetooth = true,
                isWired = false,
                isClassicA2dp = false,
                preferredDeviceId = sco?.id ?: 0,
                label = if (name.isNotEmpty()) "$name (BT SCO)" else "Bluetooth SCO Voice",
            )
        }

        if (a2dp != null) {
            val name = a2dp.productName?.toString()?.trim().orEmpty()
            return OutputRouteInfo(
                isHeadphones = true,
                isBluetooth = true,
                isWired = false,
                isClassicA2dp = true,
                preferredDeviceId = a2dp.id,
                label = if (name.isNotEmpty()) "$name (BT A2DP)" else "Bluetooth A2DP",
            )
        }

        if (sco != null) {
            val name = sco.productName?.toString()?.trim().orEmpty()
            return OutputRouteInfo(
                isHeadphones = true,
                isBluetooth = true,
                isWired = false,
                isClassicA2dp = false,
                preferredDeviceId = sco.id,
                label = if (name.isNotEmpty()) "$name (BT SCO)" else "Bluetooth SCO",
            )
        }

        return OutputRouteInfo(
            isHeadphones = false,
            isBluetooth = false,
            isWired = false,
            isClassicA2dp = false,
            preferredDeviceId = 0,
            label = "Phone / Tablet Speaker",
        )
    }

    private fun findPreferredBuiltInMic(): AudioDeviceInfo? {
        val inputs = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
        return inputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC } ?: inputs.firstOrNull()
    }

    private fun resolveTargetSampleRate(
        settings: DspSettings,
        @Suppress("UNUSED_PARAMETER") outInfo: OutputRouteInfo,
        @Suppress("UNUSED_PARAMETER") scoActive: Boolean,
    ): Int {
        if (settings.sampleRateOverride in listOf(16000, 24000, 48000)) {
            return settings.sampleRateOverride
        }
        return 0
    }

    private data class LatencyEstimate(
        val dspQuantumMs: Float,
        val outputBufferMs: Float,
        val wirelessLinkMs: Float,
        val totalMs: Float,
    )

    private fun estimateLatency(
        settings: DspSettings,
        sampleRate: Int,
        bufferFrames: Int,
        burstFrames: Int,
        hwMeasuredMs: Float?,
        outInfo: OutputRouteInfo,
    ): LatencyEstimate {
        val safeSr = max(8000, sampleRate).toFloat()
        val neuralLagMs = if (settings.processingMode == com.tabletalk.app.model.ProcessingMode.NEURAL_FOCUS) 5.33f else 0f
        val quantumMs = (burstFrames.toFloat() / safeSr) * 1000f + neuralLagMs
        val bufMs = hwMeasuredMs ?: ((bufferFrames.toFloat() / safeSr) * 1000f)
        val airMs = OboeBackendFormatter.estimateWirelessAirMs(
            isWired = outInfo.isWired,
            isBluetooth = outInfo.isBluetooth,
            isLeAudio = outInfo.isLeAudio,
            isClassicA2dp = outInfo.isClassicA2dp,
            scoActive = scoConnected.get(),
            btRouteProfile = settings.btRouteProfile,
            fidelityMode = settings.fidelityMode,
        )
        val codecMs = settings.streamCodec.codecFrameMs
        val spatialMs = if (!settings.bypassSpatializer) 45f else 0f
        val total = if (hwMeasuredMs != null) {
            hwMeasuredMs + neuralLagMs + airMs + codecMs + spatialMs
        } else {
            quantumMs + bufMs + airMs + codecMs + spatialMs
        }
        return LatencyEstimate(
            dspQuantumMs = quantumMs,
            outputBufferMs = bufMs,
            wirelessLinkMs = airMs + spatialMs,
            totalMs = total,
        )
    }

    private fun detectDeviceProfileLabel(): String =
        OboeBackendFormatter.detectDeviceProfileLabel(
            manufacturer = Build.MANUFACTURER.orEmpty(),
            model = Build.MODEL.orEmpty(),
            device = Build.DEVICE.orEmpty(),
            board = Build.BOARD.orEmpty(),
        )
}
