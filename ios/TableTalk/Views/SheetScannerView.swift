import CoreGraphics
import SwiftUI
import UniformTypeIdentifiers
#if os(iOS)
import PhotosUI
#endif

struct SheetScannerView: View {
    @ObservedObject var viewModel: TableTalkViewModel

    @State private var showFileImporter = false
    @State private var showCreateCharacter = false
    @State private var newCharacterName = ""
    @State private var newCharacterSubtitle = ""
    @State private var showRenameCharacter = false
    @State private var renameInput = ""
    @State private var activeCornerIdx: Int? = nil

    #if os(iOS)
    @State private var selectedPhotoItems: [PhotosPickerItem] = []
    #endif

    private let aspectOptions: [AspectRatioPreset] = [.letterPortrait, .a4Portrait, .free]

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                if let draft = viewModel.sheetScannerDraft {
                    keystoneEditorCard(draft: draft)
                } else {
                    rosterCard
                    importActionsCard
                    if viewModel.sheetScannerCameraOpen {
                        liveCameraCard
                    }
                    pagesViewerCard
                }
            }
            .padding(16)
        }
        .background(Color.ttSurfaceBackground)
        .fileImporter(
            isPresented: $showFileImporter,
            allowedContentTypes: [.image, .pdf],
            allowsMultipleSelection: true
        ) { result in
            if case .success(let urls) = result, !urls.isEmpty {
                viewModel.importSheetURLs(urls)
            }
        }
        #if os(iOS)
        .onChange(of: selectedPhotoItems, perform: { newItems in
            guard !newItems.isEmpty else { return }
            let picked = newItems
            selectedPhotoItems = []
            Task { @MainActor in
                var entries: [(label: String, data: Data)] = []
                for (idx, item) in picked.enumerated() {
                    if let data = try? await item.loadTransferable(type: Data.self) {
                        entries.append((label: "Photo \(idx + 1)", data: data))
                    }
                }
                if !entries.isEmpty {
                    viewModel.importSheetImageDatas(entries)
                }
            }
        })
        #endif
        .alert("New Character Sheet", isPresented: $showCreateCharacter) {
            TextField("Character Name (e.g., Lyra)", text: $newCharacterName)
            TextField("Class / Level (optional)", text: $newCharacterSubtitle)
            Button("Create") {
                viewModel.createCharacter(name: newCharacterName, subtitle: newCharacterSubtitle)
                newCharacterName = ""
                newCharacterSubtitle = ""
            }
            Button("Cancel", role: .cancel) {
                newCharacterName = ""
                newCharacterSubtitle = ""
            }
        }
        .alert("Rename Character", isPresented: $showRenameCharacter) {
            TextField("Character Name", text: $renameInput)
            Button("Save") {
                if let active = viewModel.sheetLibrary.activeCharacter {
                    viewModel.renameCharacter(characterId: active.id, newName: renameInput)
                }
            }
            Button("Cancel", role: .cancel) {}
        }
    }

    private var rosterCard: some View {
        let active = viewModel.sheetLibrary.activeCharacter

        return VStack(alignment: .leading, spacing: 10) {
            HStack {
                Label("Character Sheets", systemImage: "doc.text.fill")
                    .font(.headline)
                Spacer()
                Button {
                    newCharacterName = ""
                    newCharacterSubtitle = ""
                    showCreateCharacter = true
                } label: {
                    Label("New", systemImage: "plus")
                        .font(.caption.weight(.semibold))
                }
                .buttonStyle(.bordered)
                .controlSize(.small)
            }

            if viewModel.sheetLibrary.characters.isEmpty {
                Text("No characters yet. Create one or scan/import a sheet page to begin.")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            } else {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 8) {
                        ForEach(viewModel.sheetLibrary.characters) { ch in
                            let selected = ch.id == active?.id
                            Button {
                                viewModel.selectCharacter(ch.id)
                            } label: {
                                Text("\(ch.characterName) (\(ch.pages.count)p)")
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
                        VStack(alignment: .leading, spacing: 2) {
                            Text(active.characterName)
                                .font(.subheadline.weight(.semibold))
                            Text(active.subtitle.isEmpty ? "\(active.pages.count) stored page(s)" : active.subtitle)
                                .font(.caption2)
                                .foregroundStyle(.secondary)
                        }
                        Spacer()
                        Button {
                            renameInput = active.characterName
                            showRenameCharacter = true
                        } label: {
                            Image(systemName: "pencil")
                        }
                        .buttonStyle(.bordered)
                        .controlSize(.small)

                        Button(role: .destructive) {
                            viewModel.deleteCharacter(active.id)
                        } label: {
                            Image(systemName: "trash")
                        }
                        .buttonStyle(.bordered)
                        .controlSize(.small)
                    }
                }
            }
        }
        .sheetCardStyle()
    }

    private var importActionsCard: some View {
        let activeName = viewModel.sheetLibrary.activeCharacter?.characterName ?? "First Character"

        return VStack(alignment: .leading, spacing: 10) {
            Text("Add Pages to \(activeName)")
                .font(.subheadline.weight(.semibold))

            HStack(spacing: 8) {
                Button {
                    viewModel.setSheetScannerCameraOpen(!viewModel.sheetScannerCameraOpen)
                } label: {
                    Label(viewModel.sheetScannerCameraOpen ? "Close Cam" : "Camera", systemImage: "camera")
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(.borderedProminent)
                .tint(viewModel.sheetScannerCameraOpen ? .red : .teal)

                Button {
                    showFileImporter = true
                } label: {
                    Label("Photo / PDF", systemImage: "doc.badge.plus")
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(.bordered)

                #if os(iOS)
                PhotosPicker(selection: $selectedPhotoItems, matching: .images) {
                    Label("Photos", systemImage: "photo.on.rectangle")
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(.bordered)
                #endif
            }

            if viewModel.sheetScannerProcessing {
                ProgressView("Processing sheet page…")
                    .font(.caption)
            }

            if let msg = viewModel.sheetStatusMessage, !msg.isEmpty {
                Text(msg)
                    .font(.caption)
                    .foregroundStyle(.teal)
            }
        }
        .sheetCardStyle()
    }

    private var liveCameraCard: some View {
        let frame = viewModel.videoFrames["map_raw"] ?? viewModel.videoFrames["local"]
        let aspect: CGFloat = {
            guard let frame, frame.height > 0 else { return 4.0 / 3.0 }
            return clampCgFloat(CGFloat(frame.width) / CGFloat(frame.height), minVal: 0.6, maxVal: 1.85)
        }()

        return VStack(alignment: .leading, spacing: 10) {
            Text("Live Sheet Camera")
                .font(.subheadline.weight(.semibold))

            ZStack {
                if let frame {
                    Image(decorative: frame, scale: 1.0)
                        .resizable()
                        .scaledToFit()
                } else {
                    Color.black.opacity(0.85)
                    Text("Waiting for camera feed… Grant camera permission or use Photo / PDF.")
                        .font(.caption)
                        .foregroundStyle(.white.opacity(0.75))
                        .multilineTextAlignment(.center)
                        .padding()
                }
            }
            .aspectRatio(aspect, contentMode: .fit)
            .background(Color.black)
            .clipShape(RoundedRectangle(cornerRadius: 12))

            HStack(spacing: 10) {
                Button {
                    viewModel.captureSheetFromLiveCamera()
                } label: {
                    Label("Capture Page", systemImage: "camera.circle.fill")
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(.borderedProminent)
                .tint(.teal)
                .disabled(frame == nil)

                Button("Cancel") {
                    viewModel.setSheetScannerCameraOpen(false)
                }
                .buttonStyle(.bordered)
            }
        }
        .sheetCardStyle()
    }

    private func keystoneEditorCard(draft: AppleSheetScannerDraft) -> some View {
        let displayImage = draft.previewFlattened ? (viewModel.sheetDraftPreviewImage ?? draft.sourceImage) : draft.sourceImage
        let aspect: CGFloat = {
            guard displayImage.height > 0 else { return 8.5 / 11.0 }
            return clampCgFloat(CGFloat(displayImage.width) / CGFloat(displayImage.height), minVal: 0.55, maxVal: 1.85)
        }()
        let clampedQuad = HomographySolver.orderAndClampConvex(draft.corners, minMargin: 0.005)

        return VStack(alignment: .leading, spacing: 10) {
            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text(draft.sourceLabel)
                        .font(.subheadline.weight(.bold))
                        .lineLimit(1)
                    if draft.totalBatchCount > 1 {
                        Text("Import \(draft.batchIndex) of \(draft.totalBatchCount) · \(draft.pendingQueue.count) remaining")
                            .font(.caption2)
                            .foregroundStyle(.secondary)
                    }
                }
                Spacer()
                Picker("View", selection: Binding(
                    get: { draft.previewFlattened },
                    set: { next in
                        var updated = draft
                        updated.previewFlattened = next
                        viewModel.updateSheetDraft(updated)
                    }
                )) {
                    Text("Corners").tag(false)
                    Text("Flattened").tag(true)
                }
                .pickerStyle(.segmented)
                .frame(width: 170)
            }

            if viewModel.sheetScannerProcessing {
                ProgressView()
            }

            GeometryReader { geo in
                let w = max(1, geo.size.width)
                let h = max(1, geo.size.height)
                let pts = clampedQuad.asArray

                ZStack {
                    Image(decorative: displayImage, scale: 1.0)
                        .resizable()
                        .aspectRatio(contentMode: draft.previewFlattened ? .fit : .fill)
                        .frame(width: w, height: h)

                    if !draft.previewFlattened {
                        Canvas { ctx, size in
                            let cgPts = pts.map { CGPoint(x: CGFloat($0.x) * size.width, y: CGFloat($0.y) * size.height) }
                            if let unitToQuad = HomographySolver.solve(
                                src: [Point2f(x: 0, y: 0), Point2f(x: 1, y: 0), Point2f(x: 1, y: 1), Point2f(x: 0, y: 1)],
                                dst: pts
                            ) {
                                for step in 1...3 {
                                    let t = Float(step) / 4.0
                                    let topP = unitToQuad.mapPoint(Point2f(x: t, y: 0))
                                    let botP = unitToQuad.mapPoint(Point2f(x: t, y: 1))
                                    var vPath = Path()
                                    vPath.move(to: CGPoint(x: CGFloat(topP.x) * size.width, y: CGFloat(topP.y) * size.height))
                                    vPath.addLine(to: CGPoint(x: CGFloat(botP.x) * size.width, y: CGFloat(botP.y) * size.height))
                                    ctx.stroke(vPath, with: .color(.teal.opacity(0.45)), lineWidth: 1.2)

                                    let leftP = unitToQuad.mapPoint(Point2f(x: 0, y: t))
                                    let rightP = unitToQuad.mapPoint(Point2f(x: 1, y: t))
                                    var hPath = Path()
                                    hPath.move(to: CGPoint(x: CGFloat(leftP.x) * size.width, y: CGFloat(leftP.y) * size.height))
                                    hPath.addLine(to: CGPoint(x: CGFloat(rightP.x) * size.width, y: CGFloat(rightP.y) * size.height))
                                    ctx.stroke(hPath, with: .color(.teal.opacity(0.45)), lineWidth: 1.2)
                                }
                            }

                            var poly = Path()
                            poly.move(to: cgPts[0])
                            poly.addLine(to: cgPts[1])
                            poly.addLine(to: cgPts[2])
                            poly.addLine(to: cgPts[3])
                            poly.closeSubpath()
                            ctx.stroke(poly, with: .color(.teal), lineWidth: 2.5)

                            for idx in 0..<4 {
                                let selected = (activeCornerIdx == idx)
                                let r: CGFloat = selected ? 13 : 10
                                let rect = CGRect(x: cgPts[idx].x - r, y: cgPts[idx].y - r, width: r * 2, height: r * 2)
                                ctx.fill(Path(ellipseIn: rect), with: .color(selected ? .orange : .teal))
                                ctx.stroke(Path(ellipseIn: rect), with: .color(.white), lineWidth: 2)
                            }
                        }

                        if let activeIdx = activeCornerIdx, (0..<4).contains(activeIdx) {
                            let cNorm = pts[activeIdx]
                            let cx = CGFloat(cNorm.x) * w
                            let cy = CGFloat(cNorm.y) * h
                            let loupeSize: CGFloat = 88
                            let ly = clampCgFloat(
                                cy > loupeSize * 1.4 ? cy - loupeSize * 0.95 : cy + loupeSize * 0.95,
                                minVal: loupeSize * 0.55,
                                maxVal: max(loupeSize * 0.55, h - loupeSize * 0.55)
                            )
                            let lx = clampCgFloat(cx, minVal: loupeSize * 0.55, maxVal: max(loupeSize * 0.55, w - loupeSize * 0.55))

                            cornerLoupe(rawImage: displayImage, cornerNorm: cNorm, diameter: loupeSize)
                                .position(x: lx, y: ly)
                        }
                    }
                }
                .background(Color.black)
                .clipShape(RoundedRectangle(cornerRadius: 12))
                .contentShape(Rectangle())
                .gesture(
                    DragGesture(minimumDistance: 0)
                        .onChanged { value in
                            guard !draft.previewFlattened else { return }
                            if activeCornerIdx == nil {
                                let sx = value.startLocation.x
                                let sy = value.startLocation.y
                                var bestIdx: Int? = nil
                                var bestDist: CGFloat = 48.0
                                for idx in 0..<4 {
                                    let px = CGFloat(pts[idx].x) * w
                                    let py = CGFloat(pts[idx].y) * h
                                    let d = hypot(px - sx, py - sy)
                                    if d < bestDist {
                                        bestDist = d
                                        bestIdx = idx
                                    }
                                }
                                activeCornerIdx = bestIdx
                            }
                            if let idx = activeCornerIdx, (0..<4).contains(idx) {
                                var updatedPts = pts
                                let nx = max(0.005, min(0.995, Float(value.location.x / w)))
                                let ny = max(0.005, min(0.995, Float(value.location.y / h)))
                                updatedPts[idx] = Point2f(x: nx, y: ny)
                                var nextDraft = draft
                                nextDraft.corners = HomographySolver.orderAndClampConvex(
                                    QuadCorners(
                                        topLeft: updatedPts[0],
                                        topRight: updatedPts[1],
                                        bottomRight: updatedPts[2],
                                        bottomLeft: updatedPts[3]
                                    ),
                                    minMargin: 0.005
                                )
                                viewModel.updateSheetDraft(nextDraft)
                            }
                        }
                        .onEnded { _ in
                            activeCornerIdx = nil
                        }
                )
            }
            .aspectRatio(aspect, contentMode: .fit)
            .frame(maxHeight: 420)

            Picker("Document Enhance", selection: Binding(
                get: { draft.enhanceMode },
                set: { mode in
                    var updated = draft
                    updated.enhanceMode = mode
                    viewModel.updateSheetDraft(updated)
                }
            )) {
                ForEach(DocumentEnhanceMode.allCases) { mode in
                    Text(mode.label).tag(mode)
                }
            }
            .pickerStyle(.segmented)

            HStack(spacing: 8) {
                Picker("Aspect", selection: Binding(
                    get: { draft.aspectPreset },
                    set: { preset in
                        var updated = draft
                        updated.aspectPreset = preset
                        viewModel.updateSheetDraft(updated)
                    }
                )) {
                    ForEach(aspectOptions) { preset in
                        Text(preset.label).tag(preset)
                    }
                }
                .pickerStyle(.segmented)

                Button {
                    var updated = draft
                    updated.quarterTurns = (updated.quarterTurns + 1) % 4
                    viewModel.updateSheetDraft(updated)
                } label: {
                    Label("\(draft.quarterTurns * 90)°", systemImage: "rotate.right")
                        .font(.caption.monospacedDigit())
                }
                .buttonStyle(.bordered)

                Button("Full") {
                    var updated = draft
                    updated.corners = AppleSheetQuadDefaults.fullFrame
                    updated.quarterTurns = 0
                    viewModel.updateSheetDraft(updated)
                }
                .buttonStyle(.bordered)
                .font(.caption)
            }

            HStack(spacing: 8) {
                Button("Cancel") {
                    viewModel.cancelSheetDraft()
                }
                .buttonStyle(.bordered)

                if !draft.pendingQueue.isEmpty {
                    Button("Skip") {
                        viewModel.skipSheetDraftPage()
                    }
                    .buttonStyle(.bordered)
                }

                Button {
                    viewModel.commitSheetDraftPage()
                } label: {
                    Label(
                        draft.pendingQueue.isEmpty ? "Flatten & Save Page" : "Save & Next (\(draft.pendingQueue.count))",
                        systemImage: "checkmark.circle.fill"
                    )
                    .frame(maxWidth: .infinity)
                }
                .buttonStyle(.borderedProminent)
                .tint(.teal)
                .disabled(viewModel.sheetScannerProcessing)
            }
        }
        .sheetCardStyle()
    }

    @ViewBuilder
    private var pagesViewerCard: some View {
        if let activeChar = viewModel.sheetLibrary.activeCharacter, !activeChar.pages.isEmpty {
            VStack(alignment: .leading, spacing: 10) {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 8) {
                        ForEach(Array(activeChar.pages.enumerated()), id: \.element.id) { idx, page in
                            let selected = page.id == viewModel.sheetLibrary.activePage?.id
                            Button {
                                viewModel.selectSheetPage(characterId: activeChar.id, pageId: page.id)
                            } label: {
                                Text("P\(idx + 1) · \(page.title)")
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

                if let activePage = viewModel.sheetLibrary.activePage,
                   let activeIdx = activeChar.pages.firstIndex(where: { $0.id == activePage.id }) {
                    HStack {
                        VStack(alignment: .leading, spacing: 2) {
                            Text("\(activePage.title) (\(activeIdx + 1)/\(activeChar.pages.count))")
                                .font(.subheadline.weight(.semibold))
                            Text("\(activePage.width)×\(activePage.height) · \(activePage.enhanceMode.label)")
                                .font(.caption2.monospacedDigit())
                                .foregroundStyle(.secondary)
                        }
                        Spacer()

                        Button {
                            viewModel.reorderSheetPage(characterId: activeChar.id, fromIndex: activeIdx, toIndex: activeIdx - 1)
                        } label: {
                            Image(systemName: "arrow.left")
                        }
                        .buttonStyle(.bordered)
                        .controlSize(.small)
                        .disabled(activeIdx <= 0)

                        Button {
                            viewModel.reorderSheetPage(characterId: activeChar.id, fromIndex: activeIdx, toIndex: activeIdx + 1)
                        } label: {
                            Image(systemName: "arrow.right")
                        }
                        .buttonStyle(.bordered)
                        .controlSize(.small)
                        .disabled(activeIdx >= activeChar.pages.count - 1)

                        Button(role: .destructive) {
                            viewModel.deleteSheetPage(characterId: activeChar.id, pageId: activePage.id)
                        } label: {
                            Image(systemName: "trash")
                        }
                        .buttonStyle(.bordered)
                        .controlSize(.small)
                    }

                    let pageAspect = (activePage.width > 0 && activePage.height > 0)
                        ? clampCgFloat(CGFloat(activePage.width) / CGFloat(activePage.height), minVal: 0.55, maxVal: 1.85)
                        : CGFloat(8.5 / 11.0)

                    ZStack {
                        if let cgImage = viewModel.loadSavedSheetPageCGImage(characterId: activeChar.id, page: activePage) {
                            Image(decorative: cgImage, scale: 1.0)
                                .resizable()
                                .scaledToFit()
                        } else {
                            Color.black.opacity(0.85)
                            Text("Unable to load saved PNG (\(activePage.pngFileName))")
                                .font(.caption)
                                .foregroundStyle(.white.opacity(0.75))
                        }
                    }
                    .aspectRatio(pageAspect, contentMode: .fit)
                    .frame(maxHeight: 520)
                    .background(Color.black)
                    .clipShape(RoundedRectangle(cornerRadius: 12))
                }
            }
            .sheetCardStyle()
        } else {
            VStack(alignment: .leading, spacing: 6) {
                Text("No Scanned Pages Yet")
                    .font(.subheadline.weight(.semibold))
                Text("Use Camera to snap skewed tabletop character sheets, or Photo / PDF to import multi-page PDF sheets. Adjust the 4 corners with the zoom loupe, apply Clean Paper shadow removal, and save crisp upright PNG pages.")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .sheetCardStyle()
        }
    }

    @ViewBuilder
    private func cornerLoupe(rawImage: CGImage, cornerNorm: Point2f, diameter: CGFloat) -> some View {
        let imgW = CGFloat(rawImage.width)
        let imgH = CGFloat(rawImage.height)
        let cropW = max(12.0, imgW / 2.5)
        let cropH = max(12.0, imgH / 2.5)
        let cropX = clampCgFloat(CGFloat(cornerNorm.x) * imgW - cropW * 0.5, minVal: 0, maxVal: max(0, imgW - cropW))
        let cropY = clampCgFloat(CGFloat(cornerNorm.y) * imgH - cropH * 0.5, minVal: 0, maxVal: max(0, imgH - cropH))
        let cropped = rawImage.cropping(to: CGRect(x: cropX, y: cropY, width: cropW, height: cropH))

        ZStack {
            if let cropped {
                Image(decorative: cropped, scale: 1.0)
                    .resizable()
                    .scaledToFill()
            } else {
                Color.black
            }
            Rectangle().fill(Color.teal.opacity(0.8)).frame(width: diameter, height: 1.5)
            Rectangle().fill(Color.teal.opacity(0.8)).frame(width: 1.5, height: diameter)
        }
        .frame(width: diameter, height: diameter)
        .clipShape(Circle())
        .overlay(Circle().stroke(Color.white, lineWidth: 2.5))
        .shadow(radius: 4)
    }

    private func clampCgFloat(_ value: CGFloat, minVal: CGFloat, maxVal: CGFloat) -> CGFloat {
        Swift.min(maxVal, Swift.max(minVal, value))
    }
}

private extension View {
    func sheetCardStyle() -> some View {
        self
            .padding(14)
            .background(Color.ttCardBackground)
            .clipShape(RoundedRectangle(cornerRadius: 16))
    }
}
