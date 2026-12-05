package com.tabletalk.desktop.network

import com.tabletalk.app.audio.VoipPeerAudioMixer
import com.tabletalk.app.model.IceCandidateSpec
import com.tabletalk.app.model.IceServerSpec
import com.tabletalk.app.model.PeerConnectionState
import com.tabletalk.app.model.SdpType
import com.tabletalk.app.model.SessionDescription
import com.tabletalk.app.network.NetworkQualitySample
import com.tabletalk.app.network.RtcPeerEngineFactory
import com.tabletalk.app.network.RtcPeerSession
import com.tabletalk.app.network.RtcPeerSessionListener
import com.tabletalk.app.network.VideoFrameSnapshot
import com.tabletalk.app.network.VideoQualityTier
import com.tabletalk.app.network.i420ToSnapshot
import dev.onvoid.webrtc.CreateSessionDescriptionObserver
import dev.onvoid.webrtc.PeerConnectionFactory
import dev.onvoid.webrtc.PeerConnectionObserver
import dev.onvoid.webrtc.RTCAnswerOptions
import dev.onvoid.webrtc.RTCConfiguration
import dev.onvoid.webrtc.RTCIceCandidate
import dev.onvoid.webrtc.RTCIceServer
import dev.onvoid.webrtc.RTCOfferOptions
import dev.onvoid.webrtc.RTCPeerConnection
import dev.onvoid.webrtc.RTCPeerConnectionState
import dev.onvoid.webrtc.RTCPriorityType
import dev.onvoid.webrtc.RTCRtpReceiver
import dev.onvoid.webrtc.RTCRtpSender
import dev.onvoid.webrtc.RTCRtpTransceiver
import dev.onvoid.webrtc.RTCSdpType
import dev.onvoid.webrtc.RTCSessionDescription
import dev.onvoid.webrtc.RTCStatsType
import dev.onvoid.webrtc.SetSessionDescriptionObserver
import dev.onvoid.webrtc.media.MediaDevices
import dev.onvoid.webrtc.media.MediaStream
import dev.onvoid.webrtc.media.MediaStreamTrack
import dev.onvoid.webrtc.media.audio.AudioTrack
import dev.onvoid.webrtc.media.audio.AudioTrackSink
import dev.onvoid.webrtc.media.audio.CustomAudioSource
import dev.onvoid.webrtc.media.audio.HeadlessAudioDeviceModule
import dev.onvoid.webrtc.media.video.VideoDeviceSource
import dev.onvoid.webrtc.media.video.VideoFrame
import dev.onvoid.webrtc.media.video.VideoTrack
import dev.onvoid.webrtc.media.video.VideoTrackSink
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
import kotlin.math.roundToInt

/**
 * Full-duplex desktop WebRTC Opus + adaptive face-cam video engine backed by `webrtc-java`.
 *
 * - Audio hardware remains exclusively owned by TableTalk's native WASAPI/ASIO/PipeWire/ALSA/JVM
 *   engine via [popNearEndTx] and [pushFarEndRx].
 * - Opus VoIP audio senders receive `HIGH` network priority and `4.0x` bitrate weight while webcam
 *   video tracks run on lower priority and dynamically scale `720p -> 360p -> 180p -> PAUSED`.
 */
