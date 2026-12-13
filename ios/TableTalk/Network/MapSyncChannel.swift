import Combine
import Foundation

/// Dual-DataChannel battlemap synchronizer mirroring `MapSyncChannel.kt`:
/// - Unreliable unordered `map-ephemeral`: `30 Hz` laser pointers + `1.8 s` expanding ping ripples.
/// - Reliable ordered `map-state`: `GridSpec`, stroke add/remove/undo/redo/clear deltas, and
///   automatic `snap:req` / `snap:full` hydration for late joiners.
final class MapSyncChannel: ObservableObject, VoipDataChannelListener {
    static let pointerMinIntervalMs: Int64 = 33
    static let pingDurationMs: Int64 = 1800
    static let pointerStaleMs: Int64 = 3000

    @Published private(set) var state = MapCanvasState()
    weak var transport: MapDataChannelTransport?

    private let lock = NSRecursiveLock()
    private var latestState = MapCanvasState()
    private var inRoom = false
    private var localPeerId = "local"
    private var localDisplayName = "Player"
    private var localRole: PeerRole = .gm
    private var hostPeerId: String? = nil
    private var allowPlayersToDraw = false
    private var hydratedFromRemote = false
    private var localPointerSeq: Int64 = 0
    private var lastPointerSendMs: Int64 = 0

    private static func nowMs() -> Int64 {
        Int64(Date().timeIntervalSince1970 * 1000.0)
    }

    private func publishStateLocked(_ next: MapCanvasState) {
        latestState = next
        if Thread.isMainThread {
            state = next
        } else {
            DispatchQueue.main.async {
                self.state = next
            }
        }
    }

    func updateRoomContext(
        inRoom: Bool,
        localPeerId: String?,
        displayName: String,
        localRole: PeerRole,
        hostPeerId: String?,
        allowPlayersToDraw: Bool
    ) {
        lock.lock()
        let wasInRoom = self.inRoom
        let prevHost = self.hostPeerId
        self.inRoom = inRoom
        self.localPeerId = (localPeerId?.isEmpty == false ? localPeerId! : "local")
        let trimmedName = displayName.trimmingCharacters(in: .whitespacesAndNewlines)
        self.localDisplayName = trimmedName.isEmpty ? "Player" : trimmedName
        self.localRole = localRole
        self.hostPeerId = (hostPeerId?.isEmpty == false ? hostPeerId : nil)
        self.allowPlayersToDraw = allowPlayersToDraw

        if !inRoom && wasInRoom {
            hydratedFromRemote = false
            var next = latestState
            next.remotePointers = [:]
            next.activePings = []
            publishStateLocked(next)
            lock.unlock()
            return
        }

        if inRoom && prevHost != self.hostPeerId && localRole == .player && !latestState.quickMapInitialized {
            hydratedFromRemote = false
        }

        let canDraw = MapWhiteboardEngine.canDraw(inRoom: inRoom, localRole: localRole, allowPlayersToDraw: allowPlayersToDraw)
        if !canDraw && latestState.activeTool != .pointer {
            var next = latestState
            next.activeTool = .pointer
            publishStateLocked(next)
        }
        lock.unlock()
    }

    func resetRoomSession() {
        lock.lock()
        inRoom = false
        localPeerId = "local"
        localRole = .gm
        hostPeerId = nil
        allowPlayersToDraw = false
        hydratedFromRemote = false
        localPointerSeq = 0
        lastPointerSendMs = 0
        var next = latestState
        next.remotePointers = [:]
        next.activePings = []
        publishStateLocked(next)
        lock.unlock()
    }

    func applyQuickMap(_ spec: GridSpec) {
        var outbound: String? = nil
        lock.lock()
        let clamped = spec.clamped()
        var next = latestState
        let prevTheme = next.gridSpec.canvasTheme
        if next.selectedColorArgb == prevTheme.primaryInkArgb {
            next.selectedColorArgb = clamped.canvasTheme.primaryInkArgb
        }
        next.backgroundMode = .whiteboardGrid
        next.gridSpec = clamped
        next.quickMapInitialized = true
        next.highlightedCell = nil
        if !inRoom || localRole == .gm {
            next.activeTool = .freehand
        }
        next.stateVersion += 1
        next.lastExportStatus = nil
        hydratedFromRemote = true
        publishStateLocked(next)
        if inRoom && localRole == .gm {
            outbound = encodeGridMessage(version: next.stateVersion, mode: .whiteboardGrid, spec: clamped)
        }
        lock.unlock()

        if let outbound {
            transport?.broadcastData(channelLabel: VoipMeshCoordinator.mapStateChannel, payload: outbound)
        }
    }

