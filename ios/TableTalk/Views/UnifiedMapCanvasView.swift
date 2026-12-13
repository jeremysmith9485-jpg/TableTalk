import CoreGraphics
import SwiftUI

struct UnifiedMapCanvasView: View {
    @ObservedObject var viewModel: TableTalkViewModel
    let showKeystoneButton: Bool
    var expandedCanvas: Bool = false
    var isViewingRemoteMapCam: Bool = false
    var remoteBroadcasterName: String? = nil

    @State private var viewportTransform = MapViewportTransform.fit
    @State private var gestureBaseTransform: MapViewportTransform? = nil
    @State private var viewportSize = CGSize(width: 640, height: 360)
    @State private var draftStroke: VectorStroke? = nil
    @State private var draftReadout: String? = nil
    @State private var eraserCursorNorm: NormalizedPoint? = nil
    @State private var erasedInCurrentDrag: Set<String> = []
    @State private var isPinching: Bool = false
    @State private var localPointerNorm: NormalizedPoint? = nil
    @State private var lastTapDate: Date = .distantPast
    @State private var lastTapLocation: CGPoint = .zero
    @State private var longPressWorkItem: DispatchWorkItem? = nil
    @State private var longPressFired: Bool = false
    @State private var movedPastSlop: Bool = false

