import CoreGraphics
import CoreImage
import CoreImage.CIFilterBuiltins
import Foundation
import ImageIO

struct Point2f: Equatable, Codable {
    var x: Float
    var y: Float
}

/// 4-corner normalized quadrilateral (`[0...1]` top-left origin) ordered as
/// `(topLeft, topRight, bottomRight, bottomLeft)`.
struct QuadCorners: Equatable, Codable {
    var topLeft: Point2f
    var topRight: Point2f
    var bottomRight: Point2f
    var bottomLeft: Point2f

    init(
        topLeft: Point2f = Point2f(x: 0.08, y: 0.08),
        topRight: Point2f = Point2f(x: 0.92, y: 0.08),
        bottomRight: Point2f = Point2f(x: 0.92, y: 0.92),
        bottomLeft: Point2f = Point2f(x: 0.08, y: 0.92)
    ) {
        self.topLeft = topLeft
        self.topRight = topRight
        self.bottomRight = bottomRight
        self.bottomLeft = bottomLeft
    }

    var asArray: [Point2f] { [topLeft, topRight, bottomRight, bottomLeft] }

    func toPixelSpace(width: Int, height: Int) -> QuadCorners {
        let maxX = Float(max(1, width - 1))
        let maxY = Float(max(1, height - 1))
        return QuadCorners(
            topLeft: Point2f(x: topLeft.x * maxX, y: topLeft.y * maxY),
            topRight: Point2f(x: topRight.x * maxX, y: topRight.y * maxY),
            bottomRight: Point2f(x: bottomRight.x * maxX, y: bottomRight.y * maxY),
            bottomLeft: Point2f(x: bottomLeft.x * maxX, y: bottomLeft.y * maxY)
        )
    }

    func rotated90(_ quarterTurns: Int) -> QuadCorners {
        let steps = ((quarterTurns % 4) + 4) % 4
        if steps == 0 { return self }
        let pts = asArray
        return QuadCorners(
            topLeft: pts[(0 + steps) % 4],
            topRight: pts[(1 + steps) % 4],
            bottomRight: pts[(2 + steps) % 4],
            bottomLeft: pts[(3 + steps) % 4]
        )
    }
}

enum AspectRatioPreset: String, CaseIterable, Codable, Identifiable {
    case free
    case widescreen16_9
    case table4_3
    case square1_1
    case letterPortrait
    case a4Portrait

    var id: String { rawValue }

    var label: String {
        switch self {
        case .free: return "Free"
        case .widescreen16_9: return "16:9"
        case .table4_3: return "4:3"
        case .square1_1: return "1:1"
        case .letterPortrait: return "Letter (8.5×11)"
        case .a4Portrait: return "A4"
        }
    }

    var ratio: Float? {
        switch self {
        case .free: return nil
        case .widescreen16_9: return 16.0 / 9.0
        case .table4_3: return 4.0 / 3.0
        case .square1_1: return 1.0
        case .letterPortrait: return 8.5 / 11.0
        case .a4Portrait: return 210.0 / 297.0
        }
    }
}

enum DocumentEnhanceMode: String, CaseIterable, Codable, Identifiable {
    case original = "original"
    case cleanPaper = "clean_paper"
    case highContrastBw = "high_contrast_bw"

    var id: String { rawValue }

    var label: String {
        switch self {
        case .original: return "Original Photo"
        case .cleanPaper: return "Clean Paper"
        case .highContrastBw: return "High-Contrast B&W"
        }
    }
}

struct HomographyMatrix: Equatable {
    let m: [Double]

    init(m: [Double]) {
        precondition(m.count == 9, "HomographyMatrix requires 9 elements")
        self.m = m
    }

    func mapPoint(_ x: Double, _ y: Double) -> (Double, Double) {
        let w = m[6] * x + m[7] * y + m[8]
        guard abs(w) >= 1e-12 else { return (x, y) }
        return ((m[0] * x + m[1] * y + m[2]) / w, (m[3] * x + m[4] * y + m[5]) / w)
    }

    func mapPoint(_ p: Point2f) -> Point2f {
        let (u, v) = mapPoint(Double(p.x), Double(p.y))
        return Point2f(x: Float(u), y: Float(v))
    }

