package com.tabletalk.app

import com.tabletalk.app.network.TableJsonObj
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TableJsonTest {
    @Test
    fun jsonRoundTrip_parsesNestedRoomStateAndEscapesStrings() {
        val raw = """
            {
              "type": "room:state",
              "room": {
                "roomCode": "A9K2",
                "hostId": "c1",
                "hostName": "Jeremy \"Main\" Mic",
                "streamCodec": "adpcm",
                "processingMode": "low_latency",
                "audioFidelityMode": "speech_fast",
                "streamingActive": true,
                "participants": [
                  {"id": "c1", "name": "Host", "role": "host", "headphoneLabel": "USB-C", "isMuted": false, "rttMs": 14},
                  {"id": "c2", "name": "Guest", "role": "listener", "headphoneLabel": "AirPods", "isMuted": true, "rttMs": null}
                ]
              }
            }
        """.trimIndent()

        val root = TableJsonObj.parseObject(raw)
        assertEquals("room:state", root.optString("type"))
        val room = root.optObj("room")!!
        assertEquals("A9K2", room.optString("roomCode"))
        assertEquals("Jeremy \"Main\" Mic", room.optString("hostName"))
        assertTrue(room.optBoolean("streamingActive"))
        val parts = room.optArr("participants")!!
        assertEquals(2, parts.length())
        assertEquals(14, parts.getObj(0).optInt("rttMs"))
        assertFalse(parts.getObj(0).isNull("rttMs"))
        assertTrue(parts.getObj(1).isNull("rttMs"))
        assertTrue(parts.getObj(1).optBoolean("isMuted"))

        val out = TableJsonObj()
            .put("type", "ping")
            .put("clientTs", 1730000000123L)
            .toJsonString()
        val reparsed = TableJsonObj.parseObject(out)
        assertEquals("ping", reparsed.optString("type"))
        assertEquals(1730000000123L, reparsed.optLong("clientTs"))
    }
}