    func setBackgroundMode(_ mode: MapBackgroundMode) {
        var outbound: String? = nil
        lock.lock()
        var next = latestState
        next.backgroundMode = mode
        next.quickMapInitialized = true
        next.stateVersion += 1
        next.lastExportStatus = nil
        publishStateLocked(next)
        if inRoom && localRole == .gm {
            outbound = encodeGridMessage(version: next.stateVersion, mode: mode, spec: next.gridSpec)
        }
        lock.unlock()

        if let outbound {
            transport?.broadcastData(channelLabel: VoipMeshCoordinator.mapStateChannel, payload: outbound)
        }
    }

    func showSharedCameraFeedLocally() {
        lock.lock()
        var next = latestState
        if next.backgroundMode == .cameraFeed && next.quickMapInitialized {
            lock.unlock()
            return
        }
        next.backgroundMode = .cameraFeed
        next.quickMapInitialized = true
        next.lastExportStatus = nil
        publishStateLocked(next)
        lock.unlock()
    }

    func updateGridSpec(_ spec: GridSpec) {
        var outbound: String? = nil
        lock.lock()
        let clamped = spec.clamped()
        var next = latestState
        next.gridSpec = clamped
        next.stateVersion += 1
        publishStateLocked(next)
        if inRoom && localRole == .gm {
            outbound = encodeGridMessage(version: next.stateVersion, mode: next.backgroundMode, spec: clamped)
        }
        lock.unlock()

        if let outbound {
            transport?.broadcastData(channelLabel: VoipMeshCoordinator.mapStateChannel, payload: outbound)
        }
    }

    func selectCell(_ cell: GridCell?) {
        lock.lock()
        var next = latestState
        next.highlightedCell = cell
        publishStateLocked(next)
        lock.unlock()
    }

    func selectTool(_ tool: MapTool) {
        lock.lock()
        let allowed = MapWhiteboardEngine.canDraw(inRoom: inRoom, localRole: localRole, allowPlayersToDraw: allowPlayersToDraw)
        var next = latestState
        next.activeTool = MapWhiteboardEngine.effectiveTool(tool, canDraw: allowed)
        next.lastExportStatus = nil
        publishStateLocked(next)
        lock.unlock()
    }

    func selectColor(_ colorArgb: UInt64) {
        lock.lock()
        var next = latestState
        next.selectedColorArgb = colorArgb
        next.lastExportStatus = nil
        publishStateLocked(next)
        lock.unlock()
    }

    func cycleStrokeWidth() {
        lock.lock()
        let presets = MapInkPalette.widthPresets
        let cur = latestState.strokeWidthNorm
        let idx = presets.firstIndex { abs($0 - cur) < 0.001 } ?? 1
        var next = latestState
        next.strokeWidthNorm = presets[(idx + 1) % presets.count]
        publishStateLocked(next)
        lock.unlock()
    }

    func toggleSnapToGrid() {
        lock.lock()
        var next = latestState
        next.snapToGrid.toggle()
        publishStateLocked(next)
        lock.unlock()
    }

    func setExportStatus(_ status: String?) {
        lock.lock()
        var next = latestState
        next.lastExportStatus = status
        publishStateLocked(next)
        lock.unlock()
    }

