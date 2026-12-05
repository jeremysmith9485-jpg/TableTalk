import SwiftUI

struct NotesWorkspaceView: View {
    @ObservedObject var viewModel: TableTalkViewModel

    @State private var showCreateNote = false
    @State private var newNoteTitle = ""
    @State private var showRenameNote = false
    @State private var renameNoteTitle = ""
    @State private var draftSketchStroke: SheetInkStroke? = nil
    @State private var eraserCursorNorm: NormalizedPoint? = nil

    private let sketchTools: [SheetInkTool] = [.pencil, .pen, .highlighter, .eraser]

    var body: some View {
        let ws = viewModel.notesState
        let active = ws.activeNote
        let visible = ws.filteredNotes(query: viewModel.notesSearchQuery)

        VStack(alignment: .leading, spacing: 10) {
            HStack {
                Label("Table Notes", systemImage: "note.text")
                    .font(.headline)
                Spacer()
                Button {
                    newNoteTitle = ""
                    showCreateNote = true
                } label: {
                    Label("New Note", systemImage: "plus")
                        .font(.caption.weight(.semibold))
                }
                .buttonStyle(.bordered)
                .controlSize(.small)
            }

            HStack(spacing: 6) {
                Image(systemName: "magnifyingglass")
                    .foregroundStyle(.secondary)
                TextField("Search notes & campaign logs…", text: $viewModel.notesSearchQuery)
                    .textFieldStyle(.plain)
                if !viewModel.notesSearchQuery.isEmpty {
                    Button {
                        viewModel.notesSearchQuery = ""
                    } label: {
                        Image(systemName: "xmark.circle.fill")
                            .foregroundStyle(.secondary)
                    }
                    .buttonStyle(.plain)
                }
            }
            .padding(8)
            .background(Color.ttTertiaryBackground)
            .clipShape(RoundedRectangle(cornerRadius: 10))

            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) {
                    ForEach(visible) { note in
                        let selected = note.id == active?.id
                        Button {
                            viewModel.selectNoteTab(note.id)
                        } label: {
                            Text(note.sketchMode ? "\(note.title) ✎" : note.title)
                                .font(.caption.weight(.semibold))
                                .padding(.horizontal, 10)
                                .padding(.vertical, 6)
                                .background(selected ? Color.teal.opacity(0.22) : Color.secondary.opacity(0.14))
                                .foregroundStyle(selected ? .teal : .primary)
                                .clipShape(Capsule())
                        }
                        .buttonStyle(.plain)
                    }
                }
            }

