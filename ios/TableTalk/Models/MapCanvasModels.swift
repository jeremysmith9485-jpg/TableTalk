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

struct MapCanvasState: Equatable {
    var backgroundMode: MapBackgroundMode = .whiteboardGrid
    var gridSpec: GridSpec = GridSpec()
    var strokes: [VectorStroke] = []
    var highlightedCell: GridCell? = nil
    var quickMapInitialized: Bool = false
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
