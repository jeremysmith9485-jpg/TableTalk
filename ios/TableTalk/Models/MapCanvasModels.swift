import CoreGraphics
import Foundation
import SwiftUI

enum MapBackgroundMode: String, CaseIterable, Codable, Identifiable {
    case cameraFeed = "camera_feed"
    case whiteboardGrid = "whiteboard_grid"

    var id: String { rawValue }
    var label: String {
        switch self {
        case .cameraFeed: return "Camera Feed"
        case .whiteboardGrid: return "Quick Map"
        }
    }
}

enum GridType: String, CaseIterable, Codable, Identifiable {
    case square = "square"
    case hexPointy = "hex_pointy"
    case hexFlat = "hex_flat"

    var id: String { rawValue }
    var label: String {
        switch self {
        case .square: return "Square"
        case .hexPointy: return "Hex Pointy"
        case .hexFlat: return "Hex Flat"
        }
    }
}

enum CanvasTheme: String, CaseIterable, Codable, Identifiable {
    case parchment = "parchment"
    case darkSlate = "dark_slate"
    case whiteboard = "whiteboard"

    var id: String { rawValue }
    var label: String {
        switch self {
        case .parchment: return "Parchment"
        case .darkSlate: return "Dark Slate"
        case .whiteboard: return "White"
        }
    }

    var backgroundArgb: UInt64 {
        switch self {
        case .parchment: return 0xFFF4EAD5
        case .darkSlate: return 0xFF18202C
        case .whiteboard: return 0xFFFAFAFA
        }
    }

    var defaultGridArgb: UInt64 {
        switch self {
        case .parchment: return 0xFF786246
        case .darkSlate: return 0xFF94A3B8
        case .whiteboard: return 0xFF64748B
        }
    }

    var primaryInkArgb: UInt64 {
        switch self {
        case .parchment, .whiteboard: return 0xFF111827
        case .darkSlate: return 0xFFF8FAFC
        }
    }
}

enum MapTool: String, CaseIterable, Codable, Identifiable {
    case pointer = "pointer"
    case freehand = "freehand"
    case line = "line"
    case circleAoe = "circle_aoe"
    case coneAoe = "cone_aoe"
    case eraser = "eraser"

    var id: String { rawValue }
    var label: String {
        switch self {
        case .pointer: return "Pointer"
        case .freehand: return "Pen"
        case .line: return "Wall"
        case .circleAoe: return "Circle"
        case .coneAoe: return "Cone"
        case .eraser: return "Eraser"
        }
    }

    var systemImage: String {
        switch self {
        case .pointer: return "hand.point.up.left"
        case .freehand: return "pencil.tip"
        case .line: return "line.diagonal"
        case .circleAoe: return "circle"
        case .coneAoe: return "triangle"
        case .eraser: return "eraser"
        }
    }

    var isDrawingTool: Bool {
        self == .freehand || self == .line || self == .circleAoe || self == .coneAoe
    }
}

struct MapInkSwatch: Identifiable, Equatable {
    let label: String
    let argb: UInt64
    var id: UInt64 { argb }
}

enum MapInkPalette {
    static let widthPresets: [Float] = [0.0028, 0.0048, 0.0085]

    static func swatchesFor(_ theme: CanvasTheme) -> [MapInkSwatch] {
        let primaryLabel = (theme == .darkSlate) ? "Chalk" : "Ink"
        return [
            MapInkSwatch(label: primaryLabel, argb: theme.primaryInkArgb),
            MapInkSwatch(label: "Crimson", argb: 0xFFEF4444),
            MapInkSwatch(label: "Cobalt", argb: 0xFF2563EB),
            MapInkSwatch(label: "Emerald", argb: 0xFF10B981),
            MapInkSwatch(label: "Amber", argb: 0xFFF59E0B),
            MapInkSwatch(label: "Arcane", argb: 0xFFA855F7),
        ]
    }
}

struct GridSpec: Equatable, Codable {
    var type: GridType = .square
    var columns: Int = 20
    var rows: Int = 14
    var opacity: Float = 0.45
    var lineColorArgb: UInt64 = CanvasTheme.parchment.defaultGridArgb
    var showOverCamera: Bool = false
    var canvasTheme: CanvasTheme = .parchment

    func clamped() -> GridSpec {
        var copy = self
        copy.columns = max(8, min(40, columns))
        copy.rows = max(8, min(40, rows))
        copy.opacity = max(0.0, min(1.0, opacity.isFinite ? opacity : 0.45))
        return copy
    }
}

enum StrokeKind: String, CaseIterable, Codable {
    case freehand = "freehand"
    case line = "line"
    case circleAoe = "circle_aoe"
    case coneAoe = "cone_aoe"
}

struct NormalizedPoint: Equatable, Codable {
    var x: Float
    var y: Float
}

