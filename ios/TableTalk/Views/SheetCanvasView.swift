import CoreGraphics
import SwiftUI
#if os(iOS)
import UIKit
#endif

struct SheetCanvasView: View {
    @ObservedObject var viewModel: TableTalkViewModel
    let activeCharacter: CharacterSheetDoc
    let page: CharacterSheetPage
    let onRequestImport: () -> Void

    @State private var viewportTransform = MapViewportTransform.fit
    @State private var gestureBaseTransform: MapViewportTransform? = nil
    @State private var viewportSize = CGSize(width: 640, height: 820)
    @State private var draftStroke: SheetInkStroke? = nil
    @State private var eraserCursorNorm: NormalizedPoint? = nil
    @State private var isPinching = false

    var body: some View {
        let tb = viewModel.sheetToolbarState
        let ink = viewModel.activeSheetInkPage
        let pageCG = viewModel.loadSavedSheetPageCGImage(characterId: activeCharacter.id, page: page)
        let pageAspect: CGFloat = {
            if page.width > 0 && page.height > 0 {
                return min(2.2, max(0.45, CGFloat(page.width) / CGFloat(page.height)))
            }
            if let pageCG, pageCG.height > 0 {
                return min(2.2, max(0.45, CGFloat(pageCG.width) / CGFloat(pageCG.height)))
            }
            return 8.5 / 11.0
        }()

        VStack(alignment: .leading, spacing: 8) {
            // Primary drawing toolbar
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 6) {
                    ForEach(SheetInkTool.allCases) { tool in
                        let selected = tb.activeTool == tool
                        Button {
                            viewModel.selectSheetTool(tool)
                        } label: {
                            Label(tool.label, systemImage: tool.systemImage)
                                .font(.caption2.weight(.semibold))
                        }
                        .buttonStyle(.bordered)
                        .tint(selected ? .teal : .secondary)
                    }

                    Button {
                        viewModel.toggleSheetStylusOnly(!tb.stylusOnlyDraw)
                    } label: {
                        Label(
                            tb.stylusOnlyDraw ? "Pencil Only" : "Touch + Pencil",
                            systemImage: "applepencil"
                        )
                        .font(.caption2.weight(.semibold))
                    }
                    .buttonStyle(.bordered)
                    .tint(tb.stylusOnlyDraw ? .teal : .secondary)

                    Button {
                        viewModel.undoSheetInk()
                    } label: {
                        Image(systemName: "arrow.uturn.backward")
                    }
                    .buttonStyle(.bordered)
                    .disabled(!tb.canUndo)

                    Button {
                        viewModel.redoSheetInk()
                    } label: {
                        Image(systemName: "arrow.uturn.forward")
                    }
                    .buttonStyle(.bordered)
                    .disabled(!tb.canRedo)

                    Button(role: .destructive) {
                        viewModel.clearSheetInk()
                    } label: {
                        Image(systemName: "trash")
                    }
                    .buttonStyle(.bordered)
                    .disabled(ink.strokes.isEmpty && ink.stamps.isEmpty)

                    Button {
                        let crop = FloatingMiniSheetEngine.captureZoomCrop(
                            transform: viewportTransform,
                            viewportW: max(1, viewportSize.width),
                            viewportH: max(1, viewportSize.height),
                            pageAspect: pageAspect
                        )
                        viewModel.pinActivePageToMiniSheet(crop: crop)
                    } label: {
                        Label("Pin Mini-Sheet", systemImage: "pin.fill")
                            .font(.caption2.weight(.semibold))
                    }
                    .buttonStyle(.bordered)
                    .tint(.teal)
                }
            }