    func inverted() -> HomographyMatrix? {
        let a00 = m[0], a01 = m[1], a02 = m[2]
        let a10 = m[3], a11 = m[4], a12 = m[5]
        let a20 = m[6], a21 = m[7], a22 = m[8]

        let c00 = a11 * a22 - a12 * a21
        let c01 = -(a10 * a22 - a12 * a20)
        let c02 = a10 * a21 - a11 * a20
        let c10 = -(a01 * a22 - a02 * a21)
        let c11 = a00 * a22 - a02 * a20
        let c12 = -(a00 * a21 - a01 * a20)
        let c20 = a01 * a12 - a02 * a11
        let c21 = -(a00 * a12 - a02 * a10)
        let c22 = a00 * a11 - a01 * a10

        let det = a00 * c00 + a01 * c01 + a02 * c02
        guard det.isFinite, abs(det) >= 1e-12 else { return nil }

        return Self.normalized([
            c00 / det, c10 / det, c20 / det,
            c01 / det, c11 / det, c21 / det,
            c02 / det, c12 / det, c22 / det
        ])
    }

    func composed(with other: HomographyMatrix) -> HomographyMatrix {
        var out = [Double](repeating: 0.0, count: 9)
        for r in 0..<3 {
            let r3 = r * 3
            for c in 0..<3 {
                out[r3 + c] =
                    m[r3 + 0] * other.m[0 + c] +
                    m[r3 + 1] * other.m[3 + c] +
                    m[r3 + 2] * other.m[6 + c]
            }
        }
        return Self.normalized(out)
    }

    static func identity() -> HomographyMatrix {
        HomographyMatrix(m: [1, 0, 0, 0, 1, 0, 0, 0, 1])
    }

    static func normalized(_ raw: [Double]) -> HomographyMatrix {
        var copy = raw
        let norm = copy[8]
        if norm.isFinite, abs(norm) > 1e-12 {
            for i in 0..<9 { copy[i] /= norm }
        }
        return HomographyMatrix(m: copy)
    }
}

struct WarpGeometry {
    let srcToDst: HomographyMatrix
    let dstToSrc: HomographyMatrix
    let clampedCorners: QuadCorners
    let outWidth: Int
    let outHeight: Int
}

enum HomographySolver {
    static func isStrictlyConvex(_ quad: QuadCorners, minCrossEps: Float = 1e-5) -> Bool {
        let pts = quad.asArray
        var sign: Float = 0.0
        for i in 0..<4 {
            let p0 = pts[i]
            let p1 = pts[(i + 1) % 4]
            let p2 = pts[(i + 2) % 4]
            let cross = (p1.x - p0.x) * (p2.y - p1.y) - (p1.y - p0.y) * (p2.x - p1.x)
            guard cross.isFinite, abs(cross) > minCrossEps else { return false }
            if sign == 0.0 {
                sign = cross
            } else if (sign > 0 && cross < 0) || (sign < 0 && cross > 0) {
                return false
            }
        }
        return true
    }

    static func isStrictlyClockwiseConvex(_ quad: QuadCorners, minCrossEps: Float = 1e-5) -> Bool {
        let pts = quad.asArray
        for i in 0..<4 {
            let p0 = pts[i]
            let p1 = pts[(i + 1) % 4]
            let p2 = pts[(i + 2) % 4]
            let cross = (p1.x - p0.x) * (p2.y - p1.y) - (p1.y - p0.y) * (p2.x - p1.x)
            guard cross.isFinite, cross > minCrossEps else { return false }
        }
        return true
    }

