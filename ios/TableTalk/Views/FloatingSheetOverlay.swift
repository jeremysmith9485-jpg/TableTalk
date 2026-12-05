import CoreGraphics
import SwiftUI

struct FloatingSheetOverlay: View {
    @ObservedObject var viewModel: TableTalkViewModel
    let onExpandFullScreen: () -> Void

    @State private var dragStartMiniState: FloatingMiniSheetState? = nil
    @State private var resizeStartMiniState: FloatingMiniSheetState? = nil
    @State private var panStartCrop: SavedZoomCrop? = nil
    @State private var draftStroke: SheetInkStroke? = nil
    @State private var eraserCursorNorm: NormalizedPoint? = nil
    @State private var canvasSize = CGSize(width: 260, height: 180)

    var body: some View {
        let mini = viewModel.floatingMiniSheet
        if mini.isPinned,
           let ch = viewModel.sheetLibrary.characters.first(where: { $0.id == mini.characterId }),
           let page = ch.pages.first(where: { $0.id == mini.pageId }) {
            GeometryReader { geo in
                let pillSize = CGSize(width: 178, height: 42)
                let cardSize = CGSize(width: mini.widthPt, height: mini.heightPt)
                let targetSize = mini.isCollapsed ? pillSize : cardSize
                let origin = FloatingMiniSheetEngine.cardOrigin(state: mini, containerSize: geo.size, cardSize: targetSize)

                ZStack(alignment: .topLeading) {
                    if mini.isCollapsed {
                        collapsedPill(mini: mini, page: page, containerSize: geo.size, pillSize: pillSize)
                            .offset(x: origin.x, y: origin.y)
                    } else {
                        expandedCard(mini: mini, ch: ch, page: page, containerSize: geo.size, cardSize: cardSize)
                            .offset(x: origin.x, y: origin.y)
                    }
                }
                .frame(width: geo.size.width, height: geo.size.height, alignment: .topLeading)
            }
        }
    }

    private func collapsedPill(
        mini: FloatingMiniSheetState,
        page: CharacterSheetPage,
        containerSize: CGSize,
        pillSize: CGSize
    ) -> some View {
        HStack(spacing: 6) {
            Image(systemName: "pin.fill")
                .font(.caption2)
                .foregroundStyle(.teal)
            Text(mini.pageTitle.isEmpty ? page.title : mini.pageTitle)
                .font(.caption.weight(.semibold))
                .lineLimit(1)
            Spacer(minLength: 2)
            Button {
                viewModel.unpinFloatingMiniSheet()
            } label: {
                Image(systemName: "xmark")
                    .font(.caption2)
            }
            .buttonStyle(.plain)
        }
        .padding(.horizontal, 12)
        .frame(width: pillSize.width, height: pillSize.height)
        .background(Color.ttCardBackground)
        .clipShape(Capsule())
        .overlay(Capsule().stroke(Color.teal, lineWidth: 1.5))
        .shadow(radius: 6)
        .onTapGesture {
            viewModel.toggleFloatingMiniSheetCollapsed(false)
        }
        .gesture(
            DragGesture()
                .onChanged { val in
                    let base = dragStartMiniState ?? viewModel.floatingMiniSheet
                    if dragStartMiniState == nil { dragStartMiniState = base }
                    viewModel.updateFloatingMiniSheet(
                        FloatingMiniSheetEngine.dragCard(state: base, delta: val.translation, containerSize: containerSize, cardSize: pillSize)
                    )
                }
                .onEnded { _ in
                    dragStartMiniState = nil
                    viewModel.updateFloatingMiniSheet(
                        FloatingMiniSheetEngine.snapToNearestEdge(state: viewModel.floatingMiniSheet, containerW: containerSize.width, cardW: pillSize.width)
                    )
                }
        )
    }

