package com.tabletalk.app.network

import android.content.Context
import android.media.MediaRecorder
import com.tabletalk.app.audio.VoipPeerAudioMixer
import com.tabletalk.app.model.IceCandidateSpec
import com.tabletalk.app.model.IceServerSpec
import com.tabletalk.app.model.PeerConnectionState
import com.tabletalk.app.model.SdpType
import com.tabletalk.app.model.SessionDescription
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.AudioTrackSink
import org.webrtc.DataChannel
import org.webrtc.ExternalAudioProcessingFactory
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription as WebRtcSdp
import org.webrtc.audio.JavaAudioDeviceModule
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Full-duplex Android WebRTC Opus engine backed by `stream-webrtc-android`.
 *
 * `OboeAudioEngine` retains hardware capture & playout ownership:
 * - WebRTC's `JavaAudioDeviceModule` is muted on both speaker & mic (`setSpeakerMute(true)` /
 *   `setMicrophoneMute(true)`) so it provides the 10 ms native clock without double-capturing
 *   the mic or competing with Oboe output.
 * - `ExternalAudioProcessingFactory.setCapturePostProcessing` injects `popNearEndTx` (post-AEC,
 *   post-TableTalkDsp) directly into the 10 ms encoder frame.
 * - Remote `AudioTrackSink` instances feed [VoipPeerAudioMixer], whose 48 kHz mono output is
 *   pushed into `OboeAudioEngine.pushVoipFarEndBlock` via a dedicated 10 ms RX thread.
 */
