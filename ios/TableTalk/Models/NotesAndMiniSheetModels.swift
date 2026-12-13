import CoreGraphics
import Foundation

struct NoteTabDoc: Codable, Identifiable, Equatable {
    let id: String
    var title: String
    var bodyText: String
    var sketchMode: Bool
    var sketchInk: SheetInkPage
    var updatedAtMs: Int64
}

struct NotesWorkspaceState: Codable, Equatable {
    var notes: [NoteTabDoc] = []
    var activeNoteId: String? = nil

    var activeNote: NoteTabDoc? {
        if let activeNoteId, let match = notes.first(where: { $0.id == activeNoteId }) {
            return match
        }
        return notes.first
    }

    func filteredNotes(query: String) -> [NoteTabDoc] {
        let q = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !q.isEmpty else { return notes }
        return notes.filter {
            $0.title.localizedCaseInsensitiveContains(q) || $0.bodyText.localizedCaseInsensitiveContains(q)
        }
    }
}

enum SheetNotesPaneMode: String, CaseIterable, Identifiable {
    case sheet = "Character Sheet"
    case notes = "Notes"
    var id: String { rawValue }
}

enum FloatingSnapEdge: String, Codable {
    case left
    case right
}

enum TableWorkspace: String, CaseIterable, Identifiable, Hashable {
    case audio = "Audio"
    case callAndMap = "Call & Map"
    case sheetAndNotes = "Sheet & Notes"
    case setup = "Setup"

    var id: String { rawValue }

    var compactLabel: String {
        switch self {
        case .audio: return "Audio"
        case .callAndMap: return "Call & Map"
        case .sheetAndNotes: return "Sheets"
        case .setup: return "Setup"
        }
    }

    var systemImage: String {
        switch self {
        case .audio: return "waveform"
        case .callAndMap: return "person.2.wave.2"
        case .sheetAndNotes: return "doc.text.viewfinder"
        case .setup: return "slider.horizontal.3"
        }
    }

    var subtitle: String {
        switch self {
        case .audio: return "Table Mic · EQ · Noise Control"
        case .callAndMap: return "Room · Voice Call · Shared Map"
        case .sheetAndNotes: return "Character Sheets · Notes"
        case .setup: return "Audio Hardware · Server · Guide"
        }
    }
}

enum AudioSubPane: String, CaseIterable, Identifiable {
    case amplifier = "Amplifier & ANC"
    case equalizer = "Vocal EQ"

    var id: String { rawValue }
}

struct SavedZoomCrop: Equatable, Codable {
    var scale: Float = 1.0
    var focusNormX: Float = 0.5
    var focusNormY: Float = 0.5
}

struct FloatingMiniSheetState: Equatable {
    var isPinned: Bool = false
    var isCollapsed: Bool = false
    var quickEditInk: Bool = false
    var characterId: String? = nil
    var pageId: String? = nil
    var pageTitle: String = ""
    var savedCrop: SavedZoomCrop = SavedZoomCrop()
    var posNormX: CGFloat = 0.96
    var posNormY: CGFloat = 0.16
    var widthPt: CGFloat = 280
    var heightPt: CGFloat = 240
    var snappedEdge: FloatingSnapEdge = .right
}

enum FloatingMiniSheetEngine {
    private static let minW: CGFloat = 200
    private static let maxW: CGFloat = 520
    private static let minH: CGFloat = 170
    private static let maxH: CGFloat = 520

    static func shouldUseSplitView(width: CGFloat, height: CGFloat) -> Bool {
        let isLandscape = width > height
        return (width >= 1200 && isLandscape) || (isLandscape && width >= 680) || (!isLandscape && width >= 760)
    }

    static func captureZoomCrop(
        transform: MapViewportTransform,
        viewportW: CGFloat,
        viewportH: CGFloat,
        pageAspect: CGFloat
    ) -> SavedZoomCrop {
        let vw = max(1.0, viewportW)
        let vh = max(1.0, viewportH)
        let centerNorm = MapGridEngine.screenToBoard(
            sx: vw * 0.5,
            sy: vh * 0.5,
            viewportW: vw,
            viewportH: vh,
            boardAspect: pageAspect,
            transform: transform
        )
        return SavedZoomCrop(
            scale: Float(min(6.0, max(1.0, transform.scale))),
            focusNormX: min(1.0, max(0.0, centerNorm.x)),
            focusNormY: min(1.0, max(0.0, centerNorm.y))
        )
    }

