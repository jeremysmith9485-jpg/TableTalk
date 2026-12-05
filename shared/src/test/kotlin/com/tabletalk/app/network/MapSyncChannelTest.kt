package com.tabletalk.app.network

import com.tabletalk.app.model.CanvasTheme
import com.tabletalk.app.model.GridSpec
import com.tabletalk.app.model.GridType
import com.tabletalk.app.model.MapBackgroundMode
import com.tabletalk.app.model.MapTool
import com.tabletalk.app.model.NormalizedPoint
import com.tabletalk.app.model.PeerRole
import com.tabletalk.app.model.StrokeKind
import com.tabletalk.app.model.VectorStroke
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MapSyncChannelTest {

    private class VirtualMapMesh {
        val channels = LinkedHashMap<String, MapSyncChannel>()
        val sentLog = ArrayList<Triple<String, String, String>>() // fromPeer, channel, payload

        fun attach(peerId: String, channel: MapSyncChannel) {
            channels[peerId] = channel
            channel.transport = object : MapDataChannelTransport {
                override fun sendDataToPeer(targetPeerId: String, channelLabel: String, payload: String): Boolean {
                    sentLog.add(Triple(peerId, channelLabel, payload))
                    val target = channels[targetPeerId] ?: return false
                    target.onDataChannelMessage(peerId, channelLabel, payload)
                    return true
                }

                override fun broadcastData(channelLabel: String, payload: String): Int {
                    sentLog.add(Triple(peerId, channelLabel, payload))
                    var count = 0
                    for ((otherId, target) in channels) {
                        if (otherId == peerId) continue
                        target.onDataChannelMessage(peerId, channelLabel, payload)
                        count++
                    }
                    return count
                }
            }
        }

        fun connectPair(peerA: String, peerB: String) {
            channels[peerA]?.onDataChannelOpen(peerB, VoipMeshCoordinator.MAP_EPHEMERAL_CHANNEL)
            channels[peerB]?.onDataChannelOpen(peerA, VoipMeshCoordinator.MAP_EPHEMERAL_CHANNEL)
            channels[peerA]?.onDataChannelOpen(peerB, VoipMeshCoordinator.MAP_STATE_CHANNEL)
            channels[peerB]?.onDataChannelOpen(peerA, VoipMeshCoordinator.MAP_STATE_CHANNEL)
        }
    }

    @Test
    fun ephemeralPointer30HzThrottleUnorderedDropAndPingRippleLifecycle() {
        var nowMs = 10_000L
        val gm = MapSyncChannel(clockMs = { nowMs })
        val p1 = MapSyncChannel(clockMs = { nowMs })
        val mesh = VirtualMapMesh()
        mesh.attach("gm", gm)
        mesh.attach("p1", p1)

        gm.updateRoomContext(true, "gm", "GM Alice", PeerRole.GM, "gm", allowPlayersToDraw = false)
        p1.updateRoomContext(true, "p1", "Player Bob", PeerRole.PLAYER, "gm", allowPlayersToDraw = false)
        // Player defaults to Pointer Mode
        assertEquals(MapTool.POINTER, p1.state.value.activeTool)
        mesh.connectPair("gm", "p1")

        // Measure in-memory LAN-like pointer sync latency < 40 ms + 30 Hz (33 ms) throttling
        val t0Ns = System.nanoTime()
        p1.publishLocalPointer(0.20f, 0.30f, active = true)
        val syncElapsedMs = (System.nanoTime() - t0Ns) / 1_000_000.0
        assertTrue("Expected pointer sync < 40 ms, got $syncElapsedMs ms", syncElapsedMs < 40.0)

        val ptrOnGm = gm.state.value.remotePointers["p1"]
        assertNotNull(ptrOnGm)
        assertEquals("Player Bob", ptrOnGm!!.displayName)
        assertEquals(0.20f, ptrOnGm.x, 0.001f)
        assertEquals(0.30f, ptrOnGm.y, 0.001f)

        // 10 ms later (< 33 ms): throttled out so no extra packet emitted
        nowMs = 10_010L
        val countBefore = mesh.sentLog.count { it.first == "p1" && it.second == VoipMeshCoordinator.MAP_EPHEMERAL_CHANNEL }
        p1.publishLocalPointer(0.25f, 0.35f, active = true)
        val countAfterThrottle = mesh.sentLog.count { it.first == "p1" && it.second == VoipMeshCoordinator.MAP_EPHEMERAL_CHANNEL }
        assertEquals(countBefore, countAfterThrottle)

        // 35 ms later (>= 33 ms): allowed -> updates pointer to seq=2
        nowMs = 10_035L
        p1.publishLocalPointer(0.55f, 0.65f, active = true)
        assertEquals(0.55f, gm.state.value.remotePointers["p1"]!!.x, 0.001f)

        // Simulated out-of-order delayed seq=1 UDP/SCTP packet must NOT regress GM's cursor
        gm.onDataChannelMessage(
            peerId = "p1",
            channelLabel = VoipMeshCoordinator.MAP_EPHEMERAL_CHANNEL,
            payload = """{"t":"ptr","pid":"p1","n":"Player Bob","x":0.10,"y":0.10,"c":4293870660,"a":true,"seq":1,"ts":10000}""",
        )
        assertEquals(0.55f, gm.state.value.remotePointers["p1"]!!.x, 0.001f)

        // Emit tap-to-ping ripple and verify 1.8 s expiry + 3.0 s idle pointer cleanup
        nowMs = 10_050L
        p1.publishPing(0.60f, 0.40f)
        assertEquals(1, gm.state.value.activePings.size)
        assertEquals(0.60f, gm.state.value.activePings[0].x, 0.001f)

        nowMs = 11_700L
        gm.pruneExpired(nowMs)
        assertEquals(1, gm.state.value.activePings.size)

        nowMs = 11_900L // > 1800 ms after ping, < 3000 ms after pointer update (10_035)
        gm.pruneExpired(nowMs)
        assertEquals(0, gm.state.value.activePings.size)
        assertNotNull(gm.state.value.remotePointers["p1"])

        nowMs = 13_100L // > 3000 ms after last pointer update
        gm.pruneExpired(nowMs)
        assertNull(gm.state.value.remotePointers["p1"])
    }

    @Test
    fun lateJoinerHydratesFullSnapshotAndSyncsUndoEraseWithPermissions() {
        val gm = MapSyncChannel()
        val p1 = MapSyncChannel()
        val late = MapSyncChannel()
        val mesh = VirtualMapMesh()
        mesh.attach("gm", gm)
        mesh.attach("p1", p1)

        gm.updateRoomContext(true, "gm", "GM", PeerRole.GM, "gm", allowPlayersToDraw = false)
        p1.updateRoomContext(true, "p1", "Player 1", PeerRole.PLAYER, "gm", allowPlayersToDraw = false)
        mesh.connectPair("gm", "p1")

        // GM launches 16x12 Dark Slate Pointy Hex map + draws 2 strokes
        val hexSpec = GridSpec(
            type = GridType.HEX_POINTY,
            columns = 16,
            rows = 12,
            canvasTheme = CanvasTheme.DARK_SLATE,
        )
        gm.applyQuickMap(hexSpec)
        val gmStroke1 = VectorStroke(
            id = "gm-wall-1",
            authorPeerId = "gm",
            kind = StrokeKind.LINE,
            colorArgb = 0xFFF8FAFCL,
            points = listOf(NormalizedPoint(0.2f, 0.2f), NormalizedPoint(0.6f, 0.2f)),
        )
        val gmStroke2 = VectorStroke(
            id = "gm-wall-2",
            authorPeerId = "gm",
            kind = StrokeKind.FREEHAND,
            colorArgb = 0xFFEF4444L,
            points = listOf(NormalizedPoint(0.3f, 0.4f), NormalizedPoint(0.4f, 0.5f)),
        )
        gm.commitStroke(gmStroke1)
        gm.commitStroke(gmStroke2)

        assertEquals(GridType.HEX_POINTY, p1.state.value.gridSpec.type)
        assertEquals(16, p1.state.value.gridSpec.columns)
        assertEquals(2, p1.state.value.strokes.size)

        // Late joiner connects later and receives full state via snap:req / snap:full
        mesh.attach("late", late)
        late.updateRoomContext(true, "late", "Late Player", PeerRole.PLAYER, "gm", allowPlayersToDraw = false)
        mesh.connectPair("gm", "late")
        mesh.connectPair("p1", "late")

        assertEquals(GridType.HEX_POINTY, late.state.value.gridSpec.type)
        assertEquals(CanvasTheme.DARK_SLATE, late.state.value.gridSpec.canvasTheme)
        assertEquals(MapTool.POINTER, late.state.value.activeTool)
        assertEquals(listOf("gm-wall-1", "gm-wall-2"), late.state.value.strokes.map { it.id })

        // While locked, spoofed player stroke:add is rejected on GM/late
        gm.onDataChannelMessage(
            peerId = "p1",
            channelLabel = VoipMeshCoordinator.MAP_STATE_CHANNEL,
            payload = """{"t":"stroke:add","v":99,"stroke":{"id":"spoof","authorPeerId":"p1","kind":"freehand","colorArgb":4293870660,"widthNorm":0.004,"points":[{"x":0.5,"y":0.5}],"createdAtMs":1}}""",
        )
        assertFalse(gm.state.value.strokes.any { it.id == "spoof" })

        // Unlock drawing for players; p1 commits stroke, then undoes and redoes across peers
        gm.updateRoomContext(true, "gm", "GM", PeerRole.GM, "gm", allowPlayersToDraw = true)
        p1.updateRoomContext(true, "p1", "Player 1", PeerRole.PLAYER, "gm", allowPlayersToDraw = true)
        late.updateRoomContext(true, "late", "Late Player", PeerRole.PLAYER, "gm", allowPlayersToDraw = true)

        val p1Stroke = VectorStroke(
            id = "p1-aoe",
            authorPeerId = "p1",
            kind = StrokeKind.CIRCLE_AOE,
            colorArgb = 0xFF3B82F6L,
            points = listOf(NormalizedPoint(0.5f, 0.5f), NormalizedPoint(0.6f, 0.5f)),
        )
        p1.commitStroke(p1Stroke)
        assertEquals(3, gm.state.value.strokes.size)
        assertEquals(3, late.state.value.strokes.size)

        // p1 cannot delete GM's wall remotely, even when unlocked
        gm.onDataChannelMessage(
            peerId = "p1",
            channelLabel = VoipMeshCoordinator.MAP_STATE_CHANNEL,
            payload = """{"t":"stroke:remove","v":100,"ids":["gm-wall-1"]}""",
        )
        assertTrue(gm.state.value.strokes.any { it.id == "gm-wall-1" })

        // Synchronized undo & redo of p1's stroke
        p1.undo()
        assertEquals(2, p1.state.value.strokes.size)
        assertEquals(2, gm.state.value.strokes.size)
        assertEquals(2, late.state.value.strokes.size)

        p1.redo()
        assertEquals(3, p1.state.value.strokes.size)
        assertEquals(3, gm.state.value.strokes.size)
        assertEquals(3, late.state.value.strokes.size)

        // GM undo removes GM's stroke everywhere
        gm.undo()
        assertEquals(listOf("gm-wall-1", "p1-aoe"), gm.state.value.strokes.map { it.id })
        assertEquals(listOf("gm-wall-1", "p1-aoe"), p1.state.value.strokes.map { it.id })
        assertEquals(listOf("gm-wall-1", "p1-aoe"), late.state.value.strokes.map { it.id })
    }
}