class AndroidWebRtcEngine(
    private val context: Context,
    private val popNearEndTx: (FloatArray, Int) -> Int,
    private val pushFarEndRx: (FloatArray, Int) -> Unit,
) : RtcPeerEngineFactory {

    companion object {
        private const val SAMPLE_RATE = 48000
        private const val RX_CHUNK_FRAMES = 480 // 10 ms @ 48 kHz
        private const val SDP_TIMEOUT_MS = 3000L
    }

    @Volatile
    var onPeerAudioLevel: ((peerId: String, rmsDb: Float) -> Unit)? = null

    private val mixer = VoipPeerAudioMixer(outputSampleRate = SAMPLE_RATE) { peerId, rmsDb ->
        onPeerAudioLevel?.invoke(peerId, rmsDb)
    }

    private val signalExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "TableTalk-Android-VoIP-Signal").apply { isDaemon = true }
    }

    private val initLock = Any()
    private var adm: JavaAudioDeviceModule? = null
    private var externalApm: ExternalAudioProcessingFactory? = null
    private var factory: PeerConnectionFactory? = null
    private var sharedAudioSource: AudioSource? = null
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
        val (pcFactory, audioSource) = ensureFactoryInitialized()
        if (pcFactory == null || audioSource == null) {
            return NoOpPeerSession(peerId, mixer)
        }
        return runCatching {
            val session = AndroidRtcPeerSession(
                peerId = peerId,
                iceServers = iceServers,
                listener = listener,
                factory = pcFactory,
                sharedSource = audioSource,
            )
            activeSessions[peerId] = session
            mixer.registerPeer(peerId)
            ensureRxPumpStarted()
            session
        }.getOrElse {
            NoOpPeerSession(peerId, mixer)
        }
    }

    fun release() {
        val snapshot = activeSessions.values.toList()
        for (session in snapshot) {
            runCatching { session.close() }
        }
        activeSessions.clear()
        stopRxPump()
        mixer.clear()
        synchronized(initLock) {
            runCatching { sharedAudioSource?.dispose() }
            sharedAudioSource = null
            runCatching { factory?.dispose() }
            factory = null
            runCatching { externalApm?.destroy() }
            externalApm = null
            runCatching { adm?.release() }
            adm = null
            initAttempted = false
        }
        runCatching { signalExecutor.shutdownNow() }
    }

    private fun ensureFactoryInitialized(): Pair<PeerConnectionFactory?, AudioSource?> {
        synchronized(initLock) {
            if (initAttempted) {
                return factory to sharedAudioSource
            }
            initAttempted = true
            runCatching {
                PeerConnectionFactory.initialize(
                    PeerConnectionFactory.InitializationOptions.builder(context.applicationContext)
                        .createInitializationOptions(),
                )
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
                    .createPeerConnectionFactory()

                val audioConstraints = MediaConstraints().apply {
                    mandatory.add(MediaConstraints.KeyValuePair("googEchoCancellation", "false"))
                    mandatory.add(MediaConstraints.KeyValuePair("googAutoGainControl", "false"))
                    mandatory.add(MediaConstraints.KeyValuePair("googNoiseSuppression", "false"))
                    mandatory.add(MediaConstraints.KeyValuePair("googHighpassFilter", "false"))
                    mandatory.add(MediaConstraints.KeyValuePair("googTypingNoiseDetection", "false"))
                    mandatory.add(MediaConstraints.KeyValuePair("googAudioMirroring", "false"))
                }
                val source = pcFactory.createAudioSource(audioConstraints)
                adm = audioModule
                externalApm = apm
                factory = pcFactory
                sharedAudioSource = source
            }.onFailure {
                runCatching { sharedAudioSource?.dispose() }
                runCatching { factory?.dispose() }
                runCatching { externalApm?.destroy() }
                runCatching { adm?.release() }
                sharedAudioSource = null
                factory = null
                externalApm = null
                adm = null
            }
            return factory to sharedAudioSource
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
        if (activeSessions.isEmpty()) {
            stopRxPump()
        }
    }

    private inner class AndroidRtcPeerSession(
        private val peerId: String,
        iceServers: List<IceServerSpec>,
        private val listener: RtcPeerSessionListener,
        factory: PeerConnectionFactory,
        sharedSource: AudioSource,
    ) : RtcPeerSession {

        private val closed = AtomicBoolean(false)
        private val initialized = AtomicBoolean(false)
        private val pendingIceRestart = AtomicBoolean(false)
        private val remoteTrackLock = Any()
        private var remoteAudioTrack: AudioTrack? = null
        private var remoteSink: AudioTrackSink? = null
        private var receiveGain = 1.0f
        private var allowSendAudio = true
        private var allowReceiveAudio = true
        private var pcmScratch = ByteArray(1920)
        private val nativeLittleEndian = ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN

        private val localAudioTrack: AudioTrack =
            factory.createAudioTrack("tabletalk-mic-$peerId", sharedSource)

        private val observer = object : PeerConnection.Observer {
            override fun onSignalingChange(newState: PeerConnection.SignalingState) {}
            override fun onIceConnectionChange(newState: PeerConnection.IceConnectionState) {}
            override fun onIceConnectionReceivingChange(receiving: Boolean) {}
            override fun onIceGatheringChange(newState: PeerConnection.IceGatheringState) {}
            override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>) {}
            override fun onAddStream(stream: MediaStream) {}
            override fun onRemoveStream(stream: MediaStream) {}
            override fun onDataChannel(dataChannel: DataChannel) {}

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
                attachRemoteTrackIfAudio(transceiver.receiver?.track())
            }

            override fun onAddTrack(receiver: RtpReceiver, mediaStreams: Array<out MediaStream>) {
                attachRemoteTrackIfAudio(receiver.track())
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
            peerConnection.addTrack(localAudioTrack, listOf("tabletalk-voip"))
            initialized.set(true)
        }

        override fun configureMedia(sendAudio: Boolean, receiveAudio: Boolean, sendVideo: Boolean) {
            if (closed.get()) return
            allowSendAudio = sendAudio
            allowReceiveAudio = receiveAudio
            runCatching { localAudioTrack.setEnabled(sendAudio) }
            synchronized(remoteTrackLock) {
                runCatching { remoteAudioTrack?.setEnabled(receiveAudio) }
            }
            mixer.setPeerGain(peerId, if (receiveAudio) receiveGain else 0f)
        }

        override fun createOffer(): SessionDescription? {
            if (closed.get()) return null
            val constraints = MediaConstraints().apply {
                mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"))
                mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "false"))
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
                mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "false"))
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
            synchronized(remoteTrackLock) {
                val track = remoteAudioTrack
                val sink = remoteSink
                if (track != null && sink != null) {
                    runCatching { track.removeSink(sink) }
                }
                remoteAudioTrack = null
                remoteSink = null
            }
            runCatching { localAudioTrack.dispose() }
            runCatching {
                peerConnection.close()
                peerConnection.dispose()
            }
            onSessionClosed(peerId, this)
        }

        private fun attachRemoteTrackIfAudio(track: Any?) {
            val audioTrack = track as? AudioTrack ?: return
            synchronized(remoteTrackLock) {
                if (closed.get() || remoteAudioTrack === audioTrack) return
                val prevTrack = remoteAudioTrack
                val prevSink = remoteSink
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
                remoteAudioTrack = audioTrack
                remoteSink = sink
                runCatching {
                    audioTrack.setEnabled(allowReceiveAudio)
                    audioTrack.setVolume(0.0) // OboeAudioEngine plays the mixed far-end stream.
                    audioTrack.addSink(sink)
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