struct VectorStroke: Identifiable, Equatable, Codable {
    let id: String
    let authorPeerId: String
    var kind: StrokeKind = .freehand
    var colorArgb: UInt64 = 0xFFEF4444
    var widthNorm: Float = 0.004
    var points: [NormalizedPoint] = []
    var createdAtMs: Int64 = 0
}

struct GridCell: Equatable, Codable {
    let col: Int
    let row: Int

    var label: String {
        let c = max(0, col)
        let scalarA = Int(UnicodeScalar("A").value)
        let colName: String
        if c < 26 {
            colName = String(UnicodeScalar(scalarA + c) ?? "A")
        } else {
            let first = String(UnicodeScalar(scalarA + (c / 26 - 1)) ?? "A")
            let second = String(UnicodeScalar(scalarA + (c % 26)) ?? "A")
            colName = first + second
        }
        return "\(colName)\(row + 1)"
    }
}

struct MapViewportTransform: Equatable {
    var scale: CGFloat = 1.0
    var panX: CGFloat = 0.0
    var panY: CGFloat = 0.0

    static let fit = MapViewportTransform()
}

struct BoardRect: Equatable {
    let left: CGFloat
    let top: CGFloat
    let width: CGFloat
    let height: CGFloat
}

enum PeerColorPalette {
    private static let colors: [UInt64] = [
        0xFFEF4444,
        0xFF3B82F6,
        0xFF10B981,
        0xFFF59E0B,
        0xFFA855F7,
        0xFF06B6D4,
        0xFFF43F5E,
        0xFF84CC16,
    ]

    static func colorForPeer(_ peerId: String) -> UInt64 {
        guard !peerId.isEmpty else { return colors[0] }
        var hash = 17
        for scalar in peerId.unicodeScalars {
            hash = hash &* 31 &+ Int(scalar.value)
        }
        let idx = ((hash % colors.count) + colors.count) % colors.count
        return colors[idx]
    }
}

struct RemotePointer: Identifiable, Equatable {
    let peerId: String
    var displayName: String
    var x: Float
    var y: Float
    var colorArgb: UInt64
    var active: Bool = true
    var updatedAtMs: Int64 = 0
    var seq: Int64 = 0
    var id: String { peerId }
}

struct MapPingRipple: Identifiable, Equatable {
    let id: String
    let peerId: String
    var displayName: String
    var x: Float
    var y: Float
    var colorArgb: UInt64
    var createdAtMs: Int64 = 0
}

struct StrokeBounds: Equatable {
    let minX: Float
    let minY: Float
    let maxX: Float
    let maxY: Float
}

enum MapHistoryAction: Equatable {
    case addStroke(VectorStroke)
    case removeStrokes([VectorStroke])
}

struct MapCanvasState: Equatable {
    var backgroundMode: MapBackgroundMode = .whiteboardGrid
    var gridSpec: GridSpec = GridSpec()
    var strokes: [VectorStroke] = []
    var highlightedCell: GridCell? = nil
    var quickMapInitialized: Bool = false
    var activeTool: MapTool = .pointer
    var selectedColorArgb: UInt64 = 0xFFEF4444
    var strokeWidthNorm: Float = 0.0048
    var snapToGrid: Bool = true
    var undoStack: [MapHistoryAction] = []
    var redoStack: [MapHistoryAction] = []
    var remotePointers: [String: RemotePointer] = [:]
    var activePings: [MapPingRipple] = []
    var stateVersion: Int64 = 0
    var lastExportStatus: String? = nil
}

enum MapGridEngine {
    private static let sqrt3 = sqrt(3.0)
    private static let minScale: CGFloat = 1.0
    private static let maxScale: CGFloat = 6.0

    static func boardAspectRatio(
        spec: GridSpec,
        mode: MapBackgroundMode,
        cameraAspect: CGFloat = 16.0 / 9.0
    ) -> CGFloat {
        if mode == .cameraFeed {
            let finite = cameraAspect.isFinite ? cameraAspect : (16.0 / 9.0)
            return min(4.0, max(0.25, finite))
        }
        let s = spec.clamped()
        switch s.type {
        case .square:
            return min(4.0, max(0.25, CGFloat(s.columns) / CGFloat(s.rows)))
        case .hexPointy:
            let tw = (Double(s.columns) + 0.5) * sqrt3
            let th = Double(s.rows) * 1.5 + 0.5
            return min(4.0, max(0.25, CGFloat(tw / th)))
        case .hexFlat:
            let tw = Double(s.columns) * 1.5 + 0.5
            let th = (Double(s.rows) + 0.5) * sqrt3
            return min(4.0, max(0.25, CGFloat(tw / th)))
        }
    }

