import SwiftUI

struct SharedTableView: View {
    @ObservedObject var viewModel: TableTalkViewModel

    private var ui: SharedTableUiState { viewModel.sharedTableClient.uiState }

    var body: some View {
        ScrollView {
            VStack(spacing: 16) {
                if let room = ui.room {
                    activeRoomCard(room: room)
                } else {
                    connectCard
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
            .padding()
        }
    }

    private var connectCard: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack {
                Text("Shared Table Relay")
                    .font(.headline)
                Spacer()
                Text(ui.connectionStatus.rawValue)
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(.teal)
            }

            Text("Let another iPhone or Android device at the table listen to your tabletop phone mic over Wi-Fi / WebSocket (`0xA1` PCM & `0xA2` ADPCM).")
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
                get: { viewModel.settings.streamCodec },
                set: { codec in viewModel.updateSettings { $0.streamCodec = codec } }
            )) {
                ForEach(StreamCodec.allCases) { codec in
                    Text(codec.label).tag(codec)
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

            Text("Tripod mode: joins audio-muted, dims screen, and streams cropped & keystoned 1080p overhead map.")
                .font(.caption2)
                .foregroundStyle(.secondary)

            Divider()

            if viewModel.showQuickMapSetup {
                QuickMapSetupView(
                    initialSpec: viewModel.mapCanvasState.gridSpec,
                    onLaunchQuickMap: { viewModel.applyQuickMap($0) },
                    onCancel: { viewModel.showQuickMapSetup = false }
                )
            } else if viewModel.mapCanvasState.quickMapInitialized {
                UnifiedMapCanvasView(viewModel: viewModel, showKeystoneButton: false)
            } else {
                Button {
                    viewModel.showQuickMapSetup = true
                } label: {
                    Label("Quick Map Whiteboard Setup (Square / Hex)", systemImage: "square.grid.3x3")
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(.bordered)
            }
        }
        .padding()
        .background(Color.ttCardBackground)
        .clipShape(RoundedRectangle(cornerRadius: 16))
    }

    private func activeRoomCard(room: SharedTableRoomState) -> some View {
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

            voipVoiceCallCard(room: room)

            if viewModel.voipState.inVoiceCall {
                CallVideoStrip(viewModel: viewModel)
            }

            let showMapSection = viewModel.voipState.localRole == .mapCam ||
                viewModel.voipState.mapCamStreaming ||
                room.mapCamPeerId != nil ||
                viewModel.videoFrames["map"] != nil ||
                viewModel.calibratingMapCam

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
                    showKeystoneButton: showMapSection || viewModel.voipState.localRole != .mapCam
                )
            }

            HStack(spacing: 10) {
                Button {
                    viewModel.showQuickMapSetup.toggle()
                } label: {
                    Label("Quick Map", systemImage: "square.grid.3x3")
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(.bordered)

                if viewModel.voipState.localRole != .mapCam {
                    Button {
                        viewModel.toggleMapCamSharing()
                    } label: {
                        Text(viewModel.voipState.mapCamStreaming ? "Stop Map Cam" : "Share Map Cam")
                            .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(.bordered)
                    .tint(viewModel.voipState.mapCamStreaming ? .teal : .secondary)
                }
            }
            .font(.caption.weight(.semibold))

            if viewModel.voipState.localRole == .mapCam {
                HStack {
                    Toggle("Dim Screen", isOn: Binding(
                        get: { viewModel.mapCamConfig.dimScreenWhenDedicated },
                        set: { dim in
                            var next = viewModel.mapCamConfig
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

            if viewModel.calibratingMapCam {
                MapCamCalibrationView(viewModel: viewModel)
            }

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
