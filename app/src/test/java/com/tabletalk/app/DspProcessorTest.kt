package com.tabletalk.app

import com.tabletalk.app.audio.AncCalibrator
import com.tabletalk.app.audio.BiquadFilter
import com.tabletalk.app.audio.DspProcessor
import com.tabletalk.app.audio.TableTalkAec
import com.tabletalk.app.model.AncMode
import com.tabletalk.app.model.AudioFidelityMode
import com.tabletalk.app.model.CaptureSource
import com.tabletalk.app.model.DspSettings
import com.tabletalk.app.model.FilterType
import com.tabletalk.app.model.ProcessingMode
import com.tabletalk.app.model.VocalProfile
import com.tabletalk.app.model.VoipAecMode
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
            compressorPercent = 0,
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
            compressorPercent = 0,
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
            compressorPercent = 0,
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

    @Test
    fun ancPredictiveMode_cancelsMultiHarmonicCabinDroneAcross8msHeadphoneLatency() {
        val sr = 48000
        val block = 128
        val delaySamples = 384 // 8.0 ms headphone round-trip delay
        val totalBlocks = 300 // 0.8 s convergence
        val outStereo = FloatArray(block * 2)
        val proc = DspProcessor(maxBlockFrames = block)

        fun droneWave(sampleIndex: Int): Double {
            val t = sampleIndex / sr.toDouble()
            return 0.14 * sin(2.0 * PI * 60.0 * t) +
                0.09 * sin(2.0 * PI * 120.0 * t + 0.4) +
                0.06 * sin(2.0 * PI * 180.0 * t + 1.1)
        }

        val settings = DspSettings(
            processingMode = ProcessingMode.LOW_LATENCY,
            micGainDb = 0f,
            voiceGainDb = 0f,
            ancEnabled = true,
            ancMode = AncMode.PREDICTIVE,
            ancStrengthPercent = 50,
            ancDelayMs = 8.0f,
            ancPhaseDeg = 0f,
            ancCutoffHz = 360f,
            ancMuteVoice = true,
            feedbackGuardOverride = true,
        )

        var leakedSq = 0.0
        var residualSq = 0.0
        var lastAncLock = 0f

        for (b in 0 until totalBlocks) {
            val micIn = FloatArray(block) { i -> droneWave(b * block + i - delaySamples).toFloat() }
            val metrics = proc.processBlock(
                inputMono = micIn,
                frameCount = block,
                outputStereoInterleaved = outStereo,
                settings = settings,
                captureSource = CaptureSource.PHONE_MIC,
                headphonesConnected = true,
                sampleRate = sr,
            )
            lastAncLock = metrics.ancLockDb

            if (b >= totalBlocks - 60) {
                for (i in 0 until block) {
                    val leakedAtEar = droneWave(b * block + i)
                    val combined = leakedAtEar + proc.processedMono[i].toDouble()
                    leakedSq += leakedAtEar * leakedAtEar
                    residualSq += combined * combined
                }
            }
        }

        val cancellationDb = 10.0 * kotlin.math.log10(leakedSq / kotlin.math.max(1e-12, residualSq))
        assertTrue(
            "Expected >= 12.0 dB predictive ANC cancellation across 8 ms latency, got $cancellationDb dB",
            cancellationDb >= 12.0,
        )
        assertTrue(
            "Expected NLMS hum lock >= 10 dB, got $lastAncLock dB",
            lastAncLock >= 10.0f,
        )
    }

    @Test
    fun ancDirectModeAndPhaseTrim_cancelsBroadbandLowRumbleAndRotatesQuadraturePhase() {
        val sr = 48000
        val block = 128
        val outStereo = FloatArray(block * 2)

        // 1) Direct 0-ms broadband inversion cancels sub-80 Hz rumble
        val procDirect = DspProcessor(maxBlockFrames = block)
        val directSettings = DspSettings(
            processingMode = ProcessingMode.LOW_LATENCY,
            micGainDb = 0f,
            voiceGainDb = 0f,
            ancEnabled = true,
            ancMode = AncMode.DIRECT,
            ancStrengthPercent = 50,
            ancDelayMs = 0f,
            ancPhaseDeg = 0f,
            ancCutoffHz = 200f,
            ancMuteVoice = true,
            feedbackGuardOverride = true,
        )
        var rumbleSq = 0.0
        var residualSq = 0.0
        for (b in 0 until 80) {
            val input = FloatArray(block) { i ->
                val t = (b * block + i) / sr.toDouble()
                (0.12 * sin(2.0 * PI * 45.0 * t) +
                    0.09 * sin(2.0 * PI * 62.0 * t + 0.5) +
                    0.07 * sin(2.0 * PI * 75.0 * t + 1.3)).toFloat()
            }
            procDirect.processBlock(input, block, outStereo, directSettings, CaptureSource.PHONE_MIC, true, sr)
            if (b >= 60) {
                for (i in 0 until block) {
                    val x = input[i].toDouble()
                    val combined = x + procDirect.processedMono[i].toDouble()
                    rumbleSq += x * x
                    residualSq += combined * combined
                }
            }
        }
        val directCutDb = 10.0 * kotlin.math.log10(rumbleSq / kotlin.math.max(1e-12, residualSq))
        assertTrue(
            "Expected >= 10.0 dB Direct ANC low-rumble cancellation, got $directCutDb dB",
            directCutDb >= 10.0,
        )

        // 2) Quadrature Phase Trim: +90° orthogonal & +180° polarity inverted at fc ~ 120 Hz
        fun runToneWithPhase(phaseDeg: Float): FloatArray {
            val p = DspProcessor(maxBlockFrames = block)
            val s = directSettings.copy(ancCutoffHz = 260f, ancPhaseDeg = phaseDeg)
            val tail = FloatArray(block * 10)
            for (b in 0 until 60) {
                val tone = FloatArray(block) { i ->
                    val t = (b * block + i) / sr.toDouble()
                    (0.15 * sin(2.0 * PI * 120.0 * t)).toFloat()
                }
                p.processBlock(tone, block, outStereo, s, CaptureSource.PHONE_MIC, true, sr)
                if (b >= 50) {
                    System.arraycopy(p.processedMono, 0, tail, (b - 50) * block, block)
                }
            }
            return tail
        }

        val y0 = runToneWithPhase(0f)
        val y90 = runToneWithPhase(90f)
        val y180 = runToneWithPhase(180f)

        var p0 = 0.0; var p90 = 0.0; var p180 = 0.0
        var dot090 = 0.0; var dot0180 = 0.0
        for (i in y0.indices) {
            p0 += y0[i] * y0[i]
            p90 += y90[i] * y90[i]
            p180 += y180[i] * y180[i]
            dot090 += y0[i] * y90[i]
            dot0180 += y0[i] * y180[i]
        }
        val corr090 = dot090 / kotlin.math.sqrt(kotlin.math.max(1e-12, p0 * p90))
        val corr0180 = dot0180 / kotlin.math.sqrt(kotlin.math.max(1e-12, p0 * p180))
        val rmsDiff090Db = kotlin.math.abs(10.0 * kotlin.math.log10(p90 / kotlin.math.max(1e-12, p0)))

        assertTrue("Expected |corr(0°, 90°)| < 0.15, got $corr090", abs(corr090) < 0.15)
        assertTrue("Expected unity amplitude across quadrature trim, diff=$rmsDiff090Db dB", rmsDiff090Db < 0.5)
        assertTrue("Expected corr(0°, 180°) < -0.95, got $corr0180", corr0180 < -0.95)
    }

    @Test
    fun ancHybridWithVoice_preservesSpeechWhileCancellingHumAndRespectsSpeakerGuard() {
        val sr = 48000
        val block = 128
        val outStereo = FloatArray(block * 2)

        val procAncOn = DspProcessor(maxBlockFrames = block)
        val procAncOff = DspProcessor(maxBlockFrames = block)

        val baseSettings = DspSettings(
            processingMode = ProcessingMode.LOW_LATENCY,
            fidelityMode = AudioFidelityMode.SPEECH_FAST,
            vocalProfile = VocalProfile.CONFERENCE,
            eqGains = VocalProfile.CONFERENCE.gainsDb,
            noiseReductionPercent = 65,
            micGainDb = 0f,
            voiceGainDb = 0f,
            ancEnabled = true,
            ancMode = AncMode.HYBRID,
            ancStrengthPercent = 50,
            ancDelayMs = 0f,
            ancCutoffHz = 260f,
            ancMuteVoice = false,
            feedbackGuardOverride = true,
        )
        val offSettings = baseSettings.copy(ancEnabled = false)

        var humInSq = 0.0
        var cH = 0.0
        var sH = 0.0
        var speechOffSq = 0.0
        var speechOnSq = 0.0
        var measureSamples = 0

        // Blocks 150..199 = 50 * 128 = 6400 samples = 8 exact 60 Hz cycles at 48 kHz
        for (b in 0 until 200) {
            val hum = DoubleArray(block)
            val mix = FloatArray(block) { i ->
                val t = (b * block + i) / sr.toDouble()
                val mod = 0.5 + 0.5 * sin(2.0 * PI * 4.0 * t)
                val h = 0.12 * sin(2.0 * PI * 60.0 * t)
                val sp = 0.08 * mod * sin(2.0 * PI * 1200.0 * t)
                hum[i] = h
                (h + sp).toFloat()
            }
            procAncOn.processBlock(mix, block, outStereo, baseSettings, CaptureSource.PHONE_MIC, true, sr)
            procAncOff.processBlock(mix, block, outStereo, offSettings, CaptureSource.PHONE_MIC, true, sr)

            if (b >= 150) {
                var cSoff = 0.0; var sSoff = 0.0
                var cSon = 0.0; var sSon = 0.0
                for (i in 0 until block) {
                    val t = (b * block + i) / sr.toDouble()
                    val combinedHum = hum[i] + procAncOn.processedMono[i].toDouble()
                    val cosH = kotlin.math.cos(2.0 * PI * 60.0 * t)
                    val sinH = sin(2.0 * PI * 60.0 * t)
                    humInSq += hum[i] * hum[i]
                    cH += combinedHum * cosH; sH += combinedHum * sinH
                    measureSamples++

                    val cosS = kotlin.math.cos(2.0 * PI * 1200.0 * t)
                    val sinS = sin(2.0 * PI * 1200.0 * t)
                    val yOff = procAncOff.processedMono[i].toDouble()
                    val yOn = procAncOn.processedMono[i].toDouble()
                    cSoff += yOff * cosS; sSoff += yOff * sinS
                    cSon += yOn * cosS; sSon += yOn * sinS
                }
                speechOffSq += cSoff * cSoff + sSoff * sSoff
                speechOnSq += cSon * cSon + sSon * sSon
            }
        }

        val humResidualSq = (2.0 / measureSamples) * (cH * cH + sH * sH)
        val humCutDb = 10.0 * kotlin.math.log10(humInSq / kotlin.math.max(1e-12, humResidualSq))
        val speechDiffDb = abs(10.0 * kotlin.math.log10(speechOnSq / kotlin.math.max(1e-12, speechOffSq)))
        assertTrue("Expected >= 10 dB 60 Hz hum cancellation in Hybrid ANC, got $humCutDb dB", humCutDb >= 10.0)
        assertTrue("Expected 1.2 kHz speech untouched (< 2 dB diff), got $speechDiffDb dB", speechDiffDb < 2.0)

        // Speaker safety guard must mute ANC
        val pSpeaker = DspProcessor(maxBlockFrames = block)
        val spkMetrics = pSpeaker.processBlock(
            inputMono = FloatArray(block) { i -> (0.12 * sin(2.0 * PI * 60.0 * i / sr.toDouble())).toFloat() },
            frameCount = block,
            outputStereoInterleaved = outStereo,
            settings = baseSettings.copy(ancMuteVoice = true, feedbackGuardOverride = false),
            captureSource = CaptureSource.PHONE_MIC,
            headphonesConnected = false,
            sampleRate = sr,
        )
        assertEquals(0f, spkMetrics.ancLockDb, 1e-4f)
        for (i in 0 until block) {
            assertEquals("Expected ANC muted on phone/tablet speaker", 0f, pSpeaker.processedMono[i], 1e-5f)
        }
    }

    @Test
    fun spikeCompressor_clampsSuddenNoiseSpikeFastAndRecoversWithoutDuckingSpeech() {
        val sr = 48000
        val block = 128
        val outStereo = FloatArray(block * 2)

        data class SpikeResult(
            val leadingPeak: Float,
            val settledPeak: Float,
            val maxGr: Float,
            val tailRms: Float,
        )

        fun runSpikeScenario(compPercent: Int): SpikeResult {
            val proc = DspProcessor(maxBlockFrames = block)
            val settings = DspSettings(
                processingMode = ProcessingMode.LOW_LATENCY,
                fidelityMode = AudioFidelityMode.HIFI_STEREO,
                vocalProfile = VocalProfile.FLAT,
                eqGains = VocalProfile.FLAT.gainsDb,
                noiseReductionPercent = 0,
                compressorPercent = compPercent,
                micGainDb = 0f,
                voiceGainDb = 0f,
                feedbackGuardOverride = true,
            )

            var leadingPeak = 0f
            var settledPeak = 0f
            var maxSpikeGr = 0f
            var tailSq = 0.0
            var tailCount = 0

            val totalBlocks = 40 // 12 steady speech + 3 sudden spike + 25 steady speech (~107 ms)
            for (b in 0 until totalBlocks) {
                val isSpike = b in 12..14
                val amp = if (isSpike) 0.70 else 0.10
                val freq = if (isSpike) 2400.0 else 1000.0
                val buf = FloatArray(block) { i ->
                    val t = (b * block + i) / sr.toDouble()
                    (amp * sin(2.0 * PI * freq * t)).toFloat()
                }
                val metrics = proc.processBlock(
                    inputMono = buf,
                    frameCount = block,
                    outputStereoInterleaved = outStereo,
                    settings = settings,
                    captureSource = CaptureSource.PHONE_MIC,
                    headphonesConnected = true,
                    sampleRate = sr,
                )
                if (isSpike) {
                    if (metrics.compGainReductionDb > maxSpikeGr) maxSpikeGr = metrics.compGainReductionDb
                    for (i in 0 until block) {
                        val a = abs(proc.processedMono[i])
                        if (a > leadingPeak) leadingPeak = a
                        if (b >= 13 && a > settledPeak) settledPeak = a
                    }
                } else if (b >= 35) {
                    for (i in 0 until block) {
                        val s = proc.processedMono[i].toDouble()
                        tailSq += s * s
                        tailCount++
                    }
                }
            }
            val tailRms = kotlin.math.sqrt(tailSq / kotlin.math.max(1, tailCount)).toFloat()
            return SpikeResult(leadingPeak, settledPeak, maxSpikeGr, tailRms)
        }

        val res0 = runSpikeScenario(0)
        val res40 = runSpikeScenario(40)
        val res85 = runSpikeScenario(85)

        assertEquals(0f, res0.maxGr, 1e-4f)
        assertTrue(
            "Expected monotonic settled spike peak reduction (0%=${res0.settledPeak}, 40%=${res40.settledPeak}, 85%=${res85.settledPeak})",
            res85.settledPeak < res40.settledPeak && res40.settledPeak < res0.settledPeak,
        )
        val leadingCutDb = 20.0 * kotlin.math.log10(res0.leadingPeak.toDouble() / kotlin.math.max(1e-6, res85.leadingPeak.toDouble()))
        assertTrue("Expected >= 4.5 dB immediate 0.10 ms leading-edge spike shaving at 85%, got $leadingCutDb dB", leadingCutDb >= 4.5)
        val settledCutDb = 20.0 * kotlin.math.log10(res0.settledPeak.toDouble() / kotlin.math.max(1e-6, res85.settledPeak.toDouble()))
        assertTrue("Expected >= 10.0 dB settled spike peak clamping at 85%, got $settledCutDb dB", settledCutDb >= 10.0)
        assertTrue("Expected reported compGainReductionDb >= 10.0 dB, got ${res85.maxGr} dB", res85.maxGr >= 10.0f)

        val recoveryDiffDb = abs(20.0 * kotlin.math.log10(res85.tailRms.toDouble() / kotlin.math.max(1e-6, res0.tailRms.toDouble())))
        assertTrue(
            "Expected post-spike speech recovery within 1.5 dB of un-compressed, got $recoveryDiffDb dB",
            recoveryDiffDb < 1.5,
        )
    }

    @Test
    fun ancFxNlmsCalibration_outperformsUncalibratedNlmsOnDispersiveEarbud() {
        val sr = 48000
        val block = 128
        val outStereo = FloatArray(block * 2)

        // Simulated non-ANC earbud acoustic path: 4.0 ms latency + 95 Hz high-pass resonance + 180 Hz all-pass phase shift
        fun simulateEarbudPlant(input: FloatArray): FloatArray {
            val delaySamples = (0.0040f * sr).toInt()
            val ring = FloatArray(delaySamples + 1)
            var idx = 0
            val hp = BiquadFilter().apply { configure(FilterType.HIGHPASS, 95.0, sr.toDouble(), q = 1.35) }
            val ap = BiquadFilter().apply { configure(FilterType.ALLPASS, 180.0, sr.toDouble(), q = 1.1) }
            val out = FloatArray(input.size)
            for (i in input.indices) {
                ring[idx] = input[i]
                val delayed = ring[(idx + 1) % ring.size]
                idx = (idx + 1) % ring.size
                out[i] = ap.process(hp.process(delayed)) * 0.85f
            }
            return out
        }

        val chirp = AncCalibrator.generateLogChirp(sr)
        val recordedChirp = simulateEarbudPlant(chirp)
        val calRes = AncCalibrator.estimateSecondaryPath(recordedChirp, chirp, sr, cutoffHz = 400f)
        assertTrue("Expected calibration to succeed: ${calRes.exceptionOrNull()}", calRes.isSuccess)
        val cal = calRes.getOrThrow()
        assertEquals(32, cal.secondaryIr.size)

        // Generate 3.0 seconds of 85 + 170 + 255 Hz engine/HVAC drone
        val totalSamples = sr * 3
        val drone = FloatArray(totalSamples) { i ->
            val t = i.toDouble() / sr
            (0.14 * sin(2.0 * PI * 85.0 * t) +
                0.09 * sin(2.0 * PI * 170.0 * t) +
                0.05 * sin(2.0 * PI * 255.0 * t)).toFloat()
        }

        fun runAncWithPlant(calibrated: Boolean): Double {
            val proc = DspProcessor(maxBlockFrames = block)
            val settings = DspSettings(
                processingMode = ProcessingMode.LOW_LATENCY,
                fidelityMode = AudioFidelityMode.HIFI_STEREO,
                noiseReductionPercent = 65,
                compressorPercent = 0,
                micGainDb = 0f,
                voiceGainDb = 0f,
                ancEnabled = true,
                ancMode = AncMode.PREDICTIVE,
                ancStrengthPercent = 50,
                ancDelayMs = if (calibrated) cal.measuredDelayMs else 0f,
                ancPhaseDeg = 0f,
                ancCutoffHz = 400f,
                ancMuteVoice = true,
                ancCalibrated = calibrated,
                ancSecondaryIr = if (calibrated) cal.secondaryIr else AncCalibrator.defaultSecondaryIr(),
                feedbackGuardOverride = true,
            )
            val antiNoise = FloatArray(totalSamples)
            var pos = 0
            val chunk = FloatArray(block)
            while (pos < totalSamples) {
                val n = kotlin.math.min(block, totalSamples - pos)
                System.arraycopy(drone, pos, chunk, 0, n)
                if (n < block) chunk.fill(0f, n, block)
                proc.processBlock(chunk, n, outStereo, settings, CaptureSource.PHONE_MIC, true, sr)
                System.arraycopy(proc.processedMono, 0, antiNoise, pos, n)
                pos += n
            }
            val atEar = simulateEarbudPlant(antiNoise)
            val startEval = (totalSamples * 2) / 3
            var inSq = 0.0
            var errSq = 0.0
            for (i in startEval until totalSamples) {
                val d = drone[i].toDouble()
                val e = d + atEar[i].toDouble()
                inSq += d * d
                errSq += e * e
            }
            return 10.0 * kotlin.math.log10(inSq / kotlin.math.max(1e-12, errSq))
        }

        val uncalDb = runAncWithPlant(calibrated = false)
        val calDb = runAncWithPlant(calibrated = true)
        val gainOverUncalDb = calDb - uncalDb
        assertTrue(
            "Expected >= 8.0 dB deeper cancellation with calibrated FxNLMS than uncalibrated NLMS (uncal=$uncalDb dB, cal=$calDb dB, gain=$gainOverUncalDb dB)",
            gainOverUncalDb >= 8.0,
        )
    }

    @Test
    fun multibandWdrcLimiter_clamps5kHzClinkWithoutDuckingSimultaneous1200HzSpeech() {
        val sr = 48000
        val block = 128
        val outStereo = FloatArray(block * 2)

        fun measureSimultaneousClink(compPercent: Int): Pair<Double, Double> {
            val proc = DspProcessor(maxBlockFrames = block)
            val settings = DspSettings(
                processingMode = ProcessingMode.LOW_LATENCY,
                fidelityMode = AudioFidelityMode.HIFI_STEREO,
                vocalProfile = VocalProfile.FLAT,
                eqGains = VocalProfile.FLAT.gainsDb,
                noiseReductionPercent = 0,
                compressorPercent = compPercent,
                micGainDb = 0f,
                voiceGainDb = 0f,
                feedbackGuardOverride = true,
            )
            var speechSq = 0.0
            var clinkSq = 0.0
            // 20 blocks warm-up of 1.2 kHz speech + 20 blocks with 5 kHz silverware clink superimposed
            for (b in 0 until 40) {
                val hasClink = b >= 20
                val inBuf = FloatArray(block) { i ->
                    val t = (b * block + i) / sr.toDouble()
                    val speech = 0.10 * sin(2.0 * PI * 1200.0 * t)
                    val clink = if (hasClink) 0.70 * sin(2.0 * PI * 5000.0 * t) else 0.0
                    (speech + clink).toFloat()
                }
                proc.processBlock(inBuf, block, outStereo, settings, CaptureSource.PHONE_MIC, true, sr)
                if (b in 25 until 35) {
                    var c1 = 0.0; var s1 = 0.0
                    var c5 = 0.0; var s5 = 0.0
                    for (i in 0 until block) {
                        val t = (b * block + i) / sr.toDouble()
                        val y = proc.processedMono[i].toDouble()
                        c1 += y * kotlin.math.cos(2.0 * PI * 1200.0 * t)
                        s1 += y * sin(2.0 * PI * 1200.0 * t)
                        c5 += y * kotlin.math.cos(2.0 * PI * 5000.0 * t)
                        s5 += y * sin(2.0 * PI * 5000.0 * t)
                    }
                    speechSq += c1 * c1 + s1 * s1
                    clinkSq += c5 * c5 + s5 * s5
                }
            }
            return speechSq to clinkSq
        }

        val (spOff, clOff) = measureSimultaneousClink(0)
        val (spOn, clOn) = measureSimultaneousClink(85)
        val clinkCutDb = 10.0 * kotlin.math.log10(clOff / kotlin.math.max(1e-12, clOn))
        val speechDipDb = abs(10.0 * kotlin.math.log10(spOff / kotlin.math.max(1e-12, spOn)))
        assertTrue("Expected >= 10.0 dB 5 kHz spike clamp, got $clinkCutDb dB", clinkCutDb >= 10.0)
        assertTrue("Expected < 0.6 dB dip on simultaneous 1.2 kHz speech, got $speechDipDb dB", speechDipDb < 0.6)

        // Verify optional WDRC lifts quiet -42 dBFS 2.5 kHz consonant speech by >= +2.5 dB
        fun runQuietSpeech(wdrc: Boolean): Double {
            val proc = DspProcessor(maxBlockFrames = block)
            val settings = DspSettings(
                processingMode = ProcessingMode.LOW_LATENCY,
                fidelityMode = AudioFidelityMode.HIFI_STEREO,
                vocalProfile = VocalProfile.FLAT,
                eqGains = VocalProfile.FLAT.gainsDb,
                noiseReductionPercent = 0,
                compressorPercent = 0,
                wdrcEnabled = wdrc,
                micGainDb = 0f,
                voiceGainDb = 0f,
                feedbackGuardOverride = true,
            )
            var outSq = 0.0
            for (b in 0 until 120) {
                val buf = FloatArray(block) { i ->
                    val t = (b * block + i) / sr.toDouble()
                    val mod = 0.4 + 0.6 * sin(2.0 * PI * 4.0 * t)
                    (0.012 * mod * sin(2.0 * PI * 2500.0 * t)).toFloat()
                }
                proc.processBlock(buf, block, outStereo, settings, CaptureSource.PHONE_MIC, true, sr)
                if (b >= 90) {
                    for (i in 0 until block) {
                        val y = proc.processedMono[i].toDouble()
                        outSq += y * y
                    }
                }
            }
            return outSq
        }
        val wdrcGainDb = 10.0 * kotlin.math.log10(runQuietSpeech(true) / kotlin.math.max(1e-12, runQuietSpeech(false)))
        assertTrue("Expected WDRC soft-speech lift >= 2.5 dB at -42 dBFS, got $wdrcGainDb dB", wdrcGainDb >= 2.5)
    }

    @Test
    fun perEarAudiogramEq_shapesLeftAndRightChannelsIndependently() {
        val sr = 48000
        val block = 128
        val outStereo = FloatArray(block * 2)
        val proc = DspProcessor(maxBlockFrames = block)
        val settings = DspSettings(
            processingMode = ProcessingMode.LOW_LATENCY,
            fidelityMode = AudioFidelityMode.HIFI_STEREO,
            vocalProfile = VocalProfile.CUSTOM,
            eqGains = listOf(0f, 0f, 0f, 0f, 9f, 0f),
            perEarEqEnabled = true,
            rightEqGains = listOf(0f, 0f, 0f, 0f, -9f, 0f),
            noiseReductionPercent = 0,
            compressorPercent = 0,
            micGainDb = 0f,
            voiceGainDb = 0f,
            feedbackGuardOverride = true,
        )

        var leftSq = 0.0
        var rightSq = 0.0
        for (b in 0 until 40) {
            val buf = FloatArray(block) { i ->
                val t = (b * block + i) / sr.toDouble()
                (0.08 * sin(2.0 * PI * 2500.0 * t)).toFloat()
            }
            proc.processBlock(buf, block, outStereo, settings, CaptureSource.PHONE_MIC, true, sr)
            if (b >= 25) {
                for (i in 0 until block) {
                    val l = outStereo[i * 2].toDouble()
                    val r = outStereo[i * 2 + 1].toDouble()
                    leftSq += l * l
                    rightSq += r * r
                }
            }
        }
        val diffDb = 10.0 * kotlin.math.log10(leftSq / kotlin.math.max(1e-12, rightSq))
        assertTrue("Expected independent L/R EQ difference >= 14.0 dB at 2.5 kHz, got $diffDb dB", diffDb >= 14.0)
    }

    @Test
    fun neuralFocusMode_isolatesTargetVoiceFromCompetingTalkerUnder10msLag() {
        val sr = 48000
        val block = 128
        val outStereo = FloatArray(block * 2)

        // 1. Verify algorithmic group delay <= 480 samples (<= 10.0 ms @ 48 kHz)
        val lagProc = DspProcessor(maxBlockFrames = block)
        val lagSettings = DspSettings(
            processingMode = ProcessingMode.NEURAL_FOCUS,
            fidelityMode = AudioFidelityMode.HIFI_STEREO,
            vocalProfile = VocalProfile.FLAT,
            eqGains = VocalProfile.FLAT.gainsDb,
            noiseReductionPercent = 0,
            compressorPercent = 0,
            neuralVoiceLock = false,
            micGainDb = 0f,
            voiceGainDb = 0f,
            feedbackGuardOverride = true,
        )
        val impulseTotal = 1024
        val impOut = FloatArray(impulseTotal)
        var cursor = 0
        for (b in 0 until impulseTotal / block) {
            val inBuf = FloatArray(block) { i -> if (b == 0 && i == 20) 0.5f else 0f }
            lagProc.processBlock(inBuf, block, outStereo, lagSettings, CaptureSource.PHONE_MIC, true, sr)
            System.arraycopy(lagProc.processedMono, 0, impOut, cursor, block)
            cursor += block
        }
        var peakIdx = 0
        var peakVal = 0f
        for (i in impOut.indices) {
            if (abs(impOut[i]) > peakVal) {
                peakVal = abs(impOut[i])
                peakIdx = i
            }
        }
        val lagSamples = peakIdx - 20
        assertTrue("Expected NEURAL_FOCUS peak impulse lag in [128..480] samples, got $lagSamples", lagSamples in 128..480)

        // 2. Verify F0* pitch lock boosts 135 Hz foreground talker vs 215 Hz competing talker by >= +6.0 dB SIR
        val focusProc = DspProcessor(maxBlockFrames = block)
        val focusSettings = DspSettings(
            processingMode = ProcessingMode.NEURAL_FOCUS,
            fidelityMode = AudioFidelityMode.HIFI_STEREO,
            vocalProfile = VocalProfile.FLAT,
            eqGains = VocalProfile.FLAT.gainsDb,
            noiseReductionPercent = 85,
            compressorPercent = 0,
            neuralVoiceLock = true,
            micGainDb = 0f,
            voiceGainDb = 0f,
            feedbackGuardOverride = true,
        )

        fun synthHarmonicTalker(t: Double, f0: Double, maxHarm: Int, env: Double): Double {
            var s = 0.0
            for (h in 1..maxHarm) {
                s += (1.0 / (0.6 + 0.35 * h)) * sin(2.0 * PI * (f0 * h) * t)
            }
            return env * 0.055 * s
        }

        fun dftToneEnergy(buf: List<Double>, freqHz: Double): Double {
            var c = 0.0
            var s = 0.0
            for (i in buf.indices) {
                val ph = 2.0 * PI * freqHz * i / sr.toDouble()
                c += buf[i] * kotlin.math.cos(ph)
                s += buf[i] * sin(ph)
            }
            return c * c + s * s
        }

        val targetHarmFreqs = doubleArrayOf(270.0, 405.0, 540.0, 810.0, 945.0, 1080.0, 1215.0)
        val interfHarmFreqs = doubleArrayOf(215.0, 430.0, 645.0, 860.0, 1290.0, 1505.0, 1720.0)

        val mixIn = ArrayList<Double>(24000)
        val mixOut = ArrayList<Double>(24000)
        val totalBlocks = (sr / block) // 1.0 second total: 0..0.35s foreground target alone, 0.35..1.0s both talkers
        val lockBlocks = (0.35 * sr / block).toInt()
        for (b in 0 until totalBlocks) {
            val inBuf = FloatArray(block) { i ->
                val idx = b * block + i
                val t = idx / sr.toDouble()
                val modT = 0.65 + 0.35 * sin(2.0 * PI * 3.5 * t)
                val target = synthHarmonicTalker(t, 135.0, 10, modT)
                val interf = if (b >= lockBlocks) synthHarmonicTalker(t, 215.0, 9, 0.70 + 0.30 * sin(2.0 * PI * 4.2 * t + 1.1)) else 0.0
                (target + interf).toFloat()
            }
            focusProc.processBlock(inBuf, block, outStereo, focusSettings, CaptureSource.PHONE_MIC, true, sr)
            if (b >= lockBlocks + 16) {
                for (i in 0 until block) {
                    mixIn.add(inBuf[i].toDouble())
                    mixOut.add(focusProc.processedMono[i].toDouble())
                }
            }
        }

        val inTarget = targetHarmFreqs.sumOf { dftToneEnergy(mixIn, it) }
        val inInterf = interfHarmFreqs.sumOf { dftToneEnergy(mixIn, it) }
        val outTarget = targetHarmFreqs.sumOf { dftToneEnergy(mixOut, it) }
        val outInterf = interfHarmFreqs.sumOf { dftToneEnergy(mixOut, it) }

        val inSirDb = 10.0 * kotlin.math.log10(inTarget / kotlin.math.max(1e-12, inInterf))
        val outSirDb = 10.0 * kotlin.math.log10(outTarget / kotlin.math.max(1e-12, outInterf))
        val sirGainDb = outSirDb - inSirDb
        assertTrue(
            "Expected NEURAL_FOCUS + F0* pitch lock SIR gain >= +6.0 dB vs competing 215 Hz talker, got $sirGainDb dB (in=$inSirDb, out=$outSirDb)",
            sirGainDb >= 6.0,
        )
    }

    @Test
    fun stereoBeamformer_preservesOnAxisSpeechAndNullsOffAxisInterferer() {
        val sr = 48000
        val frames = 16384
        val proc = DspProcessor(maxBlockFrames = frames)

        // 1. On-axis target speech (L == R) must pass within +-0.5 dB
        val onAxis = FloatArray(frames) { i ->
            val t = i / sr.toDouble()
            (0.15 * sin(2.0 * PI * 650.0 * t) + 0.08 * sin(2.0 * PI * 1400.0 * t)).toFloat()
        }
        val monoOnAxis = FloatArray(frames)
        proc.processStereoInputToMono(onAxis, onAxis, monoOnAxis, frames, beamformingEnabled = true)
        var inOnSq = 0.0
        var outOnSq = 0.0
        for (i in 4096 until frames) {
            inOnSq += onAxis[i] * onAxis[i]
            outOnSq += monoOnAxis[i] * monoOnSqSafe(monoOnAxis[i])
        }
        val onDiffDb = abs(10.0 * kotlin.math.log10(inOnSq / kotlin.math.max(1e-12, outOnSq)))
        assertTrue("Expected on-axis signal within +-0.5 dB, got $onDiffDb dB", onDiffDb <= 0.5)

        // 2. Off-axis interferer (3-sample TDOA + head shadow between L and R)
        val offSrc = FloatArray(frames) { i ->
            val t = i / sr.toDouble()
            (0.20 * sin(2.0 * PI * 900.0 * t) + 0.14 * sin(2.0 * PI * 1750.0 * t)).toFloat()
        }
        val offRight = FloatArray(frames) { i -> if (i >= 3) (0.85f * offSrc[i - 3]) else 0f }
        val unbeamformed = FloatArray(frames)
        val beamformed = FloatArray(frames)
        proc.processStereoInputToMono(offSrc, offRight, unbeamformed, frames, beamformingEnabled = false)
        proc.reset()
        proc.processStereoInputToMono(offSrc, offRight, beamformed, frames, beamformingEnabled = true)

        var unSq = 0.0
        var bmSq = 0.0
        for (i in 8192 until frames) {
            unSq += unbeamformed[i] * unbeamformed[i]
            bmSq += beamformed[i] * beamformed[i]
        }
        val offNullDb = 10.0 * kotlin.math.log10(unSq / kotlin.math.max(1e-12, bmSq))
        assertTrue("Expected off-axis sidelobe cancellation >= 8.0 dB, got $offNullDb dB", offNullDb >= 8.0)
    }

    private fun monoOnSqSafe(v: Float): Double = v.toDouble()

    @Test
    fun voipSpeakerphoneAec_achieves18dBErleAndPreservesDoubleTalk() {
        val sr = 48000
        val block = 128
        val aec = TableTalkAec()

        fun synthRoomEcho(farHist: FloatArray, n: Int): Float {
            fun tap(d: Int): Float = if (n >= d) farHist[n - d] else 0f
            return 0.45f * tap(576) - 0.25f * tap(1152) + 0.16f * tap(1824) - 0.10f * tap(2496) + 0.06f * tap(3120)
        }

        var rng = 0x2468ACE1
        fun nextFloat(): Float {
            rng = rng * 1664525 + 1013904223
            return rng.toFloat() / 2147483648.0f
        }

        val convSamples = 57600
        val dtSamples = 19200
        val farHistory = FloatArray(convSamples + dtSamples)
        val echoHist = FloatArray(convSamples)
        val cleanedHist = FloatArray(convSamples)

        for (b in 0 until convSamples / block) {
            val farBlk = FloatArray(block)
            val micBlk = FloatArray(block)
            val outBlk = FloatArray(block)
            for (i in 0 until block) {
                val n = b * block + i
                val t = n / sr.toDouble()
                val env = (0.65 + 0.35 * sin(2.0 * PI * 3.1 * t)).toFloat()
                val far = env * (
                    0.14f * nextFloat() +
                        0.08f * sin(2.0 * PI * 380.0 * t).toFloat() +
                        0.06f * sin(2.0 * PI * 1450.0 * t).toFloat()
                    )
                farHistory[n] = far
                farBlk[i] = far
                micBlk[i] = synthRoomEcho(farHistory, n)
                echoHist[n] = micBlk[i]
            }
            aec.processBlock(farBlk, micBlk, outBlk, block, sr, true)
            for (i in 0 until block) {
                cleanedHist[b * block + i] = outBlk[i]
            }
        }

        var echoSq = 0.0
        var errSq = 0.0
        for (n in 40000 until convSamples) {
            val refEcho = echoHist[n - TableTalkAec.HOP_SIZE]
            val err = cleanedHist[n]
            echoSq += (refEcho * refEcho).toDouble()
            errSq += (err * err).toDouble()
        }
        val erleDb = 10.0 * kotlin.math.log10((echoSq + 1e-12) / (errSq + 1e-12))
        assertTrue("Expected Kotlin TableTalkAec ERLE >= 18 dB, got $erleDb dB (reported ${aec.erleDb})", erleDb >= 18.0 && aec.erleDb >= 18f)

        val dtNearRef = FloatArray(dtSamples)
        val dtCleaned = FloatArray(dtSamples)
        var sawDt = false
        for (b in 0 until dtSamples / block) {
            val farBlk = FloatArray(block)
            val micBlk = FloatArray(block)
            val outBlk = FloatArray(block)
            for (i in 0 until block) {
                val localN = b * block + i
                val n = convSamples + localN
                val t = n / sr.toDouble()
                val env = (0.65 + 0.35 * sin(2.0 * PI * 3.1 * t)).toFloat()
                val far = env * (
                    0.14f * nextFloat() +
                        0.08f * sin(2.0 * PI * 380.0 * t).toFloat() +
                        0.06f * sin(2.0 * PI * 1450.0 * t).toFloat()
                    )
                val near = (0.14 * sin(2.0 * PI * 1100.0 * t)).toFloat()
                farHistory[n] = far
                farBlk[i] = far
                micBlk[i] = synthRoomEcho(farHistory, n) + near
                dtNearRef[localN] = near
            }
            aec.processBlock(farBlk, micBlk, outBlk, block, sr, true)
            if (aec.isDoubleTalk) sawDt = true
            for (i in 0 until block) {
                dtCleaned[b * block + i] = outBlk[i]
            }
        }
        assertTrue("Expected TableTalkAec doubleTalk flag during simultaneous speech", sawDt)

        var refCos = 0.0
        var refSin = 0.0
        var outCos = 0.0
        var outSin = 0.0
        for (i in 4800 until dtSamples) {
            val ph = 2.0 * PI * 1100.0 * i / sr.toDouble()
            val c = kotlin.math.cos(ph)
            val s = sin(ph)
            refCos += dtNearRef[i - TableTalkAec.HOP_SIZE] * c
            refSin += dtNearRef[i - TableTalkAec.HOP_SIZE] * s
            outCos += dtCleaned[i] * c
            outSin += dtCleaned[i] * s
        }
        val dtRefEng = refCos * refCos + refSin * refSin
        val dtOutEng = outCos * outCos + outSin * outSin
        val distortionDb = abs(10.0 * kotlin.math.log10((dtOutEng + 1e-12) / (dtRefEng + 1e-12)))
        assertTrue("Expected double-talk 1.1 kHz distortion < 1.5 dB, got $distortionDb dB", distortionDb < 1.5)
    }

    @Test
    fun voipHeadphonesRoute_bypassesAecAndKeepsCleanNearEndTx() {
        val sr = 48000
        val block = 128
        val proc = DspProcessor(maxBlockFrames = block)
        val hpSettings = DspSettings(
            processingMode = ProcessingMode.LOW_LATENCY,
            noiseReductionPercent = 50,
            ancEnabled = true,
            ancStrengthPercent = 60,
            voipActive = true,
            voipAecMode = VoipAecMode.AUTO_BY_ROUTE,
            voipMixGainDb = 0f,
            voipLocalMonitorEnabled = true,
        )
        val outStereo = FloatArray(block * 2)
        val farBlk = FloatArray(block)
        val inBlk = FloatArray(block)
        val txBlk = FloatArray(block)
        val txHist = ArrayList<Float>()
        val monOnL = ArrayList<Float>()
        val monOffL = ArrayList<Float>()
        var lastErle = -1f

        for (b in 0 until 80) {
            for (i in 0 until block) {
                val t = (b * block + i) / sr.toDouble()
                inBlk[i] = (0.08 * sin(2.0 * PI * 1000.0 * t)).toFloat()
                farBlk[i] = (0.12 * sin(2.0 * PI * 450.0 * t)).toFloat()
            }
            val s = if (b < 40) hpSettings else hpSettings.copy(voipLocalMonitorEnabled = false)
            val metrics = proc.processBlock(
                inputMono = inBlk,
                frameCount = block,
                outputStereoInterleaved = outStereo,
                settings = s,
                captureSource = CaptureSource.PHONE_MIC,
                headphonesConnected = true,
                sampleRate = sr,
                voipFarEndMono = farBlk,
                voipNearEndTxOut = txBlk,
            )
            lastErle = metrics.aecErleDb
            for (i in 0 until block) {
                if (b in 20 until 40) {
                    txHist.add(txBlk[i])
                    monOnL.add(outStereo[i * 2])
                } else if (b >= 55) {
                    monOffL.add(outStereo[i * 2])
                }
            }
        }

        fun toneEng(samples: List<Float>, freqHz: Double): Double {
            var c = 0.0
            var s = 0.0
            for (i in samples.indices) {
                val ph = 2.0 * PI * freqHz * i / sr.toDouble()
                c += samples[i] * kotlin.math.cos(ph)
                s += samples[i] * sin(ph)
            }
            return c * c + s * s
        }

        assertEquals(0f, lastErle, 0.001f)
        val txNear = toneEng(txHist, 1000.0)
        val txBleed = toneEng(txHist, 450.0)
        val spkOnNear = toneEng(monOnL, 1000.0)
        val spkOffNear = toneEng(monOffL, 1000.0)
        val spkOffFar = toneEng(monOffL, 450.0)
        assertTrue("Expected clean TX near voice with negligible far bleed", txNear > 100.0 * txBleed)
        assertTrue("Expected local monitor mute to suppress 1 kHz monitor while keeping 450 Hz VoIP", spkOffNear * 16.0 < spkOnNear && spkOffFar > 10.0)
    }
}