    static func computeBaseBoardRect(viewportW: CGFloat, viewportH: CGFloat, boardAspect: CGFloat) -> BoardRect {
        let vw = max(1.0, viewportW)
        let vh = max(1.0, viewportH)
        let ar = min(4.0, max(0.25, boardAspect))
        let vpAspect = vw / vh
        let bw: CGFloat
        let bh: CGFloat
        if vpAspect >= ar {
            bh = vh
            bw = vh * ar
        } else {
            bw = vw
            bh = vw / ar
        }
        return BoardRect(left: (vw - bw) * 0.5, top: (vh - bh) * 0.5, width: bw, height: bh)
    }

    static func clampTransform(
        _ transform: MapViewportTransform,
        viewportW: CGFloat,
        viewportH: CGFloat,
        boardAspect: CGFloat
    ) -> MapViewportTransform {
        let vw = max(1.0, viewportW)
        let vh = max(1.0, viewportH)
        let scale = min(maxScale, max(minScale, transform.scale.isFinite ? transform.scale : 1.0))
        let base = computeBaseBoardRect(viewportW: vw, viewportH: vh, boardAspect: boardAspect)
        let maxPanX = max(vw * 0.15, (base.width * scale - vw) * 0.5 + vw * 0.1)
        let maxPanY = max(vh * 0.15, (base.height * scale - vh) * 0.5 + vh * 0.1)
        let px = scale <= 1.001 ? 0.0 : min(maxPanX, max(-maxPanX, transform.panX.isFinite ? transform.panX : 0.0))
        let py = scale <= 1.001 ? 0.0 : min(maxPanY, max(-maxPanY, transform.panY.isFinite ? transform.panY : 0.0))
        return MapViewportTransform(scale: scale, panX: px, panY: py)
    }

    static func applyZoomAtPivot(
        current: MapViewportTransform,
        zoomFactor: CGFloat,
        pivotX: CGFloat,
        pivotY: CGFloat,
        panDeltaX: CGFloat,
        panDeltaY: CGFloat,
        viewportW: CGFloat,
        viewportH: CGFloat,
        boardAspect: CGFloat
    ) -> MapViewportTransform {
        let vw = max(1.0, viewportW)
        let vh = max(1.0, viewportH)
        let oldScale = min(maxScale, max(minScale, current.scale))
        let newScale = min(maxScale, max(minScale, oldScale * zoomFactor))
        let cx = vw * 0.5
        let cy = vh * 0.5
        let relX = pivotX - cx
        let relY = pivotY - cy
        let ratio = newScale / oldScale
        let newPanX = relX - (relX - current.panX) * ratio + panDeltaX
        let newPanY = relY - (relY - current.panY) * ratio + panDeltaY
        return clampTransform(
            MapViewportTransform(scale: newScale, panX: newPanX, panY: newPanY),
            viewportW: vw,
            viewportH: vh,
            boardAspect: boardAspect
        )
    }

    static func transformedBoardRect(
        viewportW: CGFloat,
        viewportH: CGFloat,
        boardAspect: CGFloat,
        transform: MapViewportTransform
    ) -> BoardRect {
        let vw = max(1.0, viewportW)
        let vh = max(1.0, viewportH)
        let base = computeBaseBoardRect(viewportW: vw, viewportH: vh, boardAspect: boardAspect)
        let t = clampTransform(transform, viewportW: vw, viewportH: vh, boardAspect: boardAspect)
        let cx = vw * 0.5
        let cy = vh * 0.5
        return BoardRect(
            left: cx + (base.left - cx) * t.scale + t.panX,
            top: cy + (base.top - cy) * t.scale + t.panY,
            width: base.width * t.scale,
            height: base.height * t.scale
        )
    }

    static func screenToBoard(
        sx: CGFloat,
        sy: CGFloat,
        viewportW: CGFloat,
        viewportH: CGFloat,
        boardAspect: CGFloat,
        transform: MapViewportTransform
    ) -> NormalizedPoint {
        let rect = transformedBoardRect(viewportW: viewportW, viewportH: viewportH, boardAspect: boardAspect, transform: transform)
        return NormalizedPoint(
            x: Float((sx - rect.left) / max(1e-4, rect.width)),
            y: Float((sy - rect.top) / max(1e-4, rect.height))
        )
    }

    static func hitTestCell(_ pt: NormalizedPoint, spec: GridSpec) -> GridCell? {
        guard pt.x.isFinite, pt.y.isFinite, pt.x >= 0, pt.x < 1, pt.y >= 0, pt.y < 1 else {
            return nil
        }
        let s = spec.clamped()
        switch s.type {
        case .square:
            let col = min(s.columns - 1, max(0, Int(floor(Double(pt.x) * Double(s.columns)))))
            let row = min(s.rows - 1, max(0, Int(floor(Double(pt.y) * Double(s.rows)))))
            return GridCell(col: col, row: row)
        case .hexPointy:
            return hitTestHexPointyOddR(Double(pt.x), Double(pt.y), cols: s.columns, rows: s.rows)
        case .hexFlat:
            return hitTestHexFlatOddQ(Double(pt.x), Double(pt.y), cols: s.columns, rows: s.rows)
        }
    }

