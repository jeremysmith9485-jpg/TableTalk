import CoreGraphics
import Foundation
import ImageIO
import PDFKit
import UniformTypeIdentifiers

enum AppleSheetQuadDefaults {
    static let fullFrame = QuadCorners(
        topLeft: Point2f(x: 0.0, y: 0.0),
        topRight: Point2f(x: 1.0, y: 0.0),
        bottomRight: Point2f(x: 1.0, y: 1.0),
        bottomLeft: Point2f(x: 0.0, y: 1.0)
    )

    static let insetSheet = QuadCorners(
        topLeft: Point2f(x: 0.06, y: 0.06),
        topRight: Point2f(x: 0.94, y: 0.06),
        bottomRight: Point2f(x: 0.94, y: 0.94),
        bottomLeft: Point2f(x: 0.06, y: 0.94)
    )
}

struct CharacterSheetPage: Codable, Identifiable, Equatable {
    let id: String
    var title: String
    let pngFileName: String
    let width: Int
    let height: Int
    let enhanceMode: DocumentEnhanceMode
    let aspectPreset: AspectRatioPreset
    let quarterTurns: Int
    let createdAtMs: Int64
    var inkFileName: String?
}

struct CharacterSheetDoc: Codable, Identifiable, Equatable {
    let id: String
    var characterName: String
    var subtitle: String
    var pages: [CharacterSheetPage]
    var updatedAtMs: Int64
}

struct CharacterSheetLibrary: Codable, Equatable {
    var characters: [CharacterSheetDoc] = []
    var activeCharacterId: String? = nil
    var activePageId: String? = nil

    var activeCharacter: CharacterSheetDoc? {
        if let activeCharacterId, let match = characters.first(where: { $0.id == activeCharacterId }) {
            return match
        }
        return characters.first
    }

    var activePage: CharacterSheetPage? {
        guard let ch = activeCharacter else { return nil }
        if let activePageId, let match = ch.pages.first(where: { $0.id == activePageId }) {
            return match
        }
        return ch.pages.first
    }
}

struct AppleScannerQueueItem {
    let label: String
    let image: CGImage
    let defaultCorners: QuadCorners
    let defaultEnhanceMode: DocumentEnhanceMode
    let defaultAspectPreset: AspectRatioPreset
}

struct AppleSheetScannerDraft {
    var sourceLabel: String
    let sourceImage: CGImage
    var corners: QuadCorners
    var aspectPreset: AspectRatioPreset
    var quarterTurns: Int
    var enhanceMode: DocumentEnhanceMode
    var previewFlattened: Bool = false
    var pendingQueue: [AppleScannerQueueItem] = []
    var totalBatchCount: Int = 1
    var batchIndex: Int = 1
}

/// Persistent local JSON + flattened PNG store under Application Support/TableTalk/sheets/.
final class CharacterSheetStore {
    let rootDir: URL
    private let lock = NSLock()

    init(rootDir: URL = CharacterSheetStore.defaultRootDir()) {
        self.rootDir = rootDir
    }

    static func defaultRootDir() -> URL {
        let base = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
            ?? FileManager.default.temporaryDirectory
        return base.appendingPathComponent("TableTalk/sheets", isDirectory: true)
    }

    private var metadataURL: URL {
        rootDir.appendingPathComponent("library.json")
    }

    func pageURL(characterId: String, page: CharacterSheetPage) -> URL {
        let safeChar = sanitizeId(characterId)
        let fileName = URL(fileURLWithPath: page.pngFileName).lastPathComponent
        return rootDir.appendingPathComponent(safeChar, isDirectory: true).appendingPathComponent(fileName)
    }

    func inkURL(characterId: String, page: CharacterSheetPage) -> URL {
        let safeChar = sanitizeId(characterId)
        let rawName = page.inkFileName?.isEmpty == false ? (page.inkFileName ?? "\(page.id).ink.json") : "\(page.id).ink.json"
        let fileName = URL(fileURLWithPath: rawName).lastPathComponent
        return rootDir.appendingPathComponent(safeChar, isDirectory: true).appendingPathComponent(fileName)
    }

