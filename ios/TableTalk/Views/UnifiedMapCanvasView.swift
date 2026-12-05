import CoreGraphics
import SwiftUI

struct UnifiedMapCanvasView: View {
    @ObservedObject var viewModel: TableTalkViewModel
    let showKeystoneButton: Bool

    @State private var viewportTransform = MapViewportTransform.fit
    @State private var gestureBaseTransform: MapViewportTransform? = nil
    @State private var viewportSize = CGSize(width: 640, height: 360)
    @State private var draftStroke: VectorStroke? = nil
    @State private var draftReadout: String? = nil
    @State private var eraserCursorNorm: NormalizedPoint? = nil
    @State private var erasedInCurrentDrag: Set<String> = []
    @State private var isPinching: Bool = false

    var body: some View {
        let canvas = viewModel.mapCanvasState
        let inRoom = viewModel.sharedTableClient.uiState.room != nil
        let localPeerId = viewModel.sharedTableClient.uiState.myClientId
        let localRole = viewModel.voipState.localRole
        let allowPlayers = viewModel.voipState.permissions.allowPlayersToDraw
        let canDraw = MapWhiteboardEngine.canDraw(inRoom: inRoom, localRole: localRole, allowPlayersToDraw: allowPlayers)
        let activeTool = MapWhiteboardEngine.effectiveTool(canvas.activeTool, canDraw: canDraw)

        let cameraCg = viewModel.videoFrames["map_local"] ?? viewModel.videoFrames["map"]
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
                     : "GM locked drawing · Pointer, cell highlight, and Zoom/Pan are active.")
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

                    // Lightweight transient overlay for live draft stroke and eraser reticle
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
                    }

                    if canvas.backgroundMode == .cameraFeed && cameraCg == nil {
                        Text("Waiting for overhead map feed — or switch to Quick Map to draw on a Square/Hex grid")
                            .font(.caption)
                            .foregroundStyle(.white.opacity(0.75))
                            .multilineTextAlignment(.center)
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

                            switch activeTool {
                            case .pointer:
                                let base = gestureBaseTransform ?? viewportTransform
                                if gestureBaseTransform == nil {
                                    gestureBaseTransform = viewportTransform
                                }
                                viewportTransform = MapGridEngine.clampTransform(
                                    MapViewportTransform(
                                        scale: base.scale,
                                        panX: base.panX + value.translation.width,
                                        panY: base.panY + value.translation.height
                                    ),
                                    viewportW: vw,
                                    viewportH: vh,
                                    boardAspect: boardAspect
                                )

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
                            gestureBaseTransform = nil
                            if activeTool == .pointer {
                                if hypot(value.translation.width, value.translation.height) < 6.0 {
                                    let norm = MapGridEngine.screenToBoard(
                                        sx: value.location.x,
                                        sy: value.location.y,
                                        viewportW: vw,
                                        viewportH: vh,
                                        boardAspect: boardAspect,
                                        transform: viewportTransform
                                    )
                                    viewModel.selectMapCell(MapGridEngine.hitTestCell(norm, spec: canvas.gridSpec))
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
                        }
                )
                .simultaneousGesture(
                    MagnificationGesture()
                        .onChanged { mag in
                            isPinching = true
                            draftStroke = nil
                            draftReadout = nil
                            eraserCursorNorm = nil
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
            }
            .frame(minHeight: 240, maxHeight: 400)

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