    static func hexVerticesNormalized(cell: GridCell, spec: GridSpec) -> [NormalizedPoint] {
        let s = spec.clamped()
        if s.type == .square {
            let l = Float(cell.col) / Float(s.columns)
            let t = Float(cell.row) / Float(s.rows)
            let r = Float(cell.col + 1) / Float(s.columns)
            let b = Float(cell.row + 1) / Float(s.rows)
            return [
                NormalizedPoint(x: l, y: t),
                NormalizedPoint(x: r, y: t),
                NormalizedPoint(x: r, y: b),
                NormalizedPoint(x: l, y: b)
            ]
        }

        let totalW: Double
        let totalH: Double
        let cxUnits: Double
        let cyUnits: Double
        let startDeg: Double
        if s.type == .hexPointy {
            totalW = (Double(s.columns) + 0.5) * sqrt3
            totalH = Double(s.rows) * 1.5 + 0.5
            cxUnits = (Double(cell.col) + 0.5 + ((cell.row & 1) == 1 ? 0.5 : 0.0)) * sqrt3
            cyUnits = 1.0 + Double(cell.row) * 1.5
            startDeg = 30.0
        } else {
            totalW = Double(s.columns) * 1.5 + 0.5
            totalH = (Double(s.rows) + 0.5) * sqrt3
            cxUnits = 1.0 + Double(cell.col) * 1.5
            cyUnits = (Double(cell.row) + 0.5 + ((cell.col & 1) == 1 ? 0.5 : 0.0)) * sqrt3
            startDeg = 0.0
        }

        return (0..<6).map { i in
            let rad = (60.0 * Double(i) + startDeg) * .pi / 180.0
            return NormalizedPoint(
                x: Float((cxUnits + cos(rad)) / totalW),
                y: Float((cyUnits + sin(rad)) / totalH)
            )
        }
    }

    static func cellCenterNormalized(_ cell: GridCell, spec: GridSpec) -> NormalizedPoint {
        let s = spec.clamped()
        switch s.type {
        case .square:
            return NormalizedPoint(
                x: (Float(cell.col) + 0.5) / Float(s.columns),
                y: (Float(cell.row) + 0.5) / Float(s.rows)
            )
        case .hexPointy:
            let totalW = (Double(s.columns) + 0.5) * sqrt3
            let totalH = Double(s.rows) * 1.5 + 0.5
            let cxUnits = (Double(cell.col) + 0.5 + ((cell.row & 1) == 1 ? 0.5 : 0.0)) * sqrt3
            let cyUnits = 1.0 + Double(cell.row) * 1.5
            return NormalizedPoint(x: Float(cxUnits / totalW), y: Float(cyUnits / totalH))
        case .hexFlat:
            let totalW = Double(s.columns) * 1.5 + 0.5
            let totalH = (Double(s.rows) + 0.5) * sqrt3
            let cxUnits = 1.0 + Double(cell.col) * 1.5
            let cyUnits = (Double(cell.row) + 0.5 + ((cell.col & 1) == 1 ? 0.5 : 0.0)) * sqrt3
            return NormalizedPoint(x: Float(cxUnits / totalW), y: Float(cyUnits / totalH))
        }
    }

    static func snapToGridPoint(_ pt: NormalizedPoint, spec: GridSpec) -> NormalizedPoint {
        let s = spec.clamped()
        let cx = min(1.0, max(0.0, pt.x))
        let cy = min(1.0, max(0.0, pt.y))
        if s.type == .square {
            let sx = min(1.0, max(0.0, Float((Double(cx) * Double(s.columns)).rounded()) / Float(s.columns)))
            let sy = min(1.0, max(0.0, Float((Double(cy) * Double(s.rows)).rounded()) / Float(s.rows)))
            return NormalizedPoint(x: sx, y: sy)
        }
        guard let cell = hitTestCell(NormalizedPoint(x: min(0.9999, cx), y: min(0.9999, cy)), spec: s) else {
            return NormalizedPoint(x: cx, y: cy)
        }
        return cellCenterNormalized(cell, spec: s)
    }