    func loadInkPage(characterId: String, page: CharacterSheetPage) -> SheetInkPage {
        lock.lock()
        defer { lock.unlock() }
        let url = inkURL(characterId: characterId, page: page)
        guard let data = try? Data(contentsOf: url),
              let decoded = try? JSONDecoder().decode(SheetInkPage.self, from: data) else {
            return SheetInkPage(pageId: page.id)
        }
        return decoded
    }

    /// Persists the non-destructive vector ink layer (`<pageId>.ink.json`) without altering `<pageId>.png`.
    func saveInkPage(characterId: String, page: CharacterSheetPage, ink: SheetInkPage) -> CharacterSheetLibrary {
        lock.lock()
        defer { lock.unlock() }
        let charDir = rootDir.appendingPathComponent(sanitizeId(characterId), isDirectory: true)
        try? FileManager.default.createDirectory(at: charDir, withIntermediateDirectories: true)
        let url = inkURL(characterId: characterId, page: page)
        if let data = try? JSONEncoder().encode(ink) {
            try? data.write(to: url, options: .atomic)
        }
        var lib = loadLibraryUnlocked()
        if page.inkFileName == url.lastPathComponent {
            return lib
        }
        let now = Int64(Date().timeIntervalSince1970 * 1000)
        lib.characters = lib.characters.map { ch in
            guard ch.id == characterId else { return ch }
            var copy = ch
            copy.pages = ch.pages.map { p in
                guard p.id == page.id else { return p }
                var pCopy = p
                pCopy.inkFileName = url.lastPathComponent
                return pCopy
            }
            copy.updatedAtMs = now
            return copy
        }
        saveLibraryUnlocked(lib)
        return lib
    }

    func loadPageCGImage(characterId: String, page: CharacterSheetPage) -> CGImage? {
        let url = pageURL(characterId: characterId, page: page)
        guard let src = CGImageSourceCreateWithURL(url as CFURL, nil) else { return nil }
        return CGImageSourceCreateImageAtIndex(src, 0, nil)
    }

    func loadLibrary() -> CharacterSheetLibrary {
        lock.lock()
        defer { lock.unlock() }
        return loadLibraryUnlocked()
    }

    func createCharacter(name: String, subtitle: String = "") -> (CharacterSheetLibrary, String) {
        lock.lock()
        defer { lock.unlock() }
        var lib = loadLibraryUnlocked()
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        let resolvedName = trimmed.isEmpty ? "Character \(lib.characters.count + 1)" : trimmed
        let doc = CharacterSheetDoc(
            id: newId("char"),
            characterName: resolvedName,
            subtitle: subtitle.trimmingCharacters(in: .whitespacesAndNewlines),
            pages: [],
            updatedAtMs: Int64(Date().timeIntervalSince1970 * 1000)
        )
        let charDir = rootDir.appendingPathComponent(doc.id, isDirectory: true)
        try? FileManager.default.createDirectory(at: charDir, withIntermediateDirectories: true)
        lib.characters.append(doc)
        lib.activeCharacterId = doc.id
        lib.activePageId = nil
        saveLibraryUnlocked(lib)
        return (lib, "Created character \"\(doc.characterName)\".")
    }