            // Contextual color / stamp options + zoom HUD
            HStack(spacing: 8) {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 8) {
                        switch tb.activeTool {
                        case .pen:
                            Text("Pen:")
                                .font(.caption2)
                                .foregroundStyle(.secondary)
                            ForEach(SheetInkPalette.penSwatches, id: \.argb) { swatch in
                                swatchButton(argb: swatch.argb, selected: tb.penColorArgb == swatch.argb) {
                                    viewModel.selectSheetPenColor(swatch.argb)
                                }
                            }
                        case .highlighter:
                            Text("Highlight:")
                                .font(.caption2)
                                .foregroundStyle(.secondary)
                            ForEach(SheetInkPalette.highlighterSwatches, id: \.argb) { swatch in
                                swatchButton(argb: swatch.argb, selected: tb.highlighterColorArgb == swatch.argb) {
                                    viewModel.selectSheetHighlighterColor(swatch.argb)
                                }
                            }
                        case .pencil:
                            Text("Graphite Pencil · Non-destructive vector ink")
                                .font(.caption2)
                                .foregroundStyle(.secondary)
                        case .eraser:
                            Text("Precision Eraser · Erases ink & stamps only")
                                .font(.caption2)
                                .foregroundStyle(.red)
                        case .panZoom:
                            Text("Drag to pan · Pinch to zoom")
                                .font(.caption2)
                                .foregroundStyle(.secondary)
                        case .stamp:
                            ForEach(SheetInkPalette.stampPresets, id: \.self) { preset in
                                Button(preset.isEmpty ? "Text" : preset) {
                                    viewModel.updateSheetStampConfig(preset: preset, text: tb.stampText)
                                }
                                .font(.caption2.weight(.semibold))
                                .buttonStyle(.bordered)
                                .tint(tb.stampPreset == preset ? .teal : .secondary)
                            }
                            ForEach(SheetInkPalette.penSwatches, id: \.argb) { swatch in
                                swatchButton(argb: swatch.argb, selected: tb.penColorArgb == swatch.argb) {
                                    viewModel.selectSheetPenColor(swatch.argb)
                                }
                            }
                        }
                    }
                }

                HStack(spacing: 4) {
                    Button {
                        zoomStep(factor: 0.72, pageAspect: pageAspect)
                    } label: {
                        Image(systemName: "minus.magnifyingglass")
                    }
                    .buttonStyle(.bordered)
                    .controlSize(.mini)

                    Button("\(Int((viewportTransform.scale * 100).rounded()))%") {
                        viewportTransform = .fit
                    }
                    .font(.caption2.monospacedDigit().weight(.semibold))
                    .buttonStyle(.bordered)
                    .controlSize(.mini)

                    Button {
                        zoomStep(factor: 1.4, pageAspect: pageAspect)
                    } label: {
                        Image(systemName: "plus.magnifyingglass")
                    }
                    .buttonStyle(.bordered)
                    .controlSize(.mini)
                }
            }

            if tb.activeTool == .stamp {
                HStack(spacing: 8) {
                    TextField(
                        tb.stampPreset.isEmpty ? "Stamp text" : "\(tb.stampPreset) value",
                        text: Binding(
                            get: { tb.stampText },
                            set: { viewModel.updateSheetStampConfig(preset: tb.stampPreset, text: $0) }
                        )
                    )
                    .textFieldStyle(.roundedBorder)

                    Text("Tap sheet to stamp")
                        .font(.caption2)
                        .foregroundStyle(.teal)
                }
            }

            // Zoomable sheet + vector ink + vector stamps canvas
            GeometryReader { geo in
                let vw = max(1, geo.size.width)
                let vh = max(1, geo.size.height)

                ZStack {
                    Color(red: 0.06, green: 0.09, blue: 0.16)

                    Canvas { ctx, size in
                        viewportSizeChanged(size)
                        let rect = MapGridEngine.transformedBoardRect(
                            viewportW: size.width,
                            viewportH: size.height,
                            boardAspect: pageAspect,
                            transform: viewportTransform
                        )

                        // Locked background flattened sheet PNG
                        if let pageCG {
                            ctx.draw(
                                Image(decorative: pageCG, scale: 1.0),
                                in: CGRect(x: rect.left, y: rect.top, width: rect.width, height: rect.height)
                            )
                        } else {
                            ctx.fill(
                                Path(CGRect(x: rect.left, y: rect.top, width: rect.width, height: rect.height)),
                                with: .color(.white)
                            )
                        }

                        // Highlighters underneath
                        for stroke in ink.strokes where stroke.tool == .highlighter {
                            drawVectorStroke(ctx: &ctx, rect: rect, stroke: stroke)
                        }
                        if let ds = draftStroke, ds.tool == .highlighter {
                            drawVectorStroke(ctx: &ctx, rect: rect, stroke: ds)
                        }

                        // Crisp Pencil & Pen strokes
                        for stroke in ink.strokes where stroke.tool != .highlighter {
                            drawVectorStroke(ctx: &ctx, rect: rect, stroke: stroke)
                        }
                        if let ds = draftStroke, ds.tool != .highlighter {
                            drawVectorStroke(ctx: &ctx, rect: rect, stroke: ds)
                        }

                        // Resolution-independent Vector Stamps
                        for stamp in ink.stamps {
                            let text = stamp.displayText
                            guard !text.isEmpty else { continue }
                            let cx = rect.left + CGFloat(stamp.x) * rect.width
                            let cy = rect.top + CGFloat(stamp.y) * rect.height
                            let fontSize = max(9.0, rect.height * CGFloat(stamp.fontSizeNorm))
                            let stampColor = Color(argb: stamp.colorArgb)
                            let resolved = ctx.resolve(
                                Text(text)
                                    .font(.system(size: fontSize, weight: .bold, design: .monospaced))
                                    .foregroundColor(stampColor)
                            )
                            let textSize = resolved.measure(in: CGSize(width: rect.width, height: rect.height))
                            let padX = max(4.0, rect.height * 0.008)
                            let padY = max(2.0, rect.height * 0.004)
                            let pillRect = CGRect(
                                x: cx - textSize.width * 0.5 - padX,
                                y: cy - textSize.height * 0.5 - padY,
                                width: textSize.width + padX * 2,
                                height: textSize.height + padY * 2
                            )
                            let rounded = Path(roundedRect: pillRect, cornerRadius: padX)
                            ctx.fill(rounded, with: .color(.white.opacity(0.90)))
                            ctx.stroke(rounded, with: .color(stampColor.opacity(0.65)), lineWidth: 1.2)
                            ctx.draw(resolved, at: CGPoint(x: cx, y: cy), anchor: .center)
                        }

                        // Precision Eraser cursor preview
                        if let eNorm = eraserCursorNorm {
                            let ex = rect.left + CGFloat(eNorm.x) * rect.width
                            let ey = rect.top + CGFloat(eNorm.y) * rect.height
                            let radPx = CGFloat(min(0.03, max(0.006, 0.022 / Float(viewportTransform.scale)))) * rect.height
                            let ring = Path(ellipseIn: CGRect(x: ex - radPx, y: ey - radPx, width: radPx * 2, height: radPx * 2))
                            ctx.fill(ring, with: .color(Color.red.opacity(0.20)))
                            ctx.stroke(ring, with: .color(.red), lineWidth: 1.5)
                        }
                    }

                    #if os(iOS)
                    if tb.stylusOnlyDraw {
                        ApplePencilCaptureOverlay { event in
                            handlePencilEvent(event, vw: vw, vh: vh, pageAspect: pageAspect)
                        }
                    }
                    #endif
                }
                .clipShape(RoundedRectangle(cornerRadius: 12))
                .contentShape(Rectangle())
                .gesture(
                    DragGesture(minimumDistance: 0)
                        .onChanged { value in
                            guard !isPinching else { return }
                            let currentTool = tb.stylusOnlyDraw ? SheetInkTool.panZoom : tb.activeTool
                            let norm = screenToClampedNorm(value.location, vw: vw, vh: vh, pageAspect: pageAspect)

                            if currentTool == .panZoom {
                                let base = gestureBaseTransform ?? viewportTransform
                                if gestureBaseTransform == nil { gestureBaseTransform = viewportTransform }
                                viewportTransform = MapGridEngine.clampTransform(
                                    MapViewportTransform(
                                        scale: base.scale,
                                        panX: base.panX + value.translation.width,
                                        panY: base.panY + value.translation.height
                                    ),
                                    viewportW: vw,
                                    viewportH: vh,
                                    boardAspect: pageAspect
                                )
                            } else if currentTool.isInkStrokeTool {
                                if draftStroke == nil {
                                    let style = strokeStyle(for: currentTool, tb: tb)
                                    draftStroke = SheetInkStroke(
                                        id: UUID().uuidString,
                                        tool: currentTool,
                                        colorArgb: style.color,
                                        widthNorm: style.width,
                                        alpha: style.alpha,
                                        points: [norm],
                                        createdAtMs: Int64(Date().timeIntervalSince1970 * 1000)
                                    )
                                } else if var working = draftStroke {
                                    let nextPts = SheetInkEngine.appendPointFiltered(working.points, next: norm)
                                    if nextPts.count != working.points.count {
                                        working.points = nextPts
                                        draftStroke = working
                                    }
                                }
                            } else if currentTool == .eraser {
                                if eraserCursorNorm == nil {
                                    viewModel.beginSheetEraseSession()
                                }
                                eraserCursorNorm = norm
                                let radiusNorm = min(0.03, max(0.006, 0.022 / Float(viewportTransform.scale)))
                                viewModel.eraseSheetInkAt(norm, radiusNorm: radiusNorm, pageAspect: Float(pageAspect))
                            }
                        }
                        .onEnded { value in
                            gestureBaseTransform = nil
                            let currentTool = tb.stylusOnlyDraw ? SheetInkTool.panZoom : tb.activeTool
                            let norm = screenToClampedNorm(value.location, vw: vw, vh: vh, pageAspect: pageAspect)
                            if !isPinching {
                                if currentTool.isInkStrokeTool, let finished = draftStroke {
                                    viewModel.commitSheetInkStroke(finished)
                                } else if currentTool == .eraser {
                                    viewModel.endSheetEraseSession()
                                } else if currentTool == .stamp && hypot(value.translation.width, value.translation.height) < 12.0 {
                                    let val = tb.stampText.isEmpty ? (tb.stampPreset.isEmpty ? "Note" : "0") : tb.stampText
                                    viewModel.placeSheetStamp(
                                        SheetTextStamp(
                                            id: UUID().uuidString,
                                            text: val,
                                            labelPrefix: tb.stampPreset,
                                            x: norm.x,
                                            y: norm.y,
                                            colorArgb: tb.penColorArgb,
                                            fontSizeNorm: 0.024,
                                            createdAtMs: Int64(Date().timeIntervalSince1970 * 1000)
                                        )
                                    )
                                }
                            }
                            draftStroke = nil
                            eraserCursorNorm = nil
                        }
                )
                .simultaneousGesture(
                    MagnificationGesture()
                        .onChanged { mag in
                            isPinching = true
                            draftStroke = nil
                            if eraserCursorNorm != nil {
                                eraserCursorNorm = nil
                                viewModel.endSheetEraseSession()
                            }
                            let base = gestureBaseTransform ?? viewportTransform
                            if gestureBaseTransform == nil { gestureBaseTransform = viewportTransform }
                            viewportTransform = MapGridEngine.clampTransform(
                                MapViewportTransform(scale: base.scale * mag, panX: base.panX, panY: base.panY),
                                viewportW: vw,
                                viewportH: vh,
                                boardAspect: pageAspect
                            )
                        }
                        .onEnded { _ in
                            gestureBaseTransform = nil
                            isPinching = false
                        }
                )
            }
            .aspectRatio(min(1.5, max(0.6, pageAspect)), contentMode: .fit)
            .frame(minHeight: 280, maxHeight: 540)
            .onChange(of: page.id) { _ in
                viewportTransform = .fit
                draftStroke = nil
                eraserCursorNorm = nil
            }
            .onChange(of: viewModel.restoredZoomCropSeq) { _ in
                if let crop = viewModel.restoredZoomCrop {
                    viewportTransform = FloatingMiniSheetEngine.transformForZoomCrop(
                        crop: crop,
                        viewportW: max(1, viewportSize.width),
                        viewportH: max(1, viewportSize.height),
                        pageAspect: pageAspect
                    )
                }
            }

            // Quick bottom page strip: Page 1 · Page 2 · + Add Page
            let activeIdx = activeCharacter.pages.firstIndex(where: { $0.id == page.id }) ?? 0
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 6) {
                    ForEach(Array(activeCharacter.pages.enumerated()), id: \.element.id) { idx, item in
                        let selected = item.id == page.id
                        Button {
                            viewModel.selectSheetPage(characterId: activeCharacter.id, pageId: item.id)
                        } label: {
                            Text("Page \(idx + 1)")
                                .font(.caption2.weight(.semibold))
                                .padding(.horizontal, 9)
                                .padding(.vertical, 5)
                                .background(selected ? Color.teal.opacity(0.22) : Color.secondary.opacity(0.14))
                                .foregroundStyle(selected ? .teal : .primary)
                                .clipShape(Capsule())
                        }
                        .buttonStyle(.plain)
                    }

                    Button {
                        viewModel.setSheetScannerCameraOpen(true)
                    } label: {
                        Label("+ Cam", systemImage: "camera")
                            .font(.caption2.weight(.semibold))
                    }
                    .buttonStyle(.bordered)
                    .controlSize(.small)

                    Button {
                        onRequestImport()
                    } label: {
                        Label("+ PDF/Photo", systemImage: "doc.badge.plus")
                            .font(.caption2.weight(.semibold))
                    }
                    .buttonStyle(.bordered)
                    .controlSize(.small)

                    Button {
                        viewModel.reorderSheetPage(characterId: activeCharacter.id, fromIndex: activeIdx, toIndex: activeIdx - 1)
                    } label: {
                        Image(systemName: "arrow.left")
                    }
                    .buttonStyle(.bordered)
                    .controlSize(.small)
                    .disabled(activeIdx <= 0)

                    Button {
                        viewModel.reorderSheetPage(characterId: activeCharacter.id, fromIndex: activeIdx, toIndex: activeIdx + 1)
                    } label: {
                        Image(systemName: "arrow.right")
                    }
                    .buttonStyle(.bordered)
                    .controlSize(.small)
                    .disabled(activeIdx >= activeCharacter.pages.count - 1)

                    Button(role: .destructive) {
                        viewModel.deleteSheetPage(characterId: activeCharacter.id, pageId: page.id)
                    } label: {
                        Image(systemName: "trash")
                    }
                    .buttonStyle(.bordered)
                    .controlSize(.small)
                }
            }
        }
    }

    private func viewportSizeChanged(_ size: CGSize) {
        if abs(size.width - viewportSize.width) > 1 || abs(size.height - viewportSize.height) > 1 {
            DispatchQueue.main.async {
                self.viewportSize = size
            }
        }
    }

    private func swatchButton(argb: UInt64, selected: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Circle()
                .fill(Color(argb: argb))
                .frame(width: 22, height: 22)
                .overlay(
                    Circle().stroke(selected ? Color.teal : Color.secondary.opacity(0.45), lineWidth: selected ? 2.5 : 1)
                )
        }
        .buttonStyle(.plain)
    }

    private func zoomStep(factor: CGFloat, pageAspect: CGFloat) {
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
            boardAspect: pageAspect
        )
    }

    private func screenToClampedNorm(_ point: CGPoint, vw: CGFloat, vh: CGFloat, pageAspect: CGFloat) -> NormalizedPoint {
        let raw = MapGridEngine.screenToBoard(
            sx: point.x,
            sy: point.y,
            viewportW: vw,
            viewportH: vh,
            boardAspect: pageAspect,
            transform: viewportTransform
        )
        return NormalizedPoint(
            x: min(1.0, max(0.0, raw.x)),
            y: min(1.0, max(0.0, raw.y))
        )
    }

    private func strokeStyle(for tool: SheetInkTool, tb: SheetCanvasToolbarState) -> (color: UInt64, width: Float, alpha: Float) {
        switch tool {
        case .pencil:
            return (SheetInkPalette.pencilColor, SheetInkPalette.pencilWidthNorm, SheetInkPalette.pencilAlpha)
        case .pen:
            return (tb.penColorArgb, SheetInkPalette.penWidthNorm, 1.0)
        case .highlighter:
            return (tb.highlighterColorArgb, SheetInkPalette.highlighterWidthNorm, SheetInkPalette.highlighterAlpha)
        default:
            return (tb.penColorArgb, SheetInkPalette.penWidthNorm, 1.0)
        }
    }

    private func drawVectorStroke(ctx: inout GraphicsContext, rect: BoardRect, stroke: SheetInkStroke) {
        guard !stroke.points.isEmpty else { return }
        let color = Color(argb: stroke.colorArgb).opacity(Double(min(1.0, max(0.05, stroke.alpha))))
        let widthPx = max(1.2, CGFloat(stroke.widthNorm) * rect.height)

        func toCG(_ pt: NormalizedPoint) -> CGPoint {
            CGPoint(x: rect.left + CGFloat(pt.x) * rect.width, y: rect.top + CGFloat(pt.y) * rect.height)
        }

        if stroke.points.count == 1 {
            let p = toCG(stroke.points[0])
            let r = widthPx * 0.55
            ctx.fill(Path(ellipseIn: CGRect(x: p.x - r, y: p.y - r, width: r * 2, height: r * 2)), with: .color(color))
            return
        }

        var path = Path()
        path.move(to: toCG(stroke.points[0]))
        if stroke.points.count == 2 {
            path.addLine(to: toCG(stroke.points[1]))
        } else {
            for i in 1..<(stroke.points.count - 1) {
                let cur = toCG(stroke.points[i])
                let next = toCG(stroke.points[i + 1])
                let mid = CGPoint(x: (cur.x + next.x) * 0.5, y: (cur.y + next.y) * 0.5)
                path.addQuadCurve(to: mid, control: cur)
            }
            path.addLine(to: toCG(stroke.points[stroke.points.count - 1]))
        }
        ctx.stroke(path, with: .color(color), style: StrokeStyle(lineWidth: widthPx, lineCap: .round, lineJoin: .round))
    }

    #if os(iOS)
    private func handlePencilEvent(_ event: PencilTouchEvent, vw: CGFloat, vh: CGFloat, pageAspect: CGFloat) {
        let tb = viewModel.sheetToolbarState
        let tool = tb.activeTool
        let norm = screenToClampedNorm(event.location, vw: vw, vh: vh, pageAspect: pageAspect)
        switch event.phase {
        case .began:
            if tool.isInkStrokeTool {
                let style = strokeStyle(for: tool, tb: tb)
                draftStroke = SheetInkStroke(
                    id: UUID().uuidString,
                    tool: tool,
                    colorArgb: style.color,
                    widthNorm: style.width,
                    alpha: style.alpha,
                    points: [norm],
                    createdAtMs: Int64(Date().timeIntervalSince1970 * 1000)
                )
            } else if tool == .eraser {
                viewModel.beginSheetEraseSession()
                eraserCursorNorm = norm
                let radiusNorm = min(0.03, max(0.006, 0.022 / Float(viewportTransform.scale)))
                viewModel.eraseSheetInkAt(norm, radiusNorm: radiusNorm, pageAspect: Float(pageAspect))
            }
        case .moved:
            if tool.isInkStrokeTool, var working = draftStroke {
                let nextPts = SheetInkEngine.appendPointFiltered(working.points, next: norm)
                if nextPts.count != working.points.count {
                    working.points = nextPts
                    draftStroke = working
                }
            } else if tool == .eraser {
                eraserCursorNorm = norm
                let radiusNorm = min(0.03, max(0.006, 0.022 / Float(viewportTransform.scale)))
                viewModel.eraseSheetInkAt(norm, radiusNorm: radiusNorm, pageAspect: Float(pageAspect))
            }
        case .ended:
            if tool.isInkStrokeTool, let finished = draftStroke {
                viewModel.commitSheetInkStroke(finished)
            } else if tool == .eraser {
                viewModel.endSheetEraseSession()
            } else if tool == .stamp {
                let val = tb.stampText.isEmpty ? (tb.stampPreset.isEmpty ? "Note" : "0") : tb.stampText
                viewModel.placeSheetStamp(
                    SheetTextStamp(
                        id: UUID().uuidString,
                        text: val,
                        labelPrefix: tb.stampPreset,
                        x: norm.x,
                        y: norm.y,
                        colorArgb: tb.penColorArgb,
                        fontSizeNorm: 0.024,
                        createdAtMs: Int64(Date().timeIntervalSince1970 * 1000)
                    )
                )
            }
            draftStroke = nil
            eraserCursorNorm = nil
        case .cancelled:
            if tool == .eraser { viewModel.endSheetEraseSession() }
            draftStroke = nil
            eraserCursorNorm = nil
        }
    }
    #endif
}