    static func orderAndClampConvex(_ quad: QuadCorners, minMargin: Float = 0.0) -> QuadCorners {
        let lo = max(0.0, min(0.25, minMargin))
        let hi: Float = 1.0 - lo
        func clampPt(_ p: Point2f) -> Point2f {
            let fx = p.x.isFinite ? min(hi, max(lo, p.x)) : 0.5
            let fy = p.y.isFinite ? min(hi, max(lo, p.y)) : 0.5
            return Point2f(x: fx, y: fy)
        }

        let clamped = quad.asArray.map(clampPt)
        let clampedQuad = QuadCorners(topLeft: clamped[0], topRight: clamped[1], bottomRight: clamped[2], bottomLeft: clamped[3])
        let leftMidX = (clamped[0].x + clamped[3].x) * 0.5
        let rightMidX = (clamped[1].x + clamped[2].x) * 0.5
        let topMidY = (clamped[0].y + clamped[1].y) * 0.5
        let botMidY = (clamped[3].y + clamped[2].y) * 0.5
        if leftMidX < rightMidX &&
            topMidY < botMidY &&
            isStrictlyClockwiseConvex(clampedQuad, minCrossEps: 1e-4) &&
            polygonArea(clamped) >= 1e-4 {
            return clampedQuad
        }

        let cx = clamped.reduce(0.0) { $0 + $1.x } / 4.0
        let cy = clamped.reduce(0.0) { $0 + $1.y } / 4.0

        let angularSorted = clamped.sorted {
            atan2(Double($0.y - cy), Double($0.x - cx)) < atan2(Double($1.y - cy), Double($1.x - cx))
        }
        var startIdx = 0
        var bestSum = Float.infinity
        for i in 0..<4 {
            let s = angularSorted[i].x + angularSorted[i].y
            if s < bestSum {
                bestSum = s
                startIdx = i
            }
        }
        var pts = (0..<4).map { angularSorted[(startIdx + $0) % 4] }

        for _ in 0..<4 {
            for i in 0..<4 {
                let prev = pts[(i + 3) % 4]
                let curr = pts[i]
                let next = pts[(i + 1) % 4]
                let cross = (curr.x - prev.x) * (next.y - curr.y) - (curr.y - prev.y) * (next.x - curr.x)
                if cross <= 1e-4 {
                    let ex = next.x - prev.x
                    let ey = next.y - prev.y
                    let len = max(1e-5, hypot(ex, ey))
                    let nx = ey / len
                    let ny = -ex / len
                    let mx = (prev.x + next.x) * 0.5
                    let my = (prev.y + next.y) * 0.5
                    let pushDist = max(0.02, min(0.18, len * 0.18))
                    pts[i] = clampPt(Point2f(x: mx + nx * pushDist, y: my + ny * pushDist))
                }
            }
        }

        let ordered = QuadCorners(topLeft: pts[0], topRight: pts[1], bottomRight: pts[2], bottomLeft: pts[3])
        if !isStrictlyConvex(ordered) || polygonArea(pts) < 1e-4 {
            let safeLo = max(lo, 0.08)
            let safeHi = 1.0 - safeLo
            return QuadCorners(
                topLeft: Point2f(x: safeLo, y: safeLo),
                topRight: Point2f(x: safeHi, y: safeLo),
                bottomRight: Point2f(x: safeHi, y: safeHi),
                bottomLeft: Point2f(x: safeLo, y: safeHi)
            )
        }
        return ordered
    }

