package com.tabletalk.app.network

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import com.tabletalk.app.audio.VoipPeerAudioMixer
import com.tabletalk.app.model.IceCandidateSpec
import com.tabletalk.app.model.IceServerSpec
import com.tabletalk.app.model.PeerConnectionState
import com.tabletalk.app.model.SdpType
import com.tabletalk.app.model.SessionDescription
import com.tabletalk.app.vision.CameraDeviceOption
import com.tabletalk.app.vision.CameraDeviceRanker
import com.tabletalk.app.vision.KeystoneI420Warper
import com.tabletalk.app.vision.MapCamCalibrationConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.AudioTrackSink
import org.webrtc.Camera1Enumerator
import org.webrtc.Camera2Enumerator
import org.webrtc.CameraEnumerator
import org.webrtc.CameraVideoCapturer
import org.webrtc.CapturerObserver
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.ExternalAudioProcessingFactory
import org.webrtc.IceCandidate
import org.webrtc.JavaI420Buffer
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.Priority
import org.webrtc.RtpReceiver
import org.webrtc.RtpSender
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription as WebRtcSdp
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoFrame
import org.webrtc.VideoSink
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import org.webrtc.audio.JavaAudioDeviceModule
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Full-duplex Android WebRTC Opus + adaptive Camera2 face-cam engine backed by `stream-webrtc-android`.
 *
 * - `OboeAudioEngine` retains hardware audio ownership (`JavaAudioDeviceModule` muted,
 *   `ExternalAudioProcessingFactory` capture injection, remote `AudioTrackSink` -> `VoipPeerAudioMixer`).
 * - Opus VoIP senders keep `Priority.HIGH` and `4.0x` bitrate weight while adaptive Camera2 tracks
 *   run at `Priority.LOW` and scale `720p -> 360p -> 180p -> PAUSED`.
 */