#if os(iOS)
private struct PencilTouchEvent {
    enum Phase {
        case began, moved, ended, cancelled
    }
    let phase: Phase
    let location: CGPoint
}

private struct ApplePencilCaptureOverlay: UIViewRepresentable {
    let onEvent: (PencilTouchEvent) -> Void

    func makeUIView(context: Context) -> PencilOnlyUIView {
        let v = PencilOnlyUIView()
        v.onEvent = onEvent
        return v
    }

    func updateUIView(_ uiView: PencilOnlyUIView, context: Context) {
        uiView.onEvent = onEvent
    }

    final class PencilOnlyUIView: UIView {
        var onEvent: ((PencilTouchEvent) -> Void)?

        override init(frame: CGRect) {
            super.init(frame: frame)
            backgroundColor = .clear
            isOpaque = false
            isMultipleTouchEnabled = true
        }

        required init?(coder: NSCoder) {
            fatalError("init(coder:) not supported")
        }

        override func point(inside point: CGPoint, with event: UIEvent?) -> Bool {
            // Only intercept hardware Apple Pencil touches; fingers pass through for zoom/pan palm rejection.
            if let touches = event?.allTouches, !touches.isEmpty {
                return touches.contains(where: { $0.type == .pencil })
            }
            return false
        }

        override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent?) {
            if let pencil = touches.first(where: { $0.type == .pencil }) {
                onEvent?(PencilTouchEvent(phase: .began, location: pencil.location(in: self)))
            }
        }

        override func touchesMoved(_ touches: Set<UITouch>, with event: UIEvent?) {
            if let pencil = touches.first(where: { $0.type == .pencil }) {
                onEvent?(PencilTouchEvent(phase: .moved, location: pencil.location(in: self)))
            }
        }

        override func touchesEnded(_ touches: Set<UITouch>, with event: UIEvent?) {
            if let pencil = touches.first(where: { $0.type == .pencil }) {
                onEvent?(PencilTouchEvent(phase: .ended, location: pencil.location(in: self)))
            }
        }

        override func touchesCancelled(_ touches: Set<UITouch>, with event: UIEvent?) {
            if let pencil = touches.first(where: { $0.type == .pencil }) {
                onEvent?(PencilTouchEvent(phase: .cancelled, location: pencil.location(in: self)))
            }
        }
    }
}
#endif