    func commitStroke(_ stroke: VectorStroke) {
        var outbound: String? = nil
        lock.lock()
        let stamped: VectorStroke = (stroke.authorPeerId == "local" || stroke.authorPeerId.isEmpty)
            ? VectorStroke(
                id: stroke.id,
                authorPeerId: localPeerId,
                kind: stroke.kind,
                colorArgb: stroke.colorArgb,
                widthNorm: stroke.widthNorm,
                points: stroke.points,
                createdAtMs: stroke.createdAtMs
            )
            : stroke
        let cur = latestState
        var next = MapWhiteboardEngine.commitStroke(
            state: cur,
            stroke: stamped,
            inRoom: inRoom,
            localRole: localRole,
            allowPlayersToDraw: allowPlayersToDraw
        )
        if next.strokes.count > cur.strokes.count, let added = next.strokes.last {
            next.stateVersion = cur.stateVersion + 1
            next.lastExportStatus = nil
            hydratedFromRemote = true
            publishStateLocked(next)
            if inRoom {
                outbound = encodeStrokeAddMessage(version: next.stateVersion, stroke: added)
            }
        }
        lock.unlock()

        if let outbound {
            transport?.broadcastData(channelLabel: VoipMeshCoordinator.mapStateChannel, payload: outbound)
        }
    }

    func eraseStroke(_ strokeId: String) {
        var outbound: String? = nil
        lock.lock()
        let cur = latestState
        var next = MapWhiteboardEngine.eraseStroke(
            state: cur,
            strokeId: strokeId,
            inRoom: inRoom,
            localPeerId: localPeerId,
            localRole: localRole,
            allowPlayersToDraw: allowPlayersToDraw
        )
        if next.strokes.count < cur.strokes.count {
            next.stateVersion = cur.stateVersion + 1
            next.lastExportStatus = nil
            publishStateLocked(next)
            if inRoom {
                outbound = encodeStrokeRemoveMessage(version: next.stateVersion, ids: [strokeId])
            }
        }
        lock.unlock()

        if let outbound {
            transport?.broadcastData(channelLabel: VoipMeshCoordinator.mapStateChannel, payload: outbound)
        }
    }

    func clearInk() {
        var outbound: String? = nil
        lock.lock()
        let cur = latestState
        var next = MapWhiteboardEngine.clearInk(
            state: cur,
            inRoom: inRoom,
            localPeerId: localPeerId,
            localRole: localRole,
            allowPlayersToDraw: allowPlayersToDraw
        )
        if next.strokes.count < cur.strokes.count {
            let keptIds = Set(next.strokes.map(\.id))
            let removedIds = cur.strokes.filter { !keptIds.contains($0.id) }.map(\.id)
            next.stateVersion = cur.stateVersion + 1
            next.lastExportStatus = nil
            publishStateLocked(next)
            if inRoom && !removedIds.isEmpty {
                outbound = encodeStrokeRemoveMessage(version: next.stateVersion, ids: removedIds)
            }
        }
        lock.unlock()

        if let outbound {
            transport?.broadcastData(channelLabel: VoipMeshCoordinator.mapStateChannel, payload: outbound)
        }
    }

    func undo() {
        var outbound: String? = nil
        lock.lock()
        let cur = latestState
        guard let action = cur.undoStack.last else {
            lock.unlock()
            return
        }
        var next = MapWhiteboardEngine.undo(
            state: cur,
            inRoom: inRoom,
            localPeerId: localPeerId,
            localRole: localRole,
            allowPlayersToDraw: allowPlayersToDraw
        )
        if next.undoStack.count < cur.undoStack.count {
            next.stateVersion = cur.stateVersion + 1
            next.lastExportStatus = nil
            publishStateLocked(next)
            if inRoom {
                switch action {
                case .addStroke(let s):
                    outbound = encodeStrokeRemoveMessage(version: next.stateVersion, ids: [s.id])
                case .removeStrokes(let list):
                    outbound = encodeStrokeRestoreMessage(version: next.stateVersion, strokes: list)
                }
            }
        }
        lock.unlock()

        if let outbound {
            transport?.broadcastData(channelLabel: VoipMeshCoordinator.mapStateChannel, payload: outbound)
        }
    }

    func redo() {
        var outbound: String? = nil
        lock.lock()
        let cur = latestState
        guard let action = cur.redoStack.last else {
            lock.unlock()
            return
        }
        var next = MapWhiteboardEngine.redo(
            state: cur,
            inRoom: inRoom,
            localPeerId: localPeerId,
            localRole: localRole,
            allowPlayersToDraw: allowPlayersToDraw
        )
        if next.redoStack.count < cur.redoStack.count {
            next.stateVersion = cur.stateVersion + 1
            next.lastExportStatus = nil
            publishStateLocked(next)
            if inRoom {
                switch action {
                case .addStroke(let s):
                    outbound = encodeStrokeRestoreMessage(version: next.stateVersion, strokes: [s])
                case .removeStrokes(let list):
                    outbound = encodeStrokeRemoveMessage(version: next.stateVersion, ids: list.map(\.id))
                }
            }
        }
        lock.unlock()

        if let outbound {
            transport?.broadcastData(channelLabel: VoipMeshCoordinator.mapStateChannel, payload: outbound)
        }
    }