    var body: some View {
        let canvas = viewModel.mapCanvasState
        let inRoom = viewModel.sharedTableClient.uiState.room != nil
        let localPeerId = viewModel.sharedTableClient.uiState.myClientId
        let localRole = viewModel.voipState.localRole
        let allowPlayers = viewModel.voipState.permissions.allowPlayersToDraw
        let canDraw = MapWhiteboardEngine.canDraw(inRoom: inRoom, localRole: localRole, allowPlayersToDraw: allowPlayers)
        let activeTool: MapTool = viewModel.spaceHoldToPoint
            ? .pointer
            : MapWhiteboardEngine.effectiveTool(canvas.activeTool, canDraw: canDraw)

        let resolvedMap = MapCamFrameResolver.resolve(
            inRoom: inRoom,
            localPeerId: localPeerId,
            room: viewModel.sharedTableClient.uiState.room,
            voipState: viewModel.voipState,
            localMapCamActive: viewModel.localMapCamActive,
            videoFrames: viewModel.videoFrames
        )
        let cameraCg = resolvedMap.activeFrame
        let camAspect: CGFloat = {
            if let cameraCg, cameraCg.height > 0 {
                return CGFloat(cameraCg.width) / CGFloat(cameraCg.height)
            }
            return 16.0 / 9.0
        }()
        let boardAspect = MapGridEngine.boardAspectRatio(
            spec: canvas.gridSpec,
            mode: canvas.backgroundMode,
            cameraAspect: camAspect
        )
        let hasEphemerals = !canvas.activePings.isEmpty || !canvas.remotePointers.isEmpty

        VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 8) {
                Picker("Mode", selection: Binding(
                    get: { canvas.backgroundMode },
                    set: { mode in
                        viewportTransform = .fit
                        viewModel.setMapBackgroundMode(mode)
                    }
                )) {
                    ForEach(MapBackgroundMode.allCases) { m in
                        Text(m.label).tag(m)
                    }
                }
                .pickerStyle(.segmented)

                if inRoom && localRole == .gm {
                    Button {
                        viewModel.setAllowPlayersToDraw(!allowPlayers)
                    } label: {
                        Label(allowPlayers ? "Players Draw" : "Players View",
                              systemImage: allowPlayers ? "lock.open.fill" : "lock.fill")
                            .font(.caption2.weight(.semibold))
                    }
                    .buttonStyle(.bordered)
                    .tint(allowPlayers ? .teal : .secondary)
                } else if inRoom {
                    Label(canDraw ? "Unlocked" : "Locked",
                          systemImage: canDraw ? "lock.open.fill" : "lock.fill")
                        .font(.caption2.weight(.semibold))
                        .padding(.horizontal, 8)
                        .padding(.vertical, 4)
                        .background(canDraw ? Color.teal.opacity(0.18) : Color.red.opacity(0.16))
                        .foregroundStyle(canDraw ? Color.teal : Color.red)
                        .clipShape(Capsule())
                }

                let zoomPct = Int((viewportTransform.scale * 100.0).rounded())
                let cellSuffix = canvas.highlightedCell.map { " · \($0.label)" } ?? ""
                Text("\(zoomPct)%\(cellSuffix)")
                    .font(.caption2.monospacedDigit().weight(.semibold))
                    .padding(.horizontal, 8)
                    .padding(.vertical, 4)
                    .background(Color.secondary.opacity(0.14))
                    .clipShape(Capsule())
            }

            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) {
                    Button {
                        viewModel.showQuickMapSetup.toggle()
                    } label: {
                        Label("\(canvas.gridSpec.type.label) \(canvas.gridSpec.columns)×\(canvas.gridSpec.rows)", systemImage: "slider.horizontal.3")
                            .font(.caption2.weight(.semibold))
                    }
                    .buttonStyle(.bordered)

                    if showKeystoneButton {
                        Button(viewModel.calibratingMapCam ? "Hide Crop" : "Keystone") {
                            viewModel.setCalibratingMapCam(!viewModel.calibratingMapCam)
                        }
                        .font(.caption2.weight(.semibold))
                        .buttonStyle(.bordered)
                    }

                    if canDraw {
                        Button {
                            viewModel.toggleMapSnapToGrid()
                        } label: {
                            Label("Snap", systemImage: "square.grid.3x3")
                                .font(.caption2.weight(.semibold))
                        }
                        .buttonStyle(.bordered)
                        .tint(canvas.snapToGrid ? .teal : .secondary)
                    }

                    Button {
                        viewModel.exportMapSnapshotPng()
                    } label: {
                        Label("PNG", systemImage: "square.and.arrow.down")
                            .font(.caption2.weight(.semibold))
                    }
                    .buttonStyle(.bordered)
                }
            }

            if canDraw {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 6) {
                        ForEach(MapTool.allCases) { tool in
                            let selected = activeTool == tool
                            Button {
                                viewModel.selectMapTool(tool)
                            } label: {
                                Label(tool.label, systemImage: tool.systemImage)
                                    .font(.caption2.weight(.semibold))
                            }
                            .buttonStyle(.bordered)
                            .tint(selected ? .teal : .secondary)
                        }
                    }
                }

                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 8) {
                        ForEach(MapInkPalette.swatchesFor(canvas.gridSpec.canvasTheme)) { swatch in
                            let selected = canvas.selectedColorArgb == swatch.argb
                            Circle()
                                .fill(Color(argb: swatch.argb))
                                .frame(width: 22, height: 22)
                                .overlay(
                                    Circle().stroke(selected ? Color.teal : Color.secondary.opacity(0.45), lineWidth: selected ? 2.5 : 1)
                                )
                                .onTapGesture {
                                    viewModel.selectMapColor(swatch.argb)
                                }
                        }

                        let wIdx = MapInkPalette.widthPresets.firstIndex { abs($0 - canvas.strokeWidthNorm) < 0.001 } ?? 1
                        Button(wIdx == 0 ? "Tip S" : (wIdx == 2 ? "Tip L" : "Tip M")) {
                            viewModel.cycleMapStrokeWidth()
                        }
                        .font(.caption2.weight(.semibold))
                        .buttonStyle(.bordered)

                        Button {
                            viewModel.undoMapInk()
                        } label: {
                            Image(systemName: "arrow.uturn.backward")
                        }
                        .buttonStyle(.bordered)
                        .disabled(canvas.undoStack.isEmpty)

                        Button {
                            viewModel.redoMapInk()
                        } label: {
                            Image(systemName: "arrow.uturn.forward")
                        }
                        .buttonStyle(.bordered)
                        .disabled(canvas.redoStack.isEmpty)

                        Button {
                            viewModel.clearMapInk()
                        } label: {
                            Image(systemName: "trash")
                        }
                        .buttonStyle(.bordered)
                        .disabled(!canvas.strokes.contains {
                            MapWhiteboardEngine.canEraseStroke(
                                $0,
                                inRoom: inRoom,
                                localPeerId: localPeerId,
                                localRole: localRole,
                                allowPlayersToDraw: allowPlayers
                            )
                        })
                    }
                }
            } else {
                Text(localRole == .mapCam
                     ? "Map Cam view only · Audio & drawing disabled on dedicated camera device."
                     : "Pointer Mode · Drag to point laser, double-tap or hold to ping, 2-finger to zoom/pan.")
                    .font(.caption2)
                    .foregroundStyle(.secondary)
            }

            GeometryReader { geo in
                let vw = max(1, geo.size.width)
                let vh = max(1, geo.size.height)
                let rect = MapGridEngine.transformedBoardRect(
                    viewportW: vw,
                    viewportH: vh,
                    boardAspect: boardAspect,
                    transform: viewportTransform
                )

                ZStack {
                    Color.black.opacity(0.92)

                    if canvas.backgroundMode == .cameraFeed, let cameraCg {
                        Image(decorative: cameraCg, scale: 1.0)
                            .resizable()
                            .frame(width: max(1, rect.width), height: max(1, rect.height))
                            .position(x: rect.left + rect.width * 0.5, y: rect.top + rect.height * 0.5)
                    }

                    // Background grid + Metal-cached static stroke layer for 60 fps with 200+ strokes
                    Canvas { ctx, size in
                        let r = MapGridEngine.transformedBoardRect(
                            viewportW: size.width,
                            viewportH: size.height,
                            boardAspect: boardAspect,
                            transform: viewportTransform
                        )

                        if canvas.backgroundMode == .whiteboardGrid {
                            let bgRect = CGRect(x: r.left, y: r.top, width: r.width, height: r.height)
                            ctx.fill(Path(bgRect), with: .color(Color(argb: canvas.gridSpec.canvasTheme.backgroundArgb)))
                            drawGrid(ctx: &ctx, rect: r, spec: canvas.gridSpec, highlighted: canvas.highlightedCell)
                        } else if canvas.gridSpec.showOverCamera {
                            drawGrid(ctx: &ctx, rect: r, spec: canvas.gridSpec, highlighted: canvas.highlightedCell)
                        }

                        drawStrokes(ctx: &ctx, rect: r, strokes: canvas.strokes)
                    }
                    .drawingGroup()

                    // Transient draft stroke + eraser reticle + animated 60 fps pointers & ping ripples
                    TimelineView(.animation(minimumInterval: 1.0 / 60.0, paused: canvas.activePings.isEmpty)) { timeline in
                        let nowMs = Int64(timeline.date.timeIntervalSince1970 * 1000.0)
                        Canvas { ctx, size in
                            let r = MapGridEngine.transformedBoardRect(
                                viewportW: size.width,
                                viewportH: size.height,
                                boardAspect: boardAspect,
                                transform: viewportTransform
                            )
                            if let draftStroke {
                                drawStrokes(ctx: &ctx, rect: r, strokes: [draftStroke])
                            }
                            if let eraserPt = eraserCursorNorm {
                                let cx = r.left + CGFloat(eraserPt.x) * r.width
                                let cy = r.top + CGFloat(eraserPt.y) * r.height
                                let rad = min(28, max(10, 0.02 * r.height))
                                let oval = Path(ellipseIn: CGRect(x: cx - rad, y: cy - rad, width: rad * 2, height: rad * 2))
                                ctx.fill(oval, with: .color(Color.white.opacity(0.28)))
                                ctx.stroke(oval, with: .color(Color.red), lineWidth: 1.5)
                            }
                            drawPingsAndPointers(
                                ctx: &ctx,
                                rect: r,
                                nowMs: nowMs,
                                localPointer: localPointerNorm,
                                localColorArgb: PeerColorPalette.colorForPeer(localPeerId ?? "local"),
                                remotePointers: Array(canvas.remotePointers.values),
                                activePings: canvas.activePings
                            )
                        }
                    }

                    if canvas.backgroundMode == .cameraFeed && cameraCg == nil {
                        let mapCamRunning = resolvedMap.isLocalBroadcaster ||
                            (!inRoom && (viewModel.localMapCamActive || viewModel.voipState.mapCamStreaming || viewModel.voipState.localRole == .mapCam))
                        let viewingRemote = isViewingRemoteMapCam || resolvedMap.isViewingRemoteBroadcaster
                        let broadcasterTitle = remoteBroadcasterName ?? resolvedMap.broadcasterName ?? "Room"
                        VStack(spacing: 8) {
                            Text(viewModel.mapCamError ?? (viewingRemote
                                ? "Connecting to \(broadcasterTitle)'s Map Cam…"
                                : (mapCamRunning ? "Starting overhead Map Camera…" : (inRoom ? "No Map Cam Shared Yet" : "Map Camera Off"))))
                                .font(.subheadline.weight(.semibold))
                                .foregroundStyle(viewModel.mapCamError != nil ? Color.red.opacity(0.95) : Color.white)
                                .multilineTextAlignment(.center)
                            Text(viewingRemote
                                 ? "Waiting for live overhead video stream from the broadcaster."
                                 : (mapCamRunning
                                    ? "Waiting for first video frame — check camera selection or tap Refresh."
                                    : (inRoom ? "Share your camera as the room's shared tabletop feed." : "Open your Map Camera to view your tabletop and calibrate keystone corners.")))
                                .font(.caption)
                                .foregroundStyle(.white.opacity(0.75))
                                .multilineTextAlignment(.center)
                            if !viewingRemote {
                                Button {
                                    if mapCamRunning {
                                        viewModel.refreshMapCamDevices()
                                    } else {
                                        viewModel.toggleMapCamSharing()
                                    }
                                } label: {
                                    Label(mapCamRunning ? "Refresh Cameras" : (inRoom ? "Share Map Cam" : "Open Map Camera"),
                                          systemImage: mapCamRunning ? "arrow.clockwise" : "video.fill")
                                        .font(.caption.weight(.semibold))
                                }
                                .buttonStyle(.borderedProminent)
                                .tint(.teal)
                            }
                        }
                        .padding()
                    }
                }
                .clipShape(RoundedRectangle(cornerRadius: 12))
                .contentShape(Rectangle())
                .gesture(
                    DragGesture(minimumDistance: 0)
                        .onChanged { value in
                            guard !isPinching else { return }
                            let norm = MapGridEngine.screenToBoard(
                                sx: value.location.x,
                                sy: value.location.y,
                                viewportW: vw,
                                viewportH: vh,
                                boardAspect: boardAspect,
                                transform: viewportTransform
                            )
                            let travel = hypot(value.translation.width, value.translation.height)
                            if travel >= 14.0 && !movedPastSlop {
                                movedPastSlop = true
                                longPressWorkItem?.cancel()
                                longPressWorkItem = nil
                            }

                            switch activeTool {
                            case .pointer:
                                if longPressWorkItem == nil && !movedPastSlop && !longPressFired {
                                    let startNorm = MapGridEngine.screenToBoard(
                                        sx: value.startLocation.x,
                                        sy: value.startLocation.y,
                                        viewportW: vw,
                                        viewportH: vh,
                                        boardAspect: boardAspect,
                                        transform: viewportTransform
                                    )
                                    let work = DispatchWorkItem { [weak viewModel] in
                                        longPressFired = true
                                        viewModel?.emitMapPing(startNorm)
                                    }
                                    longPressWorkItem = work
                                    DispatchQueue.main.asyncAfter(deadline: .now() + 0.42, execute: work)
                                }
                                localPointerNorm = norm
                                viewModel.publishLocalPointer(norm, active: true)

                            case .freehand, .line, .circleAoe, .coneAoe:
                                if draftStroke == nil {
                                    let kind: StrokeKind = {
                                        switch activeTool {
                                        case .line: return .line
                                        case .circleAoe: return .circleAoe
                                        case .coneAoe: return .coneAoe
                                        default: return .freehand
                                        }
                                    }()
                                    let startNorm = MapGridEngine.screenToBoard(
                                        sx: value.startLocation.x,
                                        sy: value.startLocation.y,
                                        viewportW: vw,
                                        viewportH: vh,
                                        boardAspect: boardAspect,
                                        transform: viewportTransform
                                    )
                                    let anchor = (kind != .freehand && canvas.snapToGrid)
                                        ? MapGridEngine.snapToGridPoint(startNorm, spec: canvas.gridSpec)
                                        : NormalizedPoint(x: min(1.0, max(0.0, startNorm.x)), y: min(1.0, max(0.0, startNorm.y)))
                                    draftStroke = VectorStroke(
                                        id: UUID().uuidString,
                                        authorPeerId: localPeerId ?? "local",
                                        kind: kind,
                                        colorArgb: canvas.selectedColorArgb,
                                        widthNorm: canvas.strokeWidthNorm,
                                        points: [anchor],
                                        createdAtMs: Int64(Date().timeIntervalSince1970 * 1000)
                                    )
                                    draftReadout = nil
                                }

                                if var cur = draftStroke {
                                    switch activeTool {
                                    case .freehand:
                                        cur.points = MapWhiteboardEngine.appendFreehandPoint(cur.points, next: norm)
                                        draftStroke = cur
                                    case .line:
                                        if let anchor = cur.points.first {
                                            cur.points = MapWhiteboardEngine.buildWallLinePoints(
                                                start: anchor,
                                                end: norm,
                                                spec: canvas.gridSpec,
                                                snapToGrid: canvas.snapToGrid
                                            )
                                            draftStroke = cur
                                            let cells = MapWhiteboardEngine.distanceInCells(
                                                a: cur.points.first ?? anchor,
                                                b: cur.points.last ?? anchor,
                                                spec: canvas.gridSpec,
                                                mode: canvas.backgroundMode,
                                                cameraAspect: camAspect
                                            )
                                            draftReadout = "Wall · \(MapWhiteboardEngine.formatDistanceReadout(cells: cells, spec: canvas.gridSpec))"
                                        }
                                    case .circleAoe:
                                        if let center = cur.points.first {
                                            let edge = canvas.snapToGrid
                                                ? MapGridEngine.snapToGridPoint(norm, spec: canvas.gridSpec)
                                                : NormalizedPoint(x: min(1.0, max(0.0, norm.x)), y: min(1.0, max(0.0, norm.y)))
                                            cur.points = [center, edge]
                                            draftStroke = cur
                                            let cells = MapWhiteboardEngine.distanceInCells(
                                                a: center,
                                                b: edge,
                                                spec: canvas.gridSpec,
                                                mode: canvas.backgroundMode,
                                                cameraAspect: camAspect
                                            )
                                            draftReadout = "Radius · \(MapWhiteboardEngine.formatDistanceReadout(cells: cells, spec: canvas.gridSpec))"
                                        }
                                    case .coneAoe:
                                        if let apex = cur.points.first {
                                            let aim = canvas.snapToGrid
                                                ? MapGridEngine.snapToGridPoint(norm, spec: canvas.gridSpec)
                                                : NormalizedPoint(x: min(1.0, max(0.0, norm.x)), y: min(1.0, max(0.0, norm.y)))
                                            cur.points = MapWhiteboardEngine.buildConeVertices(
                                                apex: apex,
                                                aim: aim,
                                                boardAspect: boardAspect
                                            )
                                            draftStroke = cur
                                            let cells = MapWhiteboardEngine.distanceInCells(
                                                a: apex,
                                                b: aim,
                                                spec: canvas.gridSpec,
                                                mode: canvas.backgroundMode,
                                                cameraAspect: camAspect
                                            )
                                            draftReadout = "Cone · \(MapWhiteboardEngine.formatDistanceReadout(cells: cells, spec: canvas.gridSpec))"
                                        }
                                    default:
                                        break
                                    }
                                }

                            case .eraser:
                                eraserCursorNorm = norm
                                if let hit = MapWhiteboardEngine.hitTestStroke(
                                    pt: norm,
                                    strokes: canvas.strokes,
                                    boardAspect: boardAspect,
                                    filter: { s in
                                        !erasedInCurrentDrag.contains(s.id) &&
                                            MapWhiteboardEngine.canEraseStroke(
                                                s,
                                                inRoom: inRoom,
                                                localPeerId: localPeerId,
                                                localRole: localRole,
                                                allowPlayersToDraw: allowPlayers
                                            )
                                    }
                                ) {
                                    erasedInCurrentDrag.insert(hit.id)
                                    viewModel.eraseMapStroke(hit.id)
                                }
                            }
                        }
                        .onEnded { value in
                            longPressWorkItem?.cancel()
                            longPressWorkItem = nil
                            gestureBaseTransform = nil
                            let norm = MapGridEngine.screenToBoard(
                                sx: value.location.x,
                                sy: value.location.y,
                                viewportW: vw,
                                viewportH: vh,
                                boardAspect: boardAspect,
                                transform: viewportTransform
                            )
                            if activeTool == .pointer {
                                if viewModel.spaceHoldToPoint {
                                    viewModel.publishLocalPointer(norm, active: true)
                                } else {
                                    localPointerNorm = nil
                                    viewModel.publishLocalPointer(norm, active: false)
                                }
                                if hypot(value.translation.width, value.translation.height) < 12.0 && !longPressFired {
                                    if viewModel.spaceHoldToPoint {
                                        viewModel.emitMapPing(norm)
                                    } else {
                                        let now = Date()
                                        let dt = now.timeIntervalSince(lastTapDate)
                                        let dist = hypot(value.location.x - lastTapLocation.x, value.location.y - lastTapLocation.y)
                                        if dt <= 0.32 && dist <= 40.0 {
                                            lastTapDate = .distantPast
                                            viewModel.emitMapPing(norm)
                                        } else {
                                            lastTapDate = now
                                            lastTapLocation = value.location
                                            viewModel.selectMapCell(MapGridEngine.hitTestCell(norm, spec: canvas.gridSpec))
                                        }
                                    }
                                }
                            } else if let completed = draftStroke, !isPinching {
                                let valid: Bool
                                switch completed.kind {
                                case .freehand:
                                    valid = !completed.points.isEmpty
                                case .line, .circleAoe:
                                    if let a = completed.points.first, let b = completed.points.last, completed.points.count >= 2 {
                                        valid = hypot(Double(b.x - a.x), Double(b.y - a.y)) > 0.004
                                    } else {
                                        valid = false
                                    }
                                case .coneAoe:
                                    if completed.points.count >= 3 {
                                        valid = hypot(Double(completed.points[1].x - completed.points[0].x),
                                                      Double(completed.points[1].y - completed.points[0].y)) > 0.004
                                    } else {
                                        valid = false
                                    }
                                }
                                if valid {
                                    viewModel.commitMapStroke(completed)
                                }
                            }
                            draftStroke = nil
                            draftReadout = nil
                            eraserCursorNorm = nil
                            erasedInCurrentDrag.removeAll()
                            movedPastSlop = false
                            longPressFired = false
                        }
                )
                .simultaneousGesture(
                    MagnificationGesture()
                        .onChanged { mag in
                            isPinching = true
                            longPressWorkItem?.cancel()
                            longPressWorkItem = nil
                            draftStroke = nil
                            draftReadout = nil
                            eraserCursorNorm = nil
                            if localPointerNorm != nil {
                                localPointerNorm = nil
                                viewModel.publishLocalPointer(NormalizedPoint(x: 0.5, y: 0.5), active: false)
                            }
                            let base = gestureBaseTransform ?? viewportTransform
                            if gestureBaseTransform == nil {
                                gestureBaseTransform = viewportTransform
                            }
                            viewportTransform = MapGridEngine.clampTransform(
                                MapViewportTransform(
                                    scale: base.scale * mag,
                                    panX: base.panX,
                                    panY: base.panY
                                ),
                                viewportW: vw,
                                viewportH: vh,
                                boardAspect: boardAspect
                            )
                        }
                        .onEnded { _ in
                            gestureBaseTransform = nil
                            isPinching = false
                        }
                )
                .onContinuousHover(coordinateSpace: .local) { phase in
                    guard viewModel.spaceHoldToPoint else { return }
                    switch phase {
                    case .active(let loc):
                        let norm = MapGridEngine.screenToBoard(
                            sx: loc.x,
                            sy: loc.y,
                            viewportW: vw,
                            viewportH: vh,
                            boardAspect: boardAspect,
                            transform: viewportTransform
                        )
                        localPointerNorm = norm
                        viewModel.publishLocalPointer(norm, active: true)
                    case .ended:
                        if let pt = localPointerNorm {
                            viewModel.publishLocalPointer(pt, active: false)
                        }
                        localPointerNorm = nil
                    }
                }
                .overlay(alignment: .top) {
                    if viewModel.spaceHoldToPoint {
                        Text("Space · Laser Pointer Active")
                            .font(.caption2.weight(.semibold))
                            .foregroundStyle(.white)
                            .padding(.horizontal, 10)
                            .padding(.vertical, 4)
                            .background(Color.teal.opacity(0.92))
                            .clipShape(Capsule())
                            .padding(8)
                    }
                }
                .overlay(alignment: .topLeading) {
                    if let draftReadout {
                        Text(draftReadout)
                            .font(.caption2.monospacedDigit().weight(.semibold))
                            .foregroundStyle(.white)
                            .padding(.horizontal, 8)
                            .padding(.vertical, 4)
                            .background(Color.black.opacity(0.72))
                            .clipShape(RoundedRectangle(cornerRadius: 8))
                            .padding(8)
                    }
                }
                .overlay(alignment: .bottomTrailing) {
                    HStack(spacing: 4) {
                        Button {
                            zoomStep(factor: 0.8, boardAspect: boardAspect)
                        } label: {
                            Image(systemName: "minus.magnifyingglass")
                                .font(.caption)
                                .padding(6)
                        }
                        .buttonStyle(.plain)
                        .foregroundStyle(.white)

                        Button {
                            viewportTransform = .fit
                        } label: {
                            Image(systemName: "arrow.up.left.and.arrow.down.right")
                                .font(.caption)
                                .padding(6)
                        }
                        .buttonStyle(.plain)
                        .foregroundStyle(.white)

                        Button {
                            zoomStep(factor: 1.25, boardAspect: boardAspect)
                        } label: {
                            Image(systemName: "plus.magnifyingglass")
                                .font(.caption)
                                .padding(6)
                        }
                        .buttonStyle(.plain)
                        .foregroundStyle(.white)
                    }
                    .padding(.horizontal, 6)
                    .padding(.vertical, 2)
                    .background(Color.black.opacity(0.62))
                    .clipShape(RoundedRectangle(cornerRadius: 8))
                    .padding(8)
                }
                .onAppear { viewportSize = geo.size }
                .onChange(of: geo.size) { newSize in viewportSize = newSize }
                .onChange(of: viewModel.spaceHoldToPoint) { active in
                    if !active {
                        if let pt = localPointerNorm {
                            viewModel.publishLocalPointer(pt, active: false)
                        }
                        localPointerNorm = nil
                    }
                }
            }
            .frame(minHeight: expandedCanvas ? 320 : 240, maxHeight: expandedCanvas ? 540 : 400)
            .task(id: hasEphemerals) {
                guard hasEphemerals else { return }
                while !Task.isCancelled {
                    try? await Task.sleep(nanoseconds: 180_000_000)
                    let nowMs = Int64(Date().timeIntervalSince1970 * 1000.0)
                    viewModel.pruneMapEphemeral(nowMs: nowMs)
                }
            }

            if let exportStatus = canvas.lastExportStatus {
                Text(exportStatus)
                    .font(.caption2)
                    .foregroundStyle(.teal)
            }
        }
        .padding(10)
        .background(Color.ttTertiaryBackground)
        .clipShape(RoundedRectangle(cornerRadius: 12))
    }

    private func zoomStep(factor: CGFloat, boardAspect: CGFloat) {
        let vw = max(1.0, viewportSize.width)
        let vh = max(1.0, viewportSize.height)
        viewportTransform = MapGridEngine.applyZoomAtPivot(
            current: viewportTransform,
            zoomFactor: factor,
            pivotX: vw * 0.5,
            pivotY: vh * 0.5,
            panDeltaX: 0,
            panDeltaY: 0,
            viewportW: vw,
            viewportH: vh,
            boardAspect: boardAspect
        )
    }

    private func drawPingsAndPointers(
        ctx: inout GraphicsContext,
        rect: BoardRect,
        nowMs: Int64,
        localPointer: NormalizedPoint?,
        localColorArgb: UInt64,
        remotePointers: [RemotePointer],
        activePings: [MapPingRipple]
    ) {
        for ping in activePings {
            let age = min(MapSyncChannel.pingDurationMs, max(0, nowMs - ping.createdAtMs))
            let p = CGFloat(age) / CGFloat(MapSyncChannel.pingDurationMs)
            let cx = rect.left + CGFloat(ping.x) * rect.width
            let cy = rect.top + CGFloat(ping.y) * rect.height
            let c = Color(argb: ping.colorArgb)
            let outerR = 8.0 + 44.0 * p
            let ring1 = Path(ellipseIn: CGRect(x: cx - outerR, y: cy - outerR, width: outerR * 2, height: outerR * 2))
            ctx.stroke(ring1, with: .color(c.opacity(Double((1.0 - p) * 0.85))), lineWidth: 2.8)
            if p > 0.15 {
                let p2 = min(1.0, max(0.0, (p - 0.15) / 0.85))
                let r2 = 6.0 + 32.0 * p2
                let ring2 = Path(ellipseIn: CGRect(x: cx - r2, y: cy - r2, width: r2 * 2, height: r2 * 2))
                ctx.stroke(ring2, with: .color(c.opacity(Double((1.0 - p2) * 0.55))), lineWidth: 2.0)
            }
            let centerDot = Path(ellipseIn: CGRect(x: cx - 5, y: cy - 5, width: 10, height: 10))
            ctx.fill(centerDot, with: .color(c.opacity(Double(1.0 - p * 0.7))))
            let labelText = Text("\(ping.displayName) ping").font(.system(size: 9, weight: .semibold)).foregroundColor(.white)
            ctx.draw(labelText, at: CGPoint(x: cx + 12, y: cy + 12), anchor: .topLeading)
        }

        if let lp = localPointer {
            let cx = rect.left + CGFloat(lp.x) * rect.width
            let cy = rect.top + CGFloat(lp.y) * rect.height
            let c = Color(argb: localColorArgb)
            ctx.fill(Path(ellipseIn: CGRect(x: cx - 15, y: cy - 15, width: 30, height: 30)), with: .color(c.opacity(0.28)))
            ctx.fill(Path(ellipseIn: CGRect(x: cx - 6, y: cy - 6, width: 12, height: 12)), with: .color(c))
            ctx.fill(Path(ellipseIn: CGRect(x: cx - 2.5, y: cy - 2.5, width: 5, height: 5)), with: .color(.white))
        }

        for remote in remotePointers {
            let cx = rect.left + CGFloat(remote.x) * rect.width
            let cy = rect.top + CGFloat(remote.y) * rect.height
            let c = Color(argb: remote.colorArgb)
            ctx.fill(Path(ellipseIn: CGRect(x: cx - 16, y: cy - 16, width: 32, height: 32)), with: .color(c.opacity(0.28)))
            ctx.fill(Path(ellipseIn: CGRect(x: cx - 6.5, y: cy - 6.5, width: 13, height: 13)), with: .color(c))
            ctx.fill(Path(ellipseIn: CGRect(x: cx - 2.5, y: cy - 2.5, width: 5, height: 5)), with: .color(.white))
            let badge = Text(remote.displayName).font(.system(size: 10, weight: .bold)).foregroundColor(c)
            ctx.draw(badge, at: CGPoint(x: cx + 10, y: cy - 10), anchor: .bottomLeading)
        }
    }

    private func drawGrid(ctx: inout GraphicsContext, rect: BoardRect, spec: GridSpec, highlighted: GridCell?) {
        let s = spec.clamped()
        let lineColor = Color(argb: s.lineColorArgb).opacity(Double(s.opacity))

        if s.type == .square {
            if let highlighted, highlighted.col >= 0, highlighted.col < s.columns, highlighted.row >= 0, highlighted.row < s.rows {
                let cw = rect.width / CGFloat(s.columns)
                let ch = rect.height / CGFloat(s.rows)
                let cellRect = CGRect(
                    x: rect.left + CGFloat(highlighted.col) * cw,
                    y: rect.top + CGFloat(highlighted.row) * ch,
                    width: cw,
                    height: ch
                )
                ctx.fill(Path(cellRect), with: .color(Color.teal.opacity(0.24)))
            }
            var lines = Path()
            for c in 0...s.columns {
                let x = rect.left + (CGFloat(c) / CGFloat(s.columns)) * rect.width
                lines.move(to: CGPoint(x: x, y: rect.top))
                lines.addLine(to: CGPoint(x: x, y: rect.top + rect.height))
            }
            for r in 0...s.rows {
                let y = rect.top + (CGFloat(r) / CGFloat(s.rows)) * rect.height
                lines.move(to: CGPoint(x: rect.left, y: y))
                lines.addLine(to: CGPoint(x: rect.left + rect.width, y: y))
            }
            ctx.stroke(lines, with: .color(lineColor), lineWidth: 1.0)
            return
        }

        for r in 0..<s.rows {
            for c in 0..<s.columns {
                let cell = GridCell(col: c, row: r)
                let verts = MapGridEngine.hexVerticesNormalized(cell: cell, spec: s)
                var path = Path()
                path.move(to: CGPoint(x: rect.left + CGFloat(verts[0].x) * rect.width, y: rect.top + CGFloat(verts[0].y) * rect.height))
                for i in 1..<verts.count {
                    path.addLine(to: CGPoint(x: rect.left + CGFloat(verts[i].x) * rect.width, y: rect.top + CGFloat(verts[i].y) * rect.height))
                }
                path.closeSubpath()
                if highlighted == cell {
                    ctx.fill(path, with: .color(Color.teal.opacity(0.26)))
                }
                ctx.stroke(path, with: .color(lineColor), lineWidth: 1.0)
            }
        }
    }

    private func drawStrokes(ctx: inout GraphicsContext, rect: BoardRect, strokes: [VectorStroke]) {
        for stroke in strokes where !stroke.points.isEmpty {
            let color = Color(argb: stroke.colorArgb)
            let lineW = max(1.5, CGFloat(stroke.widthNorm) * min(rect.width, rect.height))
            switch stroke.kind {
            case .freehand, .line:
                if stroke.points.count == 1 {
                    let p = stroke.points[0]
                    let dot = Path(ellipseIn: CGRect(
                        x: rect.left + CGFloat(p.x) * rect.width - lineW * 0.5,
                        y: rect.top + CGFloat(p.y) * rect.height - lineW * 0.5,
                        width: lineW,
                        height: lineW
                    ))
                    ctx.fill(dot, with: .color(color))
                } else {
                    var p = Path()
                    p.move(to: CGPoint(x: rect.left + CGFloat(stroke.points[0].x) * rect.width, y: rect.top + CGFloat(stroke.points[0].y) * rect.height))
                    for pt in stroke.points.dropFirst() {
                        p.addLine(to: CGPoint(x: rect.left + CGFloat(pt.x) * rect.width, y: rect.top + CGFloat(pt.y) * rect.height))
                    }
                    ctx.stroke(p, with: .color(color), style: StrokeStyle(lineWidth: lineW, lineCap: .round, lineJoin: .round))
                }
            case .circleAoe:
                guard let c = stroke.points.first, let e = stroke.points.last else { continue }
                let cx = rect.left + CGFloat(c.x) * rect.width
                let cy = rect.top + CGFloat(c.y) * rect.height
                let ex = rect.left + CGFloat(e.x) * rect.width
                let ey = rect.top + CGFloat(e.y) * rect.height
                let r = hypot(ex - cx, ey - cy)
                let oval = Path(ellipseIn: CGRect(x: cx - r, y: cy - r, width: r * 2, height: r * 2))
                ctx.fill(oval, with: .color(color.opacity(0.20)))
                ctx.stroke(oval, with: .color(color), lineWidth: lineW)
            case .coneAoe:
                guard stroke.points.count >= 3 else { continue }
                var p = Path()
                p.move(to: CGPoint(x: rect.left + CGFloat(stroke.points[0].x) * rect.width, y: rect.top + CGFloat(stroke.points[0].y) * rect.height))
                for pt in stroke.points.dropFirst() {
                    p.addLine(to: CGPoint(x: rect.left + CGFloat(pt.x) * rect.width, y: rect.top + CGFloat(pt.y) * rect.height))
                }
                p.closeSubpath()
                ctx.fill(p, with: .color(color.opacity(0.22)))
                ctx.stroke(p, with: .color(color), style: StrokeStyle(lineWidth: lineW, lineJoin: .round))
            }
        }
    }
}
