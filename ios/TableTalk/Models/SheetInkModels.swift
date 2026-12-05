import CoreGraphics
import Foundation

enum SheetInkTool: String, CaseIterable, Codable, Identifiable {
    case panZoom = "pan_zoom"
    case pencil = "pencil"
    case pen = "pen"
    case highlighter = "highlighter"
    case eraser = "eraser"
    case stamp = "stamp"

    var id: String { rawValue }

    var label: String {
        switch self {
        case .panZoom: return "Pan"
        case .pencil: return "Pencil"
        case .pen: return "Pen"
        case .highlighter: return "Highlight"
        case .eraser: return "Eraser"
        case .stamp: return "Stamp"
        }
    }

    var systemImage: String {
        switch self {
        case .panZoom: return "hand.draw"
        case .pencil: return "pencil"
        case .pen: return "pencil.tip"
        case .highlighter: return "highlighter"
        case .eraser: return "eraser"
        case .stamp: return "textformat.123"
        }
    }

    var isInkStrokeTool: Bool {
        self == .pencil || self == .pen || self == .highlighter
    }
}

struct SheetInkStroke: Codable, Identifiable, Equatable {
    let id: String
    let tool: SheetInkTool
    let colorArgb: UInt64
    let widthNorm: Float
    let alpha: Float
    var points: [NormalizedPoint]
    let createdAtMs: Int64
}

struct SheetTextStamp: Codable, Identifiable, Equatable {
    let id: String
    let text: String
    let labelPrefix: String
    let x: Float
    let y: Float
    let colorArgb: UInt64
    let fontSizeNorm: Float
    let createdAtMs: Int64

    var displayText: String {
        let p = labelPrefix.trimmingCharacters(in: .whitespacesAndNewlines)
        let t = text.trimmingCharacters(in: .whitespacesAndNewlines)
        if p.isEmpty { return t }
        if t.isEmpty { return p }
        return "\(p): \(t)"
    }
}

struct SheetInkPage: Codable, Equatable {
    let pageId: String
    var strokes: [SheetInkStroke] = []
    var stamps: [SheetTextStamp] = []
    var updatedAtMs: Int64 = Int64(Date().timeIntervalSince1970 * 1000)
}

struct SheetCanvasToolbarState: Equatable {
    var activeTool: SheetInkTool = .pencil
    var penColorArgb: UInt64 = SheetInkPalette.penSwatches[0].argb
    var highlighterColorArgb: UInt64 = SheetInkPalette.highlighterSwatches[0].argb
    var stampPreset: String = "HP"
    var stampText: String = "42"
    var stylusOnlyDraw: Bool = false
    var canUndo: Bool = false
    var canRedo: Bool = false
}

enum SheetInkPalette {
    static let pencilColor: UInt64 = 0xFF374151
    static let pencilAlpha: Float = 0.80
    static let pencilWidthNorm: Float = 0.0026

    static let penWidthNorm: Float = 0.0036
    static let penSwatches: [(argb: UInt64, label: String)] = [
        (0xFF111827, "Black"),
        (0xFF1D4ED8, "Blue"),
        (0xFFDC2626, "Red"),
    ]

    static let highlighterAlpha: Float = 0.34
    static let highlighterWidthNorm: Float = 0.018
    static let highlighterSwatches: [(argb: UInt64, label: String)] = [
        (0xFFFACC15, "Yellow"),
        (0xFF4ADE80, "Green"),
        (0xFF22D3EE, "Cyan"),
        (0xFFF472B6, "Pink"),
    ]

    static let stampPresets: [String] = ["HP", "AC", "XP", "Init", "DC", ""]
}

enum SheetInkEngine {
    static func appendPointFiltered(
        _ points: [NormalizedPoint],
        next: NormalizedPoint,
        minDeltaNorm: Float = 0.0012
    ) -> [NormalizedPoint] {
        let nx = next.x.isFinite ? min(1.0, max(0.0, next.x)) : 0.0
        let ny = next.y.isFinite ? min(1.0, max(0.0, next.y)) : 0.0
        let clamped = NormalizedPoint(x: nx, y: ny)
        guard let last = points.last else { return [clamped] }
        let d = hypot(clamped.x - last.x, clamped.y - last.y)
        return d >= minDeltaNorm ? (points + [clamped]) : points
    }