    func publishLocalPointer(x: Float, y: Float, active: Bool) {
        let cx = min(1.0, max(0.0, x))
        let cy = min(1.0, max(0.0, y))
        let now = Self.nowMs()
        lock.lock()
        guard inRoom else {
            lock.unlock()
            return
        }
        if active && (now - lastPointerSendMs) < Self.pointerMinIntervalMs {
            lock.unlock()
            return
        }
        lastPointerSendMs = now
        localPointerSeq += 1
        let seq = localPointerSeq
        let color = PeerColorPalette.colorForPeer(localPeerId)
        let msg: [String: Any] = [
            "t": "ptr",
            "pid": localPeerId,
            "n": localDisplayName,
            "x": Double(cx),
            "y": Double(cy),
            "c": Int64(bitPattern: color),
            "a": active,
            "seq": seq,
            "ts": now,
        ]
        let payload = Self.encodeJson(msg)
        lock.unlock()

        if let payload {
            transport?.broadcastData(channelLabel: VoipMeshCoordinator.mapEphemeralChannel, payload: payload)
        }
    }

    func publishPing(x: Float, y: Float) {
        let cx = min(1.0, max(0.0, x))
        let cy = min(1.0, max(0.0, y))
        let now = Self.nowMs()
        let pingId = UUID().uuidString

        lock.lock()
        let color = PeerColorPalette.colorForPeer(localPeerId)
        let ripple = MapPingRipple(
            id: pingId,
            peerId: localPeerId,
            displayName: localDisplayName,
            x: cx,
            y: cy,
            colorArgb: color,
            createdAtMs: now
        )
        var next = latestState
        next.activePings = next.activePings.filter { (now - $0.createdAtMs) <= Self.pingDurationMs } + [ripple]
        publishStateLocked(next)
        var outbound: String? = nil
        if inRoom {
            outbound = Self.encodeJson([
                "t": "ping",
                "id": pingId,
                "pid": localPeerId,
                "n": localDisplayName,
                "x": Double(cx),
                "y": Double(cy),
                "c": Int64(bitPattern: color),
                "ts": now,
            ])
        }
        lock.unlock()

        if let outbound {
            transport?.broadcastData(channelLabel: VoipMeshCoordinator.mapEphemeralChannel, payload: outbound)
        }
    }

    func pruneExpired(nowMs: Int64 = Int64(Date().timeIntervalSince1970 * 1000.0)) {
        lock.lock()
        let cur = latestState
        if cur.activePings.isEmpty && cur.remotePointers.isEmpty {
            lock.unlock()
            return
        }
        let validPings = cur.activePings.filter {
            let age = nowMs - $0.createdAtMs
            return age >= 0 && age <= Self.pingDurationMs
        }
        let validPtrs = cur.remotePointers.filter { (nowMs - $0.value.updatedAtMs) <= Self.pointerStaleMs }
        if validPings.count != cur.activePings.count || validPtrs.count != cur.remotePointers.count {
            var next = cur
            next.activePings = validPings
            next.remotePointers = validPtrs
            publishStateLocked(next)
        }
        lock.unlock()
    }

    func onDataChannelOpen(peerId: String, channelLabel: String) {
        guard channelLabel == VoipMeshCoordinator.mapStateChannel else { return }
        lock.lock()
        guard inRoom else {
            lock.unlock()
            return
        }
        let cur = latestState
        let outbound: String?
        if localRole == .gm || cur.quickMapInitialized || !cur.strokes.isEmpty {
            outbound = encodeFullSnapshotLocked(cur)
        } else {
            outbound = Self.encodeJson([
                "t": "snap:req",
                "pid": localPeerId,
            ])
        }
        lock.unlock()

        if let outbound {
            transport?.sendDataToPeer(peerId: peerId, channelLabel: VoipMeshCoordinator.mapStateChannel, payload: outbound)
        }
    }