    func renameCharacter(characterId: String, newName: String) -> (CharacterSheetLibrary, String) {
        lock.lock()
        defer { lock.unlock() }
        var lib = loadLibraryUnlocked()
        let trimmed = newName.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return (lib, "") }
        let now = Int64(Date().timeIntervalSince1970 * 1000)
        lib.characters = lib.characters.map { ch in
            guard ch.id == characterId else { return ch }
            var copy = ch
            copy.characterName = trimmed
            copy.updatedAtMs = now
            return copy
        }
        saveLibraryUnlocked(lib)
        return (lib, "Renamed character to \"\(trimmed)\".")
    }

    func deleteCharacter(characterId: String) -> (CharacterSheetLibrary, String) {
        lock.lock()
        defer { lock.unlock() }
        var lib = loadLibraryUnlocked()
        lib.characters.removeAll { $0.id == characterId }
        let charDir = rootDir.appendingPathComponent(sanitizeId(characterId), isDirectory: true)
        try? FileManager.default.removeItem(at: charDir)
        let activeChar = lib.activeCharacter
        lib.activeCharacterId = activeChar?.id
        lib.activePageId = activeChar?.pages.first?.id
        saveLibraryUnlocked(lib)
        return (lib, "Deleted character sheet.")
    }

    func selectCharacter(characterId: String) -> CharacterSheetLibrary {
        lock.lock()
        defer { lock.unlock() }
        var lib = loadLibraryUnlocked()
        guard let target = lib.characters.first(where: { $0.id == characterId }) else { return lib }
        lib.activeCharacterId = target.id
        lib.activePageId = target.pages.first?.id
        saveLibraryUnlocked(lib)
        return lib
    }

    func selectPage(characterId: String, pageId: String) -> CharacterSheetLibrary {
        lock.lock()
        defer { lock.unlock() }
        var lib = loadLibraryUnlocked()
        guard let target = lib.characters.first(where: { $0.id == characterId }),
              target.pages.contains(where: { $0.id == pageId }) else { return lib }
        lib.activeCharacterId = target.id
        lib.activePageId = pageId
        saveLibraryUnlocked(lib)
        return lib
    }

    func addFlattenedPage(
        characterId: String?,
        cgImage: CGImage,
        title: String,
        enhanceMode: DocumentEnhanceMode,
        aspectPreset: AspectRatioPreset,
        quarterTurns: Int
    ) -> (CharacterSheetLibrary, String) {
        lock.lock()
        defer { lock.unlock() }
        var lib = loadLibraryUnlocked()
        var targetChar: CharacterSheetDoc?
        if let characterId {
            targetChar = lib.characters.first(where: { $0.id == characterId })
        }
        if targetChar == nil {
            targetChar = lib.activeCharacter
        }
        if targetChar == nil {
            let doc = CharacterSheetDoc(
                id: newId("char"),
                characterName: "Character 1",
                subtitle: "",
                pages: [],
                updatedAtMs: Int64(Date().timeIntervalSince1970 * 1000)
            )
            lib.characters.append(doc)
            lib.activeCharacterId = doc.id
            targetChar = doc
        }
        guard let resolvedChar = targetChar else { return (lib, "") }

        let pageId = newId("page")
        let pngName = "\(pageId).png"
        let charDir = rootDir.appendingPathComponent(sanitizeId(resolvedChar.id), isDirectory: true)
        try? FileManager.default.createDirectory(at: charDir, withIntermediateDirectories: true)
        let outURL = charDir.appendingPathComponent(pngName)

        guard writePng(cgImage, to: outURL) else {
            return (lib, "Failed to encode sheet PNG.")
        }

        let trimmedTitle = title.trimmingCharacters(in: .whitespacesAndNewlines)
        let resolvedTitle = trimmedTitle.isEmpty ? "Page \(resolvedChar.pages.count + 1)" : trimmedTitle
        let newPage = CharacterSheetPage(
            id: pageId,
            title: resolvedTitle,
            pngFileName: pngName,
            width: cgImage.width,
            height: cgImage.height,
            enhanceMode: enhanceMode,
            aspectPreset: aspectPreset,
            quarterTurns: ((quarterTurns % 4) + 4) % 4,
            createdAtMs: Int64(Date().timeIntervalSince1970 * 1000),
            inkFileName: nil
        )
        let now = Int64(Date().timeIntervalSince1970 * 1000)
        lib.characters = lib.characters.map { ch in
            guard ch.id == resolvedChar.id else { return ch }
            var copy = ch
            copy.pages.append(newPage)
            copy.updatedAtMs = now
            return copy
        }
        lib.activeCharacterId = resolvedChar.id
        lib.activePageId = newPage.id
        saveLibraryUnlocked(lib)
        return (lib, "Saved \"\(resolvedTitle)\" (\(cgImage.width)×\(cgImage.height)).")
    }

    func reorderPage(characterId: String, fromIndex: Int, toIndex: Int) -> (CharacterSheetLibrary, String) {
        lock.lock()
        defer { lock.unlock() }
        var lib = loadLibraryUnlocked()
        guard let charIdx = lib.characters.firstIndex(where: { $0.id == characterId }) else { return (lib, "") }
        var pages = lib.characters[charIdx].pages
        guard fromIndex >= 0, fromIndex < pages.count, toIndex >= 0, toIndex < pages.count, fromIndex != toIndex else {
            return (lib, "")
        }
        let moved = pages.remove(at: fromIndex)
        pages.insert(moved, at: toIndex)
        lib.characters[charIdx].pages = pages
        lib.characters[charIdx].updatedAtMs = Int64(Date().timeIntervalSince1970 * 1000)
        saveLibraryUnlocked(lib)
        return (lib, "Moved \"\(moved.title)\" to page \(toIndex + 1).")
    }

    func deletePage(characterId: String, pageId: String) -> (CharacterSheetLibrary, String) {
        lock.lock()
        defer { lock.unlock() }
        var lib = loadLibraryUnlocked()
        guard let charIdx = lib.characters.firstIndex(where: { $0.id == characterId }),
              let pageIdx = lib.characters[charIdx].pages.firstIndex(where: { $0.id == pageId }) else {
            return (lib, "")
        }
        let removed = lib.characters[charIdx].pages.remove(at: pageIdx)
        let pngURL = pageURL(characterId: characterId, page: removed)
        try? FileManager.default.removeItem(at: pngURL)
        let inkFileURL = inkURL(characterId: characterId, page: removed)
        try? FileManager.default.removeItem(at: inkFileURL)
        lib.characters[charIdx].updatedAtMs = Int64(Date().timeIntervalSince1970 * 1000)
        if lib.activePageId == pageId {
            let remaining = lib.characters[charIdx].pages
            if remaining.isEmpty {
                lib.activePageId = nil
            } else {
                lib.activePageId = remaining[min(pageIdx, remaining.count - 1)].id
            }
        }
        saveLibraryUnlocked(lib)
        return (lib, "Deleted \"\(removed.title)\".")
    }

    private func loadLibraryUnlocked() -> CharacterSheetLibrary {
        guard let data = try? Data(contentsOf: metadataURL),
              var decoded = try? JSONDecoder().decode(CharacterSheetLibrary.self, from: data) else {
            return CharacterSheetLibrary()
        }
        let activeChar = decoded.activeCharacter
        decoded.activeCharacterId = activeChar?.id
        decoded.activePageId = decoded.activePage?.id
        return decoded
    }

    private func saveLibraryUnlocked(_ lib: CharacterSheetLibrary) {
        try? FileManager.default.createDirectory(at: rootDir, withIntermediateDirectories: true)
        if let data = try? JSONEncoder().encode(lib) {
            try? data.write(to: metadataURL, options: .atomic)
        }
    }

    private func writePng(_ image: CGImage, to url: URL) -> Bool {
        let pngType = UTType.png.identifier as CFString
        guard let dest = CGImageDestinationCreateWithURL(url as CFURL, pngType, 1, nil) else {
            return false
        }
        CGImageDestinationAddImage(dest, image, nil)
        return CGImageDestinationFinalize(dest)
    }

    private func newId(_ prefix: String) -> String {
        "\(prefix)_\(UUID().uuidString.replacingOccurrences(of: "-", with: "").prefix(12))"
    }

    private func sanitizeId(_ raw: String) -> String {
        let allowed = CharacterSet.alphanumerics.union(CharacterSet(charactersIn: "_-"))
        let cleaned = raw.unicodeScalars.map { allowed.contains($0) ? Character($0) : Character("_") }
        let out = String(cleaned)
        return out.isEmpty ? "default" : out
    }
}