    static func moveCornerKeepingConvex(
        _ quad: QuadCorners,
        cornerIndex: Int,
        target: Point2f,
        minMargin: Float = 0.01
    ) -> QuadCorners {
        let lo = max(0.0, min(0.25, minMargin))
        let hi: Float = 1.0 - lo
        func clampPt(_ p: Point2f) -> Point2f {
            let fx = p.x.isFinite ? min(hi, max(lo, p.x)) : 0.5
            let fy = p.y.isFinite ? min(hi, max(lo, p.y)) : 0.5
            return Point2f(x: fx, y: fy)
        }
        func withCorner(_ pts: [Point2f], idx: Int, pt: Point2f) -> QuadCorners {
            var copy = pts
            copy[idx] = pt
            return QuadCorners(topLeft: copy[0], topRight: copy[1], bottomRight: copy[2], bottomLeft: copy[3])
        }

        let base = orderAndClampConvex(quad, minMargin: lo)
        guard (0..<4).contains(cornerIndex) else { return base }

        let basePts = base.asArray
        let desired = clampPt(target)
        let direct = withCorner(basePts, idx: cornerIndex, pt: desired)
        if isStrictlyClockwiseConvex(direct, minCrossEps: 1e-4) && polygonArea(direct.asArray) >= 2e-4 {
            return direct
        }

        let prev = basePts[(cornerIndex + 3) % 4]
        let next = basePts[(cornerIndex + 1) % 4]
        let opp = basePts[(cornerIndex + 2) % 4]
        let planeMargin: Float = 0.015

        func projectHalfPlane(_ p: Point2f, _ a: Point2f, _ b: Point2f) -> Point2f {
            let vx = b.x - a.x
            let vy = b.y - a.y
            let len = hypot(vx, vy)
            if len < 1e-6 { return p }
            let cross = (p.x - a.x) * vy - (p.y - a.y) * vx
            let req = planeMargin * len
            if cross >= req { return p }
            let push = (req - cross) / (len * len)
            return Point2f(x: p.x + vy * push, y: p.y - vx * push)
        }

        var proj = desired
        for _ in 0..<4 {
            proj = projectHalfPlane(proj, prev, next)
            proj = projectHalfPlane(proj, prev, opp)
            proj = projectHalfPlane(proj, opp, next)
            proj = clampPt(proj)
        }
        let projectedQuad = withCorner(basePts, idx: cornerIndex, pt: proj)
        if isStrictlyClockwiseConvex(projectedQuad, minCrossEps: 1e-4) && polygonArea(projectedQuad.asArray) >= 2e-4 {
            return projectedQuad
        }

        let origin = basePts[cornerIndex]
        var goodT: Float = 0.0
        var badT: Float = 1.0
        for _ in 0..<16 {
            let midT = 0.5 * (goodT + badT)
            let candidatePt = clampPt(
                Point2f(
                    x: origin.x + (desired.x - origin.x) * midT,
                    y: origin.y + (desired.y - origin.y) * midT
                )
            )
            let candQuad = withCorner(basePts, idx: cornerIndex, pt: candidatePt)
            if isStrictlyClockwiseConvex(candQuad, minCrossEps: 1e-4) && polygonArea(candQuad.asArray) >= 2e-4 {
                goodT = midT
            } else {
                badT = midT
            }
        }
        let safePt = clampPt(
            Point2f(
                x: origin.x + (desired.x - origin.x) * goodT,
                y: origin.y + (desired.y - origin.y) * goodT
            )
        )
        return withCorner(basePts, idx: cornerIndex, pt: safePt)
    }

    static func solve(src: [Point2f], dst: [Point2f]) -> HomographyMatrix? {
        guard src.count == 4, dst.count == 4 else { return nil }
        guard let (srcNorm, tSrc) = normalizePoints(src),
              let (dstNorm, tDst) = normalizePoints(dst) else { return nil }

        var a = [[Double]](repeating: [Double](repeating: 0.0, count: 9), count: 8)
        for i in 0..<4 {
            let (x, y) = srcNorm[i]
            let (u, v) = dstNorm[i]
            let r0 = i * 2
            a[r0][0] = x; a[r0][1] = y; a[r0][2] = 1.0; a[r0][6] = -u * x; a[r0][7] = -u * y; a[r0][8] = u
            let r1 = r0 + 1
            a[r1][3] = x; a[r1][4] = y; a[r1][5] = 1.0; a[r1][6] = -v * x; a[r1][7] = -v * y; a[r1][8] = v
        }

        guard let hVec = solveLinearSystem8x8(&a),
              let tDstInv = tDst.inverted() else { return nil }
        let hNorm = HomographyMatrix(m: [
            hVec[0], hVec[1], hVec[2],
            hVec[3], hVec[4], hVec[5],
            hVec[6], hVec[7], 1.0
        ])
        return HomographyMatrix.normalized(tDstInv.composed(with: hNorm).composed(with: tSrc).m)
    }

