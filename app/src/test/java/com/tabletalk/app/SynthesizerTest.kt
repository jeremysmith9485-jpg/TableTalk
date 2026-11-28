package com.tabletalk.app

import com.tabletalk.app.audio.ChimeSynthesizer
import com.tabletalk.app.audio.RoomSimSynthesizer
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class SynthesizerTest {

    @Test
    fun roomSimSynthesizer_generatesBoundedNonSilentAudio() {
        val synth = RoomSimSynthesizer()
        val buf = FloatArray(1024)
        synth.fillBlock(buf, 1024, 48000)

        var maxAbs = 0f
        for (s in buf) {
            assertFalse(s.isNaN())
            assertTrue(abs(s) <= 0.96f)
            if (abs(s) > maxAbs) maxAbs = abs(s)
        }
        assertTrue("Expected audible room simulation signal", maxAbs > 0.01f)
    }

    @Test
    fun chimeSynthesizer_mixesBoundedArpeggioWhenTriggered() {
        val chime = ChimeSynthesizer()
        chime.trigger()
        val buf = FloatArray(2048)
        chime.mixInto(buf, 2048, 48000)

        var maxAbs = 0f
        for (s in buf) {
            assertFalse(s.isNaN())
            assertTrue(abs(s) <= 0.98f)
            if (abs(s) > maxAbs) maxAbs = abs(s)
        }
        assertTrue("Expected audible chime signal", maxAbs > 0.05f)
    }
}