enum AppleSheetImporter {
    private static let maxPhotoDim: Int = 2048
    private static let maxPdfDim: CGFloat = 1600
    private static let maxPdfPages: Int = 20

    static func importURLs(_ urls: [URL]) -> [AppleScannerQueueItem] {
        var results: [AppleScannerQueueItem] = []
        for url in urls {
            let accessed = url.startAccessingSecurityScopedResource()
            defer {
                if accessed { url.stopAccessingSecurityScopedResource() }
            }
            if url.pathExtension.lowercased() == "pdf" {
                results.append(contentsOf: importPdf(url: url))
            } else if let item = importImage(url: url) {
                results.append(item)
            }
        }
        return results
    }

    static func importImageData(_ data: Data, label: String) -> AppleScannerQueueItem? {
        guard let source = CGImageSourceCreateWithData(data as CFData, nil),
              let cg = createOrientedImage(from: source, maxDim: maxPhotoDim) else {
            return nil
        }
        return AppleScannerQueueItem(
            label: label,
            image: cg,
            defaultCorners: AppleSheetQuadDefaults.insetSheet,
            defaultEnhanceMode: .cleanPaper,
            defaultAspectPreset: .letterPortrait
        )
    }

    private static func importPdf(url: URL) -> [AppleScannerQueueItem] {
        guard let doc = PDFDocument(url: url) else { return [] }
        let baseName = url.deletingPathExtension().lastPathComponent.ifEmpty("Sheet PDF")
        let count = min(doc.pageCount, maxPdfPages)
        var out: [AppleScannerQueueItem] = []

        for idx in 0..<count {
            guard let page = doc.page(at: idx) else { continue }
            let bounds = page.bounds(for: .mediaBox)
            let srcW = max(1.0, bounds.width)
            let srcH = max(1.0, bounds.height)
            let scale = min(maxPdfDim / max(srcW, srcH), 2.5)
            let dstW = max(64, Int((srcW * scale).rounded()))
            let dstH = max(64, Int((srcH * scale).rounded()))

            let colorSpace = CGColorSpaceCreateDeviceRGB()
            guard let ctx = CGContext(
                data: nil,
                width: dstW,
                height: dstH,
                bitsPerComponent: 8,
                bytesPerRow: 0,
                space: colorSpace,
                bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue
            ) else { continue }

            ctx.setFillColor(CGColor(red: 1, green: 1, blue: 1, alpha: 1))
            ctx.fill(CGRect(x: 0, y: 0, width: dstW, height: dstH))
            ctx.saveGState()
            ctx.scaleBy(x: CGFloat(dstW) / srcW, y: CGFloat(dstH) / srcH)
            ctx.translateBy(x: -bounds.origin.x, y: -bounds.origin.y)
            page.draw(with: .mediaBox, to: ctx)
            ctx.restoreGState()

            if let rendered = ctx.makeImage() {
                out.append(
                    AppleScannerQueueItem(
                        label: "\(baseName) · Page \(idx + 1)",
                        image: rendered,
                        defaultCorners: AppleSheetQuadDefaults.fullFrame,
                        defaultEnhanceMode: .original,
                        defaultAspectPreset: dstH >= dstW ? .letterPortrait : .free
                    )
                )
            }
        }
        return out
    }

    private static func importImage(url: URL) -> AppleScannerQueueItem? {
        guard let source = CGImageSourceCreateWithURL(url as CFURL, nil),
              let cg = createOrientedImage(from: source, maxDim: maxPhotoDim) else {
            return nil
        }
        let label = url.deletingPathExtension().lastPathComponent.ifEmpty("Scanned Photo")
        return AppleScannerQueueItem(
            label: label,
            image: cg,
            defaultCorners: AppleSheetQuadDefaults.insetSheet,
            defaultEnhanceMode: .cleanPaper,
            defaultAspectPreset: .letterPortrait
        )
    }

    private static func createOrientedImage(from source: CGImageSource, maxDim: Int) -> CGImage? {
        let options: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceShouldCacheImmediately: true,
            kCGImageSourceThumbnailMaxPixelSize: maxDim
        ]
        return CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary)
    }
}

private extension String {
    func ifEmpty(_ fallback: String) -> String {
        isEmpty ? fallback : self
    }
}