    static func transformForZoomCrop(
        crop: SavedZoomCrop,
        viewportW: CGFloat,
        viewportH: CGFloat,
        pageAspect: CGFloat
    ) -> MapViewportTransform {
        let vw = max(1.0, viewportW)
        let vh = max(1.0, viewportH)
        let scale = CGFloat(min(6.0, max(1.0, crop.scale)))
        if scale <= 1.001 { return .fit }
        let base = MapGridEngine.computeBaseBoardRect(viewportW: vw, viewportH: vh, boardAspect: pageAspect)
        let fx = CGFloat(min(1.0, max(0.0, crop.focusNormX)))
        let fy = CGFloat(min(1.0, max(0.0, crop.focusNormY)))
        let cx = vw * 0.5
        let cy = vh * 0.5
        let basePtX = base.left + fx * base.width
        let basePtY = base.top + fy * base.height
        return MapGridEngine.clampTransform(
            MapViewportTransform(
                scale: scale,
                panX: -(basePtX - cx) * scale,
                panY: -(basePtY - cy) * scale
            ),
            viewportW: vw,
            viewportH: vh,
            boardAspect: pageAspect
        )
    }

    static func cardOrigin(
        state: FloatingMiniSheetState,
        containerSize: CGSize,
        cardSize: CGSize,
        margin: CGFloat = 10
    ) -> CGPoint {
        let maxX = max(margin, containerSize.width - cardSize.width - margin)
        let maxY = max(margin, containerSize.height - cardSize.height - margin)
        let spanX = max(0, maxX - margin)
        let spanY = max(0, maxY - margin)
        let x = min(maxX, max(margin, margin + min(1, max(0, state.posNormX)) * spanX))
        let y = min(maxY, max(margin, margin + min(1, max(0, state.posNormY)) * spanY))
        return CGPoint(x: x, y: y)
    }

    static func dragCard(
        state: FloatingMiniSheetState,
        delta: CGSize,
        containerSize: CGSize,
        cardSize: CGSize,
        margin: CGFloat = 10
    ) -> FloatingMiniSheetState {
        let cur = cardOrigin(state: state, containerSize: containerSize, cardSize: cardSize, margin: margin)
        let maxX = max(margin, containerSize.width - cardSize.width - margin)
        let maxY = max(margin, containerSize.height - cardSize.height - margin)
        let spanX = max(1, maxX - margin)
        let spanY = max(1, maxY - margin)
        let nextX = min(maxX, max(margin, cur.x + delta.width))
        let nextY = min(maxY, max(margin, cur.y + delta.height))
        var next = state
        next.posNormX = min(1, max(0, (nextX - margin) / spanX))
        next.posNormY = min(1, max(0, (nextY - margin) / spanY))
        return next
    }

    static func snapToNearestEdge(
        state: FloatingMiniSheetState,
        containerW: CGFloat,
        cardW: CGFloat,
        margin: CGFloat = 10
    ) -> FloatingMiniSheetState {
        let cur = cardOrigin(state: state, containerSize: CGSize(width: containerW, height: 1000), cardSize: CGSize(width: cardW, height: 100), margin: margin)
        let snapRight = (cur.x + cardW * 0.5) >= containerW * 0.5
        var next = state
        next.posNormX = snapRight ? 1.0 : 0.0
        next.snappedEdge = snapRight ? .right : .left
        return next
    }

    static func resizeCard(
        state: FloatingMiniSheetState,
        delta: CGSize,
        containerSize: CGSize
    ) -> FloatingMiniSheetState {
        let capW = max(minW, min(maxW, containerSize.width * 0.85))
        let capH = max(minH, min(maxH, containerSize.height * 0.78))
        var next = state
        next.widthPt = min(capW, max(minW, state.widthPt + delta.width))
        next.heightPt = min(capH, max(minH, state.heightPt + delta.height))
        return next
    }

    static func toggleShortcut(
        state: FloatingMiniSheetState,
        activeCharacterId: String?,
        activePageId: String?,
        activePageTitle: String?
    ) -> (state: FloatingMiniSheetState, openSheetWorkspace: Bool) {
        if state.isPinned {
            var next = state
            next.isCollapsed.toggle()
            return (next, false)
        }
        if let cid = activeCharacterId, !cid.isEmpty,
           let pid = activePageId, !pid.isEmpty {
            var next = state
            next.isPinned = true
            next.isCollapsed = false
            next.characterId = cid
            next.pageId = pid
            next.pageTitle = activePageTitle ?? ""
            return (next, false)
        }
        return (state, true)
    }
}

final class NotesStore {
    let rootDir: URL
    private let lock = NSLock()

    init(rootDir: URL = NotesStore.defaultRootDir()) {
        self.rootDir = rootDir
    }

    static func defaultRootDir() -> URL {
        let base = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
            ?? FileManager.default.temporaryDirectory
        return base.appendingPathComponent("TableTalk/notes", isDirectory: true)
    }

    private var notesFileURL: URL {
        rootDir.appendingPathComponent("notes.json")
    }

    func loadWorkspace() -> NotesWorkspaceState {
        lock.lock()
        defer { lock.unlock() }
        return loadUnlocked()
    }

    func selectNote(_ id: String) -> NotesWorkspaceState {
        lock.lock()
        defer { lock.unlock() }
        var ws = loadUnlocked()
        guard ws.notes.contains(where: { $0.id == id }) else { return ws }
        ws.activeNoteId = id
        saveUnlocked(ws)
        return ws
    }