    private static func hitTestHexPointyOddR(_ nx: Double, _ ny: Double, cols: Int, rows: Int) -> GridCell? {
        let totalW = (Double(cols) + 0.5) * sqrt3
        let totalH = Double(rows) * 1.5 + 0.5
        let px = nx * totalW - 0.5 * sqrt3
        let py = ny * totalH - 1.0
        let qf = (sqrt3 / 3.0) * px - (1.0 / 3.0) * py
        let rf = (2.0 / 3.0) * py
        let (rq, rr) = cubeRoundAxial(qf, rf)
        let col = rq + ((rr - (rr & 1)) / 2)
        let row = rr
        guard col >= 0, col < cols, row >= 0, row < rows else { return nil }
        return GridCell(col: col, row: row)
    }

    private static func hitTestHexFlatOddQ(_ nx: Double, _ ny: Double, cols: Int, rows: Int) -> GridCell? {
        let totalW = Double(cols) * 1.5 + 0.5
        let totalH = (Double(rows) + 0.5) * sqrt3
        let px = nx * totalW - 1.0
        let py = ny * totalH - 0.5 * sqrt3
        let qf = (2.0 / 3.0) * px
        let rf = -(1.0 / 3.0) * px + (sqrt3 / 3.0) * py
        let (rq, rr) = cubeRoundAxial(qf, rf)
        let col = rq
        let row = rr + ((rq - (rq & 1)) / 2)
        guard col >= 0, col < cols, row >= 0, row < rows else { return nil }
        return GridCell(col: col, row: row)
    }

    private static func cubeRoundAxial(_ qf: Double, _ rf: Double) -> (Int, Int) {
        let sf = -qf - rf
        var rq = Int(qf.rounded())
        var rr = Int(rf.rounded())
        let rs = Int(sf.rounded())
        let dq = abs(Double(rq) - qf)
        let dr = abs(Double(rr) - rf)
        let ds = abs(Double(rs) - sf)
        if dq > dr && dq > ds {
            rq = -rr - rs
        } else if dr > ds {
            rr = -rq - rs
        }
        return (rq, rr)
    }
}

extension Color {
    init(argb: UInt64) {
        let a = Double((argb >> 24) & 0xFF) / 255.0
        let r = Double((argb >> 16) & 0xFF) / 255.0
        let g = Double((argb >> 8) & 0xFF) / 255.0
        let b = Double(argb & 0xFF) / 255.0
        self.init(.sRGB, red: r, green: g, blue: b, opacity: a)
    }
}

enum MapWhiteboardEngine {
    static let maxHistoryDepth = 100
    private static let sqrt3 = sqrt(3.0)

    static func canDraw(inRoom: Bool, localRole: PeerRole, allowPlayersToDraw: Bool) -> Bool {
        if !inRoom { return true }
        switch localRole {
        case .gm: return true
        case .player: return allowPlayersToDraw
        case .mapCam: return false
        }
    }

    static func effectiveTool(_ requested: MapTool, canDraw: Bool) -> MapTool {
        canDraw ? requested : .pointer
    }

    static func canEraseStroke(
        _ stroke: VectorStroke,
        inRoom: Bool,
        localPeerId: String?,
        localRole: PeerRole,
        allowPlayersToDraw: Bool
    ) -> Bool {
        guard canDraw(inRoom: inRoom, localRole: localRole, allowPlayersToDraw: allowPlayersToDraw) else {
            return false
        }
        if !inRoom || localRole == .gm { return true }
        guard let localPeerId, !localPeerId.isEmpty else { return false }
        return stroke.authorPeerId == localPeerId
    }

    static func appendFreehandPoint(
        _ points: [NormalizedPoint],
        next: NormalizedPoint,
        minDeltaNorm: Float = 0.0025
    ) -> [NormalizedPoint] {
        let clamped = NormalizedPoint(x: min(1.0, max(0.0, next.x)), y: min(1.0, max(0.0, next.y)))
        guard let prev = points.last else { return [clamped] }
        let d = Float(hypot(Double(clamped.x - prev.x), Double(clamped.y - prev.y)))
        return d >= minDeltaNorm ? (points + [clamped]) : points
    }

    static func buildWallLinePoints(
        start: NormalizedPoint,
        end: NormalizedPoint,
        spec: GridSpec,
        snapToGrid: Bool
    ) -> [NormalizedPoint] {
        let a = NormalizedPoint(x: min(1.0, max(0.0, start.x)), y: min(1.0, max(0.0, start.y)))
        let b = NormalizedPoint(x: min(1.0, max(0.0, end.x)), y: min(1.0, max(0.0, end.y)))
        guard snapToGrid else { return [a, b] }
        return [
            MapGridEngine.snapToGridPoint(a, spec: spec),
            MapGridEngine.snapToGridPoint(b, spec: spec),
        ]
    }