    static func eraseAt(
        page: SheetInkPage,
        point: NormalizedPoint,
        radiusNorm: Float = 0.022,
        pageAspect: Float = 8.5 / 11.0
    ) -> (page: SheetInkPage, changed: Bool) {
        let safeAspect = pageAspect.isFinite ? min(4.0, max(0.25, pageAspect)) : 1.0
        let r = min(0.12, max(0.003, radiusNorm))
        var anyChanged = false

        var survivingStamps: [SheetTextStamp] = []
        survivingStamps.reserveCapacity(page.stamps.count)
        for stamp in page.stamps {
            if isStampHit(stamp: stamp, point: point, radius: r, aspect: safeAspect) {
                anyChanged = true
            } else {
                survivingStamps.append(stamp)
            }
        }

        var survivingStrokes: [SheetInkStroke] = []
        survivingStrokes.reserveCapacity(page.strokes.count)
        for stroke in page.strokes {
            let hitR = r + stroke.widthNorm * 0.5
            let pts = stroke.points
            if pts.isEmpty {
                anyChanged = true
                continue
            }
            if pts.count == 1 {
                let p = pts[0]
                let d = hypot((p.x - point.x) * safeAspect, p.y - point.y)
                if d <= hitR {
                    anyChanged = true
                } else {
                    survivingStrokes.append(stroke)
                }
                continue
            }

            let split = splitStrokeExcludingCircle(
                stroke: stroke,
                center: point,
                hitRadius: hitR,
                aspect: safeAspect
            )
            if split.count == 1 && split[0].id == stroke.id && split[0].points.count == pts.count {
                survivingStrokes.append(stroke)
            } else {
                anyChanged = true
                survivingStrokes.append(contentsOf: split)
            }
        }

        if !anyChanged {
            return (page, false)
        }
        var updated = page
        updated.strokes = survivingStrokes
        updated.stamps = survivingStamps
        updated.updatedAtMs = Int64(Date().timeIntervalSince1970 * 1000)
        return (updated, true)
    }

    private static func splitStrokeExcludingCircle(
        stroke: SheetInkStroke,
        center: NormalizedPoint,
        hitRadius: Float,
        aspect: Float
    ) -> [SheetInkStroke] {
        let pts = stroke.points
        var chunks: [[NormalizedPoint]] = []
        var current: [NormalizedPoint] = []
        var hadHit = false

        for i in 0..<(pts.count - 1) {
            let a = pts[i]
            let b = pts[i + 1]
            let dist = pointToSegmentDistAspect(
                px: center.x, py: center.y,
                ax: a.x, ay: a.y,
                bx: b.x, by: b.y,
                aspect: aspect
            )
            if dist <= hitRadius {
                hadHit = true
                if current.count >= 2 {
                    chunks.append(current)
                }
                current = []
            } else {
                if current.isEmpty {
                    current.append(a)
                }
                current.append(b)
            }
        }
        if current.count >= 2 {
            chunks.append(current)
        }

        if !hadHit { return [stroke] }
        return chunks.enumerated().map { idx, chunkPts in
            SheetInkStroke(
                id: "\(stroke.id)_s\(idx)",
                tool: stroke.tool,
                colorArgb: stroke.colorArgb,
                widthNorm: stroke.widthNorm,
                alpha: stroke.alpha,
                points: chunkPts,
                createdAtMs: stroke.createdAtMs
            )
        }
    }

    private static func isStampHit(
        stamp: SheetTextStamp,
        point: NormalizedPoint,
        radius: Float,
        aspect: Float
    ) -> Bool {
        let label = stamp.displayText
        let halfW = max(0.032, Float(label.count) * stamp.fontSizeNorm * 0.34 / aspect)
        let halfH = max(0.018, stamp.fontSizeNorm * 0.9)
        let clampedDx = max(0.0, abs(point.x - stamp.x) - halfW)
        let clampedDy = max(0.0, abs(point.y - stamp.y) - halfH)
        return hypot(clampedDx * aspect, clampedDy) <= radius
    }

    private static func pointToSegmentDistAspect(
        px: Float, py: Float,
        ax: Float, ay: Float,
        bx: Float, by: Float,
        aspect: Float
    ) -> Float {
        let sx = (bx - ax) * aspect
        let sy = by - ay
        let wx = (px - ax) * aspect
        let wy = py - ay
        let lenSq = sx * sx + sy * sy
        if lenSq <= 1e-10 {
            return hypot(wx, wy)
        }
        let t = min(1.0, max(0.0, (wx * sx + wy * sy) / lenSq))
        return hypot(wx - t * sx, wy - t * sy)
    }
}

final class SheetInkHistory {
    private let maxDepth = 60
    private var undoMap: [String: [SheetInkPage]] = [:]
    private var redoMap: [String: [SheetInkPage]] = [:]

    func pushUndo(_ previous: SheetInkPage) {
        guard !previous.pageId.isEmpty else { return }
        var stack = undoMap[previous.pageId] ?? []
        stack.append(previous)
        if stack.count > maxDepth {
            stack.removeFirst(stack.count - maxDepth)
        }
        undoMap[previous.pageId] = stack
        redoMap[previous.pageId] = []
    }

    func undo(current: SheetInkPage) -> SheetInkPage? {
        guard var stack = undoMap[current.pageId], let prev = stack.popLast() else { return nil }
        undoMap[current.pageId] = stack
        var rStack = redoMap[current.pageId] ?? []
        rStack.append(current)
        redoMap[current.pageId] = rStack
        return prev
    }

    func redo(current: SheetInkPage) -> SheetInkPage? {
        guard var rStack = redoMap[current.pageId], let next = rStack.popLast() else { return nil }
        redoMap[current.pageId] = rStack
        var stack = undoMap[current.pageId] ?? []
        stack.append(current)
        undoMap[current.pageId] = stack
        return next
    }

    func canUndo(pageId: String) -> Bool {
        !(undoMap[pageId] ?? []).isEmpty
    }

    func canRedo(pageId: String) -> Bool {
        !(redoMap[pageId] ?? []).isEmpty
    }

    func clearPage(_ pageId: String) {
        undoMap.removeValue(forKey: pageId)
        redoMap.removeValue(forKey: pageId)
    }
}