    func onPeerDisconnected(peerId: String) {
        lock.lock()
        if latestState.remotePointers[peerId] != nil {
            var next = latestState
            next.remotePointers.removeValue(forKey: peerId)
            publishStateLocked(next)
        }
        lock.unlock()
    }

    func onDataChannelMessage(peerId: String, channelLabel: String, payload: String) {
        guard let data = payload.data(using: .utf8),
              let json = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
              let type = json["t"] as? String else {
            return
        }
        if channelLabel == VoipMeshCoordinator.mapEphemeralChannel {
            handleEphemeralMessage(fromPeerId: peerId, type: type, json: json)
        } else if channelLabel == VoipMeshCoordinator.mapStateChannel {
            handleStateMessage(fromPeerId: peerId, type: type, json: json)
        }
    }

    private func handleEphemeralMessage(fromPeerId: String, type: String, json: [String: Any]) {
        let now = Self.nowMs()
        lock.lock()
        var cur = latestState
        switch type {
        case "ptr":
            let pidRaw = json["pid"] as? String ?? ""
            let pid = pidRaw.isEmpty ? fromPeerId : pidRaw
            if pid == localPeerId {
                lock.unlock()
                return
            }
            let seq = (json["seq"] as? NSNumber)?.int64Value ?? 0
            let existing = cur.remotePointers[pid]
            if let existing, seq > 0 && seq <= existing.seq {
                lock.unlock()
                return
            }
            let active = json["a"] as? Bool ?? true
            if !active {
                if existing != nil {
                    cur.remotePointers.removeValue(forKey: pid)
                    publishStateLocked(cur)
                }
                lock.unlock()
                return
            }
            let colorNum = (json["c"] as? NSNumber)?.int64Value
            let colorArgb = colorNum.map { UInt64(bitPattern: $0) } ?? PeerColorPalette.colorForPeer(pid)
            let ptr = RemotePointer(
                peerId: pid,
                displayName: json["n"] as? String ?? existing?.displayName ?? "Player",
                x: min(1.0, max(0.0, (json["x"] as? NSNumber)?.floatValue ?? 0.5)),
                y: min(1.0, max(0.0, (json["y"] as? NSNumber)?.floatValue ?? 0.5)),
                colorArgb: colorArgb,
                active: true,
                updatedAtMs: now,
                seq: seq
            )
            cur.remotePointers[pid] = ptr
            publishStateLocked(cur)

        case "ping":
            guard let id = json["id"] as? String, !id.isEmpty else {
                lock.unlock()
                return
            }
            if cur.activePings.contains(where: { $0.id == id }) {
                lock.unlock()
                return
            }
            let pidRaw = json["pid"] as? String ?? ""
            let pid = pidRaw.isEmpty ? fromPeerId : pidRaw
            let colorNum = (json["c"] as? NSNumber)?.int64Value
            let colorArgb = colorNum.map { UInt64(bitPattern: $0) } ?? PeerColorPalette.colorForPeer(pid)
            let ripple = MapPingRipple(
                id: id,
                peerId: pid,
                displayName: json["n"] as? String ?? "Player",
                x: min(1.0, max(0.0, (json["x"] as? NSNumber)?.floatValue ?? 0.5)),
                y: min(1.0, max(0.0, (json["y"] as? NSNumber)?.floatValue ?? 0.5)),
                colorArgb: colorArgb,
                createdAtMs: now
            )
            cur.activePings = cur.activePings.filter { (now - $0.createdAtMs) <= Self.pingDurationMs } + [ripple]
            publishStateLocked(cur)

        default:
            break
        }
        lock.unlock()
    }