    static func solveRectification(
        cornersNormalized: QuadCorners,
        srcWidth: Int,
        srcHeight: Int,
        targetMaxDim: Int = 1280,
        aspectPreset: AspectRatioPreset = .free,
        quarterTurns: Int = 0
    ) -> WarpGeometry {
        let clamped = orderAndClampConvex(cornersNormalized)
        let safeW = max(16, srcWidth)
        let safeH = max(16, srcHeight)
        let srcPx = clamped.toPixelSpace(width: safeW, height: safeH)

        let topW = hypot(Double(srcPx.topRight.x - srcPx.topLeft.x), Double(srcPx.topRight.y - srcPx.topLeft.y))
        let botW = hypot(Double(srcPx.bottomRight.x - srcPx.bottomLeft.x), Double(srcPx.bottomRight.y - srcPx.bottomLeft.y))
        let leftH = hypot(Double(srcPx.bottomLeft.x - srcPx.topLeft.x), Double(srcPx.bottomLeft.y - srcPx.topLeft.y))
        let rightH = hypot(Double(srcPx.bottomRight.x - srcPx.topRight.x), Double(srcPx.bottomRight.y - srcPx.topRight.y))

        let rawRatio = max(0.2, ((topW + botW) * 0.5) / max(1.0, (leftH + rightH) * 0.5))
        let oddTurns = ((((quarterTurns % 4) + 4) % 4) % 2) == 1
        let targetRatio: Double
        if let preset = aspectPreset.ratio {
            targetRatio = Double(preset)
        } else if oddTurns {
            targetRatio = 1.0 / rawRatio
        } else {
            targetRatio = rawRatio
        }
        let clampedRatio = min(4.0, max(0.25, targetRatio))

        let cappedMax = max(16, targetMaxDim)
        let rawOutW = clampedRatio >= 1.0 ? cappedMax : Int((Double(cappedMax) * clampedRatio).rounded())
        let rawOutH = clampedRatio >= 1.0 ? Int((Double(cappedMax) / clampedRatio).rounded()) : cappedMax
        let outW = max(16, min(cappedMax, rawOutW) & ~1)
        let outH = max(16, min(cappedMax, rawOutH) & ~1)

        let baseDst = QuadCorners(
            topLeft: Point2f(x: 0, y: 0),
            topRight: Point2f(x: Float(outW - 1), y: 0),
            bottomRight: Point2f(x: Float(outW - 1), y: Float(outH - 1)),
            bottomLeft: Point2f(x: 0, y: Float(outH - 1))
        ).rotated90(quarterTurns)

        let srcList = srcPx.asArray
        let dstList = baseDst.asArray
        let srcToDst = solve(src: srcList, dst: dstList) ?? HomographyMatrix.identity()
        let dstToSrc = solve(src: dstList, dst: srcList) ?? srcToDst.inverted() ?? HomographyMatrix.identity()

        return WarpGeometry(
            srcToDst: srcToDst,
            dstToSrc: dstToSrc,
            clampedCorners: clamped,
            outWidth: outW,
            outHeight: outH
        )
    }

    private static func polygonArea(_ pts: [Point2f]) -> Float {
        var area: Float = 0.0
        for i in 0..<pts.count {
            let a = pts[i]
            let b = pts[(i + 1) % pts.count]
            area += a.x * b.y - b.x * a.y
        }
        return abs(area) * 0.5
    }

    private static func normalizePoints(_ pts: [Point2f]) -> ([(Double, Double)], HomographyMatrix)? {
        var cx = 0.0, cy = 0.0
        for p in pts {
            cx += Double(p.x)
            cy += Double(p.y)
        }
        cx /= Double(pts.count)
        cy /= Double(pts.count)

        var meanDist = 0.0
        for p in pts {
            meanDist += hypot(Double(p.x) - cx, Double(p.y) - cy)
        }
        meanDist /= Double(pts.count)
        guard meanDist.isFinite, meanDist >= 1e-9 else { return nil }

        let scale = sqrt(2.0) / meanDist
        let normPts = pts.map { ((Double($0.x) - cx) * scale, (Double($0.y) - cy) * scale) }
        let t = HomographyMatrix(m: [
            scale, 0.0, -scale * cx,
            0.0, scale, -scale * cy,
            0.0, 0.0, 1.0
        ])
        return (normPts, t)
    }

    private static func solveLinearSystem8x8(_ m: inout [[Double]]) -> [Double]? {
        let n = 8
        for col in 0..<n {
            var pivotRow = col
            var maxVal = abs(m[col][col])
            for r in (col + 1)..<n {
                let v = abs(m[r][col])
                if v > maxVal {
                    maxVal = v
                    pivotRow = r
                }
            }
            guard maxVal >= 1e-12 else { return nil }
            if pivotRow != col {
                m.swapAt(col, pivotRow)
            }
            let diag = m[col][col]
            for c in col...n { m[col][c] /= diag }
            for r in 0..<n where r != col {
                let factor = m[r][col]
                if abs(factor) < 1e-18 { continue }
                for c in col...n { m[r][c] -= factor * m[col][c] }
            }
        }
        return (0..<n).map { m[$0][n] }
    }
}

/// Hardware-accelerated CoreImage perspective warper & document cleanup pipeline for iOS & macOS.
final class ApplePerspectiveWarper {
    let ciContext: CIContext

    init(useSoftwareRenderer: Bool = false) {
        self.ciContext = CIContext(options: [.useSoftwareRenderer: useSoftwareRenderer])
    }

