import CoreGraphics
import SwiftUI

struct MapCamCalibrationView: View {
    @ObservedObject var viewModel: TableTalkViewModel
    @State private var previewDeskewed = false
    @State private var activeCornerIdx: Int? = nil
    @State private var dragGrabOffset: CGSize = .zero
    @State private var justSaved = false

    private let aspectOptions: [AspectRatioPreset] = [.free, .widescreen16_9, .table4_3, .square1_1]

    var body: some View {
        let cfg = viewModel.mapCamConfig
        let rawImage = viewModel.videoFrames["map_raw"]
        let deskewedImage = viewModel.videoFrames["map_local"]
        let displayImage = previewDeskewed ? (deskewedImage ?? rawImage) : rawImage
        let clampedQuad = HomographySolver.orderAndClampConvex(cfg.corners, minMargin: 0.01)

        VStack(alignment: .leading, spacing: 10) {
            HStack {
                Label("Top-Down Map Keystone", systemImage: "crop")
                    .font(.subheadline.weight(.semibold))
                Spacer()
                Picker("View", selection: $previewDeskewed) {
                    Text("Calibrate Raw").tag(false)
                    Text("Deskewed").tag(true)
                }
                .pickerStyle(.segmented)
                .frame(width: 190)
            }

            VStack(alignment: .leading, spacing: 6) {
                HStack {
                    Label("Detected Cameras (\(viewModel.availableCameras.count))", systemImage: "camera.rotate")
                        .font(.caption2.weight(.semibold))
                        .foregroundStyle(.secondary)
                    Spacer()
                    Button {
                        justSaved = false
                        viewModel.refreshMapCamDevices()
                    } label: {
                        Label("Refresh", systemImage: "arrow.clockwise")
                            .font(.caption2.weight(.semibold))
                    }
                    .buttonStyle(.bordered)
                }

                if viewModel.availableCameras.isEmpty {
                    Text("No cameras detected — connect a camera and tap Refresh.")
                        .font(.caption2)
                        .foregroundStyle(.red)
                } else {
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 8) {
                            ForEach(viewModel.availableCameras) { cam in
                                let selected = cam.id == cfg.cameraId
                                let hasPreset = viewModel.mapCamPresets[cam.id] != nil
                                let virtSuffix = cam.isVirtual ? " · Virtual" : ""
                                let presetSuffix = hasPreset ? " ★" : ""
                                Button {
                                    justSaved = false
                                    viewModel.selectMapCamera(cam.id)
                                } label: {
                                    Text("\(cam.label)\(virtSuffix)\(presetSuffix)")
                                        .font(.caption2.weight(.semibold))
                                        .padding(.horizontal, 9)
                                        .padding(.vertical, 5)
                                        .background(selected ? Color.teal.opacity(0.22) : Color.secondary.opacity(0.14))
                                        .clipShape(Capsule())
                                }
                                .buttonStyle(.plain)
                            }
                        }
                    }
                }
            }