    private func expandedCard(
        mini: FloatingMiniSheetState,
        ch: CharacterSheetDoc,
        page: CharacterSheetPage,
        containerSize: CGSize,
        cardSize: CGSize
    ) -> some View {
        let tb = viewModel.sheetToolbarState
        let pinnedInk = viewModel.pinnedSheetInkPage
        let pageCG = viewModel.loadSavedSheetPageCGImage(characterId: ch.id, page: page)
        let pageAspect: CGFloat = (page.width > 0 && page.height > 0)
            ? min(2.2, max(0.45, CGFloat(page.width) / CGFloat(page.height)))
            : (8.5 / 11.0)

        return VStack(spacing: 0) {
            // Draggable header bar
            HStack(spacing: 6) {
                Image(systemName: "line.3.horizontal")
                    .font(.caption2)
                    .foregroundStyle(.secondary)
                Text(mini.pageTitle.isEmpty ? page.title : mini.pageTitle)
                    .font(.caption2.weight(.bold))
                    .lineLimit(1)
                Spacer(minLength: 4)

                Button {
                    viewModel.toggleFloatingMiniSheetQuickEdit(!mini.quickEditInk)
                } label: {
                    Image(systemName: "pencil")
                        .font(.caption2)
                        .foregroundStyle(mini.quickEditInk ? Color.teal : Color.secondary)
                }
                .buttonStyle(.plain)

                Button {
                    viewModel.toggleFloatingMiniSheetCollapsed(true)
                } label: {
                    Image(systemName: "minus")
                        .font(.caption2)
                }
                .buttonStyle(.plain)

                Button {
                    viewModel.expandFloatingMiniSheetFullScreen()
                    onExpandFullScreen()
                } label: {
                    Image(systemName: "arrow.up.left.and.arrow.down.right")
                        .font(.caption2)
                }
                .buttonStyle(.plain)

                Button {
                    viewModel.unpinFloatingMiniSheet()
                } label: {
                    Image(systemName: "xmark")
                        .font(.caption2)
                }
                .buttonStyle(.plain)
            }
            .padding(.horizontal, 10)
            .padding(.vertical, 6)
            .background(Color.ttTertiaryBackground)
            .gesture(
                DragGesture()
                    .onChanged { val in
                        let base = dragStartMiniState ?? viewModel.floatingMiniSheet
                        if dragStartMiniState == nil { dragStartMiniState = base }
                        viewModel.updateFloatingMiniSheet(
                            FloatingMiniSheetEngine.dragCard(state: base, delta: val.translation, containerSize: containerSize, cardSize: cardSize)
                        )
                    }
                    .onEnded { _ in
                        dragStartMiniState = nil
                        viewModel.updateFloatingMiniSheet(
                            FloatingMiniSheetEngine.snapToNearestEdge(state: viewModel.floatingMiniSheet, containerW: containerSize.width, cardW: cardSize.width)
                        )
                    }
            )

            if mini.quickEditInk {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 6) {
                        ForEach([SheetInkTool.pencil, .pen, .eraser, .stamp]) { t in
                            Button(t.label) {
                                viewModel.selectSheetTool(t)
                            }
                            .font(.caption2.weight(.semibold))
                            .buttonStyle(.bordered)
                            .controlSize(.mini)
                            .tint(tb.activeTool == t ? .teal : .secondary)
                        }
                        ForEach(SheetInkPalette.penSwatches, id: \.argb) { sw in
                            Button {
                                viewModel.selectSheetPenColor(sw.argb)
                            } label: {
                                Circle()
                                    .fill(Color(argb: sw.argb))
                                    .frame(width: 14, height: 14)
                            }
                            .buttonStyle(.plain)
                        }
                        Button {
                            viewModel.undoPinnedSheetInk()
                        } label: {
                            Image(systemName: "arrow.uturn.backward")
                                .font(.caption2)
                        }
                        .buttonStyle(.bordered)
                        .controlSize(.mini)
                    }
                    .padding(.horizontal, 6)
                    .padding(.vertical, 4)
                }
            }