    private func handleStateMessage(fromPeerId: String, type: String, json: [String: Any]) {
        var directReply: String? = nil
        lock.lock()
        var cur = latestState
        let senderIsGm = (hostPeerId == nil || fromPeerId == hostPeerId)

        switch type {
        case "snap:req":
            if localRole == .gm || cur.quickMapInitialized || !cur.strokes.isEmpty {
                directReply = encodeFullSnapshotLocked(cur)
            }

        case "snap:full":
            if senderIsGm || !hydratedFromRemote {
                let incomingVer = (json["v"] as? NSNumber)?.int64Value ?? 0
                if !hydratedFromRemote || incomingVer >= cur.stateVersion {
                    cur.backgroundMode = MapBackgroundMode(rawValue: json["mode"] as? String ?? "whiteboard_grid") ?? .whiteboardGrid
                    cur.gridSpec = Self.decodeGridSpec(json["spec"] as? [String: Any])
                    cur.strokes = Self.decodeStrokes(json["strokes"] as? [[String: Any]])
                    cur.quickMapInitialized = true
                    cur.undoStack = []
                    cur.redoStack = []
                    cur.stateVersion = max(cur.stateVersion, incomingVer)
                    cur.lastExportStatus = nil
                    hydratedFromRemote = true
                    publishStateLocked(cur)
                }
            }

        case "grid":
            if senderIsGm {
                let incomingVer = (json["v"] as? NSNumber)?.int64Value ?? 0
                cur.backgroundMode = MapBackgroundMode(rawValue: json["mode"] as? String ?? cur.backgroundMode.rawValue) ?? cur.backgroundMode
                cur.gridSpec = Self.decodeGridSpec(json["spec"] as? [String: Any])
                cur.quickMapInitialized = true
                cur.stateVersion = max(cur.stateVersion, incomingVer)
                hydratedFromRemote = true
                publishStateLocked(cur)
            }

        case "stroke:add":
            if let stroke = Self.decodeStroke(json["stroke"] as? [String: Any]) {
                let permitted = senderIsGm || (allowPlayersToDraw && stroke.authorPeerId == fromPeerId)
                if permitted && !cur.strokes.contains(where: { $0.id == stroke.id }) {
                    let incomingVer = (json["v"] as? NSNumber)?.int64Value ?? 0
                    cur.strokes.append(stroke)
                    cur.quickMapInitialized = true
                    cur.stateVersion = max(cur.stateVersion, incomingVer)
                    hydratedFromRemote = true
                    publishStateLocked(cur)
                }
            }

        case "stroke:restore":
            let restored = Self.decodeStrokes(json["strokes"] as? [[String: Any]])
            if !restored.isEmpty {
                let permitted = senderIsGm || (allowPlayersToDraw && restored.allSatisfy { $0.authorPeerId == fromPeerId })
                if permitted {
                    let existing = Set(cur.strokes.map(\.id))
                    let toAdd = restored.filter { !existing.contains($0.id) }
                    if !toAdd.isEmpty {
                        let incomingVer = (json["v"] as? NSNumber)?.int64Value ?? 0
                        cur.strokes.append(contentsOf: toAdd)
                        cur.stateVersion = max(cur.stateVersion, incomingVer)
                        publishStateLocked(cur)
                    }
                }
            }

        case "stroke:remove":
            if let rawIds = json["ids"] as? [String] {
                let requested = Set(rawIds.filter { !$0.isEmpty })
                let allowed = Set(cur.strokes.filter { s in
                    requested.contains(s.id) && (senderIsGm || (allowPlayersToDraw && s.authorPeerId == fromPeerId))
                }.map(\.id))
                if !allowed.isEmpty {
                    let incomingVer = (json["v"] as? NSNumber)?.int64Value ?? 0
                    cur.strokes.removeAll { allowed.contains($0.id) }
                    cur.stateVersion = max(cur.stateVersion, incomingVer)
                    publishStateLocked(cur)
                }
            }

        default:
            break
        }
        lock.unlock()

        if let directReply {
            transport?.sendDataToPeer(peerId: fromPeerId, channelLabel: VoipMeshCoordinator.mapStateChannel, payload: directReply)
        }
    }

    private static func encodeGridSpec(_ spec: GridSpec) -> [String: Any] {
        let s = spec.clamped()
        return [
            "type": s.type.rawValue,
            "columns": s.columns,
            "rows": s.rows,
            "opacity": Double(s.opacity),
            "lineColorArgb": Int64(bitPattern: s.lineColorArgb),
            "showOverCamera": s.showOverCamera,
            "canvasTheme": s.canvasTheme.rawValue,
        ]
    }