            GeometryReader { geo in
                let w = max(1, geo.size.width)
                let h = max(1, geo.size.height)
                let pts = clampedQuad.asArray

                ZStack {
                    if let displayImage {
                        Image(decorative: displayImage, scale: 1.0)
                            .resizable()
                            .frame(width: w, height: h)
                    } else {
                        Color.black.opacity(0.85)
                        Text("Waiting for camera frame · Drag the 4 corners onto mat edges")
                            .font(.caption)
                            .foregroundStyle(.white.opacity(0.75))
                            .multilineTextAlignment(.center)
                            .padding()
                    }

                    if !previewDeskewed {
                        Canvas { ctx, size in
                            let cgPts = pts.map { CGPoint(x: CGFloat($0.x) * size.width, y: CGFloat($0.y) * size.height) }

                            if let unitToQuad = HomographySolver.solve(
                                src: [Point2f(x: 0, y: 0), Point2f(x: 1, y: 0), Point2f(x: 1, y: 1), Point2f(x: 0, y: 1)],
                                dst: pts
                            ) {
                                for step in 1...2 {
                                    let t = Float(step) / 3.0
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
                                let circleRect = CGRect(x: cgPts[idx].x - r, y: cgPts[idx].y - r, width: r * 2, height: r * 2)
                                ctx.fill(Path(ellipseIn: circleRect), with: .color(selected ? .orange : .teal))
                                ctx.stroke(Path(ellipseIn: circleRect), with: .color(.white), lineWidth: 2)
                            }
                        }

                        if let activeIdx = activeCornerIdx, (0..<4).contains(activeIdx) {
                            let cNorm = pts[activeIdx]
                            let cx = CGFloat(cNorm.x) * w
                            let cy = CGFloat(cNorm.y) * h
                            let loupeSize: CGFloat = 88
                            let ly = (cy > loupeSize * 1.4 ? cy - loupeSize * 0.95 : cy + loupeSize * 0.95)
                                .clamped(to: (loupeSize * 0.55)...max(loupeSize * 0.55, h - loupeSize * 0.55))
                            let lx = cx.clamped(to: (loupeSize * 0.55)...max(loupeSize * 0.55, w - loupeSize * 0.55))

                            loupeMagnifier(rawImage: displayImage, cornerNorm: cNorm, diameter: loupeSize)
                                .position(x: lx, y: ly)
                        }
                    }
                }
                .clipShape(RoundedRectangle(cornerRadius: 12))
                .contentShape(Rectangle())
                .gesture(
                    DragGesture(minimumDistance: 0)
                        .onChanged { value in
                            guard !previewDeskewed else { return }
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
                                if let hitIdx = bestIdx {
                                    activeCornerIdx = hitIdx
                                    dragGrabOffset = CGSize(
                                        width: CGFloat(pts[hitIdx].x) * w - sx,
                                        height: CGFloat(pts[hitIdx].y) * h - sy
                                    )
                                }
                            }
                            if let idx = activeCornerIdx, (0..<4).contains(idx) {
                                let targetX = value.location.x + dragGrabOffset.width
                                let targetY = value.location.y + dragGrabOffset.height
                                let nx = max(0.01, min(0.99, Float(targetX / w)))
                                let ny = max(0.01, min(0.99, Float(targetY / h)))
                                let nextQuad = HomographySolver.moveCornerKeepingConvex(
                                    clampedQuad,
                                    cornerIndex: idx,
                                    target: Point2f(x: nx, y: ny),
                                    minMargin: 0.01
                                )
                                var nextCfg = cfg
                                nextCfg.corners = nextQuad
                                justSaved = false
                                viewModel.updateMapCamConfig(nextCfg)
                            }
                        }
                        .onEnded { _ in
                            activeCornerIdx = nil
                            dragGrabOffset = .zero
                        }
                )
            }
            .aspectRatio(16.0 / 9.0, contentMode: .fit)

            Picker("Aspect", selection: Binding(
                get: { cfg.aspectPreset },
                set: { preset in
                    justSaved = false
                    var next = cfg
                    next.aspectPreset = preset
                    viewModel.updateMapCamConfig(next)
                }
            )) {
                ForEach(aspectOptions) { preset in
                    Text(preset.label).tag(preset)
                }
            }
            .pickerStyle(.segmented)

            HStack(spacing: 8) {
                Button {
                    justSaved = false
                    var next = cfg
                    next.quarterTurns = (next.quarterTurns + 1) % 4
                    viewModel.updateMapCamConfig(next)
                } label: {
                    Label("\(cfg.quarterTurns * 90)°", systemImage: "rotate.right")
                        .font(.caption.monospacedDigit())
                }
                .buttonStyle(.bordered)

                Picker("FPS", selection: Binding(
                    get: {
                        if cfg.targetFps <= 17 { return 15 }
                        if cfg.targetFps >= 22 { return 24 }
                        return 20
                    },
                    set: { fps in
                        justSaved = false
                        var next = cfg
                        next.targetFps = fps
                        viewModel.updateMapCamConfig(next)
                    }
                )) {
                    Text("15 fps").tag(15)
                    Text("20 fps").tag(20)
                    Text("24 fps").tag(24)
                }
                .pickerStyle(.segmented)

                Button("Reset") {
                    justSaved = false
                    var next = cfg
                    next.corners = QuadCorners()
                    next.quarterTurns = 0
                    next.aspectPreset = .widescreen16_9
                    viewModel.updateMapCamConfig(next)
                }
                .font(.caption)
                .buttonStyle(.bordered)
            }