    static func distanceInCells(
        a: NormalizedPoint,
        b: NormalizedPoint,
        spec: GridSpec,
        mode: MapBackgroundMode = .whiteboardGrid,
        cameraAspect: CGFloat = 16.0 / 9.0
    ) -> Float {
        let s = spec.clamped()
        let dx = Double(b.x - a.x)
        let dy = Double(b.y - a.y)
        if s.type == .square || mode == .cameraFeed {
            let aspect = Double(MapGridEngine.boardAspectRatio(spec: s, mode: mode, cameraAspect: cameraAspect))
            let cellW = 1.0 / Double(s.columns)
            let cellH = mode == .cameraFeed ? (cellW * aspect) : (1.0 / Double(s.rows))
            return Float(hypot(dx / cellW, dy / cellH))
        } else if s.type == .hexPointy {
            let totalW = (Double(s.columns) + 0.5) * sqrt3
            let totalH = Double(s.rows) * 1.5 + 0.5
            return Float(hypot(dx * totalW, dy * totalH) / sqrt3)
        } else {
            let totalW = Double(s.columns) * 1.5 + 0.5
            let totalH = (Double(s.rows) + 0.5) * sqrt3
            return Float(hypot(dx * totalW, dy * totalH) / sqrt3)
        }
    }

    static func formatDistanceReadout(cells: Float, spec: GridSpec, feetPerCell: Int = 5) -> String {
        let safeCells = (cells.isFinite && cells >= 0) ? cells : 0
        let rounded = (Double(safeCells) * 10.0).rounded() / 10.0
        let feet = Int((Double(safeCells) * Double(feetPerCell)).rounded())
        let unit = spec.type == .square ? "sq" : "hex"
        let cellLabel = abs(rounded - rounded.rounded()) < 0.05 ? "\(Int(rounded.rounded()))" : "\(rounded)"
        return "\(cellLabel) \(unit) (\(feet) ft)"
    }

    static func buildConeVertices(
        apex: NormalizedPoint,
        aim: NormalizedPoint,
        boardAspect: CGFloat,
        halfAngleDeg: Float = 26.565
    ) -> [NormalizedPoint] {
        let ar = Double(min(4.0, max(0.25, boardAspect)))
        let ax = Double(min(1.0, max(0.0, apex.x))) * ar
        let ay = Double(min(1.0, max(0.0, apex.y)))
        let bx = Double(min(1.0, max(0.0, aim.x))) * ar
        let by = Double(min(1.0, max(0.0, aim.y)))

        let vx = bx - ax
        let vy = by - ay
        let dist = hypot(vx, vy)
        guard dist >= 1e-4 else {
            let pt = NormalizedPoint(x: Float(ax / ar), y: Float(ay))
            return [pt, pt, pt]
        }

        let rad = Double(halfAngleDeg) * (.pi / 180.0)
        let c = cos(rad)
        let s = sin(rad)
        let sideLen = dist / max(0.2, c)
        let ux = vx / dist
        let uy = vy / dist

        let lx = ax + sideLen * (ux * c - uy * s)
        let ly = ay + sideLen * (ux * s + uy * c)
        let rx = ax + sideLen * (ux * c + uy * s)
        let ry = ay + sideLen * (-ux * s + uy * c)

        return [
            NormalizedPoint(x: min(1.0, max(0.0, Float(ax / ar))), y: min(1.0, max(0.0, Float(ay)))),
            NormalizedPoint(x: min(1.0, max(0.0, Float(lx / ar))), y: min(1.0, max(0.0, Float(ly)))),
            NormalizedPoint(x: min(1.0, max(0.0, Float(rx / ar))), y: min(1.0, max(0.0, Float(ry)))),
        ]
    }

    static func computeStrokeBounds(_ stroke: VectorStroke, boardAspect: Float) -> StrokeBounds {
        guard !stroke.points.isEmpty else { return StrokeBounds(minX: 0, minY: 0, maxX: 0, maxY: 0) }
        let ar = min(4.0, max(0.25, boardAspect))
        if stroke.kind == .circleAoe, stroke.points.count >= 2 {
            let c = stroke.points[0]
            let e = stroke.points[stroke.points.count - 1]
            let rAspect = Float(hypot(Double((e.x - c.x) * ar), Double(e.y - c.y)))
            let rxNorm = rAspect / ar
            return StrokeBounds(minX: c.x - rxNorm, minY: c.y - rAspect, maxX: c.x + rxNorm, maxY: c.y + rAspect)
        }
        var minX: Float = .infinity
        var minY: Float = .infinity
        var maxX: Float = -.infinity
        var maxY: Float = -.infinity
        for p in stroke.points {
            minX = min(minX, p.x)
            minY = min(minY, p.y)
            maxX = max(maxX, p.x)
            maxY = max(maxY, p.y)
        }
        return StrokeBounds(minX: minX, minY: minY, maxX: maxX, maxY: maxY)
    }

