import SwiftUI

/// Room Host / Join, QR invite, Dedicated Map-Cam tripod entry, and Relay URL card (Setup workspace).
struct RoomSetupCardView: View {
    @ObservedObject var viewModel: TableTalkViewModel
    var onOpenCallAndMap: (() -> Void)? = nil

    private var ui: SharedTableUiState { viewModel.sharedTableClient.uiState }

    private var pttHoldIdleLabel: String {
        #if os(macOS)
        return "Hold to Talk (V)"
        #else
        return "Hold to Talk"
        #endif
    }

    var body: some View {
        VStack(spacing: 16) {
            if let room = ui.room {
                activeRoomSetupCard(room: room)
            } else {
                connectSetupCard
            }

            if let error = ui.statusError {
                Text(error)
                    .font(.caption)
                    .foregroundStyle(.red)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding()
                    .background(Color.red.opacity(0.1))
                    .clipShape(RoundedRectangle(cornerRadius: 12))
            }
        }
    }

    private var connectSetupCard: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack {
                Text("Shared Table Room & Relay")
                    .font(.headline)
                Spacer()
                Text(ui.connectionStatus.rawValue)
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(.teal)
            }

            Text("Room connection, audio relay codec, and server URL.")
                .font(.caption)
                .foregroundStyle(.secondary)

            TextField("Your Name", text: Binding(
                get: { viewModel.settings.userName },
                set: { val in viewModel.updateSettings { $0.userName = val } }
            ))
            .textFieldStyle(.roundedBorder)

            TextField("Relay Server URL", text: Binding(
                get: { viewModel.settings.serverOrigin },
                set: { val in viewModel.updateSettings { $0.serverOrigin = val } }
            ))
            .textFieldStyle(.roundedBorder)
            .ttUrlInputStyle()

            Picker("Network Codec", selection: Binding(
                get: { viewModel.settings.streamCodec == .pcm16Bit ? .pcm16Bit : .autoOptimal },
                set: { codec in viewModel.updateSettings { $0.streamCodec = codec } }
            )) {
                ForEach(StreamCodec.supportedRelayCodecs) { codec in
                    Text(codec.relayPickerLabel).tag(codec)
                }
            }
            .pickerStyle(.segmented)

            Toggle("Join voice call muted", isOn: Binding(
                get: { viewModel.settings.joinMutedByDefault },
                set: { muted in viewModel.updateSettings { $0.joinMutedByDefault = muted } }
            ))
            .font(.caption.weight(.medium))

