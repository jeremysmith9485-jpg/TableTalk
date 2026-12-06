package com.tabletalk.desktop.audio

import com.tabletalk.app.audio.AncCalibrator
import com.tabletalk.app.audio.DspProcessor
import com.tabletalk.app.audio.FftAnalyzer
import com.tabletalk.app.audio.RemoteJitterBuffer
import com.tabletalk.app.audio.RoomSimSynthesizer
import com.tabletalk.app.model.AncCalibrationResult
import com.tabletalk.app.model.AudioTelemetry
import com.tabletalk.app.model.CaptureSource
import com.tabletalk.app.model.DspSettings
import com.tabletalk.app.model.LoopbackResult
import com.tabletalk.app.model.PlatformCapabilities
import com.tabletalk.app.model.PlatformTarget
import com.tabletalk.app.network.SharedTableClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.SourceDataLine
import javax.sound.sampled.TargetDataLine
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Full-duplex desktop audio engine for Windows & Linux.
 * Uses [DesktopNativeBridge] (`tabletalk_desktop_audio` WASAPI/ASIO/PipeWire/ALSA C++ driver) when
 * present, and falls back seamlessly to `javax.sound.sampled` running the shared Kotlin [DspProcessor].
 */
class DesktopAudioEngine(
    initialSettings: DspSettings,
    initialConfig: DesktopAudioConfig = DesktopAudioConfig(),
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val nativeHandle: Long = DesktopNativeBridge.createDriver()

    @Volatile
    private var currentSettings: DspSettings = initialSettings

    @Volatile
    private var currentConfig: DesktopAudioConfig = initialConfig

    @Volatile
    private var jvmWorkerRunning = false
    private var jvmThread: Thread? = null

    @Volatile
    private var chimeCursor = -1

    private val dsp = DspProcessor(maxBlockFrames = 1024)
    private val roomSim = RoomSimSynthesizer()
    private val fftAnalyzer = FftAnalyzer()
    private val remoteJitterBuffer = RemoteJitterBuffer()
    private val jvmVoipFarRing = SynchronizedFloatRing(16384)
    private val jvmVoipTxRing = SynchronizedFloatRing(16384)

    val sharedTableClient = SharedTableClient(
        jitterBuffer = remoteJitterBuffer,
        localSampleRateProvider = { _telemetry.value.sampleRate },
    )

    private val platformCaps = PlatformCapabilities.detectDesktopFromOsName()
    private val _telemetry = MutableStateFlow(
        AudioTelemetry(
            audioBackendLabel = if (DesktopNativeBridge.isAvailable) {
                when (platformCaps.target) {
                    PlatformTarget.WINDOWS -> "Windows WASAPI / ASIO Ready"
                    PlatformTarget.LINUX -> "Linux PipeWire / ALSA Ready"
                    else -> "Native C++ Driver Ready"
                }
            } else {
                "JVM JavaSound Ready"
            },
            deviceProfileLabel = "${System.getProperty("os.name")} (${System.getProperty("os.arch")})",
            activeMicLabel = "Default Desktop Mic",
            activeOutputLabel = "Default Headphones",
            headphonesConnected = true,
        ),
    )
    val telemetry: StateFlow<AudioTelemetry> = _telemetry.asStateFlow()

    private val _endpoints = MutableStateFlow(enumerateAllEndpoints())
    val endpoints: StateFlow<List<AudioEndpointEntry>> = _endpoints.asStateFlow()

    init {
        scope.launch {
            while (isActive) {
                if (nativeHandle != 0L && jvmThread == null) {
                    val snap = DesktopNativeBridge.readTelemetry(nativeHandle)
                    if (snap.running) {
                        val broadcastBuf = FloatArray(1024)
                        val popped = DesktopNativeBridge.popBroadcast(nativeHandle, broadcastBuf, broadcastBuf.size)
                        if (popped > 0 && sharedTableClient.uiState.value.isHost) {
                            sharedTableClient.broadcastMonoSamples(
                                samples = broadcastBuf,
                                frameCount = popped,
                                sampleRate = snap.sampleRate,
                                codec = currentSettings.streamCodec,
                                lowLatencyFlag = currentSettings.processingMode.name != "DEEP_DENOISE",
                            )
                        }
                        if (sharedTableClient.uiState.value.room != null && !sharedTableClient.uiState.value.isHost) {
                            val remoteChunk = FloatArray(256)
                            remoteJitterBuffer.popBlock(remoteChunk, 256)
                            DesktopNativeBridge.pushRemoteSamples(nativeHandle, remoteChunk, 256)
                        }
                        _telemetry.value = _telemetry.value.copy(
                            isRunning = true,
                            inputDb = snap.inputDb,
                            outputDb = snap.outputDb,
                            gateAttenuationDb = snap.gateAttenuationDb,
                            noiseFloorDb = snap.noiseFloorDb,
                            ancLockDb = snap.ancLockDb,
                            compGainReductionDb = snap.compGainReductionDb,
                            aecErleDb = snap.aecErleDb,
                            aecDoubleTalk = snap.aecDoubleTalk,
                            voipAecActive = currentSettings.voipActive &&
                                currentSettings.voipAecMode.resolveSpeakerphoneAec(true),
                            isClipping = snap.isClipping,
                            feedbackGuardClamped = snap.feedbackGuardClamped,
                            sampleRate = snap.sampleRate,
                            bufferFrames = snap.bufferFrames,
                            hardwareBurstFrames = snap.hardwareBurstFrames,
                            measuredHwLatencyMs = snap.measuredHwLatencyMs.takeIf { it > 0.1f },
                            totalLatencyMs = snap.measuredHwLatencyMs.takeIf { it > 0.1f }
                                ?: (snap.bufferFrames * 1000f / max(8000, snap.sampleRate)),
                            underrunCount = snap.underrunCount,
                            audioBackendLabel = snap.backendLabel.ifBlank { _telemetry.value.audioBackendLabel },
                            activeMicLabel = snap.inputLabel.ifBlank { _telemetry.value.activeMicLabel },
                            activeOutputLabel = snap.outputLabel.ifBlank { _telemetry.value.activeOutputLabel },
                            headphonesConnected = true,
                        )
                    }
                }
                delay(40L)
            }
        }
    }

    fun refreshEndpoints() {
        _endpoints.value = enumerateAllEndpoints()
    }

    fun updateSettings(settings: DspSettings) {
        currentSettings = settings
        if (nativeHandle != 0L && jvmThread == null) {
            DesktopNativeBridge.updateSettings(nativeHandle, settings)
        }
    }

    fun updateDesktopConfig(config: DesktopAudioConfig) {
        val restartNeeded = _telemetry.value.isRunning && config != currentConfig
        currentConfig = config
        if (restartNeeded) {
            stop()
            start(currentSettings, config)
        }
    }

    fun start(settings: DspSettings = currentSettings, config: DesktopAudioConfig = currentConfig) {
        stop()
        currentSettings = settings
        currentConfig = config
        val preferJvm = config.driverBackend == DesktopDriverBackend.JAVASOUND || nativeHandle == 0L
        if (!preferJvm && DesktopNativeBridge.start(nativeHandle, config, settings)) {
            _telemetry.value = _telemetry.value.copy(
                isRunning = true,
                headphonesConnected = true,
                lastError = null,
            )
            return
        }
        startJvmJavaSound(settings, config)
    }

    fun stop() {
        if (nativeHandle != 0L) {
            DesktopNativeBridge.stop(nativeHandle)
        }
        jvmWorkerRunning = false
        jvmThread?.join(600L)
        jvmThread = null
        jvmVoipFarRing.clear()
        jvmVoipTxRing.clear()
        _telemetry.value = _telemetry.value.copy(isRunning = false)
    }

    fun pushVoipFarEndBlock(samples: FloatArray, count: Int) {
        if (count <= 0) return
        if (nativeHandle != 0L && jvmThread == null) {
            DesktopNativeBridge.pushVoipFarEndBlock(nativeHandle, samples, count)
        } else {
            jvmVoipFarRing.push(samples, count)
        }
    }

    fun popVoipNearEndTx(outArray: FloatArray, maxCount: Int): Int {
        if (maxCount <= 0) return 0
        return if (nativeHandle != 0L && jvmThread == null) {
            DesktopNativeBridge.popVoipNearEndTx(nativeHandle, outArray, maxCount)
        } else {
            jvmVoipTxRing.pop(outArray, maxCount)
        }
    }

    fun playTestChime() {
        if (nativeHandle != 0L && jvmThread == null) {
            DesktopNativeBridge.playChime(nativeHandle)
        } else {
            chimeCursor = 0
        }
    }

    suspend fun measureLoopbackOnce(settings: DspSettings): LoopbackResult = withContext(Dispatchers.IO) {
        val sr = 48000
        val sweepSamples = (sr * 0.65f).toInt()
        val tailSamples = (sr * 0.35f).toInt()
        val tx = FloatArray(sweepSamples) { i ->
            val t = i / sr.toDouble()
            val phase = 2.0 * PI * (400.0 * t + 1200.0 * t * t)
            (0.28 * sin(phase) * sin(PI * i / sweepSamples)).toFloat()
        }
        val recorded = runAcousticChirpCapture(tx, sweepSamples + tailSamples, sr)
        var bestLag = (sr * 0.018f).toInt()
        var bestCorr = 0.0
        var txEnergy = 0.0
        for (v in tx) txEnergy += v * v
        val maxLag = min(recorded.size - sweepSamples, (sr * 0.25f).toInt())
        if (recorded.size >= sweepSamples + 16 && maxLag > 0) {
            for (lag in 0 until maxLag) {
                var corr = 0.0
                for (i in 0 until sweepSamples step 2) {
                    corr += tx[i] * recorded[lag + i]
                }
                if (corr > bestCorr) {
                    bestCorr = corr
                    bestLag = lag
                }
            }
        }
        val conf = if (bestCorr > 0.0 && txEnergy > 1e-6) {
            min(0.99f, (bestCorr * 2.0 / sqrt(txEnergy)).toFloat()).coerceAtLeast(0.25f)
        } else {
            0.35f
        }
        LoopbackResult(
            id = System.currentTimeMillis(),
            measuredMs = (bestLag * 1000f / sr),
            confidence = conf,
            routeLabel = _telemetry.value.audioBackendLabel,
            bufferProfile = settings.bufferProfile,
            sampleRate = sr,
            timestampMs = System.currentTimeMillis(),
        )
    }

    suspend fun calibrateAncOnce(settings: DspSettings): AncCalibrationResult = withContext(Dispatchers.IO) {
        val sr = 48000
        val chirp = AncCalibrator.generateLogChirp(sr)
        val totalCap = chirp.size + (sr * 0.12f).toInt()
        val recorded = runAcousticChirpCapture(chirp, totalCap, sr)
        if (recorded.size >= chirp.size) {
            AncCalibrator.estimateSecondaryPath(
                recordedMono = recorded,
                referenceChirp = chirp,
                sampleRate = sr,
                cutoffHz = settings.ancCutoffHz,
            ).getOrElse {
                AncCalibrationResult(
                    measuredDelayMs = settings.ancDelayMs,
                    secondaryIr = List(32) { i -> if (i == 0) 1f else 0f },
                    confidence = 0f,
                )
            }
        } else {
            AncCalibrationResult(
                measuredDelayMs = settings.ancDelayMs,
                secondaryIr = List(32) { i -> if (i == 0) 1f else 0f },
                confidence = 0f,
            )
        }
    }

    fun release() {
        stop()
        sharedTableClient.release()
        DesktopNativeBridge.destroyDriver(nativeHandle)
        scope.cancel()
    }

    private fun startJvmJavaSound(settings: DspSettings, config: DesktopAudioConfig) {
        val sr = 48000
        val blockFrames = max(512, settings.bufferProfile.defaultFrames * 2).coerceIn(512, 1024)
        val inFmt = AudioFormat(sr.toFloat(), 16, 1, true, false)
        val outFmt = AudioFormat(sr.toFloat(), 16, 2, true, false)

        val captureLine: TargetDataLine? = if (config.selectedInputId.startsWith("jvm:")) {
            findMixerByName(config.selectedInputId.removePrefix("jvm:"))?.let { info ->
                runCatching { AudioSystem.getTargetDataLine(inFmt, info) }.getOrNull()
            }
        } else {
            val dataInfo = DataLine.Info(TargetDataLine::class.java, inFmt)
            if (AudioSystem.isLineSupported(dataInfo)) {
                runCatching { AudioSystem.getLine(dataInfo) as TargetDataLine }.getOrNull()
            } else null
        }

        val playbackLine: SourceDataLine? = if (config.selectedOutputId.startsWith("jvm:")) {
            findMixerByName(config.selectedOutputId.removePrefix("jvm:"))?.let { info ->
                runCatching { AudioSystem.getSourceDataLine(outFmt, info) }.getOrNull()
            }
        } else {
            val dataInfo = DataLine.Info(SourceDataLine::class.java, outFmt)
            if (AudioSystem.isLineSupported(dataInfo)) {
                runCatching { AudioSystem.getLine(dataInfo) as SourceDataLine }.getOrNull()
            } else null
        }

        val capRingFrames = max(8192, blockFrames * 16)
        val renRingFrames = max(4096, blockFrames * 8)

        val openedIn = runCatching {
            captureLine?.apply {
                open(inFmt, capRingFrames * 2)
                start()
            }
        }.getOrNull()

        val openedOut = runCatching {
            playbackLine?.apply {
                open(outFmt, renRingFrames * 4)
                start()
                // Prime 2 blocks of silence (~21 ms) so DirectSound never underruns on first block
                write(ByteArray(blockFrames * 4 * 2), 0, blockFrames * 4 * 2)
            }
        }.getOrNull()

        jvmWorkerRunning = true
        _telemetry.value = _telemetry.value.copy(
            isRunning = true,
            sampleRate = sr,
            bufferFrames = blockFrames,
            hardwareBurstFrames = blockFrames,
            totalLatencyMs = (blockFrames * 2f * 1000f / sr),
            measuredHwLatencyMs = if (openedOut != null) (blockFrames * 2f * 1000f / sr) else null,
            audioBackendLabel = "JVM JavaSound ($blockFrames f)",
            activeMicLabel = config.selectedInputId.removePrefix("jvm:").ifBlank { "Default Desktop Mic" },
            activeOutputLabel = config.selectedOutputId.removePrefix("jvm:").ifBlank {
                if (openedOut != null) "Default Desktop Output" else "Virtual Headless Sink"
            },
            headphonesConnected = true,
        )

        jvmThread = thread(start = true, isDaemon = true, name = "TableTalk-JVM-Audio") {
            val inBytes = ByteArray(blockFrames * 2)
            val outBytes = ByteArray(blockFrames * 4)
            val inMono = FloatArray(blockFrames)
            val outStereo = FloatArray(blockFrames * 2)
            val voipFarScratch = FloatArray(blockFrames)
            val voipTxScratch = FloatArray(blockFrames)
            val inBb = ByteBuffer.wrap(inBytes).order(ByteOrder.LITTLE_ENDIAN)
            val outBb = ByteBuffer.wrap(outBytes).order(ByteOrder.LITTLE_ENDIAN)
            val chimeLen = (sr * 0.25f).toInt()
            var lastUiEmitMs = 0L

            try {
                while (jvmWorkerRunning) {
                    val s = currentSettings
                    when (s.captureSource) {
                        CaptureSource.TEST_ROOM_SIM -> roomSim.fillBlock(inMono, blockFrames, sr)
                        CaptureSource.REMOTE_TABLE -> {
                            remoteJitterBuffer.popBlock(inMono, blockFrames)
                        }
                        CaptureSource.PHONE_MIC -> {
                            if (openedIn != null) {
                                if (s.zeroBacklogDrain) {
                                    val queued = openedIn.available()
                                    if (queued > inBytes.size * 3) {
                                        val skipTarget = queued - inBytes.size
                                        val frameAlign = 2
                                        val toSkip = (skipTarget / frameAlign) * frameAlign
                                        if (toSkip > 0) {
                                            val discard = ByteArray(min(toSkip, 8192))
                                            var remaining = toSkip
                                            while (remaining > 0 && jvmWorkerRunning) {
                                                val chunk = min(remaining, discard.size)
                                                val drained = openedIn.read(discard, 0, chunk)
                                                if (drained <= 0) break
                                                remaining -= drained
                                            }
                                        }
                                    }
                                }
                                val read = openedIn.read(inBytes, 0, inBytes.size)
                                val framesRead = max(0, read / 2)
                                inBb.rewind()
                                for (i in 0 until framesRead) {
                                    inMono[i] = inBb.short.toFloat() / 32768f
                                }
                                for (i in framesRead until blockFrames) inMono[i] = 0f
                            } else {
                                inMono.fill(0f)
                                Thread.sleep((blockFrames * 1000L) / sr)
                            }
                        }
                    }

                    val voipFarPtr = if (s.voipActive) {
                        val poppedFar = jvmVoipFarRing.pop(voipFarScratch, blockFrames)
                        for (i in poppedFar until blockFrames) voipFarScratch[i] = 0f
                        voipFarScratch
                    } else {
                        null
                    }
                    val voipTxPtr = if (s.voipActive) voipTxScratch else null

                    val metrics = dsp.processBlock(
                        inputMono = inMono,
                        frameCount = blockFrames,
                        outputStereoInterleaved = outStereo,
                        settings = s,
                        captureSource = s.captureSource,
                        headphonesConnected = true,
                        sampleRate = sr,
                        voipFarEndMono = voipFarPtr,
                        voipNearEndTxOut = voipTxPtr,
                    )
                    if (voipTxPtr != null) {
                        jvmVoipTxRing.push(voipTxPtr, blockFrames)
                    }

                    val cc = chimeCursor
                    if (cc >= 0) {
                        for (i in 0 until blockFrames) {
                            val idx = cc + i
                            if (idx < chimeLen) {
                                val env = 1f - (idx.toFloat() / chimeLen)
                                val chime = (0.18 * env * env * sin(2.0 * PI * 880.0 * idx / sr)).toFloat()
                                outStereo[i * 2] = (outStereo[i * 2] + chime).coerceIn(-0.98f, 0.98f)
                                outStereo[i * 2 + 1] = (outStereo[i * 2 + 1] + chime).coerceIn(-0.98f, 0.98f)
                            }
                        }
                        chimeCursor = if (cc + blockFrames >= chimeLen) -1 else (cc + blockFrames)
                    }

                    if (openedOut != null) {
                        outBb.rewind()
                        for (i in 0 until blockFrames * 2) {
                            outBb.putShort((outStereo[i].coerceIn(-1f, 1f) * 32767f).roundToInt().toShort())
                        }
                        openedOut.write(outBytes, 0, outBytes.size)
                    } else if (s.captureSource != CaptureSource.PHONE_MIC) {
                        Thread.sleep((blockFrames * 1000L) / sr)
                    }

                    if (sharedTableClient.uiState.value.isHost) {
                        sharedTableClient.broadcastMonoSamples(
                            samples = dsp.processedMono,
                            frameCount = blockFrames,
                            sampleRate = sr,
                            codec = s.streamCodec,
                            lowLatencyFlag = s.processingMode.name != "DEEP_DENOISE",
                        )
                    }

                    val now = System.currentTimeMillis()
                    if (now - lastUiEmitMs >= 33L) {
                        lastUiEmitMs = now
                        val spectrum = fftAnalyzer.analyze(dsp.processedMono, blockFrames, sr)
                        _telemetry.value = _telemetry.value.copy(
                            inputDb = metrics.inputDb,
                            outputDb = metrics.outputDb,
                            gateAttenuationDb = metrics.gateAttenuationDb,
                            noiseFloorDb = metrics.noiseFloorDb,
                            ancLockDb = metrics.ancLockDb,
                            compGainReductionDb = metrics.compGainReductionDb,
                            aecErleDb = metrics.aecErleDb,
                            aecDoubleTalk = metrics.aecDoubleTalk,
                            voipAecActive = s.voipActive && s.voipAecMode.resolveSpeakerphoneAec(true),
                            isClipping = metrics.isClipping,
                            feedbackGuardClamped = metrics.feedbackGuardClamped,
                            spectrumBars = spectrum,
                        )
                    }
                }
            } finally {
                runCatching { openedIn?.stop(); openedIn?.close() }
                runCatching { openedOut?.drain(); openedOut?.stop(); openedOut?.close() }
            }
        }
    }

    private fun runAcousticChirpCapture(tx: FloatArray, totalCapSamples: Int, sr: Int): FloatArray {
        val inFmt = AudioFormat(sr.toFloat(), 16, 1, true, false)
        val outFmt = AudioFormat(sr.toFloat(), 16, 2, true, false)
        val outData = DataLine.Info(SourceDataLine::class.java, outFmt)
        val inData = DataLine.Info(TargetDataLine::class.java, inFmt)
        if (!AudioSystem.isLineSupported(outData) || !AudioSystem.isLineSupported(inData)) {
            return FloatArray(0)
        }
        val recorded = FloatArray(totalCapSamples)
        val txBytes = ByteArray(tx.size * 4)
        val txBb = ByteBuffer.wrap(txBytes).order(ByteOrder.LITTLE_ENDIAN)
        for (s in tx) {
            val v = (s.coerceIn(-1f, 1f) * 32767f).roundToInt().toShort()
            txBb.putShort(v)
            txBb.putShort(v)
        }
        runCatching {
            val ren = (AudioSystem.getLine(outData) as SourceDataLine).apply { open(outFmt, 2048); start() }
            val cap = (AudioSystem.getLine(inData) as TargetDataLine).apply { open(inFmt, 2048); start() }
            val playThread = thread(start = true) {
                ren.write(txBytes, 0, txBytes.size)
                ren.drain()
            }
            val buf = ByteArray(1024)
            val bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)
            var idx = 0
            while (idx < totalCapSamples) {
                val nBytes = cap.read(buf, 0, min(buf.size, (totalCapSamples - idx) * 2))
                if (nBytes <= 0) break
                bb.rewind()
                val nSamples = nBytes / 2
                for (i in 0 until nSamples) {
                    if (idx < totalCapSamples) recorded[idx++] = bb.short.toFloat() / 32768f
                }
            }
            playThread.join(1500)
            cap.stop(); cap.close()
            ren.stop(); ren.close()
        }
        return recorded
    }

    private fun findMixerByName(name: String) =
        AudioSystem.getMixerInfo().firstOrNull { it.name == name }

    private fun enumerateAllEndpoints(): List<AudioEndpointEntry> {
        val native = DesktopNativeBridge.listEndpoints(nativeHandle)
        if (native.isNotEmpty()) return native
        val list = ArrayList<AudioEndpointEntry>()
        val inFmt = AudioFormat(48000f, 16, 1, true, false)
        val outFmt = AudioFormat(48000f, 16, 2, true, false)
        val inInfo = DataLine.Info(TargetDataLine::class.java, inFmt)
        val outInfo = DataLine.Info(SourceDataLine::class.java, outFmt)
        for (mi in AudioSystem.getMixerInfo()) {
            val mixer = AudioSystem.getMixer(mi)
            if (mixer.isLineSupported(inInfo)) {
                list.add(AudioEndpointEntry("jvm:${mi.name}", mi.name, isInput = true, isDefault = false))
            }
            if (mixer.isLineSupported(outInfo)) {
                list.add(AudioEndpointEntry("jvm:${mi.name}", mi.name, isInput = false, isDefault = false))
            }
        }
        return list
    }

    private class SynchronizedFloatRing(capacity: Int) {
        private val buffer = FloatArray(capacity.coerceAtLeast(256))
        private var head = 0
        private var tail = 0
        private var count = 0

        @Synchronized
        fun push(samples: FloatArray, frameCount: Int) {
            val n = min(frameCount, samples.size)
            for (i in 0 until n) {
                if (count == buffer.size) {
                    tail = (tail + 1) % buffer.size
                    count--
                }
                buffer[head] = samples[i]
                head = (head + 1) % buffer.size
                count++
            }
        }

        @Synchronized
        fun pop(dst: FloatArray, maxCount: Int): Int {
            val toRead = minOf(maxCount, dst.size, count)
            for (i in 0 until toRead) {
                dst[i] = buffer[tail]
                tail = (tail + 1) % buffer.size
            }
            count -= toRead
            return toRead
        }

        @Synchronized
        fun clear() {
            head = 0
            tail = 0
            count = 0
        }
    }
}