class DesktopWebRtcEngine(
    private val popNearEndTx: (FloatArray, Int) -> Int,
    private val pushFarEndRx: (FloatArray, Int) -> Unit,
) : RtcPeerEngineFactory {

    companion object {
        private const val SAMPLE_RATE = 48000
        private const val CHANNELS = 1
        private const val CHUNK_FRAMES = 480
        private const val SDP_TIMEOUT_MS = 3000L
        private const val LOCAL_PREVIEW_INTERVAL_MS = 66L
    }

    @Volatile
    var onPeerAudioLevel: ((peerId: String, rmsDb: Float) -> Unit)? = null

    @Volatile
    var onNetworkQualitySample: ((NetworkQualitySample) -> Unit)? = null

    private val _videoFrames = MutableStateFlow<Map<String, VideoFrameSnapshot>>(emptyMap())
    val videoFrames: StateFlow<Map<String, VideoFrameSnapshot>> = _videoFrames.asStateFlow()

    private val mixer = VoipPeerAudioMixer(outputSampleRate = SAMPLE_RATE) { peerId, rmsDb ->
        onPeerAudioLevel?.invoke(peerId, rmsDb)
    }

    private val signalExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "TableTalk-Desktop-VoIP-Signal").apply { isDaemon = true }
    }
    private val statsScheduler = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "TableTalk-Desktop-VoIP-Stats").apply { isDaemon = true }
    }

    private val initLock = Any()
    private var adm: HeadlessAudioDeviceModule? = null
    private var factory: PeerConnectionFactory? = null
    private var customAudioSource: CustomAudioSource? = null
    private var videoSource: VideoDeviceSource? = null
    private var localPreviewTrack: VideoTrack? = null
    private var localPreviewSink: VideoTrackSink? = null
    private var cameraRunning = false
    private var initAttempted = false

    private val activeSessions = ConcurrentHashMap<String, DesktopRtcPeerSession>()
    private val pumpRunning = AtomicBoolean(false)
    private var pumpThread: Thread? = null

    override fun createSession(
        peerId: String,
        iceServers: List<IceServerSpec>,
        listener: RtcPeerSessionListener,
    ): RtcPeerSession {
        val (pcFactory, source, camSource) = ensureFactoryInitialized()
        if (pcFactory == null || source == null) {
            return NoOpPeerSession(peerId, mixer)
        }
        return runCatching {
            val session = DesktopRtcPeerSession(
                peerId = peerId,
                iceServers = iceServers,
                listener = listener,
                factory = pcFactory,
                sharedAudioSource = source,
                sharedVideoSource = camSource,
            )
            activeSessions[peerId] = session
            mixer.registerPeer(peerId)
            ensurePumpStarted()
            session
        }.getOrElse {
            NoOpPeerSession(peerId, mixer)
        }
    }

    fun setLocalCameraRunning(enabled: Boolean) {
        synchronized(initLock) {
            if (enabled) {
                ensureFactoryInitialized()
                val cam = videoSource ?: return
                if (!cameraRunning) {
                    val started = runCatching {
                        cam.start()
                        true
                    }.getOrDefault(false)
                    cameraRunning = started
                    if (started) {
                        localPreviewTrack?.let { tr -> runCatching { tr.setEnabled(true) } }
                    }
                }
            } else {
                if (cameraRunning) {
                    runCatching { videoSource?.stop() }
                    cameraRunning = false
                }
                localPreviewTrack?.let { tr -> runCatching { tr.setEnabled(false) } }
                removeVideoFrame("local")
            }
        }
    }

    fun release() {
        setLocalCameraRunning(false)
        val snapshot = activeSessions.values.toList()
        for (session in snapshot) {
            runCatching { session.close() }
        }
        activeSessions.clear()
        stopPump()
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
            runCatching { videoSource?.dispose() }
            videoSource = null
            runCatching { customAudioSource?.dispose() }
            customAudioSource = null
            runCatching { factory?.dispose() }
            factory = null
            runCatching {
                adm?.stopPlayout()
                adm?.dispose()
            }
            adm = null
            initAttempted = false
        }
        runCatching { statsScheduler.shutdownNow() }
        runCatching { signalExecutor.shutdownNow() }
    }

    private fun ensureFactoryInitialized(): Triple<PeerConnectionFactory?, CustomAudioSource?, VideoDeviceSource?> {
        synchronized(initLock) {
            if (initAttempted) {
                return Triple(factory, customAudioSource, videoSource)
            }
            initAttempted = true
            runCatching {
                val headlessAdm = HeadlessAudioDeviceModule().apply {
                    initPlayout()
                    startPlayout()
                }
                val pcFactory = PeerConnectionFactory.builder()
                    .setAudioDeviceModule(headlessAdm)
                    .build()
                val audioSrc = CustomAudioSource()
                var camSrc: VideoDeviceSource? = null
                runCatching {
                    val devices = MediaDevices.getVideoCaptureDevices()
                    val selected = devices.firstOrNull()
                    if (selected != null) {
                        val caps = MediaDevices.getVideoCaptureCapabilities(selected)
                        val bestCap = caps
                            .filter { it.width <= 1280 && it.height <= 720 && it.frameRate in 10..30 }
                            .maxByOrNull { it.width * it.height * 100 + it.frameRate }
                            ?: caps.firstOrNull()
                        val src = VideoDeviceSource().apply {
                            setVideoCaptureDevice(selected)
                            if (bestCap != null) {
                                setVideoCaptureCapability(bestCap)
                            }
                        }
                        val previewTrack = pcFactory.createVideoTrack("tabletalk-local-preview", src)
                        previewTrack.setEnabled(false)
                        var lastCaptureMs = 0L
                        val previewSink = VideoTrackSink { frame ->
                            val now = System.currentTimeMillis()
                            if (now - lastCaptureMs < LOCAL_PREVIEW_INTERVAL_MS) return@VideoTrackSink
                            lastCaptureMs = now
                            publishVideoFrame("local", frame, now)
                        }
                        previewTrack.addSink(previewSink)
                        camSrc = src
                        localPreviewTrack = previewTrack
                        localPreviewSink = previewSink
                    }
                }
                adm = headlessAdm
                factory = pcFactory
                customAudioSource = audioSrc
                videoSource = camSrc
            }.onFailure {
                runCatching { localPreviewTrack?.dispose() }
                runCatching { videoSource?.dispose() }
                runCatching { customAudioSource?.dispose() }
                runCatching { factory?.dispose() }
                runCatching { adm?.dispose() }
                localPreviewTrack = null
                localPreviewSink = null
                videoSource = null
                customAudioSource = null
                factory = null
                adm = null
            }
            return Triple(factory, customAudioSource, videoSource)
        }
    }

    private fun publishVideoFrame(peerId: String, frame: VideoFrame, nowMs: Long) {
        val i420 = runCatching { frame.buffer.toI420() }.getOrNull() ?: return
        try {
            val snap = i420ToSnapshot(
                peerId = peerId,
                srcWidth = i420.width,
                srcHeight = i420.height,
                yBuf = i420.dataY,
                strideY = i420.strideY,
                uBuf = i420.dataU,
                strideU = i420.strideU,
                vBuf = i420.dataV,
                strideV = i420.strideV,
                timestampMs = nowMs,
            ) ?: return
            synchronized(_videoFrames) {
                val next = HashMap(_videoFrames.value)
                next[peerId] = snap
                _videoFrames.value = next
            }
        } finally {
            runCatching { i420.release() }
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

    private fun ensurePumpStarted() {
        if (!pumpRunning.compareAndSet(false, true)) return
        pumpThread = thread(start = true, isDaemon = true, name = "TableTalk-Desktop-VoIP-AudioPump") {
            val txFloat = FloatArray(CHUNK_FRAMES)
            val txBytes = ByteArray(CHUNK_FRAMES * CHANNELS * 2)
            val txBb = ByteBuffer.wrap(txBytes).order(ByteOrder.nativeOrder())
            val rxFloat = FloatArray(CHUNK_FRAMES)
            val intervalNs = 10_000_000L
            var nextTickNs = System.nanoTime()

            while (pumpRunning.get()) {
                val popped = runCatching { popNearEndTx(txFloat, CHUNK_FRAMES) }.getOrDefault(0)
                txBb.clear()
                for (i in 0 until CHUNK_FRAMES) {
                    val sample = if (i < popped && txFloat[i].isFinite()) txFloat[i] else 0f
                    val pcm = (sample.coerceIn(-1f, 1f) * 32767f).roundToInt().toShort()
                    txBb.putShort(pcm)
                }

                val src = synchronized(initLock) { customAudioSource }
                if (src != null) {
                    runCatching {
                        src.pushAudio(txBytes, 16, SAMPLE_RATE, CHANNELS, CHUNK_FRAMES)
                    }
                }

                mixer.mixInto(rxFloat, CHUNK_FRAMES)
                runCatching { pushFarEndRx(rxFloat, CHUNK_FRAMES) }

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

    private fun stopPump() {
        if (!pumpRunning.compareAndSet(true, false)) return
        pumpThread?.let { t ->
            if (t !== Thread.currentThread()) {
                runCatching { t.join(500L) }
            }
        }
        pumpThread = null
    }

    private fun onSessionClosed(peerId: String, session: DesktopRtcPeerSession) {
        activeSessions.remove(peerId, session)
        mixer.unregisterPeer(peerId)
        removeVideoFrame(peerId)
        if (activeSessions.isEmpty()) {
            stopPump()
        }
    }

    private inner class DesktopRtcPeerSession(
        private val peerId: String,
        iceServers: List<IceServerSpec>,
        private val listener: RtcPeerSessionListener,
        factory: PeerConnectionFactory,
        sharedAudioSource: CustomAudioSource,
        sharedVideoSource: VideoDeviceSource?,
    ) : RtcPeerSession {

        private val closed = AtomicBoolean(false)
        private val initialized = AtomicBoolean(false)
        private val pendingIceRestart = AtomicBoolean(false)
        private val remoteTrackLock = Any()
        private var remoteAudioTrack: AudioTrack? = null
        private var remoteAudioSink: AudioTrackSink? = null
        private var remoteVideoTrack: VideoTrack? = null
        private var remoteVideoSink: VideoTrackSink? = null
        private var receiveGain = 1.0f
        private var allowSendAudio = true
        private var allowReceiveAudio = true
        private var statsFuture: ScheduledFuture<*>? = null
        private var prevPacketsLost = -1L

        private val nativeLittleEndian = ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN

        private val localAudioTrack: AudioTrack =
            factory.createAudioTrack("tabletalk-mic-$peerId", sharedAudioSource)
        private val localVideoTrack: VideoTrack? = sharedVideoSource?.let { src ->
            runCatching { factory.createVideoTrack("tabletalk-cam-$peerId", src) }.getOrNull()
        }

        private val audioSender: RTCRtpSender?
        private val videoSender: RTCRtpSender?

        private val observer = object : PeerConnectionObserver {
            override fun onIceCandidate(candidate: RTCIceCandidate) {
                if (closed.get()) return
                val spec = IceCandidateSpec(
                    sdpMid = candidate.sdpMid ?: "0",
                    sdpMLineIndex = candidate.sdpMLineIndex,
                    candidate = candidate.sdp,
                )
                dispatchSignal { listener.onLocalIceCandidate(peerId, spec) }
            }

            override fun onConnectionChange(state: RTCPeerConnectionState) {
                if (closed.get()) return
                val mapped = when (state) {
                    RTCPeerConnectionState.NEW -> PeerConnectionState.NEW
                    RTCPeerConnectionState.CONNECTING -> PeerConnectionState.CONNECTING
                    RTCPeerConnectionState.CONNECTED -> PeerConnectionState.CONNECTED
                    RTCPeerConnectionState.DISCONNECTED -> PeerConnectionState.DISCONNECTED
                    RTCPeerConnectionState.FAILED -> PeerConnectionState.FAILED
                    RTCPeerConnectionState.CLOSED -> PeerConnectionState.CLOSED
                }
                if (mapped == PeerConnectionState.CONNECTED) {
                    startStatsSampling()
                } else if (mapped == PeerConnectionState.CLOSED || mapped == PeerConnectionState.FAILED) {
                    stopStatsSampling()
                }
                dispatchSignal { listener.onConnectionStateChanged(peerId, mapped) }
            }

            override fun onRenegotiationNeeded() {
                if (closed.get() || !initialized.get()) return
                dispatchSignal { listener.onNegotiationNeeded(peerId) }
            }

            override fun onTrack(transceiver: RTCRtpTransceiver) {
                attachRemoteTrack(transceiver.receiver?.track)
            }

            override fun onAddTrack(receiver: RTCRtpReceiver, mediaStreams: Array<out MediaStream>?) {
                attachRemoteTrack(receiver.track)
            }
        }

        private val peerConnection: RTCPeerConnection

        init {
            val rtcConfig = RTCConfiguration().apply {
                this.iceServers = iceServers.map { spec ->
                    RTCIceServer().apply {
                        urls = spec.urls
                        username = spec.username
                        password = spec.credential
                    }
                }
            }
            peerConnection = factory.createPeerConnection(rtcConfig, observer)
                ?: error("createPeerConnection returned null for peer $peerId")
            audioSender = peerConnection.addTrack(localAudioTrack, listOf("tabletalk-voip"))
            applyAudioFirstPriority()

            videoSender = localVideoTrack?.let { vt ->
                vt.setEnabled(false)
                peerConnection.addTrack(vt, listOf("tabletalk-voip"))
            }
            initialized.set(true)
        }

        private fun applyAudioFirstPriority() {
            val sender = audioSender ?: return
            runCatching {
                val params = sender.parameters
                for (enc in params.encodings) {
                    enc.bitratePriority = 4.0
                    enc.networkPriority = RTCPriorityType.HIGH
                    enc.maxBitrate = 96_000
                }
                sender.parameters = params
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
                    enc.networkPriority = RTCPriorityType.LOW
                    enc.maxBitrate = if (videoOn) tier.maxBitrateBps else 0
                    enc.maxFramerate = if (videoOn) tier.maxFps.toDouble() else 0.0
                    enc.scaleResolutionDownBy = tier.scaleDownBy
                }
                sender.parameters = params
            }
        }

        override fun createOffer(): SessionDescription? {
            if (closed.get()) return null
            val options = RTCOfferOptions().apply {
                iceRestart = pendingIceRestart.getAndSet(false)
            }
            return awaitSdp { cb -> peerConnection.createOffer(options, cb) }
        }

        override fun createAnswer(): SessionDescription? {
            if (closed.get()) return null
            val options = RTCAnswerOptions()
            return awaitSdp { cb -> peerConnection.createAnswer(options, cb) }
        }

        override fun setLocalDescription(sdp: SessionDescription) {
            if (closed.get()) return
            val rtcType = if (sdp.type == SdpType.ANSWER) RTCSdpType.ANSWER else RTCSdpType.OFFER
            val rtcSdp = RTCSessionDescription(rtcType, sdp.sdp)
            awaitSetSdp { cb -> peerConnection.setLocalDescription(rtcSdp, cb) }
        }

        override fun setRemoteDescription(sdp: SessionDescription) {
            if (closed.get()) return
            val rtcType = if (sdp.type == SdpType.ANSWER) RTCSdpType.ANSWER else RTCSdpType.OFFER
            val rtcSdp = RTCSessionDescription(rtcType, sdp.sdp)
            awaitSetSdp { cb -> peerConnection.setRemoteDescription(rtcSdp, cb) }
        }

        override fun rollbackLocalDescription() {
            if (closed.get()) return
            val rollback = RTCSessionDescription(RTCSdpType.ROLLBACK, "")
            awaitSetSdp { cb -> peerConnection.setLocalDescription(rollback, cb) }
        }

        override fun addIceCandidate(candidate: IceCandidateSpec) {
            if (closed.get()) return
            runCatching {
                peerConnection.addIceCandidate(
                    RTCIceCandidate(candidate.sdpMid, candidate.sdpMLineIndex, candidate.candidate),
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
                val aTrack = remoteAudioTrack
                val aSink = remoteAudioSink
                if (aTrack != null && aSink != null) {
                    runCatching { aTrack.removeSink(aSink) }
                }
                val vTrack = remoteVideoTrack
                val vSink = remoteVideoSink
                if (vTrack != null && vSink != null) {
                    runCatching { vTrack.removeSink(vSink) }
                }
                remoteAudioTrack = null
                remoteAudioSink = null
                remoteVideoTrack = null
                remoteVideoSink = null
            }
            runCatching { localVideoTrack?.dispose() }
            runCatching { localAudioTrack.dispose() }
            runCatching { peerConnection.close() }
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
                                for (stat in report.stats.values) {
                                    when (stat.type) {
                                        RTCStatsType.CANDIDATE_PAIR -> {
                                            val attrs = stat.attributes
                                            val stateStr = attrs["state"]?.toString()
                                            if (stateStr == "succeeded" || attrs["nominated"] == true) {
                                                (attrs["availableOutgoingBitrate"] as? Number)?.let {
                                                    outBps = it.toInt()
                                                }
                                                (attrs["currentRoundTripTime"] as? Number)?.let {
                                                    rttMs = (it.toDouble() * 1000.0).roundToInt()
                                                }
                                            }
                                        }
                                        RTCStatsType.REMOTE_INBOUND_RTP -> {
                                            val attrs = stat.attributes
                                            val lost = (attrs["packetsLost"] as? Number)?.toLong() ?: -1L
                                            val recv = (attrs["packetsReceived"] as? Number)?.toLong() ?: 0L
                                            if (lost >= 0 && prevPacketsLost >= 0 && recv > 0) {
                                                val deltaLost = (lost - prevPacketsLost).coerceAtLeast(0L)
                                                lossPct = ((deltaLost.toFloat() / maxOf(1L, recv + deltaLost)) * 100f)
                                            }
                                            if (lost >= 0) prevPacketsLost = lost
                                            (attrs["roundTripTime"] as? Number)?.let {
                                                rttMs = (it.toDouble() * 1000.0).roundToInt()
                                            }
                                        }
                                        else -> {}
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

        private fun attachRemoteTrack(track: MediaStreamTrack?) {
            if (track is AudioTrack) {
                synchronized(remoteTrackLock) {
                    if (closed.get() || remoteAudioTrack === track) return
                    val prevTrack = remoteAudioTrack
                    val prevSink = remoteAudioSink
                    if (prevTrack != null && prevSink != null) {
                        runCatching { prevTrack.removeSink(prevSink) }
                    }
                    val sink = AudioTrackSink { data, bitsPerSample, sampleRate, channels, frames ->
                        if (closed.get() || bitsPerSample != 16 || data == null || frames <= 0) return@AudioTrackSink
                        val byteLen = frames * channels.coerceAtLeast(1) * 2
                        if (byteLen <= data.size) {
                            mixer.pushPeerPcm16(
                                peerId = peerId,
                                data = data,
                                byteOffset = 0,
                                byteLength = byteLen,
                                sampleRate = sampleRate,
                                channels = channels,
                                littleEndian = nativeLittleEndian,
                            )
                        }
                    }
                    remoteAudioTrack = track
                    remoteAudioSink = sink
                    runCatching {
                        track.setEnabled(allowReceiveAudio)
                        track.addSink(sink)
                    }
                }
            } else if (track is VideoTrack) {
                synchronized(remoteTrackLock) {
                    if (closed.get() || remoteVideoTrack === track) return
                    val prevTrack = remoteVideoTrack
                    val prevSink = remoteVideoSink
                    if (prevTrack != null && prevSink != null) {
                        runCatching { prevTrack.removeSink(prevSink) }
                    }
                    var lastFrameMs = 0L
                    val sink = VideoTrackSink { frame ->
                        if (closed.get()) return@VideoTrackSink
                        val now = System.currentTimeMillis()
                        if (now - lastFrameMs < LOCAL_PREVIEW_INTERVAL_MS) return@VideoTrackSink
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

        private fun dispatchSignal(block: () -> Unit) {
            if (!signalExecutor.isShutdown) {
                runCatching { signalExecutor.execute(block) }
            }
        }

        private fun awaitSdp(call: (CreateSessionDescriptionObserver) -> Unit): SessionDescription? {
            val latch = CountDownLatch(1)
            val resultRef = AtomicReference<SessionDescription?>(null)
            runCatching {
                call(
                    object : CreateSessionDescriptionObserver {
                        override fun onSuccess(description: RTCSessionDescription) {
                            val type = if (description.sdpType == RTCSdpType.ANSWER) {
                                SdpType.ANSWER
                            } else {
                                SdpType.OFFER
                            }
                            resultRef.set(SessionDescription(type = type, sdp = description.sdp))
                            latch.countDown()
                        }

                        override fun onFailure(error: String) {
                            latch.countDown()
                        }
                    },
                )
            }.onFailure { latch.countDown() }
            runCatching { latch.await(SDP_TIMEOUT_MS, TimeUnit.MILLISECONDS) }
            return resultRef.get()
        }

        private fun awaitSetSdp(call: (SetSessionDescriptionObserver) -> Unit) {
            val latch = CountDownLatch(1)
            runCatching {
                call(
                    object : SetSessionDescriptionObserver {
                        override fun onSuccess() {
                            latch.countDown()
                        }

                        override fun onFailure(error: String) {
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