            Button {
                viewModel.hostSharedTable()
            } label: {
                Label("Create Room & Join Call", systemImage: "antenna.radiowaves.left.and.right")
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 8)
            }
            .buttonStyle(.borderedProminent)
            .tint(.teal)

            Divider()

            HStack(spacing: 10) {
                TextField("4-Char Code", text: $viewModel.joinRoomCode)
                    .textFieldStyle(.roundedBorder)
                    .ttRoomCodeInputStyle()

                Button("Join Room & Call") {
                    viewModel.joinSharedTable()
                }
                .buttonStyle(.bordered)
            }

            Button {
                viewModel.joinAsDedicatedMapCam()
            } label: {
                Label("Join as Dedicated Map Cam", systemImage: "camera.viewfinder")
                    .frame(maxWidth: .infinity)
            }
            .buttonStyle(.bordered)
            .disabled(viewModel.joinRoomCode.trimmingCharacters(in: .whitespacesAndNewlines).count != 4)

            #if os(iOS)
            Text("Tripod mode: joins audio-muted, dims screen, and streams cropped & keystoned 1080p overhead map.")
                .font(.caption2)
                .foregroundStyle(.secondary)
            #else
            Text("Overhead Cam mode: joins audio-muted and streams cropped & keystoned 1080p overhead map.")
                .font(.caption2)
                .foregroundStyle(.secondary)
            #endif
        }
        .padding()
        .background(Color.ttCardBackground)
        .clipShape(RoundedRectangle(cornerRadius: 16))
    }

    private func activeRoomSetupCard(room: SharedTableRoomState) -> some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Room Code: \(room.roomCode)")
                        .font(.title3.monospaced().weight(.bold))
                    Text(ui.isHost ? "You are Hosting" : "Listening to \(room.hostName)")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
                Spacer()
                if let rtt = ui.rttMs {
                    Text("\(rtt) ms RTT")
                        .font(.caption.monospacedDigit())
                        .padding(.horizontal, 8)
                        .padding(.vertical, 4)
                        .background(Color.teal.opacity(0.15))
                        .clipShape(Capsule())
                }
            }

            let inviteUrl = "\(viewModel.settings.serverOrigin)/?table=\(room.roomCode)"
            if let qr = QrCodeGenerator.generate(from: inviteUrl) {
                HStack {
                    Spacer()
                    Image(platformImage: qr)
                        .interpolation(.none)
                        .resizable()
                        .frame(width: 150, height: 150)
                        .padding(8)
                        .background(Color.white)
                        .clipShape(RoundedRectangle(cornerRadius: 12))
                    Spacer()
                }
            }

            if !ui.isHost {
                Button {
                    viewModel.sharedTableClient.setListenerMuted(!ui.isListenerMuted)
                } label: {
                    Label(ui.isListenerMuted ? "Unmute Feed" : "Mute Feed",
                          systemImage: ui.isListenerMuted ? "speaker.slash.fill" : "speaker.wave.2.fill")
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(.bordered)
            }

            if let onOpenCallAndMap {
                Button {
                    onOpenCallAndMap()
                } label: {
                    Label("Open Call & Map Workspace", systemImage: "person.2.wave.2")
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(.borderedProminent)
                .tint(.teal)
            }

            Button(role: .destructive) {
                viewModel.leaveSharedTable()
            } label: {
                Text("Leave Table Room")
                    .frame(maxWidth: .infinity)
            }
            .buttonStyle(.borderedProminent)
            .tint(.red)
        }
        .padding()
        .background(Color.ttCardBackground)
        .clipShape(RoundedRectangle(cornerRadius: 16))
    }
}

/// Call & Map workspace: compact stacked ScrollView on phones, 38/62 split view on iPad/macOS.
struct CallAndMapWorkspaceView: View {
    @ObservedObject var viewModel: TableTalkViewModel
    var isWide: Bool = false

    @State private var roomModeTab: Int = 0
    @State private var showInlineQr: Bool = false
    @State private var copiedInvite: Bool = false
    @State private var callSettingsExpanded: Bool = false
    @State private var cameraPickerExpanded: Bool = false

    private var ui: SharedTableUiState { viewModel.sharedTableClient.uiState }

    private var pttHoldIdleLabel: String {
        #if os(macOS)
        return "Hold to Talk (V)"
        #else
        return "Hold to Talk"
        #endif
    }

    var body: some View {
        if isWide {
            GeometryReader { geo in
                let leftW = max(290, min(420, geo.size.width * 0.37))
                HStack(alignment: .top, spacing: 14) {
                    ScrollView {
                        callControlsColumn
                            .padding(.vertical)
                    }
                    .frame(width: leftW)

                    ScrollView {
                        battlemapColumn(expanded: true)
                            .padding(.vertical)
                    }
                    .frame(maxWidth: .infinity)
                }
                .padding(.horizontal)
            }
        } else {
            ScrollView {
                VStack(spacing: 16) {
                    callControlsColumn
                    battlemapColumn(expanded: false)
                }
                .padding()
            }
        }
    }