            if let active {
                HStack {
                    HStack(spacing: 6) {
                        Text(active.title)
                            .font(.subheadline.weight(.semibold))
                        Button {
                            renameNoteTitle = active.title
                            showRenameNote = true
                        } label: {
                            Image(systemName: "pencil")
                        }
                        .buttonStyle(.bordered)
                        .controlSize(.mini)

                        if ws.notes.count > 1 {
                            Button(role: .destructive) {
                                viewModel.deleteNoteTab(active.id)
                            } label: {
                                Image(systemName: "trash")
                            }
                            .buttonStyle(.bordered)
                            .controlSize(.mini)
                        }
                    }

                    Spacer()

                    Picker("Mode", selection: Binding(
                        get: { active.sketchMode },
                        set: { viewModel.setNoteSketchMode(noteId: active.id, sketchMode: $0) }
                    )) {
                        Text("Text").tag(false)
                        Text("Sketch").tag(true)
                    }
                    .pickerStyle(.segmented)
                    .frame(width: 150)
                }

                if !active.sketchMode {
                    TextEditor(text: Binding(
                        get: { active.bodyText },
                        set: { viewModel.updateNoteBody(noteId: active.id, bodyText: $0) }
                    ))
                    .font(.body)
                    .frame(minHeight: 220, maxHeight: 380)
                    .padding(6)
                    .background(Color.ttTertiaryBackground)
                    .clipShape(RoundedRectangle(cornerRadius: 10))

                    let words = active.bodyText.split { $0.isWhitespace }.count
                    Text("\(words) words · Auto-saved locally")
                        .font(.caption2.monospacedDigit())
                        .foregroundStyle(.secondary)
                } else {
                    noteSketchPad(note: active)
                }
            }
        }
        .padding(14)
        .background(Color.ttCardBackground)
        .clipShape(RoundedRectangle(cornerRadius: 16))
        .alert("New Note Tab", isPresented: $showCreateNote) {
            TextField("Tab Title", text: $newNoteTitle)
            Button("Create") {
                viewModel.createNoteTab(title: newNoteTitle)
                newNoteTitle = ""
            }
            Button("Cancel", role: .cancel) {
                newNoteTitle = ""
            }
        }
        .alert("Rename Note", isPresented: $showRenameNote) {
            TextField("Tab Title", text: $renameNoteTitle)
            Button("Save") {
                if let active = viewModel.notesState.activeNote {
                    viewModel.renameNoteTab(noteId: active.id, newTitle: renameNoteTitle)
                }
            }
            Button("Cancel", role: .cancel) {}
        }
    }

    @ViewBuilder
    private func noteSketchPad(note: NoteTabDoc) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 6) {
                    ForEach(sketchTools) { t in
                        Button {
                            viewModel.noteSketchTool = t
                        } label: {
                            Label(t.label, systemImage: t.systemImage)
                                .font(.caption2.weight(.semibold))
                        }
                        .buttonStyle(.bordered)
                        .tint(viewModel.noteSketchTool == t ? .teal : .secondary)
                    }

                    Button {
                        viewModel.undoNoteSketch(noteId: note.id)
                    } label: {
                        Image(systemName: "arrow.uturn.backward")
                    }
                    .buttonStyle(.bordered)
                    .disabled(!viewModel.canUndoNoteSketch)

                    Button {
                        viewModel.redoNoteSketch(noteId: note.id)
                    } label: {
                        Image(systemName: "arrow.uturn.forward")
                    }
                    .buttonStyle(.bordered)
                    .disabled(!viewModel.canRedoNoteSketch)

                    Button(role: .destructive) {
                        viewModel.clearNoteSketch(noteId: note.id)
                    } label: {
                        Image(systemName: "trash")
                    }
                    .buttonStyle(.bordered)
                    .disabled(note.sketchInk.strokes.isEmpty)
                }
            }

            if viewModel.noteSketchTool == .pen || viewModel.noteSketchTool == .highlighter {
                let swatches = viewModel.noteSketchTool == .pen ? SheetInkPalette.penSwatches : SheetInkPalette.highlighterSwatches
                let selectedArgb = viewModel.noteSketchTool == .pen ? viewModel.noteSketchPenColor : viewModel.noteSketchHighlighterColor
                HStack(spacing: 8) {
                    Text("Color:")
                        .font(.caption2)
                        .foregroundStyle(.secondary)
                    ForEach(swatches, id: \.argb) { sw in
                        Button {
                            if viewModel.noteSketchTool == .pen {
                                viewModel.noteSketchPenColor = sw.argb
                            } else {
                                viewModel.noteSketchHighlighterColor = sw.argb
                            }
                        } label: {
                            Circle()
                                .fill(Color(argb: sw.argb))
                                .frame(width: 20, height: 20)
                                .overlay(Circle().stroke(selectedArgb == sw.argb ? Color.teal : Color.secondary.opacity(0.4), lineWidth: selectedArgb == sw.argb ? 2.5 : 1))
                        }
                        .buttonStyle(.plain)
                    }
                }
            }

            GeometryReader { geo in
                let vw = max(1, geo.size.width)
                let vh = max(1, geo.size.height)
                let aspect = Float(vw / vh)

                ZStack {
                    Color(red: 0.98, green: 0.96, blue: 0.92)

                    Canvas { ctx, size in
                        for i in 1..<12 {
                            let y = size.height * CGFloat(i) / 12.0
                            var line = Path()
                            line.move(to: CGPoint(x: 0, y: y))
                            line.addLine(to: CGPoint(x: size.width, y: y))
                            ctx.stroke(line, with: .color(Color.gray.opacity(0.22)), lineWidth: 1.0)
                        }
                        for s in note.sketchInk.strokes where s.tool == .highlighter {
                            drawSketchStroke(ctx: &ctx, size: size, stroke: s)
                        }
                        if let ds = draftSketchStroke, ds.tool == .highlighter {
                            drawSketchStroke(ctx: &ctx, size: size, stroke: ds)
                        }
                        for s in note.sketchInk.strokes where s.tool != .highlighter {
                            drawSketchStroke(ctx: &ctx, size: size, stroke: s)
                        }
                        if let ds = draftSketchStroke, ds.tool != .highlighter {
                            drawSketchStroke(ctx: &ctx, size: size, stroke: ds)
                        }
                        if let e = eraserCursorNorm {
                            let r = CGFloat(0.025) * size.height
                            let ring = Path(ellipseIn: CGRect(x: CGFloat(e.x) * size.width - r, y: CGFloat(e.y) * size.height - r, width: r * 2, height: r * 2))
                            ctx.fill(ring, with: .color(Color.red.opacity(0.20)))
                        }
                    }
                }
                .clipShape(RoundedRectangle(cornerRadius: 12))
                .overlay(RoundedRectangle(cornerRadius: 12).stroke(Color.secondary.opacity(0.25), lineWidth: 1))
                .contentShape(Rectangle())
                .gesture(
                    DragGesture(minimumDistance: 0)
                        .onChanged { value in
                            let norm = NormalizedPoint(
                                x: min(1.0, max(0.0, Float(value.location.x / vw))),
                                y: min(1.0, max(0.0, Float(value.location.y / vh)))
                            )
                            if viewModel.noteSketchTool == .eraser {
                                if eraserCursorNorm == nil {
                                    viewModel.beginNoteSketchErase(noteId: note.id)
                                }
                                eraserCursorNorm = norm
                                viewModel.eraseNoteSketchAt(noteId: note.id, point: norm, radiusNorm: 0.025, aspect: aspect)
                            } else {
                                if draftSketchStroke == nil {
                                    let (cArgb, wNorm, alpha): (UInt64, Float, Float) = {
                                        switch viewModel.noteSketchTool {
                                        case .pencil:
                                            return (SheetInkPalette.pencilColor, SheetInkPalette.pencilWidthNorm * 1.4, SheetInkPalette.pencilAlpha)
                                        case .highlighter:
                                            return (viewModel.noteSketchHighlighterColor, SheetInkPalette.highlighterWidthNorm * 1.3, SheetInkPalette.highlighterAlpha)
                                        default:
                                            return (viewModel.noteSketchPenColor, SheetInkPalette.penWidthNorm * 1.4, 1.0)
                                        }
                                    }()
                                    draftSketchStroke = SheetInkStroke(
                                        id: UUID().uuidString,
                                        tool: viewModel.noteSketchTool,
                                        colorArgb: cArgb,
                                        widthNorm: wNorm,
                                        alpha: alpha,
                                        points: [norm],
                                        createdAtMs: Int64(Date().timeIntervalSince1970 * 1000)
                                    )
                                } else if var working = draftSketchStroke {
                                    let nextPts = SheetInkEngine.appendPointFiltered(working.points, next: norm)
                                    if nextPts.count != working.points.count {
                                        working.points = nextPts
                                        draftSketchStroke = working
                                    }
                                }
                            }
                        }
                        .onEnded { _ in
                            if viewModel.noteSketchTool == .eraser {
                                viewModel.endNoteSketchErase(noteId: note.id)
                            } else if let finished = draftSketchStroke {
                                viewModel.commitNoteSketchStroke(noteId: note.id, stroke: finished)
                            }
                            draftSketchStroke = nil
                            eraserCursorNorm = nil
                        }
                )
            }
            .frame(height: 290)
        }
    }

    private func drawSketchStroke(ctx: inout GraphicsContext, size: CGSize, stroke: SheetInkStroke) {
        guard !stroke.points.isEmpty else { return }
        let color = Color(argb: stroke.colorArgb).opacity(Double(min(1.0, max(0.05, stroke.alpha))))
        let widthPx = max(1.5, CGFloat(stroke.widthNorm) * size.height)
        func toCG(_ p: NormalizedPoint) -> CGPoint { CGPoint(x: CGFloat(p.x) * size.width, y: CGFloat(p.y) * size.height) }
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
