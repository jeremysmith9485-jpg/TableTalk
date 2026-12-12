import SwiftUI

/// Room Host / Join, QR invite, Dedicated Map-Cam tripod entry, and Relay URL card (Setup workspace).
struct RoomSetupCardView: View {
    @ObservedObject var viewModel: TableTalkViewModel
    var onOpenCallAndMap: (() -> Void)? = nil

    private var ui: SharedTableUiState { viewModel.sharedTableClient.uiState }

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

            Text("Host or join a tabletop session over Wi-Fi Relay (IMA-ADPCM 4:1 / 16-bit PCM), WebRTC Opus voice call, or Dedicated Map Cam.")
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

            Button {
                viewModel.hostSharedTable()
            } label: {
                Label("Host a Shared Table", systemImage: "antenna.radiowaves.left.and.right")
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

                Button("Join") {
                    viewModel.updateSettings { $0.captureSource = .remoteTable }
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

    private var ui: SharedTableUiState { viewModel.sharedTableClient.uiState }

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
                VStack(alignment: .leading, spacing: 14) {
                    HStack {
                        VStack(alignment: .leading, spacing: 2) {
                            Text("Room \(room.roomCode)")
                                .font(.headline.monospaced())
                            Text(ui.isHost ? "Hosting · \(room.hostName)" : "Connected to \(room.hostName)")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        }
                        Spacer()
                        Button("Invite / QR") {
                            viewModel.activeWorkspace = .setup
                        }
                        .font(.caption.weight(.semibold))
                        .buttonStyle(.bordered)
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
                        Text("Voice Call & Table Session")
                            .font(.headline)
                        Spacer()
                        Text(ui.connectionStatus.rawValue)
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(.teal)
                    }

                    Text("Host or join a room to start WebRTC Opus voice calls, adaptive face cams, and live pointers.")
                        .font(.caption)
                        .foregroundStyle(.secondary)

                    Button {
                        viewModel.activeWorkspace = .setup
                    } label: {
                        Label("Host or Join Room in Setup", systemImage: "slider.horizontal.3")
                            .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(.borderedProminent)
                    .tint(.teal)

                    HStack(spacing: 8) {
                        Button {
                            viewModel.hostSharedTable()
                        } label: {
                            Label("Host Now", systemImage: "antenna.radiowaves.left.and.right")
                                .frame(maxWidth: .infinity)
                        }
                        .buttonStyle(.bordered)

                        Button {
                            viewModel.toggleMapCamSharing()
                        } label: {
                            Label("Map Cam", systemImage: "video.fill")
                                .frame(maxWidth: .infinity)
                        }
                        .buttonStyle(.bordered)

                        Button {
                            viewModel.showQuickMapSetup = true
                        } label: {
                            Label("Quick Map", systemImage: "square.grid.3x3")
                                .frame(maxWidth: .infinity)
                        }
                        .buttonStyle(.bordered)
                    }
                    .font(.caption.weight(.semibold))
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
        let mapCamRunning = viewModel.localMapCamActive ||
            viewModel.voipState.mapCamStreaming ||
            viewModel.voipState.localRole == .mapCam
        let showMapSection = mapCamRunning ||
            room?.mapCamPeerId != nil ||
            viewModel.videoFrames["map"] != nil ||
            viewModel.videoFrames["map_local"] != nil ||
            viewModel.calibratingMapCam

        VStack(alignment: .leading, spacing: 12) {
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
                    showKeystoneButton: mapCamRunning || room != nil,
                    expandedCanvas: expanded
                )
            } else if !viewModel.showQuickMapSetup {
                Text("Unified Tactical Battlemap")
                    .font(.headline)
                Text("Launch your live Map Camera directly (no Quick Map or room required), or open a Square / Hex whiteboard grid.")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }

            HStack(spacing: 10) {
                if viewModel.voipState.localRole != .mapCam {
                    Button {
                        viewModel.toggleMapCamSharing()
                    } label: {
                        let title = mapCamRunning
                            ? "Stop Map Camera"
                            : (room != nil ? "Share Map Cam" : "Launch Map Camera")
                        Label(title, systemImage: mapCamRunning ? "video.slash.fill" : "video.fill")
                            .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(.borderedProminent)
                    .tint(mapCamRunning ? .red : .teal)
                }

                Button {
                    viewModel.showQuickMapSetup.toggle()
                } label: {
                    Label(viewModel.mapCanvasState.quickMapInitialized ? "Edit Grid" : "Quick Map",
                          systemImage: "square.grid.3x3")
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(.bordered)
            }
            .font(.caption.weight(.semibold))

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

            if viewModel.calibratingMapCam {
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
                    Text("Voice Call (WebRTC Opus)")
                        .font(.subheadline.weight(.semibold))
                    if tel.voipAecActive {
                        Text(String(format: "Speakerphone AEC · ERLE %.1f dB", tel.aecErleDb))
                            .font(.caption2)
                            .foregroundStyle(.teal)
                    } else if !tel.isSpeaker {
                        Text("Headphone Mode · AEC Bypassed · ANC Ready")
                            .font(.caption2)
                            .foregroundStyle(.secondary)
                    } else {
                        Text("Tabletop Mic Ready · Route-Aware AEC")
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
                    Label(voip.inVoiceCall ? "Leave Call" : "Join Voice Call",
                          systemImage: voip.inVoiceCall ? "phone.down.fill" : "phone.fill")
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(.borderedProminent)
                .tint(voip.inVoiceCall ? .red : .teal)
                .disabled(voip.localRole == .mapCam)

                Button {
                    viewModel.toggleLocalMicMute()
                } label: {
                    Label(voip.localMicMuted ? "Unmute" : "Mute",
                          systemImage: voip.localMicMuted ? "mic.slash.fill" : "mic.fill")
                }
                .buttonStyle(.bordered)
                .disabled(!voip.inVoiceCall || voip.localRole == .mapCam)

                Button {
                    viewModel.toggleLocalCamera()
                } label: {
                    Image(systemName: voip.localCameraEnabled ? "video.fill" : "video.slash.fill")
                }
                .buttonStyle(.bordered)
                .tint(voip.localCameraEnabled ? .teal : .secondary)
                .disabled(!voip.inVoiceCall || voip.localRole == .mapCam)
            }

            Picker("Echo Cancellation", selection: Binding(
                get: { viewModel.settings.voipAecMode },
                set: { mode in viewModel.updateSettings { $0.voipAecMode = mode } }
            )) {
                Text("Auto").tag(VoipAecMode.autoByRoute)
                Text("Force AEC").tag(VoipAecMode.forceOn)
                Text("Bypass").tag(VoipAecMode.forceOff)
            }
            .pickerStyle(.segmented)

            HStack {
                Toggle("Audio-Only Saver", isOn: Binding(
                    get: { voip.audioOnlySaver },
                    set: { enabled in viewModel.setAudioOnlySaver(enabled) }
                ))
                .font(.caption)

                Spacer()

                Button(voip.localRole == .mapCam ? "Switch to Player" : "Join as Map Cam") {
                    viewModel.toggleMapCamRole()
                }
                .font(.caption.weight(.semibold))
                .buttonStyle(.bordered)
            }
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