class AndroidWebRtcEngine(
    private val context: Context,
    private val popNearEndTx: (FloatArray, Int) -> Int,
    private val pushFarEndRx: (FloatArray, Int) -> Unit,
) : RtcPeerEngineFactory {

    companion object {
        private const val SAMPLE_RATE = 48000
        private const val RX_CHUNK_FRAMES = 480
        private const val SDP_TIMEOUT_MS = 3000L
        private const val LOCAL_PREVIEW_INTERVAL_MS = 66L
    }

    @Volatile
    var onPeerAudioLevel: ((peerId: String, rmsDb: Float) -> Unit)? = null

    @Volatile
    var onNetworkQualitySample: ((NetworkQualitySample) -> Unit)? = null

    private val _videoFrames = MutableStateFlow<Map<String, VideoFrameSnapshot>>(emptyMap())
    val videoFrames: StateFlow<Map<String, VideoFrameSnapshot>> = _videoFrames.asStateFlow()

    private val _mapCameraRunning = MutableStateFlow(false)
    val mapCameraRunning: StateFlow<Boolean> = _mapCameraRunning.asStateFlow()

    private val _cameraError = MutableStateFlow<String?>(null)
    val cameraError: StateFlow<String?> = _cameraError.asStateFlow()

    private val mixer = VoipPeerAudioMixer(outputSampleRate = SAMPLE_RATE) { peerId, rmsDb ->
        onPeerAudioLevel?.invoke(peerId, rmsDb)
    }

    private val signalExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "TableTalk-Android-VoIP-Signal").apply { isDaemon = true }
    }
    private val statsScheduler = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "TableTalk-Android-VoIP-Stats").apply { isDaemon = true }
    }

    private val initLock = Any()
    private var eglBase: EglBase? = null
    private var adm: JavaAudioDeviceModule? = null
    private var externalApm: ExternalAudioProcessingFactory? = null
    private var factory: PeerConnectionFactory? = null
    private var sharedAudioSource: AudioSource? = null
    private var sharedVideoSource: VideoSource? = null
    private var surfaceTextureHelper: SurfaceTextureHelper? = null
    private var cameraCapturer: CameraVideoCapturer? = null
    private var localPreviewTrack: VideoTrack? = null
    private var localPreviewSink: VideoSink? = null
    private var cameraRunning = false
    private var sharedMapVideoSource: VideoSource? = null
    private var mapSurfaceTextureHelper: SurfaceTextureHelper? = null
    private var mapCapturer: CameraVideoCapturer? = null
    private var mapRunning = false
    private var mapConfig = MapCamCalibrationConfig()
    private val mapWarper = KeystoneI420Warper()
    private var mapInitializedCameraId: String = ""
    private var lastMapRawPreviewMs = 0L
    private var lastMapLocalPreviewMs = 0L
    private var initAttempted = false

    @Volatile
    private var apmSampleRateHz = SAMPLE_RATE

    @Volatile
    private var apmNumChannels = 1

    private val activeSessions = ConcurrentHashMap<String, AndroidRtcPeerSession>()
    private val rxPumpRunning = AtomicBoolean(false)
    private var rxPumpThread: Thread? = null

    override fun createSession(
        peerId: String,
        iceServers: List<IceServerSpec>,
        listener: RtcPeerSessionListener,
    ): RtcPeerSession {
        val (pcFactory, audioSource, videoSource) = ensureFactoryInitialized()
        val mapSource = synchronized(initLock) { sharedMapVideoSource }
        if (pcFactory == null || audioSource == null) {
            return NoOpPeerSession(peerId, mixer)
        }
        return runCatching {
            val session = AndroidRtcPeerSession(
                peerId = peerId,
                iceServers = iceServers,
                listener = listener,
                factory = pcFactory,
                sharedAudioSource = audioSource,
                sharedVideoSource = videoSource,
                sharedMapVideoSource = mapSource,
            )
            activeSessions[peerId] = session
            mixer.registerPeer(peerId)
            ensureRxPumpStarted()
            session
        }.getOrElse {
            NoOpPeerSession(peerId, mixer)
        }
    }

    private fun createCameraEnumerator(): CameraEnumerator {
        val appCtx = context.applicationContext
        if (Camera2Enumerator.isSupported(appCtx)) {
            val cam2 = runCatching { Camera2Enumerator(appCtx) }.getOrNull()
            if (cam2 != null && runCatching { cam2.deviceNames.isNotEmpty() }.getOrDefault(false)) {
                return cam2
            }
        }
        return Camera1Enumerator(true)
    }

    fun availableCameras(): List<CameraDeviceOption> = runCatching {
        val appCtx = context.applicationContext
        val enumerator = createCameraEnumerator()
        val manager = runCatching {
            appCtx.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
        }.getOrNull()
        val raw = enumerator.deviceNames.mapIndexed { idx, name ->
            val back = runCatching { enumerator.isBackFacing(name) }.getOrDefault(false)
            val front = runCatching { enumerator.isFrontFacing(name) }.getOrDefault(false)
            val lensFacing = runCatching {
                manager?.getCameraCharacteristics(name)?.get(CameraCharacteristics.LENS_FACING)
            }.getOrNull()
            val isExt = (lensFacing == CameraCharacteristics.LENS_FACING_EXTERNAL) ||
                (!back && !front) ||
                CameraDeviceRanker.isLikelyUsbOrExternal(name)
            val roleLabel = when {
                lensFacing == CameraCharacteristics.LENS_FACING_EXTERNAL || (!back && !front) -> "USB / External Camera"
                back -> "Back Camera"
                front -> "Front Camera"
                else -> "Camera"
            }
            CameraDeviceOption(
                id = name,
                label = "$roleLabel (#${idx + 1})",
                isBackFacing = back,
                isExternal = isExt,
                isVirtual = CameraDeviceRanker.isLikelyVirtualCamera(name),
            )
        }
        _cameraError.value = null
        CameraDeviceRanker.rankForMapCam(raw, preferBackFacing = true)
    }.getOrElse { err ->
        _cameraError.value = err.message ?: "Camera scan failed"
        emptyList()
    }

    fun updateMapCamConfig(config: MapCamCalibrationConfig) {
        val clamped = config.clamped()
        var restartNeeded = false
        synchronized(initLock) {
            val prev = mapConfig
            mapConfig = clamped
            if (mapRunning && (prev.cameraId != clamped.cameraId || prev.targetFps != clamped.targetFps)) {
                restartNeeded = true
            }
        }
        if (restartNeeded) {
            setMapCameraRunning(false)
            setMapCameraRunning(true)
        }
    }

    fun setLocalCameraRunning(enabled: Boolean) {
        synchronized(initLock) {
            if (enabled) {
                val hasCamera = ContextCompat.checkSelfPermission(
                    context.applicationContext,
                    Manifest.permission.CAMERA,
                ) == PackageManager.PERMISSION_GRANTED
                if (!hasCamera) return
                if (mapRunning) {
                    stopMapCameraLocked()
                }
                ensureFactoryInitialized()
                ensureCameraInitializedLocked()
                val cap = cameraCapturer ?: return
                if (!cameraRunning) {
                    val ok = runCatching {
                        cap.startCapture(1280, 720, 24)
                        true
                    }.getOrDefault(false)
                    cameraRunning = ok
                    if (ok) {
                        localPreviewTrack?.let { tr -> runCatching { tr.setEnabled(true) } }
                    }
                }
            } else {
                if (cameraRunning) {
                    runCatching { cameraCapturer?.stopCapture() }
                    cameraRunning = false
                }
                localPreviewTrack?.let { tr -> runCatching { tr.setEnabled(false) } }
                removeVideoFrame("local")
            }
        }
    }

    fun setMapCameraRunning(enabled: Boolean) {
        synchronized(initLock) {
            if (enabled) {
                val hasCamera = ContextCompat.checkSelfPermission(
                    context.applicationContext,
                    Manifest.permission.CAMERA,
                ) == PackageManager.PERMISSION_GRANTED
                if (!hasCamera) {
                    _cameraError.value = "Camera permission required to launch Map Camera."
                    _mapCameraRunning.value = false
                    return
                }
                _cameraError.value = null
                if (cameraRunning) {
                    runCatching { cameraCapturer?.stopCapture() }
                    cameraRunning = false
                    localPreviewTrack?.let { tr -> runCatching { tr.setEnabled(false) } }
                    removeVideoFrame("local")
                }
                ensureFactoryInitialized()
                ensureMapCameraInitializedLocked()
                val cap = mapCapturer ?: run {
                    _cameraError.value = "No selectable camera detected. Plug in a camera and tap Refresh."
                    _mapCameraRunning.value = false
                    return
                }
                if (!mapRunning) {
                    val fps = mapConfig.targetFps
                    val resolutions = listOf(1920 to 1080, 1280 to 720, 640 to 480)
                    var started = false
                    var lastErr: Throwable? = null
                    for ((w, h) in resolutions) {
                        val attempt = try {
                            cap.startCapture(w, h, fps)
                            true
                        } catch (err: Throwable) {
                            lastErr = err
                            false
                        }
                        if (attempt) {
                            started = true
                            break
                        }
                    }
                    if (!started) {
                        _cameraError.value = "Could not start camera capture (${lastErr?.message ?: "unsupported format"})."
                    }
                    mapRunning = started
                    _mapCameraRunning.value = started
                } else {
                    _mapCameraRunning.value = true
                }
            } else {
                stopMapCameraLocked()
            }
        }
    }

    private fun stopMapCameraLocked() {
        if (mapRunning) {
            runCatching { mapCapturer?.stopCapture() }
            mapRunning = false
        }
        _mapCameraRunning.value = false
        removeVideoFrame("map_raw")
        removeVideoFrame("map_local")
    }

    fun release() {
        setMapCameraRunning(false)
        setLocalCameraRunning(false)
        val snapshot = activeSessions.values.toList()
        for (session in snapshot) {
            runCatching { session.close() }
        }
        activeSessions.clear()
        stopRxPump()
        mixer.clear()
        _videoFrames.value = emptyMap()
        synchronized(initLock) {
            val prevTrack = localPreviewTrack
            val prevSink = localPreviewSink
            if (prevTrack != null && prevSink != null) {
                runCatching { prevTrack.removeSink(prevSink) }
            }
            runCatching { localPreviewTrack?.dispose() }
            localPreviewTrack = null
            localPreviewSink = null
            runCatching { mapCapturer?.dispose() }
            mapCapturer = null
            runCatching { mapSurfaceTextureHelper?.dispose() }
            mapSurfaceTextureHelper = null
            runCatching { sharedMapVideoSource?.dispose() }
            sharedMapVideoSource = null
            runCatching { cameraCapturer?.dispose() }
            cameraCapturer = null
            runCatching { surfaceTextureHelper?.dispose() }
            surfaceTextureHelper = null
            runCatching { sharedVideoSource?.dispose() }
            sharedVideoSource = null
            runCatching { sharedAudioSource?.dispose() }
            sharedAudioSource = null
            runCatching { factory?.dispose() }
            factory = null
            runCatching { externalApm?.destroy() }
            externalApm = null
            runCatching { adm?.release() }
            adm = null
            runCatching { eglBase?.release() }
            eglBase = null
            initAttempted = false
        }
        runCatching { statsScheduler.shutdownNow() }
        runCatching { signalExecutor.shutdownNow() }
    }

    private fun ensureCameraInitializedLocked() {
        if (cameraCapturer != null) return
        val pcFactory = factory ?: return
        val videoSrc = sharedVideoSource ?: return
        val egl = eglBase ?: return

        runCatching {
            val enumerator = Camera2Enumerator(context.applicationContext)
            val names = enumerator.deviceNames
            val chosen = names.firstOrNull { enumerator.isFrontFacing(it) } ?: names.firstOrNull()
            if (chosen != null) {
                val capturer = enumerator.createCapturer(chosen, null)
                val helper = SurfaceTextureHelper.create("TableTalk-Cam", egl.eglBaseContext)
                if (capturer != null && helper != null) {
                    capturer.initialize(helper, context.applicationContext, videoSrc.capturerObserver)
                    val previewTrack = pcFactory.createVideoTrack("tabletalk-local-preview", videoSrc)
                    previewTrack.setEnabled(false)
                    var lastCaptureMs = 0L
                    val previewSink = VideoSink { frame ->
                        val now = System.currentTimeMillis()
                        if (now - lastCaptureMs < LOCAL_PREVIEW_INTERVAL_MS) return@VideoSink
                        lastCaptureMs = now
                        publishVideoFrame("local", frame, now)
                    }
                    previewTrack.addSink(previewSink)
                    cameraCapturer = capturer
                    surfaceTextureHelper = helper
                    localPreviewTrack = previewTrack
                    localPreviewSink = previewSink
                } else {
                    runCatching { helper?.dispose() }
                }
            }
        }
    }

    private fun ensureMapCameraInitializedLocked() {
        val mapSrc = sharedMapVideoSource ?: return
        val egl = eglBase ?: return
        val wantedId = mapConfig.cameraId

        runCatching {
            val enumerator = createCameraEnumerator()
            val names = enumerator.deviceNames
            val ranked = availableCameras()
            val preferred = CameraDeviceRanker.pickPreferredCameraId(
                cameras = ranked,
                currentCameraId = wantedId,
                preferBackFacing = true,
            )
            val chosen = preferred?.takeIf { names.contains(it) }
                ?: names.firstOrNull { enumerator.isBackFacing(it) }
                ?: names.firstOrNull()
                ?: return

            if (mapCapturer != null && mapInitializedCameraId == chosen) return

            runCatching { mapCapturer?.stopCapture() }
            runCatching { mapCapturer?.dispose() }
            runCatching { mapSurfaceTextureHelper?.dispose() }
            mapCapturer = null
            mapSurfaceTextureHelper = null

            val capturer = enumerator.createCapturer(chosen, null) ?: return
            val helper = SurfaceTextureHelper.create("TableTalk-MapCam", egl.eglBaseContext) ?: return
            val observer = object : CapturerObserver {
                override fun onCapturerStarted(success: Boolean) {
                    mapSrc.capturerObserver.onCapturerStarted(success)
                }

                override fun onCapturerStopped() {
                    mapSrc.capturerObserver.onCapturerStopped()
                }

                override fun onFrameCaptured(frame: VideoFrame) {
                    val cfg = synchronized(initLock) { mapConfig }
                    val i420 = runCatching { frame.buffer.toI420() }.getOrNull() ?: return
                    try {
                        val now = System.currentTimeMillis()
                        if (now - lastMapRawPreviewMs >= LOCAL_PREVIEW_INTERVAL_MS) {
                            lastMapRawPreviewMs = now
                            publishI420Snapshot(
                                key = "map_raw",
                                srcW = i420.width,
                                srcH = i420.height,
                                yBuf = i420.dataY,
                                strideY = i420.strideY,
                                uBuf = i420.dataU,
                                strideU = i420.strideU,
                                vBuf = i420.dataV,
                                strideV = i420.strideV,
                                nowMs = now,
                                maxW = 640,
                                maxH = 360,
                                rotationDeg = frame.rotation,
                            )
                        }

                        val geom = mapWarper.resolveOutputGeometry(
                            rawSrcWidth = i420.width,
                            rawSrcHeight = i420.height,
                            srcRotationDeg = frame.rotation,
                            config = cfg,
                        )
                        val dstBuf = JavaI420Buffer.allocate(geom.width, geom.height)
                        mapWarper.warpI420(
                            srcWidth = i420.width,
                            srcHeight = i420.height,
                            srcY = i420.dataY,
                            srcStrideY = i420.strideY,
                            srcU = i420.dataU,
                            srcStrideU = i420.strideU,
                            srcV = i420.dataV,
                            srcStrideV = i420.strideV,
                            srcRotationDeg = frame.rotation,
                            config = cfg,
                            dstY = dstBuf.dataY,
                            dstStrideY = dstBuf.strideY,
                            dstU = dstBuf.dataU,
                            dstStrideU = dstBuf.strideU,
                            dstV = dstBuf.dataV,
                            dstStrideV = dstBuf.strideV,
                        )
                        if (now - lastMapLocalPreviewMs >= LOCAL_PREVIEW_INTERVAL_MS) {
                            lastMapLocalPreviewMs = now
                            publishI420Snapshot(
                                key = "map_local",
                                srcW = dstBuf.width,
                                srcH = dstBuf.height,
                                yBuf = dstBuf.dataY,
                                strideY = dstBuf.strideY,
                                uBuf = dstBuf.dataU,
                                strideU = dstBuf.strideU,
                                vBuf = dstBuf.dataV,
                                strideV = dstBuf.strideV,
                                nowMs = now,
                                maxW = 640,
                                maxH = 360,
                                rotationDeg = 0,
                            )
                        }
                        val warpedFrame = VideoFrame(dstBuf, 0, frame.timestampNs)
                        try {
                            mapSrc.capturerObserver.onFrameCaptured(warpedFrame)
                        } finally {
                            runCatching { warpedFrame.release() }
                        }
                    } finally {
                        runCatching { i420.release() }
                    }
                }
            }
            capturer.initialize(helper, context.applicationContext, observer)
            mapCapturer = capturer
            mapSurfaceTextureHelper = helper
            mapInitializedCameraId = chosen
        }
    }

    private fun ensureFactoryInitialized(): Triple<PeerConnectionFactory?, AudioSource?, VideoSource?> {
        synchronized(initLock) {
            if (initAttempted) {
                return Triple(factory, sharedAudioSource, sharedVideoSource)
            }
            initAttempted = true
            runCatching {
                PeerConnectionFactory.initialize(
                    PeerConnectionFactory.InitializationOptions.builder(context.applicationContext)
                        .createInitializationOptions(),
                )
                val egl = EglBase.create()
                val audioModule = JavaAudioDeviceModule.builder(context.applicationContext)
                    .setSampleRate(SAMPLE_RATE)
                    .setAudioSource(MediaRecorder.AudioSource.MIC)
                    .setUseHardwareAcousticEchoCanceler(false)
                    .setUseHardwareNoiseSuppressor(false)
                    .setEnableVolumeLogger(false)
                    .createAudioDeviceModule()
                audioModule.setSpeakerMute(true)
                audioModule.setMicrophoneMute(true)

                val apm = ExternalAudioProcessingFactory()
                val txScratch = FloatArray(1920)
                apm.setCapturePostProcessing(
                    object : ExternalAudioProcessingFactory.AudioProcessing {
                        override fun initialize(sampleRateHz: Int, numChannels: Int) {
                            apmSampleRateHz = sampleRateHz.coerceAtLeast(8000)
                            apmNumChannels = numChannels.coerceAtLeast(1)
                        }

                        override fun reset(newRate: Int) {
                            apmSampleRateHz = newRate.coerceAtLeast(8000)
                        }

                        override fun process(numBands: Int, numFrames: Int, buffer: ByteBuffer) {
                            val expected10msFrames = (apmSampleRateHz / 100).coerceAtLeast(80)
                            val totalFrames = if (numBands > 1 && numFrames < expected10msFrames) {
                                numBands * numFrames
                            } else {
                                numFrames
                            }.coerceIn(1, txScratch.size)
                            val ch = apmNumChannels.coerceAtLeast(1)
                            val sampleCount = totalFrames * ch
                            if (sampleCount <= 0) return

                            val popped = runCatching { popNearEndTx(txScratch, totalFrames) }.getOrDefault(0)
                            val capBytes = buffer.capacity()
                            val bytesPerSample = capBytes / sampleCount.coerceAtLeast(1)
                            buffer.order(ByteOrder.nativeOrder())
                            buffer.position(0)

                            if (bytesPerSample >= 4 && capBytes >= sampleCount * 4) {
                                for (i in 0 until totalFrames) {
                                    val v = if (i < popped && txScratch[i].isFinite()) txScratch[i] else 0f
                                    val scaled = v.coerceIn(-1f, 1f) * 32767f
                                    for (c in 0 until ch) {
                                        if (buffer.remaining() >= 4) buffer.putFloat(scaled)
                                    }
                                }
                            } else if (bytesPerSample >= 2 && capBytes >= sampleCount * 2) {
                                for (i in 0 until totalFrames) {
                                    val v = if (i < popped && txScratch[i].isFinite()) txScratch[i] else 0f
                                    val pcm = (v.coerceIn(-1f, 1f) * 32767f).roundToInt().toShort()
                                    for (c in 0 until ch) {
                                        if (buffer.remaining() >= 2) buffer.putShort(pcm)
                                    }
                                }
                            }
                            buffer.position(0)
                        }
                    },
                )

                val pcFactory = PeerConnectionFactory.builder()
                    .setAudioDeviceModule(audioModule)
                    .setAudioProcessingFactory(apm)
                    .setVideoEncoderFactory(DefaultVideoEncoderFactory(egl.eglBaseContext, true, true))
                    .setVideoDecoderFactory(DefaultVideoDecoderFactory(egl.eglBaseContext))
                    .createPeerConnectionFactory()

                val audioConstraints = MediaConstraints().apply {
                    mandatory.add(MediaConstraints.KeyValuePair("googEchoCancellation", "false"))
                    mandatory.add(MediaConstraints.KeyValuePair("googAutoGainControl", "false"))
                    mandatory.add(MediaConstraints.KeyValuePair("googNoiseSuppression", "false"))
                    mandatory.add(MediaConstraints.KeyValuePair("googHighpassFilter", "false"))
                    mandatory.add(MediaConstraints.KeyValuePair("googTypingNoiseDetection", "false"))
                    mandatory.add(MediaConstraints.KeyValuePair("googAudioMirroring", "false"))
                }
                val aSource = pcFactory.createAudioSource(audioConstraints)
                val vSource = pcFactory.createVideoSource(false)
                val mSource = pcFactory.createVideoSource(false)
                eglBase = egl
                adm = audioModule
                externalApm = apm
                factory = pcFactory
                sharedAudioSource = aSource
                sharedVideoSource = vSource
                sharedMapVideoSource = mSource
            }.onFailure {
                runCatching { sharedMapVideoSource?.dispose() }
                runCatching { sharedVideoSource?.dispose() }
                runCatching { sharedAudioSource?.dispose() }
                runCatching { factory?.dispose() }
                runCatching { externalApm?.destroy() }
                runCatching { adm?.release() }
                runCatching { eglBase?.release() }
                sharedMapVideoSource = null
                sharedVideoSource = null
                sharedAudioSource = null
                factory = null
                externalApm = null
                adm = null
                eglBase = null
            }
            return Triple(factory, sharedAudioSource, sharedVideoSource)
        }
    }

    private fun publishVideoFrame(
        peerId: String,
        frame: VideoFrame,
        nowMs: Long,
        maxW: Int = 320,
        maxH: Int = 180,
    ) {
        val i420 = runCatching { frame.buffer.toI420() }.getOrNull() ?: return
        try {
            publishI420Snapshot(
                key = peerId,
                srcW = i420.width,
                srcH = i420.height,
                yBuf = i420.dataY,
                strideY = i420.strideY,
                uBuf = i420.dataU,
                strideU = i420.strideU,
                vBuf = i420.dataV,
                strideV = i420.strideV,
                nowMs = nowMs,
                maxW = maxW,
                maxH = maxH,
                rotationDeg = frame.rotation,
            )
        } finally {
            runCatching { i420.release() }
        }
    }

    private fun publishI420Snapshot(
        key: String,
        srcW: Int,
        srcH: Int,
        yBuf: ByteBuffer,
        strideY: Int,
        uBuf: ByteBuffer,
        strideU: Int,
        vBuf: ByteBuffer,
        strideV: Int,
        nowMs: Long,
        maxW: Int,
        maxH: Int,
        rotationDeg: Int,
    ) {
        val snap = i420ToSnapshot(
            peerId = key,
            srcWidth = srcW,
            srcHeight = srcH,
            yBuf = yBuf,
            strideY = strideY,
            uBuf = uBuf,
            strideU = strideU,
            vBuf = vBuf,
            strideV = strideV,
            timestampMs = nowMs,
            maxOutWidth = maxW,
            maxOutHeight = maxH,
            rotationDeg = rotationDeg,
        ) ?: return
        synchronized(_videoFrames) {
            val next = HashMap(_videoFrames.value)
            next[key] = snap
            _videoFrames.value = next
        }
    }

    private fun removeVideoFrame(peerId: String) {
        synchronized(_videoFrames) {
            if (_videoFrames.value.containsKey(peerId)) {
                val next = HashMap(_videoFrames.value)
                next.remove(peerId)
                _videoFrames.value = next
            }
        }
    }

    private fun ensureRxPumpStarted() {
        if (!rxPumpRunning.compareAndSet(false, true)) return
        rxPumpThread = thread(start = true, isDaemon = true, name = "TableTalk-Android-VoIP-RX") {
            val rxFloat = FloatArray(RX_CHUNK_FRAMES)
            val intervalNs = 10_000_000L
            var nextTickNs = System.nanoTime()

            while (rxPumpRunning.get()) {
                mixer.mixInto(rxFloat, RX_CHUNK_FRAMES)
                runCatching { pushFarEndRx(rxFloat, RX_CHUNK_FRAMES) }

                nextTickNs += intervalNs
                val remainingNs = nextTickNs - System.nanoTime()
                if (remainingNs > 500_000L) {
                    val ms = remainingNs / 1_000_000L
                    val ns = (remainingNs % 1_000_000L).toInt()
                    runCatching { Thread.sleep(ms, ns) }
                } else if (remainingNs < -40_000_000L) {
                    nextTickNs = System.nanoTime()
                }
            }
        }
    }

    private fun stopRxPump() {
        if (!rxPumpRunning.compareAndSet(true, false)) return
        rxPumpThread?.let { t ->
            if (t !== Thread.currentThread()) {
                runCatching { t.join(500L) }
            }
        }
        rxPumpThread = null
    }

    private fun onSessionClosed(peerId: String, session: AndroidRtcPeerSession) {
        activeSessions.remove(peerId, session)
        mixer.unregisterPeer(peerId)
        removeVideoFrame(peerId)
        if (activeSessions.isEmpty()) {
            stopRxPump()
        }
    }

    private inner class AndroidRtcPeerSession(
        private val peerId: String,
        iceServers: List<IceServerSpec>,
        private val listener: RtcPeerSessionListener,
        factory: PeerConnectionFactory,
        sharedAudioSource: AudioSource,
        sharedVideoSource: VideoSource?,
        sharedMapVideoSource: VideoSource?,
    ) : RtcPeerSession {

        private val closed = AtomicBoolean(false)
        private val initialized = AtomicBoolean(false)
        private val pendingIceRestart = AtomicBoolean(false)
        private val remoteTrackLock = Any()
        private var remoteAudioTrack: AudioTrack? = null
        private var remoteAudioSink: AudioTrackSink? = null
        private var remoteVideoTrack: VideoTrack? = null
        private var remoteVideoSink: VideoSink? = null
        private var remoteMapVideoTrack: VideoTrack? = null
        private var remoteMapVideoSink: VideoSink? = null
        private var receiveGain = 1.0f
        private var allowSendAudio = true
        private var allowReceiveAudio = true
        private var pcmScratch = ByteArray(1920)
        private val nativeLittleEndian = ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN
        private var statsFuture: ScheduledFuture<*>? = null
        private var prevPacketsLost = -1L
        private var ephemeralChannel: DataChannel? = null
        private var stateChannel: DataChannel? = null

        private val localAudioTrack: AudioTrack =
            factory.createAudioTrack("tabletalk-mic-$peerId", sharedAudioSource)
        private val localVideoTrack: VideoTrack? = sharedVideoSource?.let { src ->
            runCatching { factory.createVideoTrack("tabletalk-cam-$peerId", src) }.getOrNull()
        }
        private val localMapVideoTrack: VideoTrack? = sharedMapVideoSource?.let { src ->
            runCatching { factory.createVideoTrack("tabletalk-map-$peerId", src) }.getOrNull()
        }

        private val audioSender: RtpSender?
        private val videoSender: RtpSender?
        private val mapVideoSender: RtpSender?

        private val observer = object : PeerConnection.Observer {
            override fun onSignalingChange(newState: PeerConnection.SignalingState) {}
            override fun onIceConnectionChange(newState: PeerConnection.IceConnectionState) {}
            override fun onIceConnectionReceivingChange(receiving: Boolean) {}
            override fun onIceGatheringChange(newState: PeerConnection.IceGatheringState) {}
            override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>) {}
            override fun onAddStream(stream: MediaStream) {}
            override fun onRemoveStream(stream: MediaStream) {}
            override fun onDataChannel(dataChannel: DataChannel) {
                attachDataChannel(dataChannel)
            }

            override fun onConnectionChange(newState: PeerConnection.PeerConnectionState) {
                if (closed.get()) return
                val mapped = when (newState) {
                    PeerConnection.PeerConnectionState.NEW -> PeerConnectionState.NEW
                    PeerConnection.PeerConnectionState.CONNECTING -> PeerConnectionState.CONNECTING
                    PeerConnection.PeerConnectionState.CONNECTED -> PeerConnectionState.CONNECTED
                    PeerConnection.PeerConnectionState.DISCONNECTED -> PeerConnectionState.DISCONNECTED
                    PeerConnection.PeerConnectionState.FAILED -> PeerConnectionState.FAILED
                    PeerConnection.PeerConnectionState.CLOSED -> PeerConnectionState.CLOSED
                }
                if (mapped == PeerConnectionState.CONNECTED) {
                    startStatsSampling()
                } else if (mapped == PeerConnectionState.CLOSED || mapped == PeerConnectionState.FAILED) {
                    stopStatsSampling()
                }
                dispatchSignal { listener.onConnectionStateChanged(peerId, mapped) }
            }

            override fun onIceCandidate(candidate: IceCandidate) {
                if (closed.get()) return
                val spec = IceCandidateSpec(
                    sdpMid = candidate.sdpMid ?: "0",
                    sdpMLineIndex = candidate.sdpMLineIndex,
                    candidate = candidate.sdp,
                )
                dispatchSignal { listener.onLocalIceCandidate(peerId, spec) }
            }

            override fun onRenegotiationNeeded() {
                if (closed.get() || !initialized.get()) return
                dispatchSignal { listener.onNegotiationNeeded(peerId) }
            }

            override fun onTrack(transceiver: RtpTransceiver) {
                attachRemoteTrack(transceiver.receiver?.track(), emptyList())
            }

            override fun onAddTrack(receiver: RtpReceiver, mediaStreams: Array<out MediaStream>) {
                val streamIds = mediaStreams.mapNotNull { it.id }
                attachRemoteTrack(receiver.track(), streamIds)
            }
        }

        private val peerConnection: PeerConnection

        init {
            val rtcServers = iceServers.mapNotNull { spec ->
                if (spec.urls.isEmpty()) return@mapNotNull null
                PeerConnection.IceServer.builder(spec.urls).apply {
                    if (!spec.username.isNullOrBlank()) setUsername(spec.username)
                    if (!spec.credential.isNullOrBlank()) setPassword(spec.credential)
                }.createIceServer()
            }
            val rtcConfig = PeerConnection.RTCConfiguration(rtcServers).apply {
                sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
                continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
            }
            peerConnection = factory.createPeerConnection(rtcConfig, observer)
                ?: error("createPeerConnection returned null for peer $peerId")
            audioSender = peerConnection.addTrack(localAudioTrack, listOf("tabletalk-voip"))
            applyAudioFirstPriority()

            videoSender = localVideoTrack?.let { vt ->
                vt.setEnabled(false)
                peerConnection.addTrack(vt, listOf("tabletalk-voip"))
            }
            mapVideoSender = localMapVideoTrack?.let { mt ->
                mt.setEnabled(false)
                peerConnection.addTrack(mt, listOf("tabletalk-map"))
            }
            initDataChannels()
            initialized.set(true)
        }

        private fun initDataChannels() {
            runCatching {
                val ephInit = DataChannel.Init().apply {
                    ordered = false
                    maxRetransmits = 0
                    negotiated = true
                    id = 0
                }
                peerConnection.createDataChannel(VoipMeshCoordinator.MAP_EPHEMERAL_CHANNEL, ephInit)
                    ?.let(::attachDataChannel)

                val stateInit = DataChannel.Init().apply {
                    ordered = true
                    negotiated = true
                    id = 1
                }
                peerConnection.createDataChannel(VoipMeshCoordinator.MAP_STATE_CHANNEL, stateInit)
                    ?.let(::attachDataChannel)
            }
        }

        private fun attachDataChannel(channel: DataChannel) {
            val label = channel.label() ?: return
            if (label == VoipMeshCoordinator.MAP_EPHEMERAL_CHANNEL) {
                ephemeralChannel = channel
            } else if (label == VoipMeshCoordinator.MAP_STATE_CHANNEL) {
                stateChannel = channel
            }
            channel.registerObserver(
                object : DataChannel.Observer {
                    override fun onBufferedAmountChange(previousAmount: Long) {}
                    override fun onStateChange() {
                        if (closed.get()) return
                        if (channel.state() == DataChannel.State.OPEN) {
                            dispatchSignal { listener.onDataChannelOpen(peerId, label) }
                        }
                    }

                    override fun onMessage(buffer: DataChannel.Buffer) {
                        if (closed.get()) return
                        val bb = buffer.data
                        val bytes = ByteArray(bb.remaining())
                        bb.get(bytes)
                        val text = String(bytes, Charsets.UTF_8)
                        dispatchSignal { listener.onDataChannelMessage(peerId, label, text) }
                    }
                },
            )
            if (channel.state() == DataChannel.State.OPEN && !closed.get()) {
                dispatchSignal { listener.onDataChannelOpen(peerId, label) }
            }
        }

        override fun sendDataChannelMessage(channelLabel: String, payload: String): Boolean {
            if (closed.get()) return false
            val dc = when (channelLabel) {
                VoipMeshCoordinator.MAP_EPHEMERAL_CHANNEL -> ephemeralChannel
                VoipMeshCoordinator.MAP_STATE_CHANNEL -> stateChannel
                else -> null
            } ?: return false
            if (dc.state() != DataChannel.State.OPEN) return false
            return runCatching {
                val bytes = payload.toByteArray(Charsets.UTF_8)
                dc.send(DataChannel.Buffer(ByteBuffer.wrap(bytes), false))
            }.getOrDefault(false)
        }

        override fun isDataChannelOpen(channelLabel: String): Boolean {
            if (closed.get()) return false
            val dc = when (channelLabel) {
                VoipMeshCoordinator.MAP_EPHEMERAL_CHANNEL -> ephemeralChannel
                VoipMeshCoordinator.MAP_STATE_CHANNEL -> stateChannel
                else -> null
            } ?: return false
            return dc.state() == DataChannel.State.OPEN
        }

        private fun applyAudioFirstPriority() {
            val sender = audioSender ?: return
            runCatching {
                val params = sender.parameters
                for (enc in params.encodings) {
                    enc.bitratePriority = 4.0
                    enc.networkPriority = Priority.HIGH
                    enc.maxBitrateBps = 96_000
                }
                sender.setParameters(params)
            }
        }

        override fun configureMedia(sendAudio: Boolean, receiveAudio: Boolean, sendVideo: Boolean) {
            if (closed.get()) return
            allowSendAudio = sendAudio
            allowReceiveAudio = receiveAudio
            runCatching { localAudioTrack.setEnabled(sendAudio) }
            runCatching { localVideoTrack?.setEnabled(sendVideo) }
            synchronized(remoteTrackLock) {
                runCatching { remoteAudioTrack?.setEnabled(receiveAudio) }
            }
            mixer.setPeerGain(peerId, if (receiveAudio) receiveGain else 0f)
        }

        override fun applyVideoEncodingProfile(tier: VideoQualityTier, active: Boolean) {
            if (closed.get()) return
            val videoOn = active && tier != VideoQualityTier.PAUSED
            runCatching { localVideoTrack?.setEnabled(videoOn) }
            val sender = videoSender ?: return
            runCatching {
                val params = sender.parameters
                for (enc in params.encodings) {
                    enc.active = videoOn
                    enc.bitratePriority = 0.5
                    enc.networkPriority = Priority.LOW
                    enc.maxBitrateBps = tier.maxBitrateBps.coerceAtLeast(64_000)
                    enc.maxFramerate = tier.maxFps.coerceAtLeast(10)
                    enc.scaleResolutionDownBy = tier.scaleDownBy
                }
                sender.setParameters(params)
            }
        }

        override fun applyMapVideoProfile(active: Boolean, maxFps: Int, maxBitrateBps: Int) {
            if (closed.get()) return
            runCatching { localMapVideoTrack?.setEnabled(active) }
            val sender = mapVideoSender ?: return
            val clampedFps = maxFps.coerceIn(15, 24)
            runCatching {
                val params = sender.parameters
                for (enc in params.encodings) {
                    enc.active = active
                    enc.bitratePriority = 1.5
                    enc.networkPriority = Priority.MEDIUM
                    enc.maxBitrateBps = maxBitrateBps.coerceAtLeast(150_000)
                    enc.maxFramerate = clampedFps
                    enc.scaleResolutionDownBy = 1.0
                }
                sender.setParameters(params)
            }
        }

        override fun createOffer(): SessionDescription? {
            if (closed.get()) return null
            val constraints = MediaConstraints().apply {
                mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"))
                mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "true"))
                if (pendingIceRestart.getAndSet(false)) {
                    mandatory.add(MediaConstraints.KeyValuePair("IceRestart", "true"))
                }
            }
            return awaitCreateSdp { cb -> peerConnection.createOffer(cb, constraints) }
        }

        override fun createAnswer(): SessionDescription? {
            if (closed.get()) return null
            val constraints = MediaConstraints().apply {
                mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"))
                mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "true"))
            }
            return awaitCreateSdp { cb -> peerConnection.createAnswer(cb, constraints) }
        }

        override fun setLocalDescription(sdp: SessionDescription) {
            if (closed.get()) return
            val type = if (sdp.type == SdpType.ANSWER) WebRtcSdp.Type.ANSWER else WebRtcSdp.Type.OFFER
            val rtcSdp = WebRtcSdp(type, sdp.sdp)
            awaitSetSdp { cb -> peerConnection.setLocalDescription(cb, rtcSdp) }
        }

        override fun setRemoteDescription(sdp: SessionDescription) {
            if (closed.get()) return
            val type = if (sdp.type == SdpType.ANSWER) WebRtcSdp.Type.ANSWER else WebRtcSdp.Type.OFFER
            val rtcSdp = WebRtcSdp(type, sdp.sdp)
            awaitSetSdp { cb -> peerConnection.setRemoteDescription(cb, rtcSdp) }
        }

        override fun rollbackLocalDescription() {
            if (closed.get()) return
            val rollback = WebRtcSdp(WebRtcSdp.Type.ROLLBACK, "")
            awaitSetSdp { cb -> peerConnection.setLocalDescription(cb, rollback) }
        }

        override fun addIceCandidate(candidate: IceCandidateSpec) {
            if (closed.get()) return
            runCatching {
                peerConnection.addIceCandidate(
                    IceCandidate(candidate.sdpMid, candidate.sdpMLineIndex, candidate.candidate),
                )
            }
        }

        override fun setReceiveAudioGain(gain: Float) {
            receiveGain = gain.coerceIn(0f, 2f)
            mixer.setPeerGain(peerId, if (allowReceiveAudio) receiveGain else 0f)
        }

        override fun restartIce() {
            if (closed.get()) return
            pendingIceRestart.set(true)
            runCatching { peerConnection.restartIce() }
        }

        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            stopStatsSampling()
            synchronized(remoteTrackLock) {
                val track = remoteAudioTrack
                val sink = remoteAudioSink
                if (track != null && sink != null) {
                    runCatching { track.removeSink(sink) }
                }
                val vTrack = remoteVideoTrack
                val vSink = remoteVideoSink
                if (vTrack != null && vSink != null) {
                    runCatching { vTrack.removeSink(vSink) }
                }
                val mTrack = remoteMapVideoTrack
                val mSink = remoteMapVideoSink
                if (mTrack != null && mSink != null) {
                    runCatching { mTrack.removeSink(mSink) }
                }
                remoteAudioTrack = null
                remoteAudioSink = null
                remoteVideoTrack = null
                remoteVideoSink = null
                remoteMapVideoTrack = null
                remoteMapVideoSink = null
            }
            removeVideoFrame("map:$peerId")
            runCatching { ephemeralChannel?.unregisterObserver(); ephemeralChannel?.close(); ephemeralChannel?.dispose() }
            runCatching { stateChannel?.unregisterObserver(); stateChannel?.close(); stateChannel?.dispose() }
            ephemeralChannel = null
            stateChannel = null
            runCatching { localMapVideoTrack?.dispose() }
            runCatching { localVideoTrack?.dispose() }
            runCatching { localAudioTrack.dispose() }
            runCatching {
                peerConnection.close()
                peerConnection.dispose()
            }
            onSessionClosed(peerId, this)
        }

        private fun startStatsSampling() {
            if (statsFuture != null || statsScheduler.isShutdown) return
            statsFuture = runCatching {
                statsScheduler.scheduleAtFixedRate(
                    {
                        if (closed.get()) return@scheduleAtFixedRate
                        runCatching {
                            peerConnection.getStats { report ->
                                var outBps = 950_000
                                var rttMs = 40
                                var lossPct = 0f
                                for (stat in report.statsMap.values) {
                                    when (stat.type) {
                                        "candidate-pair" -> {
                                            val members = stat.members
                                            val stateStr = members["state"]?.toString()
                                            if (stateStr == "succeeded" || members["nominated"] == true) {
                                                (members["availableOutgoingBitrate"] as? Number)?.let {
                                                    outBps = it.toInt()
                                                }
                                                (members["currentRoundTripTime"] as? Number)?.let {
                                                    rttMs = (it.toDouble() * 1000.0).roundToInt()
                                                }
                                            }
                                        }
                                        "remote-inbound-rtp" -> {
                                            val members = stat.members
                                            val lost = (members["packetsLost"] as? Number)?.toLong() ?: -1L
                                            val recv = (members["packetsReceived"] as? Number)?.toLong() ?: 0L
                                            if (lost >= 0 && prevPacketsLost >= 0 && recv > 0) {
                                                val deltaLost = (lost - prevPacketsLost).coerceAtLeast(0L)
                                                lossPct = ((deltaLost.toFloat() / maxOf(1L, recv + deltaLost)) * 100f)
                                            }
                                            if (lost >= 0) prevPacketsLost = lost
                                            (members["roundTripTime"] as? Number)?.let {
                                                rttMs = (it.toDouble() * 1000.0).roundToInt()
                                            }
                                        }
                                    }
                                }
                                onNetworkQualitySample?.invoke(
                                    NetworkQualitySample(
                                        availableOutgoingBitrateBps = outBps,
                                        packetLossPercent = lossPct,
                                        rttMs = rttMs,
                                        timestampMs = System.currentTimeMillis(),
                                    ),
                                )
                            }
                        }
                    },
                    2000L,
                    2000L,
                    TimeUnit.MILLISECONDS,
                )
            }.getOrNull()
        }

        private fun stopStatsSampling() {
            statsFuture?.cancel(false)
            statsFuture = null
        }

        private fun attachRemoteTrack(track: Any?, streamIds: List<String> = emptyList()) {
            if (track is AudioTrack) {
                synchronized(remoteTrackLock) {
                    if (closed.get() || remoteAudioTrack === track) return
                    val prevTrack = remoteAudioTrack
                    val prevSink = remoteAudioSink
                    if (prevTrack != null && prevSink != null) {
                        runCatching { prevTrack.removeSink(prevSink) }
                    }
                    val sink = AudioTrackSink { audioData, bitsPerSample, sampleRate, numberOfChannels, numberOfFrames, _ ->
                        if (closed.get() || bitsPerSample != 16 || numberOfFrames <= 0) return@AudioTrackSink
                        val byteLen = numberOfFrames * numberOfChannels.coerceAtLeast(1) * 2
                        val dup = audioData.duplicate().order(ByteOrder.nativeOrder())
                        val available = min(byteLen, dup.remaining())
                        if (available <= 0) return@AudioTrackSink
                        if (pcmScratch.size < available) {
                            pcmScratch = ByteArray(available)
                        }
                        dup.get(pcmScratch, 0, available)
                        mixer.pushPeerPcm16(
                            peerId = peerId,
                            data = pcmScratch,
                            byteOffset = 0,
                            byteLength = available,
                            sampleRate = sampleRate,
                            channels = numberOfChannels,
                            littleEndian = nativeLittleEndian,
                        )
                    }
                    remoteAudioTrack = track
                    remoteAudioSink = sink
                    runCatching {
                        track.setEnabled(allowReceiveAudio)
                        track.setVolume(0.0)
                        track.addSink(sink)
                    }
                }
            } else if (track is VideoTrack) {
                synchronized(remoteTrackLock) {
                    if (closed.get()) return
                    val trackId = track.id().orEmpty()
                    val isMapTrack = streamIds.contains("tabletalk-map") ||
                        trackId.startsWith("tabletalk-map-") ||
                        (remoteVideoTrack != null && remoteVideoTrack !== track && !streamIds.contains("tabletalk-voip"))
                    if (isMapTrack) {
                        if (remoteMapVideoTrack === track) return
                        if (remoteVideoTrack === track) {
                            remoteVideoSink?.let { prevSink -> runCatching { track.removeSink(prevSink) } }
                            remoteVideoTrack = null
                            remoteVideoSink = null
                            removeVideoFrame(peerId)
                        }
                        val prevTrack = remoteMapVideoTrack
                        val prevSink = remoteMapVideoSink
                        if (prevTrack != null && prevSink != null) {
                            runCatching { prevTrack.removeSink(prevSink) }
                        }
                        var lastFrameMs = 0L
                        val sink = VideoSink { frame ->
                            if (closed.get()) return@VideoSink
                            val now = System.currentTimeMillis()
                            if (now - lastFrameMs < 42L) return@VideoSink
                            lastFrameMs = now
                            publishVideoFrame("map:$peerId", frame, now, maxW = 960, maxH = 540)
                        }
                        remoteMapVideoTrack = track
                        remoteMapVideoSink = sink
                        runCatching {
                            track.setEnabled(true)
                            track.addSink(sink)
                        }
                    } else {
                        if (remoteVideoTrack === track || remoteMapVideoTrack === track) return
                        val prevTrack = remoteVideoTrack
                        val prevSink = remoteVideoSink
                        if (prevTrack != null && prevSink != null) {
                            runCatching { prevTrack.removeSink(prevSink) }
                        }
                        var lastFrameMs = 0L
                        val sink = VideoSink { frame ->
                            if (closed.get()) return@VideoSink
                            val now = System.currentTimeMillis()
                            if (now - lastFrameMs < LOCAL_PREVIEW_INTERVAL_MS) return@VideoSink
                            lastFrameMs = now
                            publishVideoFrame(peerId, frame, now)
                        }
                        remoteVideoTrack = track
                        remoteVideoSink = sink
                        runCatching {
                            track.setEnabled(true)
                            track.addSink(sink)
                        }
                    }
                }
            }
        }

        private fun dispatchSignal(block: () -> Unit) {
            if (!signalExecutor.isShutdown) {
                runCatching { signalExecutor.execute(block) }
            }
        }

        private fun awaitCreateSdp(call: (SdpObserver) -> Unit): SessionDescription? {
            val latch = CountDownLatch(1)
            val resultRef = AtomicReference<SessionDescription?>(null)
            runCatching {
                call(
                    object : SdpObserver {
                        override fun onCreateSuccess(sdp: WebRtcSdp) {
                            val type = if (sdp.type == WebRtcSdp.Type.ANSWER) {
                                SdpType.ANSWER
                            } else {
                                SdpType.OFFER
                            }
                            resultRef.set(SessionDescription(type = type, sdp = sdp.description))
                            latch.countDown()
                        }

                        override fun onSetSuccess() {}
                        override fun onCreateFailure(error: String) {
                            latch.countDown()
                        }

                        override fun onSetFailure(error: String) {}
                    },
                )
            }.onFailure { latch.countDown() }
            runCatching { latch.await(SDP_TIMEOUT_MS, TimeUnit.MILLISECONDS) }
            return resultRef.get()
        }

        private fun awaitSetSdp(call: (SdpObserver) -> Unit) {
            val latch = CountDownLatch(1)
            runCatching {
                call(
                    object : SdpObserver {
                        override fun onCreateSuccess(sdp: WebRtcSdp) {}
                        override fun onSetSuccess() {
                            latch.countDown()
                        }

                        override fun onCreateFailure(error: String) {}
                        override fun onSetFailure(error: String) {
                            latch.countDown()
                        }
                    },
                )
            }.onFailure { latch.countDown() }
            runCatching { latch.await(SDP_TIMEOUT_MS, TimeUnit.MILLISECONDS) }
        }
    }

    private class NoOpPeerSession(
        private val peerId: String,
        private val mixer: VoipPeerAudioMixer,
    ) : RtcPeerSession {
        override fun configureMedia(sendAudio: Boolean, receiveAudio: Boolean, sendVideo: Boolean) {}
        override fun createOffer(): SessionDescription? = null
        override fun createAnswer(): SessionDescription? = null
        override fun setLocalDescription(sdp: SessionDescription) {}
        override fun setRemoteDescription(sdp: SessionDescription) {}
        override fun rollbackLocalDescription() {}
        override fun addIceCandidate(candidate: IceCandidateSpec) {}
        override fun setReceiveAudioGain(gain: Float) {
            mixer.setPeerGain(peerId, gain)
        }
        override fun restartIce() {}
        override fun close() {
            mixer.unregisterPeer(peerId)
        }
    }
}