    func warpImage(
        _ input: CIImage,
        cornersNormalized: QuadCorners,
        targetMaxDim: Int = 1280,
        aspectPreset: AspectRatioPreset = .free,
        quarterTurns: Int = 0,
        enhanceMode: DocumentEnhanceMode = .original
    ) -> CIImage? {
        let ext = input.extent
        guard ext.width >= 2, ext.height >= 2 else { return nil }

        let geom = HomographySolver.solveRectification(
            cornersNormalized: cornersNormalized,
            srcWidth: Int(ext.width.rounded()),
            srcHeight: Int(ext.height.rounded()),
            targetMaxDim: targetMaxDim,
            aspectPreset: aspectPreset,
            quarterTurns: quarterTurns
        )

        let q = geom.clampedCorners
        func toCoreImagePoint(_ pt: Point2f) -> CGPoint {
            CGPoint(
                x: ext.minX + CGFloat(pt.x) * ext.width,
                y: ext.minY + CGFloat(1.0 - pt.y) * ext.height
            )
        }

        let perspective = CIFilter.perspectiveCorrection()
        perspective.inputImage = input
        perspective.topLeft = toCoreImagePoint(q.topLeft)
        perspective.topRight = toCoreImagePoint(q.topRight)
        perspective.bottomRight = toCoreImagePoint(q.bottomRight)
        perspective.bottomLeft = toCoreImagePoint(q.bottomLeft)

        guard var warped = perspective.outputImage, warped.extent.width > 1, warped.extent.height > 1 else {
            return nil
        }

        let steps = ((quarterTurns % 4) + 4) % 4
        switch steps {
        case 1: warped = warped.oriented(.right)
        case 2: warped = warped.oriented(.down)
        case 3: warped = warped.oriented(.left)
        default: break
        }

        let wExt = warped.extent
        let scaleX = CGFloat(geom.outWidth) / max(1.0, wExt.width)
        let scaleY = CGFloat(geom.outHeight) / max(1.0, wExt.height)
        warped = warped
            .transformed(by: CGAffineTransform(translationX: -wExt.minX, y: -wExt.minY))
            .transformed(by: CGAffineTransform(scaleX: scaleX, y: scaleY))
            .cropped(to: CGRect(x: 0, y: 0, width: geom.outWidth, height: geom.outHeight))

        return applyEnhanceFilter(warped, mode: enhanceMode)
    }

    func renderCGImage(
        _ input: CIImage,
        cornersNormalized: QuadCorners,
        targetMaxDim: Int = 1280,
        aspectPreset: AspectRatioPreset = .free,
        quarterTurns: Int = 0,
        enhanceMode: DocumentEnhanceMode = .original
    ) -> CGImage? {
        guard let output = warpImage(
            input,
            cornersNormalized: cornersNormalized,
            targetMaxDim: targetMaxDim,
            aspectPreset: aspectPreset,
            quarterTurns: quarterTurns,
            enhanceMode: enhanceMode
        ) else { return nil }
        return ciContext.createCGImage(output, from: output.extent)
    }

    private func applyEnhanceFilter(_ image: CIImage, mode: DocumentEnhanceMode) -> CIImage {
        switch mode {
        case .original:
            return image
        case .cleanPaper:
            let shadowLift = CIFilter.highlightShadowAdjust()
            shadowLift.inputImage = image
            shadowLift.highlightAmount = 1.0
            shadowLift.shadowAmount = 0.85

            let controls = CIFilter.colorControls()
            controls.inputImage = shadowLift.outputImage ?? image
            controls.saturation = 0.85
            controls.contrast = 1.25
            controls.brightness = 0.08

            let sharpen = CIFilter.unsharpMask()
            sharpen.inputImage = controls.outputImage ?? image
            sharpen.radius = 1.2
            sharpen.intensity = 0.45
            return (sharpen.outputImage ?? image).cropped(to: image.extent)
        case .highContrastBw:
            let noir = CIFilter.photoEffectNoir()
            noir.inputImage = image

            let controls = CIFilter.colorControls()
            controls.inputImage = noir.outputImage ?? image
            controls.contrast = 1.85
            controls.brightness = 0.14
            return (controls.outputImage ?? image).cropped(to: image.extent)
        }
    }
}
