package com.tabletalk.app.network

import com.tabletalk.app.model.GridCell
import com.tabletalk.app.model.GridSpec
import com.tabletalk.app.model.MapBackgroundMode
import com.tabletalk.app.model.MapCanvasCodec
import com.tabletalk.app.model.MapCanvasState
import com.tabletalk.app.model.MapHistoryAction
import com.tabletalk.app.model.MapInkPalette
import com.tabletalk.app.model.MapPingRipple
import com.tabletalk.app.model.MapTool
import com.tabletalk.app.model.MapWhiteboardEngine
import com.tabletalk.app.model.PeerColorPalette
import com.tabletalk.app.model.PeerRole
import com.tabletalk.app.model.RemotePointer
import com.tabletalk.app.model.VectorStroke
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID
import kotlin.math.abs

/**
 * Dual-DataChannel battlemap synchronizer:
 * - Unreliable unordered `map-ephemeral`: `30 Hz` throttled laser cursors + `1.8 s` tap-to-ping rings.
 * - Reliable ordered `map-state`: `GridSpec`, stroke add/remove/undo/redo/clear deltas, and
 *   automatic `snap:req` / `snap:full` hydration for late joiners.
 */
class MapSyncChannel(
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) : VoipDataChannelListener {

    companion object {
        const val POINTER_MIN_INTERVAL_MS = 33L
        const val PING_DURATION_MS = 1800L
        const val POINTER_STALE_MS = 3000L
    }

    @Volatile
    var transport: MapDataChannelTransport? = null

    private val lock = Any()
    private val _state = MutableStateFlow(MapCanvasState())
    val state: StateFlow<MapCanvasState> = _state.asStateFlow()

    private var inRoom = false
    private var localPeerId: String = "local"
    private var localDisplayName: String = "Player"
    private var localRole: PeerRole = PeerRole.GM
    private var hostPeerId: String? = null
    private var allowPlayersToDraw = false
    private var hydratedFromRemote = false
    private var localPointerSeq = 0L
    private var lastPointerSendMs = 0L

    fun updateRoomContext(
        inRoom: Boolean,
        localPeerId: String?,
        displayName: String,
        localRole: PeerRole,
        hostPeerId: String?,
        allowPlayersToDraw: Boolean,
    ) {
        synchronized(lock) {
            val wasInRoom = this.inRoom
            val prevHost = this.hostPeerId
            this.inRoom = inRoom
            this.localPeerId = localPeerId?.takeIf { it.isNotBlank() } ?: "local"
            this.localDisplayName = displayName.trim().ifEmpty { "Player" }
            this.localRole = localRole
            this.hostPeerId = hostPeerId?.takeIf { it.isNotBlank() }
            this.allowPlayersToDraw = allowPlayersToDraw

            if (!inRoom && wasInRoom) {
                hydratedFromRemote = false
                _state.value = _state.value.copy(
                    remotePointers = emptyMap(),
                    activePings = emptyList(),
                )
                return
            }

            if (inRoom && prevHost != this.hostPeerId && localRole == PeerRole.PLAYER && !_state.value.quickMapInitialized) {
                hydratedFromRemote = false
            }

            val canDraw = MapWhiteboardEngine.canDraw(inRoom = inRoom, localRole = localRole, allowPlayersToDraw = allowPlayersToDraw)
            if (!canDraw && _state.value.activeTool != MapTool.POINTER) {
                _state.value = _state.value.copy(activeTool = MapTool.POINTER)
            }
        }
    }

    fun resetRoomSession() {
        synchronized(lock) {
            inRoom = false
            localPeerId = "local"
            localRole = PeerRole.GM
            hostPeerId = null
            allowPlayersToDraw = false
            hydratedFromRemote = false
            localPointerSeq = 0L
            lastPointerSendMs = 0L
            _state.value = _state.value.copy(
                remotePointers = emptyMap(),
                activePings = emptyList(),
            )
        }
    }

    fun applyQuickMap(spec: GridSpec) {
        var outboundPayload: String? = null
        synchronized(lock) {
            val clamped = spec.clamped()
            val cur = _state.value
            val prevTheme = cur.gridSpec.canvasTheme
            val nextColor = if (cur.selectedColorArgb == prevTheme.primaryInkArgb) {
                clamped.canvasTheme.primaryInkArgb
            } else {
                cur.selectedColorArgb
            }
            val nextVer = cur.stateVersion + 1L
            val nextTool = if (!inRoom || localRole == PeerRole.GM) MapTool.FREEHAND else cur.activeTool
            _state.value = cur.copy(
                backgroundMode = MapBackgroundMode.WHITEBOARD_GRID,
                gridSpec = clamped,
                selectedColorArgb = nextColor,
                quickMapInitialized = true,
                highlightedCell = null,
                activeTool = nextTool,
                stateVersion = nextVer,
                lastExportStatus = null,
            )
            hydratedFromRemote = true
            if (inRoom && localRole == PeerRole.GM) {
                outboundPayload = encodeGridMessage(nextVer, MapBackgroundMode.WHITEBOARD_GRID, clamped)
            }
        }
        outboundPayload?.let { transport?.broadcastData(VoipMeshCoordinator.MAP_STATE_CHANNEL, it) }
    }

    fun setBackgroundMode(mode: MapBackgroundMode) {
        var outboundPayload: String? = null
        synchronized(lock) {
            val cur = _state.value
            val nextVer = cur.stateVersion + 1L
            _state.value = cur.copy(
                backgroundMode = mode,
                quickMapInitialized = true,
                stateVersion = nextVer,
                lastExportStatus = null,
            )
            if (inRoom && localRole == PeerRole.GM) {
                outboundPayload = encodeGridMessage(nextVer, mode, cur.gridSpec)
            }
        }
        outboundPayload?.let { transport?.broadcastData(VoipMeshCoordinator.MAP_STATE_CHANNEL, it) }
    }

    /**
     * Switches the local viewport to the shared room camera feed without broadcasting a GM grid
     * override, allowing any room participant (host or player) to view a remote Map Cam automatically.
     */
    fun showSharedCameraFeedLocally() {
        synchronized(lock) {
            val cur = _state.value
            if (cur.backgroundMode == MapBackgroundMode.CAMERA_FEED && cur.quickMapInitialized) return
            _state.value = cur.copy(
                backgroundMode = MapBackgroundMode.CAMERA_FEED,
                quickMapInitialized = true,
                lastExportStatus = null,
            )
        }
    }

    fun updateGridSpec(spec: GridSpec) {
        var outboundPayload: String? = null
        synchronized(lock) {
            val cur = _state.value
            val clamped = spec.clamped()
            val nextVer = cur.stateVersion + 1L
            _state.value = cur.copy(
                gridSpec = clamped,
                stateVersion = nextVer,
            )
            if (inRoom && localRole == PeerRole.GM) {
                outboundPayload = encodeGridMessage(nextVer, cur.backgroundMode, clamped)
            }
        }
        outboundPayload?.let { transport?.broadcastData(VoipMeshCoordinator.MAP_STATE_CHANNEL, it) }
    }

    fun selectCell(cell: GridCell?) {
        synchronized(lock) {
            _state.value = _state.value.copy(highlightedCell = cell)
        }
    }

    fun selectTool(tool: MapTool) {
        synchronized(lock) {
            val allowed = MapWhiteboardEngine.canDraw(inRoom = inRoom, localRole = localRole, allowPlayersToDraw = allowPlayersToDraw)
            _state.value = _state.value.copy(
                activeTool = MapWhiteboardEngine.effectiveTool(tool, allowed),
                lastExportStatus = null,
            )
        }
    }

    fun selectColor(colorArgb: Long) {
        synchronized(lock) {
            _state.value = _state.value.copy(
                selectedColorArgb = colorArgb,
                lastExportStatus = null,
            )
        }
    }

    fun cycleStrokeWidth() {
        synchronized(lock) {
            val presets = MapInkPalette.WIDTH_PRESETS
            val cur = _state.value.strokeWidthNorm
            val idx = presets.indexOfFirst { abs(it - cur) < 0.001f }
            val next = presets[(if (idx < 0) 1 else idx + 1) % presets.size]
            _state.value = _state.value.copy(strokeWidthNorm = next)
        }
    }

    fun toggleSnapToGrid() {
        synchronized(lock) {
            _state.value = _state.value.copy(snapToGrid = !_state.value.snapToGrid)
        }
    }

    fun setExportStatus(status: String?) {
        synchronized(lock) {
            _state.value = _state.value.copy(lastExportStatus = status)
        }
    }

    fun commitStroke(stroke: VectorStroke) {
        var outboundPayload: String? = null
        synchronized(lock) {
            val cur = _state.value
            val stamped = if (stroke.authorPeerId == "local" || stroke.authorPeerId.isBlank()) {
                stroke.copy(authorPeerId = localPeerId)
            } else {
                stroke
            }
            val next = MapWhiteboardEngine.commitStroke(
                state = cur,
                stroke = stamped,
                inRoom = inRoom,
                localRole = localRole,
                allowPlayersToDraw = allowPlayersToDraw,
            )
            if (next.strokes.size > cur.strokes.size) {
                val added = next.strokes.last()
                val nextVer = cur.stateVersion + 1L
                _state.value = next.copy(stateVersion = nextVer, lastExportStatus = null)
                hydratedFromRemote = true
                if (inRoom) {
                    outboundPayload = encodeStrokeAddMessage(nextVer, added)
                }
            }
        }
        outboundPayload?.let { transport?.broadcastData(VoipMeshCoordinator.MAP_STATE_CHANNEL, it) }
    }

    fun eraseStroke(strokeId: String) {
        var outboundPayload: String? = null
        synchronized(lock) {
            val cur = _state.value
            val next = MapWhiteboardEngine.eraseStroke(
                state = cur,
                strokeId = strokeId,
                inRoom = inRoom,
                localPeerId = localPeerId,
                localRole = localRole,
                allowPlayersToDraw = allowPlayersToDraw,
            )
            if (next.strokes.size < cur.strokes.size) {
                val nextVer = cur.stateVersion + 1L
                _state.value = next.copy(stateVersion = nextVer, lastExportStatus = null)
                if (inRoom) {
                    outboundPayload = encodeStrokeRemoveMessage(nextVer, listOf(strokeId))
                }
            }
        }
        outboundPayload?.let { transport?.broadcastData(VoipMeshCoordinator.MAP_STATE_CHANNEL, it) }
    }

    fun clearInk() {
        var outboundPayload: String? = null
        synchronized(lock) {
            val cur = _state.value
            val next = MapWhiteboardEngine.clearInk(
                state = cur,
                inRoom = inRoom,
                localPeerId = localPeerId,
                localRole = localRole,
                allowPlayersToDraw = allowPlayersToDraw,
            )
            if (next.strokes.size < cur.strokes.size) {
                val keptIds = next.strokes.map { it.id }.toSet()
                val removedIds = cur.strokes.filter { it.id !in keptIds }.map { it.id }
                val nextVer = cur.stateVersion + 1L
                _state.value = next.copy(stateVersion = nextVer, lastExportStatus = null)
                if (inRoom && removedIds.isNotEmpty()) {
                    outboundPayload = encodeStrokeRemoveMessage(nextVer, removedIds)
                }
            }
        }
        outboundPayload?.let { transport?.broadcastData(VoipMeshCoordinator.MAP_STATE_CHANNEL, it) }
    }

    fun undo() {
        var outboundPayload: String? = null
        synchronized(lock) {
            val cur = _state.value
            val action = cur.undoStack.lastOrNull() ?: return
            val next = MapWhiteboardEngine.undo(
                state = cur,
                inRoom = inRoom,
                localPeerId = localPeerId,
                localRole = localRole,
                allowPlayersToDraw = allowPlayersToDraw,
            )
            if (next !== cur && next.undoStack.size < cur.undoStack.size) {
                val nextVer = cur.stateVersion + 1L
                _state.value = next.copy(stateVersion = nextVer, lastExportStatus = null)
                if (inRoom) {
                    outboundPayload = when (action) {
                        is MapHistoryAction.AddStroke -> encodeStrokeRemoveMessage(nextVer, listOf(action.stroke.id))
                        is MapHistoryAction.RemoveStrokes -> encodeStrokeRestoreMessage(nextVer, action.strokes)
                    }
                }
            }
        }
        outboundPayload?.let { transport?.broadcastData(VoipMeshCoordinator.MAP_STATE_CHANNEL, it) }
    }

    fun redo() {
        var outboundPayload: String? = null
        synchronized(lock) {
            val cur = _state.value
            val action = cur.redoStack.lastOrNull() ?: return
            val next = MapWhiteboardEngine.redo(
                state = cur,
                inRoom = inRoom,
                localPeerId = localPeerId,
                localRole = localRole,
                allowPlayersToDraw = allowPlayersToDraw,
            )
            if (next !== cur && next.redoStack.size < cur.redoStack.size) {
                val nextVer = cur.stateVersion + 1L
                _state.value = next.copy(stateVersion = nextVer, lastExportStatus = null)
                if (inRoom) {
                    outboundPayload = when (action) {
                        is MapHistoryAction.AddStroke -> encodeStrokeRestoreMessage(nextVer, listOf(action.stroke))
                        is MapHistoryAction.RemoveStrokes -> encodeStrokeRemoveMessage(nextVer, action.strokes.map { it.id })
                    }
                }
            }
        }
        outboundPayload?.let { transport?.broadcastData(VoipMeshCoordinator.MAP_STATE_CHANNEL, it) }
    }

    fun publishLocalPointer(x: Float, y: Float, active: Boolean) {
        val cx = x.coerceIn(0f, 1f)
        val cy = y.coerceIn(0f, 1f)
        val now = clockMs()
        val payload: String? = synchronized(lock) {
            if (!inRoom) return
            if (active && (now - lastPointerSendMs) < POINTER_MIN_INTERVAL_MS) {
                return
            }
            lastPointerSendMs = now
            val seq = ++localPointerSeq
            val color = PeerColorPalette.colorForPeer(localPeerId)
            TableJsonObj()
                .put("t", "ptr")
                .put("pid", localPeerId)
                .put("n", localDisplayName)
                .put("x", cx.toDouble())
                .put("y", cy.toDouble())
                .put("c", color)
                .put("a", active)
                .put("seq", seq)
                .put("ts", now)
                .toString()
        }
        payload?.let { transport?.broadcastData(VoipMeshCoordinator.MAP_EPHEMERAL_CHANNEL, it) }
    }

    fun publishPing(x: Float, y: Float) {
        val cx = x.coerceIn(0f, 1f)
        val cy = y.coerceIn(0f, 1f)
        val now = clockMs()
        val pingId = UUID.randomUUID().toString()
        val payload: String? = synchronized(lock) {
            val color = PeerColorPalette.colorForPeer(localPeerId)
            val ripple = MapPingRipple(
                id = pingId,
                peerId = localPeerId,
                displayName = localDisplayName,
                x = cx,
                y = cy,
                colorArgb = color,
                createdAtMs = now,
            )
            val cur = _state.value
            val pruned = cur.activePings.filter { (now - it.createdAtMs) <= PING_DURATION_MS }
            _state.value = cur.copy(activePings = pruned + ripple)
            if (!inRoom) {
                null
            } else {
                TableJsonObj()
                    .put("t", "ping")
                    .put("id", pingId)
                    .put("pid", localPeerId)
                    .put("n", localDisplayName)
                    .put("x", cx.toDouble())
                    .put("y", cy.toDouble())
                    .put("c", color)
                    .put("ts", now)
                    .toString()
            }
        }
        payload?.let { transport?.broadcastData(VoipMeshCoordinator.MAP_EPHEMERAL_CHANNEL, it) }
    }

    fun pruneExpired(nowMs: Long = clockMs()) {
        synchronized(lock) {
            val cur = _state.value
            if (cur.activePings.isEmpty() && cur.remotePointers.isEmpty()) return
            val validPings = cur.activePings.filter { (nowMs - it.createdAtMs) in 0L..PING_DURATION_MS }
            val validPtrs = cur.remotePointers.filterValues { (nowMs - it.updatedAtMs) <= POINTER_STALE_MS }
            if (validPings.size != cur.activePings.size || validPtrs.size != cur.remotePointers.size) {
                _state.value = cur.copy(
                    activePings = validPings,
                    remotePointers = validPtrs,
                )
            }
        }
    }

    override fun onDataChannelOpen(peerId: String, channelLabel: String) {
        if (channelLabel != VoipMeshCoordinator.MAP_STATE_CHANNEL) return
        val outbound: String? = synchronized(lock) {
            if (!inRoom) return
            val cur = _state.value
            if (localRole == PeerRole.GM || cur.quickMapInitialized || cur.strokes.isNotEmpty()) {
                encodeFullSnapshotLocked(cur)
            } else {
                TableJsonObj()
                    .put("t", "snap:req")
                    .put("pid", localPeerId)
                    .toString()
            }
        }
        outbound?.let { transport?.sendDataToPeer(peerId, VoipMeshCoordinator.MAP_STATE_CHANNEL, it) }
    }

    override fun onPeerDisconnected(peerId: String) {
        synchronized(lock) {
            val cur = _state.value
            if (cur.remotePointers.containsKey(peerId)) {
                _state.value = cur.copy(remotePointers = cur.remotePointers - peerId)
            }
        }
    }

    override fun onDataChannelMessage(peerId: String, channelLabel: String, payload: String) {
        val json = runCatching { TableJsonObj.parseObject(payload) }.getOrNull() ?: return
        val type = json.optString("t", "")
        if (channelLabel == VoipMeshCoordinator.MAP_EPHEMERAL_CHANNEL) {
            handleEphemeralMessage(peerId, type, json)
        } else if (channelLabel == VoipMeshCoordinator.MAP_STATE_CHANNEL) {
            handleStateMessage(peerId, type, json)
        }
    }

    private fun handleEphemeralMessage(fromPeerId: String, type: String, json: TableJsonObj) {
        val now = clockMs()
        synchronized(lock) {
            val cur = _state.value
            when (type) {
                "ptr" -> {
                    val pid = json.optString("pid", "").ifBlank { fromPeerId }
                    if (pid == localPeerId) return
                    val seq = json.optLong("seq", 0L)
                    val existing = cur.remotePointers[pid]
                    if (existing != null && seq <= existing.seq && seq > 0L) {
                        return
                    }
                    val active = json.optBoolean("a", true)
                    if (!active) {
                        if (existing != null) {
                            _state.value = cur.copy(remotePointers = cur.remotePointers - pid)
                        }
                        return
                    }
                    val ptr = RemotePointer(
                        peerId = pid,
                        displayName = json.optString("n", existing?.displayName ?: "Player"),
                        x = json.optDouble("x", 0.5).toFloat().coerceIn(0f, 1f),
                        y = json.optDouble("y", 0.5).toFloat().coerceIn(0f, 1f),
                        colorArgb = json.optLong("c", PeerColorPalette.colorForPeer(pid)),
                        active = true,
                        updatedAtMs = now,
                        seq = seq,
                    )
                    _state.value = cur.copy(remotePointers = cur.remotePointers + (pid to ptr))
                }
                "ping" -> {
                    val id = json.optString("id", "").ifBlank { return }
                    val pid = json.optString("pid", "").ifBlank { fromPeerId }
                    if (cur.activePings.any { it.id == id }) return
                    val ripple = MapPingRipple(
                        id = id,
                        peerId = pid,
                        displayName = json.optString("n", "Player"),
                        x = json.optDouble("x", 0.5).toFloat().coerceIn(0f, 1f),
                        y = json.optDouble("y", 0.5).toFloat().coerceIn(0f, 1f),
                        colorArgb = json.optLong("c", PeerColorPalette.colorForPeer(pid)),
                        createdAtMs = now,
                    )
                    val pruned = cur.activePings.filter { (now - it.createdAtMs) <= PING_DURATION_MS }
                    _state.value = cur.copy(activePings = pruned + ripple)
                }
            }
        }
    }

    private fun handleStateMessage(fromPeerId: String, type: String, json: TableJsonObj) {
        var directReply: String? = null
        synchronized(lock) {
            val cur = _state.value
            val senderIsGm = hostPeerId == null || fromPeerId == hostPeerId
            when (type) {
                "snap:req" -> {
                    if (localRole == PeerRole.GM || cur.quickMapInitialized || cur.strokes.isNotEmpty()) {
                        directReply = encodeFullSnapshotLocked(cur)
                    }
                }
                "snap:full" -> {
                    if (!senderIsGm && hydratedFromRemote) return
                    val incomingVer = json.optLong("v", 0L)
                    if (hydratedFromRemote && incomingVer < cur.stateVersion) return
                    val mode = MapBackgroundMode.fromWire(json.optString("mode", MapBackgroundMode.WHITEBOARD_GRID.wireValue))
                    val spec = MapCanvasCodec.decodeGridSpec(json.optObj("spec"))
                    val strokes = decodeStrokeArray(json.optArr("strokes"))
                    _state.value = cur.copy(
                        backgroundMode = mode,
                        gridSpec = spec,
                        strokes = strokes,
                        quickMapInitialized = true,
                        undoStack = emptyList(),
                        redoStack = emptyList(),
                        stateVersion = maxOf(cur.stateVersion, incomingVer),
                        lastExportStatus = null,
                    )
                    hydratedFromRemote = true
                }
                "grid" -> {
                    if (!senderIsGm) return
                    val incomingVer = json.optLong("v", 0L)
                    val mode = MapBackgroundMode.fromWire(json.optString("mode", cur.backgroundMode.wireValue))
                    val spec = MapCanvasCodec.decodeGridSpec(json.optObj("spec"))
                    _state.value = cur.copy(
                        backgroundMode = mode,
                        gridSpec = spec,
                        quickMapInitialized = true,
                        stateVersion = maxOf(cur.stateVersion, incomingVer),
                    )
                    hydratedFromRemote = true
                }
                "stroke:add" -> {
                    val stroke = MapCanvasCodec.decodeStroke(json.optObj("stroke")) ?: return
                    val permitted = senderIsGm || (allowPlayersToDraw && stroke.authorPeerId == fromPeerId)
                    if (!permitted) return
                    val incomingVer = json.optLong("v", 0L)
                    if (cur.strokes.any { it.id == stroke.id }) return
                    _state.value = cur.copy(
                        strokes = cur.strokes + stroke,
                        quickMapInitialized = true,
                        stateVersion = maxOf(cur.stateVersion, incomingVer),
                    )
                    hydratedFromRemote = true
                }
                "stroke:restore" -> {
                    val restored = decodeStrokeArray(json.optArr("strokes"))
                    if (restored.isEmpty()) return
                    val permitted = senderIsGm || (allowPlayersToDraw && restored.all { it.authorPeerId == fromPeerId })
                    if (!permitted) return
                    val existing = cur.strokes.map { it.id }.toSet()
                    val toAdd = restored.filter { it.id !in existing }
                    if (toAdd.isEmpty()) return
                    val incomingVer = json.optLong("v", 0L)
                    _state.value = cur.copy(
                        strokes = cur.strokes + toAdd,
                        stateVersion = maxOf(cur.stateVersion, incomingVer),
                    )
                }
                "stroke:remove" -> {
                    val idsArr = json.optArr("ids") ?: return
                    val requestedIds = HashSet<String>(idsArr.length())
                    for (i in 0 until idsArr.length()) {
                        val s = idsArr.getRaw(i)?.toString().orEmpty()
                        if (s.isNotBlank()) requestedIds.add(s)
                    }
                    if (requestedIds.isEmpty()) return
                    val allowedIds = cur.strokes.filter { s ->
                        s.id in requestedIds && (senderIsGm || (allowPlayersToDraw && s.authorPeerId == fromPeerId))
                    }.map { it.id }.toSet()
                    if (allowedIds.isEmpty()) return
                    val incomingVer = json.optLong("v", 0L)
                    _state.value = cur.copy(
                        strokes = cur.strokes.filterNot { it.id in allowedIds },
                        stateVersion = maxOf(cur.stateVersion, incomingVer),
                    )
                }
            }
        }
        directReply?.let { transport?.sendDataToPeer(fromPeerId, VoipMeshCoordinator.MAP_STATE_CHANNEL, it) }
    }

    private fun decodeStrokeArray(arr: TableJsonArr?): List<VectorStroke> {
        if (arr == null) return emptyList()
        val list = ArrayList<VectorStroke>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.getRaw(i) as? TableJsonObj ?: continue
            MapCanvasCodec.decodeStroke(obj)?.let { list.add(it) }
        }
        return list
    }

    private fun encodeGridMessage(version: Long, mode: MapBackgroundMode, spec: GridSpec): String =
        TableJsonObj()
            .put("t", "grid")
            .put("v", version)
            .put("mode", mode.wireValue)
            .put("spec", MapCanvasCodec.encodeGridSpec(spec))
            .toString()

    private fun encodeStrokeAddMessage(version: Long, stroke: VectorStroke): String =
        TableJsonObj()
            .put("t", "stroke:add")
            .put("v", version)
            .put("stroke", MapCanvasCodec.encodeStroke(stroke))
            .toString()

    private fun encodeStrokeRestoreMessage(version: Long, strokes: List<VectorStroke>): String {
        val arr = TableJsonArr()
        for (s in strokes) {
            arr.add(MapCanvasCodec.encodeStroke(s))
        }
        return TableJsonObj()
            .put("t", "stroke:restore")
            .put("v", version)
            .put("strokes", arr)
            .toString()
    }

    private fun encodeStrokeRemoveMessage(version: Long, ids: List<String>): String {
        val arr = TableJsonArr()
        for (id in ids) {
            arr.add(id)
        }
        return TableJsonObj()
            .put("t", "stroke:remove")
            .put("v", version)
            .put("ids", arr)
            .toString()
    }

    private fun encodeFullSnapshotLocked(state: MapCanvasState): String {
        val strokesArr = TableJsonArr()
        for (s in state.strokes) {
            strokesArr.add(MapCanvasCodec.encodeStroke(s))
        }
        return TableJsonObj()
            .put("t", "snap:full")
            .put("v", state.stateVersion)
            .put("mode", state.backgroundMode.wireValue)
            .put("spec", MapCanvasCodec.encodeGridSpec(state.gridSpec))
            .put("strokes", strokesArr)
            .toString()
    }
}