    func createNote(title: String) -> NotesWorkspaceState {
        lock.lock()
        defer { lock.unlock() }
        var ws = loadUnlocked()
        let id = "note_\(UUID().uuidString.replacingOccurrences(of: "-", with: "").prefix(12))"
        let trimmed = title.trimmingCharacters(in: .whitespacesAndNewlines)
        let resolvedTitle = trimmed.isEmpty ? "Note \(ws.notes.count + 1)" : trimmed
        let doc = NoteTabDoc(
            id: id,
            title: resolvedTitle,
            bodyText: "",
            sketchMode: false,
            sketchInk: SheetInkPage(pageId: id),
            updatedAtMs: Int64(Date().timeIntervalSince1970 * 1000)
        )
        ws.notes.append(doc)
        ws.activeNoteId = doc.id
        saveUnlocked(ws)
        return ws
    }

    func renameNote(id: String, newTitle: String) -> NotesWorkspaceState {
        lock.lock()
        defer { lock.unlock() }
        var ws = loadUnlocked()
        let trimmed = newTitle.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return ws }
        let now = Int64(Date().timeIntervalSince1970 * 1000)
        ws.notes = ws.notes.map { n in
            guard n.id == id else { return n }
            var copy = n
            copy.title = trimmed
            copy.updatedAtMs = now
            return copy
        }
        saveUnlocked(ws)
        return ws
    }

    func deleteNote(_ id: String) -> NotesWorkspaceState {
        lock.lock()
        defer { lock.unlock() }
        var ws = loadUnlocked()
        ws.notes.removeAll { $0.id == id }
        if ws.notes.isEmpty {
            ws = seedDefault()
        } else if ws.activeNoteId == id {
            ws.activeNoteId = ws.notes.first?.id
        }
        saveUnlocked(ws)
        return ws
    }

    func updateNoteBody(id: String, bodyText: String) -> NotesWorkspaceState {
        lock.lock()
        defer { lock.unlock() }
        var ws = loadUnlocked()
        let now = Int64(Date().timeIntervalSince1970 * 1000)
        ws.notes = ws.notes.map { n in
            guard n.id == id else { return n }
            var copy = n
            copy.bodyText = bodyText
            copy.updatedAtMs = now
            return copy
        }
        saveUnlocked(ws)
        return ws
    }

    func setSketchMode(id: String, sketchMode: Bool) -> NotesWorkspaceState {
        lock.lock()
        defer { lock.unlock() }
        var ws = loadUnlocked()
        let now = Int64(Date().timeIntervalSince1970 * 1000)
        ws.notes = ws.notes.map { n in
            guard n.id == id else { return n }
            var copy = n
            copy.sketchMode = sketchMode
            copy.updatedAtMs = now
            return copy
        }
        saveUnlocked(ws)
        return ws
    }

    func saveNoteSketch(id: String, ink: SheetInkPage) -> NotesWorkspaceState {
        lock.lock()
        defer { lock.unlock() }
        var ws = loadUnlocked()
        let now = Int64(Date().timeIntervalSince1970 * 1000)
        ws.notes = ws.notes.map { n in
            guard n.id == id else { return n }
            var copy = n
            copy.sketchInk = ink
            copy.updatedAtMs = now
            return copy
        }
        saveUnlocked(ws)
        return ws
    }

    private func loadUnlocked() -> NotesWorkspaceState {
        if let data = try? Data(contentsOf: notesFileURL),
           var decoded = try? JSONDecoder().decode(NotesWorkspaceState.self, from: data),
           !decoded.notes.isEmpty {
            decoded.activeNoteId = decoded.activeNote?.id
            return decoded
        }
        let seeded = seedDefault()
        saveUnlocked(seeded)
        return seeded
    }

    private func seedDefault() -> NotesWorkspaceState {
        let now = Int64(Date().timeIntervalSince1970 * 1000)
        let docs = [
            NoteTabDoc(id: "note_session_log", title: "Session Log", bodyText: "", sketchMode: false, sketchInk: SheetInkPage(pageId: "note_session_log"), updatedAtMs: now),
            NoteTabDoc(id: "note_npcs", title: "NPCs", bodyText: "", sketchMode: false, sketchInk: SheetInkPage(pageId: "note_npcs"), updatedAtMs: now),
            NoteTabDoc(id: "note_quests", title: "Quests", bodyText: "", sketchMode: false, sketchInk: SheetInkPage(pageId: "note_quests"), updatedAtMs: now),
            NoteTabDoc(id: "note_scratchpad", title: "Scratchpad", bodyText: "", sketchMode: false, sketchInk: SheetInkPage(pageId: "note_scratchpad"), updatedAtMs: now),
        ]
        return NotesWorkspaceState(notes: docs, activeNoteId: docs[0].id)
    }

    private func saveUnlocked(_ ws: NotesWorkspaceState) {
        try? FileManager.default.createDirectory(at: rootDir, withIntermediateDirectories: true)
        if let data = try? JSONEncoder().encode(ws) {
            try? data.write(to: notesFileURL, options: .atomic)
        }
    }
}