    static func hitTestStroke(
        pt: NormalizedPoint,
        strokes: [VectorStroke],
        boardAspect: CGFloat,
        toleranceNorm: Float = 0.02,
        filter: (VectorStroke) -> Bool = { _ in true }
    ) -> VectorStroke? {
        guard !strokes.isEmpty else { return nil }
        let ar = Float(min(4.0, max(0.25, boardAspect)))
        let padX = toleranceNorm / min(1.0, ar)
        let padY = toleranceNorm

        for stroke in strokes.reversed() where !stroke.points.isEmpty && filter(stroke) {
            let bounds = computeStrokeBounds(stroke, boardAspect: ar)
            if pt.x < bounds.minX - padX || pt.x > bounds.maxX + padX ||
                pt.y < bounds.minY - padY || pt.y > bounds.maxY + padY {
                continue
            }
            if strokeHitsPoint(pt, stroke: stroke, boardAspect: ar, tol: toleranceNorm + stroke.widthNorm * 0.75) {
                return stroke
            }
        }
        return nil
    }

    private static func strokeHitsPoint(
        _ pt: NormalizedPoint,
        stroke: VectorStroke,
        boardAspect: Float,
        tol: Float
    ) -> Bool {
        let px = pt.x * boardAspect
        let py = pt.y
        switch stroke.kind {
        case .freehand:
            if stroke.points.count == 1 {
                let a = stroke.points[0]
                return Float(hypot(Double(px - a.x * boardAspect), Double(py - a.y))) <= tol
            }
            for i in 0..<(stroke.points.count - 1) {
                let a = stroke.points[i]
                let b = stroke.points[i + 1]
                if pointToSegmentDist(px, py, a.x * boardAspect, a.y, b.x * boardAspect, b.y) <= tol {
                    return true
                }
            }
            return false
        case .line:
            guard let a = stroke.points.first, let b = stroke.points.last else { return false }
            return pointToSegmentDist(px, py, a.x * boardAspect, a.y, b.x * boardAspect, b.y) <= tol
        case .circleAoe:
            guard let c = stroke.points.first, let e = stroke.points.last else { return false }
            let cx = c.x * boardAspect
            let cy = c.y
            let r = Float(hypot(Double(e.x * boardAspect - cx), Double(e.y - cy)))
            let d = Float(hypot(Double(px - cx), Double(py - cy)))
            return d <= r + tol
        case .coneAoe:
            guard stroke.points.count >= 3 else { return false }
            let p0 = stroke.points[0]
            let p1 = stroke.points[1]
            let p2 = stroke.points[2]
            if pointInTriangle(px, py, p0.x * boardAspect, p0.y, p1.x * boardAspect, p1.y, p2.x * boardAspect, p2.y) {
                return true
            }
            return pointToSegmentDist(px, py, p0.x * boardAspect, p0.y, p1.x * boardAspect, p1.y) <= tol ||
                pointToSegmentDist(px, py, p1.x * boardAspect, p1.y, p2.x * boardAspect, p2.y) <= tol ||
                pointToSegmentDist(px, py, p2.x * boardAspect, p2.y, p0.x * boardAspect, p0.y) <= tol
        }
    }

    private static func pointToSegmentDist(_ px: Float, _ py: Float, _ ax: Float, _ ay: Float, _ bx: Float, _ by: Float) -> Float {
        let abx = bx - ax
        let aby = by - ay
        let lenSq = abx * abx + aby * aby
        guard lenSq > 1e-8 else { return Float(hypot(Double(px - ax), Double(py - ay))) }
        let t = min(1.0, max(0.0, ((px - ax) * abx + (py - ay) * aby) / lenSq))
        let cx = ax + t * abx
        let cy = ay + t * aby
        return Float(hypot(Double(px - cx), Double(py - cy)))
    }

    private static func pointInTriangle(_ px: Float, _ py: Float, _ ax: Float, _ ay: Float, _ bx: Float, _ by: Float, _ cx: Float, _ cy: Float) -> Bool {
        let d1 = (px - bx) * (ay - by) - (ax - bx) * (py - by)
        let d2 = (px - cx) * (by - cy) - (bx - cx) * (py - cy)
        let d3 = (px - ax) * (cy - ay) - (cx - ax) * (py - ay)
        let hasNeg = d1 < 0 || d2 < 0 || d3 < 0
        let hasPos = d1 > 0 || d2 > 0 || d3 > 0
        return !(hasNeg && hasPos)
    }

