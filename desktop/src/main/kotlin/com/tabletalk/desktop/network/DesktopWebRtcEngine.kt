package com.tabletalk.desktop.network

import com.tabletalk.app.audio.VoipPeerAudioMixer
import com.tabletalk.app.model.IceCandidateSpec
import com.tabletalk.app.model.IceServerSpec
import com.tabletalk.app.model.PeerConnectionState
import com.tabletalk.app.model.SdpType
import com.tabletalk.app.model.SessionDescription
import com.tabletalk.app.network.RtcPeerEngineFactory
import com.tabletalk.app.network.RtcPeerSession
import com.tabletalk.app.network.RtcPeerSessionListener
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
import dev.onvoid.webrtc.RTCRtpReceiver
import dev.onvoid.webrtc.RTCRtpTransceiver
import dev.onvoid.webrtc.RTCSdpType
import dev.onvoid.webrtc.RTCSessionDescription
import dev.onvoid.webrtc.SetSessionDescriptionObserver
import dev.onvoid.webrtc.media.MediaStream
import dev.onvoid.webrtc.media.audio.AudioTrack
import dev.onvoid.webrtc.media.audio.AudioTrackSink
import dev.onvoid.webrtc.media.audio.CustomAudioSource
import dev.onvoid.webrtc.media.audio.HeadlessAudioDeviceModule
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.math.roundToInt

/**
 * Full-duplex desktop WebRTC Opus engine backed by `webrtc-java` [HeadlessAudioDeviceModule],
 * [CustomAudioSource], remote [AudioTrackSink], and [VoipPeerAudioMixer].
 *
 * Audio hardware remains exclusively owned by TableTalk's native WASAPI/ASIO/PipeWire/ALSA/JVM
 * engine via [popNearEndTx] and [pushFarEndRx], keeping TableTalk's route-aware AEC and ANC
 * in complete control without OS AGC/NS interference.
 */
class DesktopWebRtcEngine(
    private val popNearEndTx: (FloatArray, Int) -> Int,
    private val pushFarEndRx: (FloatArray, Int) -> Unit,
) : RtcPeerEngineFactory {

    companion object {
        private const val SAMPLE_RATE = 48000
        private const val CHANNELS = 1
        private const val CHUNK_FRAMES = 480 // Exact 10 ms @ 48 kHz required by CustomAudioSource
        private const val SDP_TIMEOUT_MS = 3000L
    }

    @Volatile
    var onPeerAudioLevel: ((peerId: String, rmsDb: Float) -> Unit)? = null

    private val mixer = VoipPeerAudioMixer(outputSampleRate = SAMPLE_RATE) { peerId, rmsDb ->
        onPeerAudioLevel?.invoke(peerId, rmsDb)
    }

    private val signalExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "TableTalk-Desktop-VoIP-Signal").apply { isDaemon = true }
    }

    private val initLock = Any()
    private var adm: HeadlessAudioDeviceModule? = null
    private var factory: PeerConnectionFactory? = null
    private var customAudioSource: CustomAudioSource? = null
    private var initAttempted = false
    private var initFailed = false

    private val activeSessions = ConcurrentHashMap<String, DesktopRtcPeerSession>()
    private val pumpRunning = AtomicBoolean(false)
    private var pumpThread: Thread? = null

    override fun createSession(
        peerId: String,
        iceServers: List<IceServerSpec>,
        listener: RtcPeerSessionListener,
    ): RtcPeerSession {
        val (pcFactory, source) = ensureFactoryInitialized()
        if (pcFactory == null || source == null) {
            return NoOpPeerSession(peerId, mixer)
        }
        return runCatching {
            val session = DesktopRtcPeerSession(
                peerId = peerId,
                iceServers = iceServers,
                listener = listener,
                factory = pcFactory,
                sharedSource = source,
            )
            activeSessions[peerId] = session
            mixer.registerPeer(peerId)
            ensurePumpStarted()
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
        stopPump()
        mixer.clear()
        synchronized(initLock) {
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
        runCatching { signalExecutor.shutdownNow() }
    }

    private fun ensureFactoryInitialized(): Pair<PeerConnectionFactory?, CustomAudioSource?> {
        synchronized(initLock) {
            if (initAttempted) {
                return factory to customAudioSource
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
                val source = CustomAudioSource()
                adm = headlessAdm
                factory = pcFactory
                customAudioSource = source
            }.onFailure {
                initFailed = true
                runCatching { customAudioSource?.dispose() }
                runCatching { factory?.dispose() }
                runCatching { adm?.dispose() }
                adm = null
                factory = null
                customAudioSource = null
            }
            return factory to customAudioSource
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
        if (activeSessions.isEmpty()) {
            stopPump()
        }
    }

    private inner class DesktopRtcPeerSession(
        private val peerId: String,
        iceServers: List<IceServerSpec>,
        private val listener: RtcPeerSessionListener,
        factory: PeerConnectionFactory,
        sharedSource: CustomAudioSource,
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

        private val nativeLittleEndian = ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN

        private val localAudioTrack: AudioTrack =
            factory.createAudioTrack("tabletalk-mic-$peerId", sharedSource)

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
                dispatchSignal { listener.onConnectionStateChanged(peerId, mapped) }
            }

            override fun onRenegotiationNeeded() {
                if (closed.get() || !initialized.get()) return
                dispatchSignal { listener.onNegotiationNeeded(peerId) }
            }

            override fun onTrack(transceiver: RTCRtpTransceiver) {
                attachRemoteTrackIfAudio(transceiver.receiver?.track)
            }

            override fun onAddTrack(receiver: RTCRtpReceiver, mediaStreams: Array<out MediaStream>?) {
                attachRemoteTrackIfAudio(receiver.track)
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
            runCatching { peerConnection.close() }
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
                remoteAudioTrack = audioTrack
                remoteSink = sink
                runCatching {
                    audioTrack.setEnabled(allowReceiveAudio)
                    audioTrack.addSink(sink)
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