    private static func decodeGridSpec(_ dict: [String: Any]?) -> GridSpec {
        guard let dict else { return GridSpec() }
        let theme = CanvasTheme(rawValue: dict["canvasTheme"] as? String ?? "parchment") ?? .parchment
        let colorNum = (dict["lineColorArgb"] as? NSNumber)?.int64Value
        let lineColor = colorNum.map { UInt64(bitPattern: $0) } ?? theme.defaultGridArgb
        return GridSpec(
            type: GridType(rawValue: dict["type"] as? String ?? "square") ?? .square,
            columns: (dict["columns"] as? NSNumber)?.intValue ?? 20,
            rows: (dict["rows"] as? NSNumber)?.intValue ?? 14,
            opacity: (dict["opacity"] as? NSNumber)?.floatValue ?? 0.45,
            lineColorArgb: lineColor,
            showOverCamera: dict["showOverCamera"] as? Bool ?? false,
            canvasTheme: theme
        ).clamped()
    }

    private static func encodeStroke(_ stroke: VectorStroke) -> [String: Any] {
        let pts = stroke.points.map { ["x": Double($0.x), "y": Double($0.y)] }
        return [
            "id": stroke.id,
            "authorPeerId": stroke.authorPeerId,
            "kind": stroke.kind.rawValue,
            "colorArgb": Int64(bitPattern: stroke.colorArgb),
            "widthNorm": Double(stroke.widthNorm),
            "points": pts,
            "createdAtMs": stroke.createdAtMs,
        ]
    }

    private static func decodeStroke(_ dict: [String: Any]?) -> VectorStroke? {
        guard let dict,
              let id = dict["id"] as? String, !id.isEmpty,
              let rawPts = dict["points"] as? [[String: Any]] else {
            return nil
        }
        let points = rawPts.map {
            NormalizedPoint(
                x: ($0["x"] as? NSNumber)?.floatValue ?? 0,
                y: ($0["y"] as? NSNumber)?.floatValue ?? 0
            )
        }
        let colorNum = (dict["colorArgb"] as? NSNumber)?.int64Value
        return VectorStroke(
            id: id,
            authorPeerId: dict["authorPeerId"] as? String ?? "",
            kind: StrokeKind(rawValue: dict["kind"] as? String ?? "freehand") ?? .freehand,
            colorArgb: colorNum.map { UInt64(bitPattern: $0) } ?? 0xFFEF4444,
            widthNorm: min(0.05, max(0.0005, (dict["widthNorm"] as? NSNumber)?.floatValue ?? 0.004)),
            points: points,
            createdAtMs: (dict["createdAtMs"] as? NSNumber)?.int64Value ?? 0
        )
    }

    private static func decodeStrokes(_ arr: [[String: Any]]?) -> [VectorStroke] {
        guard let arr else { return [] }
        return arr.compactMap(decodeStroke)
    }

    private func encodeGridMessage(version: Int64, mode: MapBackgroundMode, spec: GridSpec) -> String? {
        Self.encodeJson([
            "t": "grid",
            "v": version,
            "mode": mode.rawValue,
            "spec": Self.encodeGridSpec(spec),
        ])
    }

    private func encodeStrokeAddMessage(version: Int64, stroke: VectorStroke) -> String? {
        Self.encodeJson([
            "t": "stroke:add",
            "v": version,
            "stroke": Self.encodeStroke(stroke),
        ])
    }

    private func encodeStrokeRestoreMessage(version: Int64, strokes: [VectorStroke]) -> String? {
        Self.encodeJson([
            "t": "stroke:restore",
            "v": version,
            "strokes": strokes.map(Self.encodeStroke),
        ])
    }

    private func encodeStrokeRemoveMessage(version: Int64, ids: [String]) -> String? {
        Self.encodeJson([
            "t": "stroke:remove",
            "v": version,
            "ids": ids,
        ])
    }

    private func encodeFullSnapshotLocked(_ state: MapCanvasState) -> String? {
        Self.encodeJson([
            "t": "snap:full",
            "v": state.stateVersion,
            "mode": state.backgroundMode.rawValue,
            "spec": Self.encodeGridSpec(state.gridSpec),
            "strokes": state.strokes.map(Self.encodeStroke),
        ])
    }

    private static func encodeJson(_ obj: [String: Any]) -> String? {
        guard let data = try? JSONSerialization.data(withJSONObject: obj),
              let text = String(data: data, encoding: .utf8) else {
            return nil
        }
        return text
    }
}