    @ViewBuilder
    private var callControlsColumn: some View {
        VStack(alignment: .leading, spacing: 14) {
            if let room = ui.room {
                let inviteUrl = "\(viewModel.settings.serverOrigin)/?room=\(room.roomCode)"
                VStack(alignment: .leading, spacing: 14) {
                    HStack(spacing: 6) {
                        VStack(alignment: .leading, spacing: 2) {
                            Text("Room \(room.roomCode)")
                                .font(.headline.monospaced())
                            Text(ui.isHost ? "Host / GM" : "Guest · Host: \(room.hostName)")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        }
                        Spacer()
                        Button(copiedInvite ? "Copied" : "Copy") {
                            ttCopyToClipboard(inviteUrl)
                            copiedInvite = true
                        }
                        .font(.caption.weight(.semibold))
                        .buttonStyle(.bordered)

                        Button("QR") {
                            withAnimation(.easeInOut(duration: 0.16)) {
                                showInlineQr.toggle()
                            }
                        }
                        .font(.caption.weight(.semibold))
                        .buttonStyle(.bordered)

                        Button("Leave", role: .destructive) {
                            viewModel.leaveSharedTable()
                        }
                        .font(.caption.weight(.semibold))
                    }

                    if showInlineQr, let qr = QrCodeGenerator.generate(from: inviteUrl) {
                        HStack(spacing: 12) {
                            Image(platformImage: qr)
                                .interpolation(.none)
                                .resizable()
                                .frame(width: 92, height: 92)
                                .padding(6)
                                .background(Color.white)
                                .clipShape(RoundedRectangle(cornerRadius: 10))
                            VStack(alignment: .leading, spacing: 6) {
                                Text("Scan to join Room \(room.roomCode)")
                                    .font(.caption.weight(.semibold))
                                Text("Shares low-lag voice call and the room's Map Cam feed.")
                                    .font(.caption2)
                                    .foregroundStyle(.secondary)
                                Button("Copy Invite Link") {
                                    ttCopyToClipboard("Join my TableTalk room (\(room.roomCode)): \(inviteUrl)")
                                    copiedInvite = true
                                }
                                .font(.caption2.weight(.semibold))
                                .buttonStyle(.bordered)
                            }
                            Spacer()
                        }
                        .padding(10)
                        .background(Color.ttTertiaryBackground)
                        .clipShape(RoundedRectangle(cornerRadius: 12))
                    }

                    voipVoiceCallCard(room: room)

                    if viewModel.voipState.inVoiceCall {
                        CallVideoStrip(viewModel: viewModel)
                    }

                    if viewModel.voipState.localRole == .mapCam {
                        HStack {
                            #if os(iOS)
                            Toggle("Dim Screen", isOn: Binding(
                                get: { viewModel.mapCamConfig.dimScreenWhenDedicated },
                                set: { dim in
                                    var next = viewModel.mapCamConfig
                                    next.dimScreenWhenDedicated = dim
                                    viewModel.updateMapCamConfig(next)
                                }
                            ))
                            .font(.caption)
                            #endif

                            Spacer()

                            Button("Exit Map Cam", role: .destructive) {
                                viewModel.toggleMapCamRole()
                            }
                            .font(.caption.weight(.semibold))
                            .buttonStyle(.bordered)
                        }
                    }

                    participantsList(room: room)
                }
                .padding()
                .background(Color.ttCardBackground)
                .clipShape(RoundedRectangle(cornerRadius: 16))
            } else {
                VStack(alignment: .leading, spacing: 12) {
                    HStack {
                        Text("Table Room & Voice Call")
                            .font(.headline)
                        Spacer()
                        Text(ui.connectionStatus.rawValue)
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(.teal)
                    }

                    Text("Create a room or enter a 4-character code to join voice & shared map.")
                        .font(.caption)
                        .foregroundStyle(.secondary)

                    if let error = ui.statusError {
                        Text(error)
                            .font(.caption)
                            .foregroundStyle(.red)
                            .padding(8)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .background(Color.red.opacity(0.1))
                            .clipShape(RoundedRectangle(cornerRadius: 8))
                    }

                    Picker("Room Action", selection: $roomModeTab) {
                        Text("Create Room").tag(0)
                        Text("Join Room").tag(1)
                    }
                    .pickerStyle(.segmented)

                    TextField("Your Name", text: Binding(
                        get: { viewModel.settings.userName },
                        set: { val in viewModel.updateSettings { $0.userName = val } }
                    ))
                    .textFieldStyle(.roundedBorder)

                    if roomModeTab == 1 {
                        TextField("4-Character Room Code", text: $viewModel.joinRoomCode)
                            .textFieldStyle(.roundedBorder)
                            .ttRoomCodeInputStyle()
                    }

                    Toggle("Join voice call muted", isOn: Binding(
                        get: { viewModel.settings.joinMutedByDefault },
                        set: { muted in viewModel.updateSettings { $0.joinMutedByDefault = muted } }
                    ))
                    .font(.caption.weight(.medium))

                    Button {
                        if roomModeTab == 0 {
                            viewModel.hostSharedTable()
                        } else {
                            viewModel.joinSharedTable()
                        }
                    } label: {
                        Label(roomModeTab == 0 ? "Create Room & Join Call" : "Join Room & Call",
                              systemImage: roomModeTab == 0 ? "antenna.radiowaves.left.and.right" : "headphones")
                            .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(.borderedProminent)
                    .tint(.teal)
                    .disabled(roomModeTab == 1 && viewModel.joinRoomCode.trimmingCharacters(in: .whitespacesAndNewlines).count != 4)

                    if roomModeTab == 1 {
                        Button {
                            viewModel.joinAsDedicatedMapCam()
                        } label: {
                            Label("Join as Dedicated Tripod Cam", systemImage: "camera.viewfinder")
                                .frame(maxWidth: .infinity)
                        }
                        .font(.caption.weight(.semibold))
                        .buttonStyle(.bordered)
                        .disabled(viewModel.joinRoomCode.trimmingCharacters(in: .whitespacesAndNewlines).count != 4)
                    }

                    Button("Relay Server & Audio Settings → Setup") {
                        viewModel.activeWorkspace = .setup
                    }
                    .font(.caption)
                    .frame(maxWidth: .infinity, alignment: .trailing)
                }
                .padding()
                .background(Color.ttCardBackground)
                .clipShape(RoundedRectangle(cornerRadius: 16))
            }
        }
    }

    @ViewBuilder
    private func battlemapColumn(expanded: Bool) -> some View {
        let room = ui.room
        let inRoom = room != nil
        let mapCamRunning = viewModel.localMapCamActive ||
            viewModel.voipState.mapCamStreaming ||
            viewModel.voipState.localRole == .mapCam
        let resolvedMap = MapCamFrameResolver.resolve(
            inRoom: inRoom,
            localPeerId: ui.myClientId,
            room: room,
            voipState: viewModel.voipState,
            localMapCamActive: viewModel.localMapCamActive,
            videoFrames: viewModel.videoFrames
        )
        let showMapSection = resolvedMap.activeFrame != nil ||
            resolvedMap.isLocalBroadcaster ||
            resolvedMap.isViewingRemoteBroadcaster ||
            viewModel.calibratingMapCam
        let showCameraPicker = !resolvedMap.isViewingRemoteBroadcaster &&
            (resolvedMap.isLocalBroadcaster || viewModel.calibratingMapCam || (!inRoom && mapCamRunning) || (viewModel.mapCamError?.isEmpty == false) || cameraPickerExpanded)

        VStack(alignment: .leading, spacing: 12) {
            if inRoom && (resolvedMap.isViewingRemoteBroadcaster || resolvedMap.isLocalBroadcaster) {
                HStack(spacing: 8) {
                    Circle()
                        .fill(resolvedMap.isViewingRemoteBroadcaster ? Color.green : Color.teal)
                        .frame(width: 8, height: 8)
                    Text(resolvedMap.isViewingRemoteBroadcaster
                         ? "Shared Map Cam · \(resolvedMap.broadcasterName ?? "Table Map Cam")"
                         : "Sharing Your Map Cam")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(resolvedMap.isViewingRemoteBroadcaster ? Color.green : Color.teal)
                    Spacer()
                    if resolvedMap.isViewingRemoteBroadcaster && viewModel.voipState.localRole != .mapCam {
                        Button("Take Over Cam") {
                            viewModel.toggleMapCamSharing()
                        }
                        .font(.caption2.weight(.semibold))
                        .buttonStyle(.bordered)
                    } else if resolvedMap.isLocalBroadcaster && viewModel.voipState.localRole != .mapCam {
                        Button(viewModel.calibratingMapCam ? "Done Crop" : "Keystone") {
                            viewModel.setCalibratingMapCam(!viewModel.calibratingMapCam)
                        }
                        .font(.caption2.weight(.semibold))
                        .buttonStyle(.bordered)

                        Button("Stop") {
                            viewModel.toggleMapCamSharing()
                        }
                        .font(.caption2.weight(.semibold))
                        .buttonStyle(.borderedProminent)
                        .tint(.red)
                    }
                }
                .padding(10)
                .background((resolvedMap.isViewingRemoteBroadcaster ? Color.green : Color.teal).opacity(0.12))
                .clipShape(RoundedRectangle(cornerRadius: 12))
            }

            if viewModel.showQuickMapSetup {
                QuickMapSetupView(
                    initialSpec: viewModel.mapCanvasState.gridSpec,
                    onLaunchQuickMap: { viewModel.applyQuickMap($0) },
                    onCancel: { viewModel.showQuickMapSetup = false }
                )
            }

            if showMapSection || viewModel.mapCanvasState.quickMapInitialized {
                UnifiedMapCanvasView(
                    viewModel: viewModel,
                    showKeystoneButton: resolvedMap.isLocalBroadcaster || (!inRoom && mapCamRunning),
                    expandedCanvas: expanded,
                    isViewingRemoteMapCam: resolvedMap.isViewingRemoteBroadcaster,
                    remoteBroadcasterName: resolvedMap.broadcasterName
                )
            } else if !viewModel.showQuickMapSetup {
                Text("Shared Battlemap & Map Cam")
                    .font(.headline)
                Text("Share an overhead camera feed that everyone in your room sees together, or draw on a Grid Map.")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }

            if viewModel.voipState.localRole != .mapCam && !resolvedMap.isLocalBroadcaster && !resolvedMap.isViewingRemoteBroadcaster {
                HStack(spacing: 10) {
                    Button {
                        viewModel.toggleMapCamSharing()
                    } label: {
                        let title = mapCamRunning
                            ? "Stop Map Camera"
                            : (inRoom ? "Share Map Cam" : "Open Map Camera")
                        Label(title, systemImage: mapCamRunning ? "video.slash.fill" : "video.fill")
                            .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(.borderedProminent)
                    .tint(mapCamRunning ? .red : .teal)

                    if !showMapSection && !viewModel.mapCanvasState.quickMapInitialized {
                        Button {
                            viewModel.showQuickMapSetup.toggle()
                        } label: {
                            Label("Create Grid Map", systemImage: "square.grid.3x3")
                                .frame(maxWidth: .infinity)
                        }
                        .buttonStyle(.bordered)
                    }
                }
                .font(.caption.weight(.semibold))
            }

            if !resolvedMap.isViewingRemoteBroadcaster && !resolvedMap.isLocalBroadcaster && !viewModel.calibratingMapCam && !(!inRoom && mapCamRunning) && (viewModel.mapCamError?.isEmpty ?? true) {
                Button {
                    withAnimation(.easeInOut(duration: 0.16)) {
                        cameraPickerExpanded.toggle()
                    }
                } label: {
                    HStack {
                        Label("Camera Source (\(viewModel.availableCameras.count))", systemImage: "camera.rotate")
                            .font(.caption2.weight(.semibold))
                            .foregroundStyle(.secondary)
                        Spacer()
                        Image(systemName: cameraPickerExpanded ? "chevron.up" : "chevron.down")
                            .font(.caption2)
                            .foregroundStyle(.secondary)
                    }
                    .padding(.horizontal, 6)
                    .padding(.vertical, 4)
                }
                .buttonStyle(.plain)
            }

            if showCameraPicker {
                VStack(alignment: .leading, spacing: 6) {
                    HStack {
                        Label("Map Cameras (\(viewModel.availableCameras.count))", systemImage: "camera.rotate")
                            .font(.caption.weight(.semibold))
                        Spacer()
                        Button {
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
                            .foregroundStyle(.secondary)
                    } else {
                        ScrollView(.horizontal, showsIndicators: false) {
                            HStack(spacing: 8) {
                                ForEach(viewModel.availableCameras) { cam in
                                    let selected = cam.id == viewModel.mapCamConfig.cameraId
                                    let hasPreset = viewModel.mapCamPresets[cam.id] != nil
                                    let virtSuffix = cam.isVirtual ? " · Virtual" : ""
                                    let presetSuffix = hasPreset ? " ★" : ""
                                    Button {
                                        viewModel.selectMapCamera(cam.id)
                                    } label: {
                                        Text("\(cam.label)\(virtSuffix)\(presetSuffix)")
                                            .font(.caption2.weight(.semibold))
                                            .padding(.horizontal, 9)
                                            .padding(.vertical, 5)
                                            .background(selected ? Color.teal.opacity(0.24) : Color.secondary.opacity(0.14))
                                            .clipShape(Capsule())
                                    }
                                    .buttonStyle(.plain)
                                }
                            }
                        }
                    }

                    if let camErr = viewModel.mapCamError, !camErr.isEmpty {
                        Text(camErr)
                            .font(.caption2)
                            .foregroundStyle(.red)
                    }
                }
                .padding(10)
                .background(Color.secondary.opacity(0.08))
                .clipShape(RoundedRectangle(cornerRadius: 12))
            }

            if viewModel.calibratingMapCam && !resolvedMap.isViewingRemoteBroadcaster {
                MapCamCalibrationView(viewModel: viewModel)
            }
        }
        .padding()
        .background(Color.ttCardBackground)
        .clipShape(RoundedRectangle(cornerRadius: 16))
    }

    private func participantsList(room: SharedTableRoomState) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Text("Table Participants (\(room.participants.count))")
                .font(.subheadline.weight(.semibold))
            ForEach(room.participants) { p in
                let peerState = viewModel.voipState.peers[p.id]
                let isSpeaking = peerState?.isSpeaking == true
                VStack(alignment: .leading, spacing: 6) {
                    HStack {
                        Circle()
                            .fill(isSpeaking ? Color.green : (peerState?.connectionState == .connected ? Color.teal : Color.gray.opacity(0.4)))
                            .frame(width: 9, height: 9)
                        VStack(alignment: .leading, spacing: 2) {
                            Text("\(p.name) · \(p.peerRole.label)")
                                .font(.subheadline)
                            let connLabel = peerState.map { " · \($0.connectionState.rawValue)" } ?? ""
                            Text("\(p.headphoneLabel)\(connLabel)")
                                .font(.caption2)
                                .foregroundStyle(.secondary)
                        }
                        Spacer()
                        if p.audioMuted || peerState?.localMuted == true {
                            Image(systemName: "mic.slash.fill")
                                .foregroundStyle(.orange)
                        } else if isSpeaking {
                            Text("Speaking")
                                .font(.caption2.weight(.semibold))
                                .foregroundStyle(.green)
                        } else if let rtt = p.rttMs {
                            Text("\(rtt) ms")
                                .font(.caption.monospacedDigit())
                                .foregroundStyle(.secondary)
                        }
                    }

                    if let peerState, peerState.role != .mapCam {
                        HStack(spacing: 10) {
                            Button {
                                viewModel.togglePeerLocalMute(peerId: p.id)
                            } label: {
                                Image(systemName: peerState.localMuted ? "speaker.slash.fill" : "speaker.wave.2.fill")
                                    .foregroundStyle(peerState.localMuted ? Color.red : Color.secondary)
                            }
                            .buttonStyle(.plain)

                            Slider(
                                value: Binding(
                                    get: { Double(peerState.volumeGain) },
                                    set: { val in viewModel.setPeerVolume(peerId: p.id, gain: Float(val)) }
                                ),
                                in: 0.0...2.0
                            )
                            .disabled(peerState.localMuted)

                            Text("\(Int((peerState.volumeGain * 100.0).rounded()))%")
                                .font(.caption2.monospacedDigit())
                                .foregroundStyle(.secondary)
                                .frame(width: 38, alignment: .trailing)
                        }
                    }
                }
                .padding(8)
                .background(Color.ttTertiaryBackground)
                .overlay(
                    RoundedRectangle(cornerRadius: 10)
                        .stroke(isSpeaking ? Color.green : Color.clear, lineWidth: 1.5)
                )
                .clipShape(RoundedRectangle(cornerRadius: 10))
            }
        }
    }

    private func voipVoiceCallCard(room: SharedTableRoomState) -> some View {
        let voip = viewModel.voipState
        let tel = viewModel.telemetry
        return VStack(alignment: .leading, spacing: 10) {
            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Voice Call")
                        .font(.subheadline.weight(.semibold))
                    if tel.voipAecActive {
                        Text(String(format: "Speaker AEC · ERLE %.1f dB", tel.aecErleDb))
                            .font(.caption2)
                            .foregroundStyle(.teal)
                    } else if !tel.isSpeaker {
                        Text("Headphones · Clear Voice Audio")
                            .font(.caption2)
                            .foregroundStyle(.secondary)
                    } else {
                        Text("Speaker Mode · Echo Suppression Ready")
                            .font(.caption2)
                            .foregroundStyle(.secondary)
                    }
                }
                Spacer()
                Text(voip.localRole == .mapCam ? "Map Cam" : (voip.inVoiceCall ? "In Call · \(voip.peers.count + 1)/\(room.maxVoipPeers)" : "Standby"))
                    .font(.caption2.weight(.semibold))
                    .padding(.horizontal, 8)
                    .padding(.vertical, 4)
                    .background(voip.inVoiceCall ? Color.teal.opacity(0.18) : Color.secondary.opacity(0.14))
                    .clipShape(Capsule())
            }

            HStack(spacing: 10) {
                Button {
                    if voip.inVoiceCall {
                        viewModel.leaveVoiceCall()
                    } else {
                        viewModel.joinVoiceCall()
                    }
                } label: {
                    Label(voip.inVoiceCall ? "Leave Call" : "Join Call",
                          systemImage: voip.inVoiceCall ? "phone.down.fill" : "phone.fill")
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(.borderedProminent)
                .tint(voip.inVoiceCall ? .red : .teal)
                .disabled(voip.localRole == .mapCam)

                if voip.inVoiceCall && voip.localRole != .mapCam {
                    if viewModel.settings.pushToTalkEnabled {
                        HStack(spacing: 6) {
                            Image(systemName: viewModel.pushToTalkPressed ? "mic.fill" : "mic.slash.fill")
                                .foregroundStyle(viewModel.pushToTalkPressed ? Color.green : Color.secondary)
                            Text(viewModel.pushToTalkPressed ? "Talking…" : pttHoldIdleLabel)
                                .font(.caption.weight(.semibold))
                            MiniMicLevelBarsView(
                                inputDb: tel.inputDb,
                                isMuted: voip.localMicMuted,
                                isActive: tel.isRunning
                            )
                        }
                        .padding(.horizontal, 10)
                        .padding(.vertical, 7)
                        .background(viewModel.pushToTalkPressed ? Color.green.opacity(0.18) : Color.secondary.opacity(0.12))
                        .overlay(
                            RoundedRectangle(cornerRadius: 8)
                                .stroke(viewModel.pushToTalkPressed ? Color.green : Color.secondary.opacity(0.35), lineWidth: 1)
                        )
                        .clipShape(RoundedRectangle(cornerRadius: 8))
                        .gesture(
                            DragGesture(minimumDistance: 0)
                                .onChanged { _ in
                                    if !viewModel.pushToTalkPressed {
                                        viewModel.setPushToTalkPressed(true)
                                    }
                                }
                                .onEnded { _ in
                                    viewModel.setPushToTalkPressed(false)
                                }
                        )
                    } else {
                        Button {
                            viewModel.toggleLocalMicMute()
                        } label: {
                            HStack(spacing: 5) {
                                Label(voip.localMicMuted ? "Unmute" : "Mute",
                                      systemImage: voip.localMicMuted ? "mic.slash.fill" : "mic.fill")
                                MiniMicLevelBarsView(
                                    inputDb: tel.inputDb,
                                    isMuted: voip.localMicMuted,
                                    isActive: tel.isRunning
                                )
                            }
                        }
                        .buttonStyle(.bordered)
                    }

                    Button {
                        viewModel.toggleLocalCamera()
                    } label: {
                        Image(systemName: voip.localCameraEnabled ? "video.fill" : "video.slash.fill")
                    }
                    .buttonStyle(.bordered)
                    .tint(voip.localCameraEnabled ? .teal : .secondary)
                }
            }

            if voip.inVoiceCall && voip.localRole != .mapCam {
                HStack(spacing: 8) {
                    Button("Open Mic") {
                        viewModel.setPushToTalkEnabled(false)
                    }
                    .font(.caption2.weight(.semibold))
                    .buttonStyle(.bordered)
                    .tint(!viewModel.settings.pushToTalkEnabled ? .teal : .secondary)

                    Button("Push-to-Talk") {
                        viewModel.setPushToTalkEnabled(true)
                    }
                    .font(.caption2.weight(.semibold))
                    .buttonStyle(.bordered)
                    .tint(viewModel.settings.pushToTalkEnabled ? .teal : .secondary)
                }
            }

            #if os(macOS)
            HStack(spacing: 6) {
                Menu {
                    Button("Default Mic") { viewModel.selectedMacInputId = 0 }
                    ForEach(viewModel.macInputDevices, id: \.deviceId) { d in
                        Button(d.name) { viewModel.selectedMacInputId = d.deviceId }
                    }
                } label: {
                    let inLabel = viewModel.macInputDevices.first(where: { $0.deviceId == viewModel.selectedMacInputId })?.name ?? "Default Mic"
                    Label(inLabel, systemImage: "mic.fill")
                        .font(.caption2)
                        .lineLimit(1)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
                .buttonStyle(.bordered)

                Menu {
                    Button("Default Output") { viewModel.selectedMacOutputId = 0 }
                    ForEach(viewModel.macOutputDevices, id: \.deviceId) { d in
                        Button(d.name) { viewModel.selectedMacOutputId = d.deviceId }
                    }
                } label: {
                    let outLabel = viewModel.macOutputDevices.first(where: { $0.deviceId == viewModel.selectedMacOutputId })?.name ?? "Default Output"
                    Label(outLabel, systemImage: "headphones")
                        .font(.caption2)
                        .lineLimit(1)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
                .buttonStyle(.bordered)

                Button {
                    viewModel.refreshMacDevices()
                } label: {
                    Image(systemName: "arrow.clockwise")
                        .font(.caption2)
                }
                .buttonStyle(.bordered)
            }
            #endif

            DisclosureGroup("Call Settings", isExpanded: $callSettingsExpanded) {
                VStack(alignment: .leading, spacing: 10) {
                    Toggle("Push-to-Talk Mode", isOn: Binding(
                        get: { viewModel.settings.pushToTalkEnabled },
                        set: { enabled in viewModel.setPushToTalkEnabled(enabled) }
                    ))
                    .font(.caption)

                    Toggle("Hear Room Mic (Local Monitor)", isOn: Binding(
                        get: { viewModel.settings.voipLocalMonitorEnabled },
                        set: { enabled in viewModel.updateSettings { $0.voipLocalMonitorEnabled = enabled } }
                    ))
                    .font(.caption)

                    Picker("Echo Cancellation", selection: Binding(
                        get: { viewModel.settings.voipAecMode },
                        set: { mode in viewModel.updateSettings { $0.voipAecMode = mode } }
                    )) {
                        Text("Auto").tag(VoipAecMode.autoByRoute)
                        Text("Force AEC").tag(VoipAecMode.forceOn)
                        Text("Bypass").tag(VoipAecMode.forceOff)
                    }
                    .pickerStyle(.segmented)

                    Toggle("Audio-Only Saver", isOn: Binding(
                        get: { voip.audioOnlySaver },
                        set: { enabled in viewModel.setAudioOnlySaver(enabled) }
                    ))
                    .font(.caption)

                    if !ui.isHost {
                        Button(voip.localRole == .mapCam ? "Switch to Player" : "Switch to Dedicated Map Cam") {
                            viewModel.toggleMapCamRole()
                        }
                        .font(.caption.weight(.semibold))
                        .buttonStyle(.bordered)
                    }
                }
                .padding(.top, 6)
            }
            .font(.caption.weight(.semibold))
        }
        .padding(10)
        .background(Color.ttTertiaryBackground)
        .clipShape(RoundedRectangle(cornerRadius: 12))
    }
}

struct SharedTableView: View {
    @ObservedObject var viewModel: TableTalkViewModel

    var body: some View {
        CallAndMapWorkspaceView(viewModel: viewModel, isWide: false)
    }
}

private struct MiniMicLevelBarsView: View {
    let inputDb: Float
    let isMuted: Bool
    let isActive: Bool

    private var normalized: Float {
        guard isActive, !isMuted else { return 0 }
        return max(0, min(1, (inputDb + 60.0) / 48.0))
    }

    var body: some View {
        let thresholds: [Float] = [0.12, 0.30, 0.50, 0.72, 0.90]
        let heights: [CGFloat] = [5, 8, 11, 14, 16]
        HStack(alignment: .bottom, spacing: 2) {
            ForEach(0..<thresholds.count, id: \.self) { idx in
                let lit = normalized >= thresholds[idx]
                let barColor: Color = lit
                    ? (normalized > 0.85 ? .red : .green)
                    : Color.secondary.opacity(0.3)
                RoundedRectangle(cornerRadius: 1.5)
                    .fill(barColor)
                    .frame(width: 2.5, height: heights[idx])
            }
        }
        .frame(height: 16, alignment: .bottom)
    }
}