            GeometryReader { cGeo in
                let vw = max(1, cGeo.size.width)
                let vh = max(1, cGeo.size.height)
                let transform = FloatingMiniSheetEngine.transformForZoomCrop(
                    crop: mini.savedCrop,
                    viewportW: vw,
                    viewportH: vh,
                    pageAspect: pageAspect
                )

                ZStack(alignment: .bottomLeading) {
                    Color(red: 0.06, green: 0.09, blue: 0.16)

                    Canvas { ctx, size in
                        let rect = MapGridEngine.transformedBoardRect(viewportW: size.width, viewportH: size.height, boardAspect: pageAspect, transform: transform)
                        if let pageCG {
                            ctx.draw(Image(decorative: pageCG, scale: 1.0), in: CGRect(x: rect.left, y: rect.top, width: rect.width, height: rect.height))
                        } else {
                            ctx.fill(Path(CGRect(x: rect.left, y: rect.top, width: rect.width, height: rect.height)), with: .color(.white))
                        }

                        for s in pinnedInk.strokes where s.tool == .highlighter { drawMiniStroke(ctx: &ctx, rect: rect, stroke: s) }
                        if let ds = draftStroke, ds.tool == .highlighter { drawMiniStroke(ctx: &ctx, rect: rect, stroke: ds) }
                        for s in pinnedInk.strokes where s.tool != .highlighter { drawMiniStroke(ctx: &ctx, rect: rect, stroke: s) }
                        if let ds = draftStroke, ds.tool != .highlighter { drawMiniStroke(ctx: &ctx, rect: rect, stroke: ds) }

                        for st in pinnedInk.stamps {
                            let label = st.displayText
                            guard !label.isEmpty else { continue }
                            let cx = rect.left + CGFloat(st.x) * rect.width
                            let cy = rect.top + CGFloat(st.y) * rect.height
                            let fs = max(8.0, rect.height * CGFloat(st.fontSizeNorm))
                            let col = Color(argb: st.colorArgb)
                            let res = ctx.resolve(Text(label).font(.system(size: fs, weight: .bold, design: .monospaced)).foregroundColor(col))
                            let tSize = res.measure(in: CGSize(width: rect.width, height: rect.height))
                            let pill = CGRect(x: cx - tSize.width * 0.5 - 3, y: cy - tSize.height * 0.5 - 2, width: tSize.width + 6, height: tSize.height + 4)
                            ctx.fill(Path(roundedRect: pill, cornerRadius: 3), with: .color(.white.opacity(0.90)))
                            ctx.draw(res, at: CGPoint(x: cx, y: cy), anchor: .center)
                        }

                        if let e = eraserCursorNorm {
                            let ex = rect.left + CGFloat(e.x) * rect.width
                            let ey = rect.top + CGFloat(e.y) * rect.height
                            let r = CGFloat(min(0.03, max(0.006, 0.022 / Float(transform.scale)))) * rect.height
                            ctx.stroke(Path(ellipseIn: CGRect(x: ex - r, y: ey - r, width: r * 2, height: r * 2)), with: .color(.red), lineWidth: 1.5)
                        }
                    }

                    HStack(spacing: 4) {
                        Button {
                            var next = mini
                            next.savedCrop.scale = max(1.0, next.savedCrop.scale / 1.3)
                            viewModel.updateFloatingMiniSheet(next)
                        } label: {
                            Image(systemName: "minus.magnifyingglass").font(.caption2).foregroundStyle(.white)
                        }
                        .buttonStyle(.plain)

                        Text("\(Int((mini.savedCrop.scale * 100).rounded()))%")
                            .font(.caption2.monospacedDigit())
                            .foregroundStyle(.white)

                        Button {
                            var next = mini
                            next.savedCrop.scale = min(6.0, next.savedCrop.scale * 1.3)
                            viewModel.updateFloatingMiniSheet(next)
                        } label: {
                            Image(systemName: "plus.magnifyingglass").font(.caption2).foregroundStyle(.white)
                        }
                        .buttonStyle(.plain)
                    }
                    .padding(.horizontal, 8)
                    .padding(.vertical, 3)
                    .background(Color.black.opacity(0.55))
                    .clipShape(Capsule())
                    .padding(6)

                    // Bottom-right resize handle
                    VStack {
                        Spacer()
                        HStack {
                            Spacer()
                            Image(systemName: "arrow.up.left.and.arrow.down.right")
                                .font(.caption2)
                                .padding(5)
                                .background(Color.ttCardBackground.opacity(0.92))
                                .clipShape(RoundedRectangle(cornerRadius: 6))
                                .gesture(
                                    DragGesture()
                                        .onChanged { val in
                                            let base = resizeStartMiniState ?? viewModel.floatingMiniSheet
                                            if resizeStartMiniState == nil { resizeStartMiniState = base }
                                            viewModel.updateFloatingMiniSheet(
                                                FloatingMiniSheetEngine.resizeCard(state: base, delta: val.translation, containerSize: containerSize)
                                            )
                                        }
                                        .onEnded { _ in
                                            resizeStartMiniState = nil
                                        }
                                )
                        }
                    }
                }
                .contentShape(Rectangle())
                .gesture(
                    DragGesture(minimumDistance: 0)
                        .onChanged { val in
                            let raw = MapGridEngine.screenToBoard(sx: val.location.x, sy: val.location.y, viewportW: vw, viewportH: vh, boardAspect: pageAspect, transform: transform)
                            let norm = NormalizedPoint(x: min(1.0, max(0.0, raw.x)), y: min(1.0, max(0.0, raw.y)))
                            if !mini.quickEditInk {
                                let baseCrop = panStartCrop ?? mini.savedCrop
                                if panStartCrop == nil { panStartCrop = baseCrop }
                                let startT = FloatingMiniSheetEngine.transformForZoomCrop(crop: baseCrop, viewportW: vw, viewportH: vh, pageAspect: pageAspect)
                                let nextT = MapGridEngine.clampTransform(
                                    MapViewportTransform(scale: startT.scale, panX: startT.panX + val.translation.width, panY: startT.panY + val.translation.height),
                                    viewportW: vw,
                                    viewportH: vh,
                                    boardAspect: pageAspect
                                )
                                var nextMini = mini
                                nextMini.savedCrop = FloatingMiniSheetEngine.captureZoomCrop(transform: nextT, viewportW: vw, viewportH: vh, pageAspect: pageAspect)
                                viewModel.updateFloatingMiniSheet(nextMini)
                            } else if tb.activeTool == .eraser {
                                if eraserCursorNorm == nil { viewModel.beginPinnedEraseSession() }
                                eraserCursorNorm = norm
                                let r = min(0.03, max(0.006, 0.022 / Float(transform.scale)))
                                viewModel.erasePinnedSheetInkAt(norm, radiusNorm: r, pageAspect: Float(pageAspect))
                            } else {
                                let activeTool = tb.activeTool == .panZoom ? SheetInkTool.pencil : tb.activeTool
                                if activeTool.isInkStrokeTool {
                                    if draftStroke == nil {
                                        let color = activeTool == .pencil ? SheetInkPalette.pencilColor : tb.penColorArgb
                                        let width = activeTool == .pencil ? SheetInkPalette.pencilWidthNorm : SheetInkPalette.penWidthNorm
                                        let alpha = activeTool == .pencil ? SheetInkPalette.pencilAlpha : Float(1.0)
                                        draftStroke = SheetInkStroke(id: UUID().uuidString, tool: activeTool, colorArgb: color, widthNorm: width, alpha: alpha, points: [norm], createdAtMs: Int64(Date().timeIntervalSince1970 * 1000))
                                    } else if var working = draftStroke {
                                        let nextPts = SheetInkEngine.appendPointFiltered(working.points, next: norm)
                                        if nextPts.count != working.points.count {
                                            working.points = nextPts
                                            draftStroke = working
                                        }
                                    }
                                }
                            }
                        }
                        .onEnded { val in
                            panStartCrop = nil
                            if mini.quickEditInk {
                                if tb.activeTool == .eraser {
                                    viewModel.endPinnedEraseSession()
                                } else if let finished = draftStroke {
                                    viewModel.commitPinnedSheetInkStroke(finished)
                                } else if tb.activeTool == .stamp && hypot(val.translation.width, val.translation.height) < 12.0 {
                                    let raw = MapGridEngine.screenToBoard(sx: val.location.x, sy: val.location.y, viewportW: vw, viewportH: vh, boardAspect: pageAspect, transform: transform)
                                    let norm = NormalizedPoint(x: min(1.0, max(0.0, raw.x)), y: min(1.0, max(0.0, raw.y)))
                                    let valText = tb.stampText.isEmpty ? (tb.stampPreset.isEmpty ? "Note" : "0") : tb.stampText
                                    viewModel.placePinnedSheetStamp(
                                        SheetTextStamp(id: UUID().uuidString, text: valText, labelPrefix: tb.stampPreset, x: norm.x, y: norm.y, colorArgb: tb.penColorArgb, fontSizeNorm: 0.024, createdAtMs: Int64(Date().timeIntervalSince1970 * 1000))
                                    )
                                }
                            }
                            draftStroke = nil
                            eraserCursorNorm = nil
                        }
                )
            }
        }
        .frame(width: cardSize.width, height: cardSize.height)
        .background(Color.ttCardBackground)
        .clipShape(RoundedRectangle(cornerRadius: 14))
        .overlay(RoundedRectangle(cornerRadius: 14).stroke(Color.teal.opacity(0.8), lineWidth: 1.5))
        .shadow(radius: 10)
    }

    private func drawMiniStroke(ctx: inout GraphicsContext, rect: BoardRect, stroke: SheetInkStroke) {
        guard !stroke.points.isEmpty else { return }
        let color = Color(argb: stroke.colorArgb).opacity(Double(min(1.0, max(0.05, stroke.alpha))))
        let widthPx = max(1.1, CGFloat(stroke.widthNorm) * rect.height)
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
                path.addQuadCurve(to: CGPoint(x: (cur.x + next.x) * 0.5, y: (cur.y + next.y) * 0.5), control: cur)
            }
            path.addLine(to: toCG(stroke.points[stroke.points.count - 1]))
        }
        ctx.stroke(path, with: .color(color), style: StrokeStyle(lineWidth: widthPx, lineCap: .round, lineJoin: .round))
    }
}