            HStack {
                Toggle("AE/AF Lock", isOn: Binding(
                    get: { cfg.focusExposureLocked },
                    set: { locked in
                        justSaved = false
                        var next = cfg
                        next.focusExposureLocked = locked
                        viewModel.updateMapCamConfig(next)
                    }
                ))
                .font(.caption)

                Spacer()

                Button {
                    viewModel.saveMapCamPreset()
                    justSaved = true
                } label: {
                    Label(justSaved ? "Saved" : "Save Preset", systemImage: justSaved ? "checkmark" : "bookmark.fill")
                        .font(.caption.weight(.semibold))
                }
                .buttonStyle(.bordered)

                Button("Done") {
                    viewModel.setCalibratingMapCam(false)
                }
                .font(.caption.weight(.semibold))
                .buttonStyle(.borderedProminent)
                .tint(.teal)
            }
        }
        .padding(12)
        .background(Color.ttTertiaryBackground)
        .clipShape(RoundedRectangle(cornerRadius: 14))
    }

    @ViewBuilder
    private func loupeMagnifier(rawImage: CGImage?, cornerNorm: Point2f, diameter: CGFloat) -> some View {
        ZStack {
            if let rawImage {
                let imgW = CGFloat(rawImage.width)
                let imgH = CGFloat(rawImage.height)
                let cropW = max(16.0, imgW / 2.5)
                let cropH = max(16.0, imgH / 2.5)
                let cx = CGFloat(cornerNorm.x) * imgW
                let cy = CGFloat(cornerNorm.y) * imgH
                let cropRect = CGRect(
                    x: max(0, min(imgW - cropW, cx - cropW * 0.5)),
                    y: max(0, min(imgH - cropH, cy - cropH * 0.5)),
                    width: min(imgW, cropW),
                    height: min(imgH, cropH)
                )
                if let cropped = rawImage.cropping(to: cropRect) {
                    Image(decorative: cropped, scale: 1.0)
                        .resizable()
                        .scaledToFill()
                } else {
                    Color.black
                }
            } else {
                Color.black
            }

            Path { p in
                p.move(to: CGPoint(x: 0, y: diameter * 0.5))
                p.addLine(to: CGPoint(x: diameter, y: diameter * 0.5))
                p.move(to: CGPoint(x: diameter * 0.5, y: 0))
                p.addLine(to: CGPoint(x: diameter * 0.5, y: diameter))
            }
            .stroke(Color.teal, lineWidth: 1.2)
        }
        .frame(width: diameter, height: diameter)
        .clipShape(Circle())
        .overlay(Circle().stroke(Color.white, lineWidth: 2))
        .shadow(radius: 4)
    }
}

struct MapCamFeedCard: View {
    @ObservedObject var viewModel: TableTalkViewModel

    var body: some View {
        let voip = viewModel.voipState
        let cfg = viewModel.mapCamConfig
        let isDedicated = voip.localRole == .mapCam
        let activeImage = viewModel.videoFrames["map_local"] ?? viewModel.videoFrames["map"]

        VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 8) {
                Text(isDedicated ? "Overhead Map Cam (Tx)" : "Tabletop Map Camera")
                    .font(.subheadline.weight(.semibold))

                Text(activeImage != nil ? "\(cfg.aspectPreset.label) · \(cfg.targetFps) fps" : "Standby")
                    .font(.caption2.monospaced())
                    .padding(.horizontal, 7)
                    .padding(.vertical, 3)
                    .background(Color.secondary.opacity(0.14))
                    .clipShape(Capsule())

                Spacer()

                Button(viewModel.calibratingMapCam ? "Hide Crop" : "Keystone") {
                    viewModel.setCalibratingMapCam(!viewModel.calibratingMapCam)
                }
                .font(.caption2.weight(.semibold))
                .buttonStyle(.bordered)

                if !isDedicated {
                    Button(voip.mapCamStreaming ? "Stop Map" : "Share Map") {
                        viewModel.toggleMapCamSharing()
                    }
                    .font(.caption2.weight(.semibold))
                    .buttonStyle(.bordered)
                    .tint(voip.mapCamStreaming ? .teal : .secondary)
                }
            }

            ZStack {
                Color.black.opacity(0.85)
                if let activeImage {
                    Image(decorative: activeImage, scale: 1.0)
                        .resizable()
                        .scaledToFit()
                } else {
                    Text(isDedicated
                         ? "Streaming audio-muted 1080p overhead feed… Tap Keystone to align corners"
                         : "Waiting for peer overhead map feed (up to 1080p @ 24 fps)")
                        .font(.caption)
                        .foregroundStyle(.white.opacity(0.75))
                        .multilineTextAlignment(.center)
                        .padding()
                }
            }
            .aspectRatio(16.0 / 9.0, contentMode: .fit)
            .clipShape(RoundedRectangle(cornerRadius: 10))

            if isDedicated {
                HStack {
                    Toggle("Dim Screen", isOn: Binding(
                        get: { cfg.dimScreenWhenDedicated },
                        set: { dim in
                            var next = cfg
                            next.dimScreenWhenDedicated = dim
                            viewModel.updateMapCamConfig(next)
                        }
                    ))
                    .font(.caption)

                    Spacer()

                    Button("Exit Map Cam", role: .destructive) {
                        viewModel.toggleMapCamRole()
                    }
                    .font(.caption.weight(.semibold))
                    .buttonStyle(.bordered)
                }
            }
        }
        .padding(10)
        .background(Color.ttTertiaryBackground)
        .clipShape(RoundedRectangle(cornerRadius: 12))
    }
}

private extension CGFloat {
    func clamped(to range: ClosedRange<CGFloat>) -> CGFloat {
        Swift.min(range.upperBound, Swift.max(range.lowerBound, self))
    }
}