    static func commitStroke(
        state: MapCanvasState,
        stroke: VectorStroke,
        inRoom: Bool,
        localRole: PeerRole,
        allowPlayersToDraw: Bool
    ) -> MapCanvasState {
        guard !stroke.points.isEmpty,
              canDraw(inRoom: inRoom, localRole: localRole, allowPlayersToDraw: allowPlayersToDraw) else {
            return state
        }
        var next = state
        var norm = stroke
        norm.widthNorm = min(0.05, max(0.001, stroke.widthNorm))
        norm.points = stroke.points.map {
            NormalizedPoint(x: min(1.0, max(0.0, $0.x)), y: min(1.0, max(0.0, $0.y)))
        }
        next.strokes.append(norm)
        next.undoStack.append(.addStroke(norm))
        if next.undoStack.count > maxHistoryDepth {
            next.undoStack.removeFirst(next.undoStack.count - maxHistoryDepth)
        }
        next.redoStack.removeAll()
        next.quickMapInitialized = true
        return next
    }

    static func eraseStroke(
        state: MapCanvasState,
        strokeId: String,
        inRoom: Bool,
        localPeerId: String?,
        localRole: PeerRole,
        allowPlayersToDraw: Bool
    ) -> MapCanvasState {
        guard let target = state.strokes.first(where: { $0.id == strokeId }),
              canEraseStroke(target, inRoom: inRoom, localPeerId: localPeerId, localRole: localRole, allowPlayersToDraw: allowPlayersToDraw) else {
            return state
        }
        var next = state
        next.strokes.removeAll { $0.id == strokeId }
        next.undoStack.append(.removeStrokes([target]))
        if next.undoStack.count > maxHistoryDepth {
            next.undoStack.removeFirst(next.undoStack.count - maxHistoryDepth)
        }
        next.redoStack.removeAll()
        return next
    }

    static func clearInk(
        state: MapCanvasState,
        inRoom: Bool,
        localPeerId: String?,
        localRole: PeerRole,
        allowPlayersToDraw: Bool
    ) -> MapCanvasState {
        guard canDraw(inRoom: inRoom, localRole: localRole, allowPlayersToDraw: allowPlayersToDraw) else {
            return state
        }
        let removable = state.strokes.filter {
            canEraseStroke($0, inRoom: inRoom, localPeerId: localPeerId, localRole: localRole, allowPlayersToDraw: allowPlayersToDraw)
        }
        guard !removable.isEmpty else { return state }
        let ids = Set(removable.map(\.id))
        var next = state
        next.strokes.removeAll { ids.contains($0.id) }
        next.undoStack.append(.removeStrokes(removable))
        if next.undoStack.count > maxHistoryDepth {
            next.undoStack.removeFirst(next.undoStack.count - maxHistoryDepth)
        }
        next.redoStack.removeAll()
        return next
    }

    static func undo(
        state: MapCanvasState,
        inRoom: Bool,
        localPeerId: String?,
        localRole: PeerRole,
        allowPlayersToDraw: Bool
    ) -> MapCanvasState {
        guard let action = state.undoStack.last,
              canDraw(inRoom: inRoom, localRole: localRole, allowPlayersToDraw: allowPlayersToDraw) else {
            return state
        }
        let permitted: Bool
        switch action {
        case .addStroke(let s):
            permitted = canEraseStroke(s, inRoom: inRoom, localPeerId: localPeerId, localRole: localRole, allowPlayersToDraw: allowPlayersToDraw)
        case .removeStrokes(let list):
            permitted = list.allSatisfy {
                canEraseStroke($0, inRoom: inRoom, localPeerId: localPeerId, localRole: localRole, allowPlayersToDraw: allowPlayersToDraw)
            }
        }
        guard permitted else { return state }

        var next = state
        switch action {
        case .addStroke(let s):
            next.strokes.removeAll { $0.id == s.id }
        case .removeStrokes(let list):
            let existing = Set(next.strokes.map(\.id))
            next.strokes.append(contentsOf: list.filter { !existing.contains($0.id) })
        }
        next.undoStack.removeLast()
        next.redoStack.append(action)
        if next.redoStack.count > maxHistoryDepth {
            next.redoStack.removeFirst(next.redoStack.count - maxHistoryDepth)
        }
        return next
    }

    static func redo(
        state: MapCanvasState,
        inRoom: Bool,
        localPeerId: String?,
        localRole: PeerRole,
        allowPlayersToDraw: Bool
    ) -> MapCanvasState {
        guard let action = state.redoStack.last,
              canDraw(inRoom: inRoom, localRole: localRole, allowPlayersToDraw: allowPlayersToDraw) else {
            return state
        }
        var next = state
        switch action {
        case .addStroke(let s):
            if !next.strokes.contains(where: { $0.id == s.id }) {
                next.strokes.append(s)
            }
        case .removeStrokes(let list):
            let ids = Set(list.map(\.id))
            next.strokes.removeAll { ids.contains($0.id) }
        }
        next.redoStack.removeLast()
        next.undoStack.append(action)
        if next.undoStack.count > maxHistoryDepth {
            next.undoStack.removeFirst(next.undoStack.count - maxHistoryDepth)
        }
        return next
    }
}
