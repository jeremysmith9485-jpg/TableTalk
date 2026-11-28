package com.tabletalk.app

import com.tabletalk.app.audio.DspProcessor
import com.tabletalk.app.model.AudioFidelityMode
import com.tabletalk.app.model.CaptureSource
import com.tabletalk.app.model.DspSettings
import com.tabletalk.app.model.ProcessingMode
import com.tabletalk.app.model.VocalProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class DspProcessorTest {

    @Test
    fun unprocessedMode_clampsLoudInputToSafetyCeiling() {
        val processor = DspProcessor(maxBlockFrames = 256)
        val settings = DspSettings(
            processingMode = ProcessingMode.UNPROCESSED,
            voiceGainDb = 24f,
            feedbackGuardOverride = true,
        )
        val input = FloatArray(128) { 0.8f }
        val outStereo = FloatArray(256)

        val metrics = processor.processBlock(
            inputMono = input,
            frameCount = 128,
            outputStereoInterleaved = outStereo,
            settings = settings,
            captureSource = CaptureSource.PHONE_MIC,
            headphonesConnected = true,
            sampleRate = 48000,
        )

        assertTrue(metrics.isClipping)
        for (sample in outStereo) {
            assertTrue("Expected safety clamp <= 0.98, got $sample", abs(sample) <= 0.9801f)
            assertFalse(sample.isNaN())
        }
    }

    @Test
    fun lowLatencySoftClipper_keepsImpulsesBoundedWithoutNaN() {
        val processor = DspProcessor(maxBlockFrames = 256)
        val settings = DspSettings(
            processingMode = ProcessingMode.LOW_LATENCY,
            voiceGainDb = 24f,
            vocalProfile = VocalProfile.FLAT,
            eqGains = VocalProfile.FLAT.gainsDb,
            feedbackGuardOverride = true,
        )
        val input = FloatArray(128) { i -> sin(2.0 * PI * 1000.0 * i / 48000.0).toFloat() * 0.6f }
        val outStereo = FloatArray(256)

        processor.processBlock(
            inputMono = input,
            frameCount = 128,
            outputStereoInterleaved = outStereo,
            settings = settings,
            captureSource = CaptureSource.PHONE_MIC,
            headphonesConnected = true,
            sampleRate = 48000,
        )

        for (sample in outStereo) {
            assertFalse(sample.isNaN())
            assertTrue("Expected soft-clipped sample <= 0.98, got $sample", abs(sample) <= 0.9801f)
        }
    }

    @Test
    fun feedbackGuard_clampsGainWhenSpeakerActiveWithoutOverride() {
        val processor = DspProcessor(maxBlockFrames = 256)
        val settings = DspSettings(
            processingMode = ProcessingMode.LOW_LATENCY,
            voiceGainDb = 20f,
            feedbackGuardOverride = false,
        )
        val input = FloatArray(128) { 0.01f }
        val outStereo = FloatArray(256)

        val metrics = processor.processBlock(
            inputMono = input,
            frameCount = 128,
            outputStereoInterleaved = outStereo,
            settings = settings,
            captureSource = CaptureSource.PHONE_MIC,
            headphonesConnected = false,
            sampleRate = 48000,
        )

        assertTrue(metrics.feedbackGuardClamped)
    }

    @Test
    fun earBalance_attenuatesOppositeChannel() {
        val processor = DspProcessor(maxBlockFrames = 256)
        val settings = DspSettings(
            processingMode = ProcessingMode.UNPROCESSED,
            voiceGainDb = 0f,
            stereoBalancePercent = -100, // Full Left
        )
        val input = FloatArray(128) { 0.1f }
        val outStereo = FloatArray(256)

        processor.processBlock(
            inputMono = input,
            frameCount = 128,
            outputStereoInterleaved = outStereo,
            settings = settings,
            captureSource = CaptureSource.TEST_ROOM_SIM,
            headphonesConnected = true,
            sampleRate = 48000,
        )

        // Left channel (even indices) has audio; Right channel (odd indices) is muted
        assertTrue(abs(outStereo[200]) > 0.05f)
        assertEquals(0f, outStereo[201], 1e-6f)
    }

    @Test
    fun deepDenoise_attenuatesQuietSteadyNoiseFloor() {
        val processor = DspProcessor(maxBlockFrames = 256)
        val settings = DspSettings(
            processingMode = ProcessingMode.DEEP_DENOISE,
            noiseReductionPercent = 100,
            voiceGainDb = 0f,
        )
        val input = FloatArray(128) { 0.0001f }
        val outStereo = FloatArray(256)

        var lastAtten = 0f
        repeat(20) {
            val metrics = processor.processBlock(
                inputMono = input,
                frameCount = 128,
                outputStereoInterleaved = outStereo,
                settings = settings,
                captureSource = CaptureSource.TEST_ROOM_SIM,
                headphonesConnected = true,
                sampleRate = 48000,
            )
            lastAtten = metrics.gateAttenuationDb
        }

        assertTrue("Expected downward expander attenuation > 3 dB, got $lastAtten", lastAtten > 3f)
    }

    @Test
    fun modeAndEqTransitions_neverProduceNaNOrSilence() {
        val processor = DspProcessor(maxBlockFrames = 256)
        val outStereo = FloatArray(256)
        val profiles = listOf(
            VocalProfile.CONFERENCE,
            VocalProfile.DEEP_VOICES,
            VocalProfile.SOFT_VOICES,
            VocalProfile.MAX_CLARITY,
            VocalProfile.FLAT,
        )
        val rates = listOf(16000, 24000, 48000)

        for (sr in rates) {
            val speech = FloatArray(128) { i ->
                (sin(2.0 * PI * 650.0 * i / sr.toDouble()) * 0.08).toFloat()
            }
            for (mode in ProcessingMode.entries) {
                for (fidelity in AudioFidelityMode.entries) {
                    for (profile in profiles) {
                        for (nr in listOf(0, 65, 100)) {
                            val settings = DspSettings(
                                processingMode = mode,
                                fidelityMode = fidelity,
                                vocalProfile = profile,
                                eqGains = profile.gainsDb,
                                noiseReductionPercent = nr,
                                voiceGainDb = 10f,
                                feedbackGuardOverride = true,
                            )
                            val metrics = processor.processBlock(
                                inputMono = speech,
                                frameCount = 128,
                                outputStereoInterleaved = outStereo,
                                settings = settings,
                                captureSource = CaptureSource.TEST_ROOM_SIM,
                                headphonesConnected = true,
                                sampleRate = sr,
                            )
                            assertFalse("NaN outputDb at sr=$sr mode=$mode", metrics.outputDb.isNaN())
                            assertTrue(
                                "Unexpected silence (${metrics.outputDb} dBFS) at sr=$sr mode=$mode fidelity=$fidelity profile=$profile nr=$nr",
                                metrics.outputDb > -45f,
                            )
                            for (s in outStereo) {
                                assertFalse("NaN sample at sr=$sr mode=$mode", s.isNaN())
                                assertFalse("Infinite sample at sr=$sr mode=$mode", s.isInfinite())
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    fun continuousSpeech_isNotGatedSilentByNoiseFloorCreep() {
        val processor = DspProcessor(maxBlockFrames = 256)
        val settings = DspSettings(
            processingMode = ProcessingMode.DEEP_DENOISE,
            noiseReductionPercent = 100,
            voiceGainDb = 6f,
        )
        val outStereo = FloatArray(256)
        val speech = FloatArray(128) { i ->
            (sin(2.0 * PI * 1000.0 * i / 48000.0) * 0.045).toFloat()
        }

        // Simulate 5 seconds (1875 blocks of 128 samples @ 48 kHz) of continuous speech
        var lastMetrics = processor.processBlock(
            inputMono = speech,
            frameCount = 128,
            outputStereoInterleaved = outStereo,
            settings = settings,
            captureSource = CaptureSource.TEST_ROOM_SIM,
            headphonesConnected = true,
            sampleRate = 48000,
        )
        repeat(1874) {
            lastMetrics = processor.processBlock(
                inputMono = speech,
                frameCount = 128,
                outputStereoInterleaved = outStereo,
                settings = settings,
                captureSource = CaptureSource.TEST_ROOM_SIM,
                headphonesConnected = true,
                sampleRate = 48000,
            )
        }

        assertTrue(
            "Expected continuous speech not to be gated silent; gateAttenuationDb=${lastMetrics.gateAttenuationDb}",
            lastMetrics.gateAttenuationDb < 3.0f,
        )
        assertTrue(
            "Expected continuous speech output > -35 dBFS, got ${lastMetrics.outputDb}",
            lastMetrics.outputDb > -35f,
        )
    }

    @Test
    fun scoMode_capsHeadroomAtMinus3DbfsAndSuppressesPilot() {
        val processor = DspProcessor(maxBlockFrames = 256)
        val settings = DspSettings(
            processingMode = ProcessingMode.LOW_LATENCY,
            voiceGainDb = 24f,
            btKeepAwakeCarrier = true,
            feedbackGuardOverride = true,
        )
        val loudInput = FloatArray(128) { i -> sin(2.0 * PI * 1000.0 * i / 48000.0).toFloat() * 0.7f }
        val outStereo = FloatArray(256)

        processor.processBlock(
            inputMono = loudInput,
            frameCount = 128,
            outputStereoInterleaved = outStereo,
            settings = settings,
            captureSource = CaptureSource.PHONE_MIC,
            headphonesConnected = true,
            sampleRate = 48000,
            scoMode = true,
        )

        for (sample in outStereo) {
            assertFalse(sample.isNaN())
            assertTrue("Expected SCO ceiling <= 0.72, got $sample", abs(sample) <= 0.7201f)
        }

        val silentProcessor = DspProcessor(maxBlockFrames = 256)
        val silence = FloatArray(128)
        val silentOut = FloatArray(256)
        silentProcessor.processBlock(
            inputMono = silence,
            frameCount = 128,
            outputStereoInterleaved = silentOut,
            settings = settings,
            captureSource = CaptureSource.TEST_ROOM_SIM,
            headphonesConnected = true,
            sampleRate = 48000,
            scoMode = true,
        )
        for (sample in silentOut) {
            assertEquals("Expected keep-awake pilot tone suppressed in SCO mode", 0f, sample, 1e-6f)
        }
    }

    @Test
    fun multibandSuppressor_suppressesSteadyLowRumbleEvenDuringActiveSpeech() {
        val sr = 48000
        val block = 128
        val totalBlocks = 1500 // 4.0 seconds settling
        val outStereo = FloatArray(block * 2)

        val settingsNrOff = DspSettings(
            processingMode = ProcessingMode.LOW_LATENCY,
            fidelityMode = AudioFidelityMode.HIFI_STEREO,
            vocalProfile = VocalProfile.FLAT,
            eqGains = VocalProfile.FLAT.gainsDb,
            noiseReductionPercent = 0,
            voiceGainDb = 0f,
            feedbackGuardOverride = true,
        )
        val settingsNrOn = settingsNrOff.copy(noiseReductionPercent = 90)

        val procOff = DspProcessor(maxBlockFrames = block)
        val procOn = DspProcessor(maxBlockFrames = block)

        var rumbleSqOff = 0.0
        var rumbleSqOn = 0.0
        var speechSqOff = 0.0
        var speechSqOn = 0.0

        val refCosRumble = DoubleArray(block)
        val refSinRumble = DoubleArray(block)
        val refCosSpeech = DoubleArray(block)
        val refSinSpeech = DoubleArray(block)

        for (b in 0 until totalBlocks) {
            val input = FloatArray(block) { i ->
                val n = b * block + i
                val t = n / sr.toDouble()
                val modEnv = 0.5 + 0.5 * sin(2.0 * PI * 4.0 * t)
                val rumble = 0.018 * sin(2.0 * PI * 180.0 * t)
                val speech = 0.055 * modEnv * sin(2.0 * PI * 1200.0 * t)
                (rumble + speech).toFloat()
            }

            procOff.processBlock(input, block, outStereo, settingsNrOff, CaptureSource.TEST_ROOM_SIM, true, sr)
            procOn.processBlock(input, block, outStereo, settingsNrOn, CaptureSource.TEST_ROOM_SIM, true, sr)

            if (b >= totalBlocks - 120) {
                for (i in 0 until block) {
                    val t = (b * block + i) / sr.toDouble()
                    refCosRumble[i] = kotlin.math.cos(2.0 * PI * 180.0 * t)
                    refSinRumble[i] = sin(2.0 * PI * 180.0 * t)
                    refCosSpeech[i] = kotlin.math.cos(2.0 * PI * 1200.0 * t)
                    refSinSpeech[i] = sin(2.0 * PI * 1200.0 * t)
                }
                var cR0 = 0.0; var sR0 = 0.0; var cS0 = 0.0; var sS0 = 0.0
                var cR1 = 0.0; var sR1 = 0.0; var cS1 = 0.0; var sS1 = 0.0
                for (i in 0 until block) {
                    val y0 = procOff.processedMono[i].toDouble()
                    val y1 = procOn.processedMono[i].toDouble()
                    cR0 += y0 * refCosRumble[i]; sR0 += y0 * refSinRumble[i]
                    cS0 += y0 * refCosSpeech[i]; sS0 += y0 * refSinSpeech[i]
                    cR1 += y1 * refCosRumble[i]; sR1 += y1 * refSinRumble[i]
                    cS1 += y1 * refCosSpeech[i]; sS1 += y1 * refSinSpeech[i]
                }
                rumbleSqOff += cR0 * cR0 + sR0 * sR0
                rumbleSqOn += cR1 * cR1 + sR1 * sR1
                speechSqOff += cS0 * cS0 + sS0 * sS0
                speechSqOn += cS1 * cS1 + sS1 * sS1
            }
        }

        val rumbleReductionDb = 10.0 * kotlin.math.log10(rumbleSqOff / kotlin.math.max(1e-12, rumbleSqOn))
        val speechLossDb = 10.0 * kotlin.math.log10(speechSqOff / kotlin.math.max(1e-12, speechSqOn))
        assertTrue(
            "Expected >= 10 dB steady 180 Hz rumble cut during active speech, got $rumbleReductionDb dB",
            rumbleReductionDb >= 10.0,
        )
        assertTrue(
            "Expected < 3.0 dB loss on 1.2 kHz modulated speech, got $speechLossDb dB",
            speechLossDb < 3.0,
        )
    }

    @Test
    fun multibandSuppressor_tracksRisingSteadyNoiseWithoutMutingModulatedSpeech() {
        val sr = 48000
        val block = 128
        val noiseBlocks = 1500 // 4.0 s of steady -42 dBFS broadband noise
        val speechBlocks = 250
        val outStereo = FloatArray(block * 2)

        val settingsNrOff = DspSettings(
            processingMode = ProcessingMode.DEEP_DENOISE,
            fidelityMode = AudioFidelityMode.HIFI_STEREO,
            vocalProfile = VocalProfile.FLAT,
            eqGains = VocalProfile.FLAT.gainsDb,
            noiseReductionPercent = 0,
            voiceGainDb = 0f,
            feedbackGuardOverride = true,
        )
        val settingsNrOn = settingsNrOff.copy(noiseReductionPercent = 95)

        val procOff = DspProcessor(maxBlockFrames = block)
        val procOn = DspProcessor(maxBlockFrames = block)

        var state = 0x12345678L
        fun nextNoise(): Float {
            state = (state * 25214903917L + 11L) and ((1L shl 48) - 1L)
            val u = (state ushr 16).toDouble() / 4294967296.0
            return ((u * 2.0 - 1.0) * 0.011).toFloat()
        }

        var noiseTailDbOff = 0f
        var noiseTailDbOn = 0f
        for (b in 0 until noiseBlocks) {
            val noiseBuf = FloatArray(block) { nextNoise() }
            val mOff = procOff.processBlock(noiseBuf, block, outStereo, settingsNrOff, CaptureSource.TEST_ROOM_SIM, true, sr)
            val mOn = procOn.processBlock(noiseBuf, block, outStereo, settingsNrOn, CaptureSource.TEST_ROOM_SIM, true, sr)
            noiseTailDbOff = mOff.outputDb
            noiseTailDbOn = mOn.outputDb
        }

        val noiseAttenDb = noiseTailDbOff - noiseTailDbOn
        assertTrue(
            "Expected steady rising noise floor suppressed >= 10 dB, got $noiseAttenDb dB (off=$noiseTailDbOff on=$noiseTailDbOn)",
            noiseAttenDb >= 10.0f,
        )

        var peakSpeechMetricsDb = -85f
        for (b in 0 until speechBlocks) {
            val mix = FloatArray(block) { i ->
                val t = (b * block + i) / sr.toDouble()
                val modEnv = 0.5 + 0.5 * sin(2.0 * PI * 4.0 * t)
                val speech = (0.06 * modEnv * sin(2.0 * PI * 1000.0 * t)).toFloat()
                nextNoise() + speech
            }
            val mOn = procOn.processBlock(mix, block, outStereo, settingsNrOn, CaptureSource.TEST_ROOM_SIM, true, sr)
            if (mOn.outputDb > peakSpeechMetricsDb) peakSpeechMetricsDb = mOn.outputDb
        }
        assertTrue(
            "Expected modulated speech to remain loud and unmuted (> -32 dBFS), got $peakSpeechMetricsDb dBFS",
            peakSpeechMetricsDb > -32f,
        )
    }

    @Test
    fun transientClatterGuard_attenuatesSharpSilverwareImpulseInHighBand() {
        val sr = 48000
        val block = 128
        val outStereo = FloatArray(block * 2)

        val settingsOff = DspSettings(
            processingMode = ProcessingMode.DEEP_DENOISE,
            fidelityMode = AudioFidelityMode.HIFI_STEREO,
            vocalProfile = VocalProfile.FLAT,
            eqGains = VocalProfile.FLAT.gainsDb,
            noiseReductionPercent = 0,
            voiceGainDb = 0f,
            feedbackGuardOverride = true,
        )
        val settingsOn = settingsOff.copy(noiseReductionPercent = 85)

        val procOff = DspProcessor(maxBlockFrames = block)
        val procOn = DspProcessor(maxBlockFrames = block)

        val ambient = FloatArray(block) { i -> (0.002 * sin(2.0 * PI * 400.0 * i / sr.toDouble())).toFloat() }
        repeat(150) {
            procOff.processBlock(ambient, block, outStereo, settingsOff, CaptureSource.TEST_ROOM_SIM, true, sr)
            procOn.processBlock(ambient, block, outStereo, settingsOn, CaptureSource.TEST_ROOM_SIM, true, sr)
        }

        val impulse = FloatArray(block) { i ->
            val env = if (i < 72) 1.0 else 0.0
            (ambient[i] + 0.55 * env * sin(2.0 * PI * 5000.0 * i / sr.toDouble())).toFloat()
        }
        procOff.processBlock(impulse, block, outStereo, settingsOff, CaptureSource.TEST_ROOM_SIM, true, sr)
        var peakOff = 0f
        for (i in 0 until block) peakOff = kotlin.math.max(peakOff, abs(procOff.processedMono[i]))

        procOn.processBlock(impulse, block, outStereo, settingsOn, CaptureSource.TEST_ROOM_SIM, true, sr)
        var peakOn = 0f
        for (i in 0 until block) peakOn = kotlin.math.max(peakOn, abs(procOn.processedMono[i]))

        assertTrue(
            "Expected TNR clatter guard to attenuate 5 kHz silverware spike by >= 35% (off=$peakOff, on=$peakOn)",
            peakOn <= peakOff * 0.65f,
        )
    }

    @Test
    fun feedbackHowlGuard_notchesOutSustainedHighPitchedSqueak() {
        val sr = 48000
        val block = 128
        val outStereo = FloatArray(block * 2)

        val settingsUnproc = DspSettings(
            processingMode = ProcessingMode.UNPROCESSED,
            fidelityMode = AudioFidelityMode.HIFI_STEREO,
            vocalProfile = VocalProfile.FLAT,
            eqGains = VocalProfile.FLAT.gainsDb,
            noiseReductionPercent = 0,
            voiceGainDb = 0f,
            feedbackGuardOverride = true,
        )
        val settingsLowLat = settingsUnproc.copy(
            processingMode = ProcessingMode.LOW_LATENCY,
            noiseReductionPercent = 65,
        )

        val procUnproc = DspProcessor(maxBlockFrames = block)
        val procHowl = DspProcessor(maxBlockFrames = block)

        var unprocSq = 0.0
        var howlTailSq = 0.0
        val totalBlocks = 120 // 320 ms of sustained 4000 Hz squeak

        for (b in 0 until totalBlocks) {
            val squeak = FloatArray(block) { i ->
                val t = (b * block + i) / sr.toDouble()
                (0.30 * sin(2.0 * PI * 4000.0 * t)).toFloat()
            }
            procUnproc.processBlock(squeak, block, outStereo, settingsUnproc, CaptureSource.TEST_ROOM_SIM, true, sr)
            procHowl.processBlock(squeak, block, outStereo, settingsLowLat, CaptureSource.TEST_ROOM_SIM, true, sr)

            if (b >= totalBlocks - 20) {
                for (i in 0 until block) {
                    val u = procUnproc.processedMono[i].toDouble()
                    val h = procHowl.processedMono[i].toDouble()
                    unprocSq += u * u
                    howlTailSq += h * h
                }
            }
        }

        val reductionDb = 10.0 * kotlin.math.log10(unprocSq / kotlin.math.max(1e-12, howlTailSq))
        assertTrue(
            "Expected >= 10 dB notch suppression on sustained 4 kHz squeak, got $reductionDb dB",
            reductionDb >= 10.0,
        )

        // Verify modulated 1200 Hz speech recovers cleanly and is not notched by FeedbackHowlGuard
        val procSpeechUnproc = DspProcessor(maxBlockFrames = block)
        val procSpeechLowLat = DspProcessor(maxBlockFrames = block)
        var spUnprocSq = 0.0
        var spLowLatSq = 0.0
        for (b in 0 until 200) {
            val speech = FloatArray(block) { i ->
                val t = (b * block + i) / sr.toDouble()
                val mod = 0.5 + 0.5 * sin(2.0 * PI * 4.0 * t)
                (0.08 * mod * sin(2.0 * PI * 1200.0 * t)).toFloat()
            }
            procSpeechUnproc.processBlock(speech, block, outStereo, settingsUnproc, CaptureSource.TEST_ROOM_SIM, true, sr)
            procSpeechLowLat.processBlock(speech, block, outStereo, settingsLowLat, CaptureSource.TEST_ROOM_SIM, true, sr)
            if (b >= 160) {
                for (i in 0 until block) {
                    val u = procSpeechUnproc.processedMono[i].toDouble()
                    val l = procSpeechLowLat.processedMono[i].toDouble()
                    spUnprocSq += u * u
                    spLowLatSq += l * l
                }
            }
        }
        val speechDiffDb = 10.0 * kotlin.math.log10(spUnprocSq / kotlin.math.max(1e-12, spLowLatSq))
        assertTrue(
            "Expected modulated 1.2 kHz speech loss < 2.0 dB, got $speechDiffDb dB",
            abs(speechDiffDb) < 2.0,
        )
    }

    @Test
    fun karaokeMode_passesCleanFullRangeVoiceWithoutNoiseGatingOrPreampClipping() {
        val sr = 48000
        val block = 128
        val outStereo = FloatArray(block * 2)
        val settingsKaraoke = DspSettings(
            captureSource = CaptureSource.PHONE_MIC,
            processingMode = ProcessingMode.KARAOKE,
            fidelityMode = AudioFidelityMode.SPEECH_FAST,
            vocalProfile = VocalProfile.FLAT,
            eqGains = VocalProfile.FLAT.gainsDb,
            noiseReductionPercent = 100,
            micGainDb = 0f,
            voiceGainDb = 0f,
            feedbackGuardOverride = true,
        )

        // 1) Verify full-range 100 Hz vocal fundamental & 10 kHz vocal air pass cleanly with 0 dB gate
        for (freq in listOf(100.0, 1000.0, 10000.0)) {
            val proc = DspProcessor(maxBlockFrames = block)
            var inSq = 0.0
            var outSq = 0.0
            var lastGate = -1f
            for (b in 0 until 40) {
                val tone = FloatArray(block) { i ->
                    val t = (b * block + i) / sr.toDouble()
                    (0.25 * sin(2.0 * PI * freq * t)).toFloat()
                }
                val metrics = proc.processBlock(tone, block, outStereo, settingsKaraoke, CaptureSource.PHONE_MIC, true, sr)
                lastGate = metrics.gateAttenuationDb
                if (b >= 30) {
                    for (i in 0 until block) {
                        inSq += tone[i].toDouble() * tone[i].toDouble()
                        outSq += proc.processedMono[i].toDouble() * proc.processedMono[i].toDouble()
                    }
                }
            }
            val diffDb = 10.0 * kotlin.math.log10(outSq / kotlin.math.max(1e-12, inSq))
            assertEquals("Expected 0 dB NR gating in Karaoke mode", 0f, lastGate, 0.05f)
            assertTrue("Expected unity 0 dB preamp passthrough at $freq Hz, got $diffDb dB", abs(diffDb) < 1.5)
        }

        // 2) Verify 25 Hz sub-sonic plosive pop rumble is rolled off by the 60 Hz pop HPF
        val popProc = DspProcessor(maxBlockFrames = block)
        var popInSq = 0.0
        var popOutSq = 0.0
        for (b in 0 until 60) {
            val rumble = FloatArray(block) { i ->
                val t = (b * block + i) / sr.toDouble()
                (0.20 * sin(2.0 * PI * 25.0 * t)).toFloat()
            }
            popProc.processBlock(rumble, block, outStereo, settingsKaraoke, CaptureSource.PHONE_MIC, true, sr)
            if (b >= 40) {
                for (i in 0 until block) {
                    popInSq += rumble[i].toDouble() * rumble[i].toDouble()
                    popOutSq += popProc.processedMono[i].toDouble() * popProc.processedMono[i].toDouble()
                }
            }
        }
        val popCutDb = 10.0 * kotlin.math.log10(popInSq / kotlin.math.max(1e-12, popOutSq))
        assertTrue("Expected >= 6 dB 25 Hz plosive rumble cut, got $popCutDb dB", popCutDb >= 6.0)

        // 3) Verify loud singing peaks are transparently soft-limited without NaN
        val peakProc = DspProcessor(maxBlockFrames = block)
        val loud = FloatArray(block) { i -> (0.85 * sin(2.0 * PI * 440.0 * i / sr.toDouble())).toFloat() }
        peakProc.processBlock(
            loud,
            block,
            outStereo,
            settingsKaraoke.copy(voiceGainDb = 6f),
            CaptureSource.PHONE_MIC,
            true,
            sr,
        )
        for (s in outStereo) {
            assertFalse(s.isNaN())
            assertTrue("Expected Karaoke soft peak <= 0.98, got $s", abs(s) <= 0.9801f)
        }
    }

    @Test
    fun karaokeMode_preservesSustainedHighVocalNoteWithoutHowlNotching() {
        val sr = 48000
        val block = 128
        val outStereo = FloatArray(block * 2)
        val settingsKaraoke = DspSettings(
            captureSource = CaptureSource.PHONE_MIC,
            processingMode = ProcessingMode.KARAOKE,
            fidelityMode = AudioFidelityMode.HIFI_STEREO,
            vocalProfile = VocalProfile.FLAT,
            eqGains = VocalProfile.FLAT.gainsDb,
            noiseReductionPercent = 80,
            micGainDb = 0f,
            voiceGainDb = 0f,
            feedbackGuardOverride = true,
        )
        val proc = DspProcessor(maxBlockFrames = block)
        var inSq = 0.0
        var outSq = 0.0
        for (b in 0 until 100) { // ~267 ms sustained 2.2 kHz vocal note
            val note = FloatArray(block) { i ->
                val t = (b * block + i) / sr.toDouble()
                (0.25 * sin(2.0 * PI * 2200.0 * t)).toFloat()
            }
            proc.processBlock(note, block, outStereo, settingsKaraoke, CaptureSource.PHONE_MIC, true, sr)
            if (b >= 80) {
                for (i in 0 until block) {
                    inSq += note[i].toDouble() * note[i].toDouble()
                    outSq += proc.processedMono[i].toDouble() * proc.processedMono[i].toDouble()
                }
            }
        }
        val lossDb = 10.0 * kotlin.math.log10(inSq / kotlin.math.max(1e-12, outSq))
        assertTrue("Expected sustained high singing note untouched in Karaoke mode, got loss=$lossDb dB", abs(lossDb) < 1.0)
    }

    @Test
    fun separateInputGainAndVoiceBoost_controlsHeadroomIndependentlyFromOutputBoost() {
        val sr = 48000
        val block = 128
        val outStereo = FloatArray(block * 2)
        val input = FloatArray(block) { i ->
            (0.04 * sin(2.0 * PI * 1000.0 * i / sr.toDouble())).toFloat()
        }

        // 1) Changing micGainDb (+12 -> 0 -> -6 dB) scales inputDb proportionally while voiceGainDb stays 0 dB
        val p12 = DspProcessor(maxBlockFrames = block)
        val m12 = p12.processBlock(
            inputMono = input,
            frameCount = block,
            outputStereoInterleaved = outStereo,
            settings = DspSettings(
                processingMode = ProcessingMode.UNPROCESSED,
                micGainDb = 12f,
                voiceGainDb = 0f,
                feedbackGuardOverride = true,
            ),
            captureSource = CaptureSource.PHONE_MIC,
            headphonesConnected = true,
            sampleRate = sr,
        )
        val p0 = DspProcessor(maxBlockFrames = block)
        val m0 = p0.processBlock(
            inputMono = input,
            frameCount = block,
            outputStereoInterleaved = outStereo,
            settings = DspSettings(
                processingMode = ProcessingMode.UNPROCESSED,
                micGainDb = 0f,
                voiceGainDb = 0f,
                feedbackGuardOverride = true,
            ),
            captureSource = CaptureSource.PHONE_MIC,
            headphonesConnected = true,
            sampleRate = sr,
        )
        val pMinus6 = DspProcessor(maxBlockFrames = block)
        val mMinus6 = pMinus6.processBlock(
            inputMono = input,
            frameCount = block,
            outputStereoInterleaved = outStereo,
            settings = DspSettings(
                processingMode = ProcessingMode.UNPROCESSED,
                micGainDb = -6f,
                voiceGainDb = 0f,
                feedbackGuardOverride = true,
            ),
            captureSource = CaptureSource.PHONE_MIC,
            headphonesConnected = true,
            sampleRate = sr,
        )
        assertEquals(12.0f, m12.inputDb - m0.inputDb, 0.3f)
        assertEquals(6.0f, m0.inputDb - mMinus6.inputDb, 0.3f)

        // 2) Raising voiceGainDb (0 -> +12 dB) with fixed micGainDb=0f boosts settled outputDb without moving inputDb
        val pBoost0 = DspProcessor(maxBlockFrames = block)
        val pBoost12 = DspProcessor(maxBlockFrames = block)
        var outBoost0Db = 0f
        var outBoost12Db = 0f
        var inBoost0Db = 0f
        var inBoost12Db = 0f
        val sBoost0 = DspSettings(
            processingMode = ProcessingMode.UNPROCESSED,
            micGainDb = 0f,
            voiceGainDb = 0f,
            feedbackGuardOverride = true,
        )
        val sBoost12 = sBoost0.copy(voiceGainDb = 12f)
        repeat(25) {
            val a = pBoost0.processBlock(input, block, outStereo, sBoost0, CaptureSource.PHONE_MIC, true, sr)
            val b = pBoost12.processBlock(input, block, outStereo, sBoost12, CaptureSource.PHONE_MIC, true, sr)
            inBoost0Db = a.inputDb
            inBoost12Db = b.inputDb
            outBoost0Db = a.outputDb
            outBoost12Db = b.outputDb
        }
        assertEquals(inBoost0Db, inBoost12Db, 0.05f)
        assertEquals(12.0f, outBoost12Db - outBoost0Db, 0.5f)

        // 3) Padding hot 0.8f signal with micGainDb=-6f keeps output unclipped in LOW_LATENCY
        val hotInput = FloatArray(block) { i ->
            (0.8f * sin(2.0 * PI * 1000.0 * i / sr.toDouble())).toFloat()
        }
        val pHot = DspProcessor(maxBlockFrames = block)
        val hotMetrics = pHot.processBlock(
            inputMono = hotInput,
            frameCount = block,
            outputStereoInterleaved = outStereo,
            settings = DspSettings(
                processingMode = ProcessingMode.LOW_LATENCY,
                vocalProfile = VocalProfile.FLAT,
                eqGains = VocalProfile.FLAT.gainsDb,
                noiseReductionPercent = 0,
                micGainDb = -6f,
                voiceGainDb = 0f,
                feedbackGuardOverride = true,
            ),
            captureSource = CaptureSource.PHONE_MIC,
            headphonesConnected = true,
            sampleRate = sr,
        )
        assertFalse("Expected padded hot signal not to clip", hotMetrics.isClipping)
        for (i in 0 until block) {
            assertTrue("Expected peak < 0.50, got ${pHot.processedMono[i]}", abs(pHot.processedMono[i]) < 0.50f)
        }

        // 4) Speaker Feedback Guard clamps excessive micGainDb even when voiceGainDb=0f
        val pGuard = DspProcessor(maxBlockFrames = block)
        val guardMetrics = pGuard.processBlock(
            inputMono = input,
            frameCount = block,
            outputStereoInterleaved = outStereo,
            settings = DspSettings(
                processingMode = ProcessingMode.LOW_LATENCY,
                micGainDb = 18f,
                voiceGainDb = 0f,
                feedbackGuardOverride = false,
            ),
            captureSource = CaptureSource.PHONE_MIC,
            headphonesConnected = false,
            sampleRate = sr,
        )
        assertTrue(guardMetrics.feedbackGuardClamped)
    }
}
