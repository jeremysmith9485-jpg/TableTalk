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
            .autocapitalization(.none)
            .keyboardType(.URL)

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
                    .textInputAutocapitalization(.characters)

                Button("Join") {
                    viewModel.updateSettings { $0.captureSource = .remoteTable }
                    viewModel.joinSharedTable()
                }
                .buttonStyle(.bordered)
            }
        }
        .padding()
        .background(Color(.secondarySystemBackground))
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
                    Image(uiImage: qr)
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

            VStack(alignment: .leading, spacing: 6) {
                Text("Table Participants (\(room.participants.count))")
                    .font(.subheadline.weight(.semibold))
                ForEach(room.participants) { p in
                    HStack {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(p.name)
                                .font(.subheadline)
                            Text("\(p.role.capitalized) · \(p.headphoneLabel)")
                                .font(.caption2)
                                .foregroundStyle(.secondary)
                        }
                        Spacer()
                        if p.isMuted {
                            Image(systemName: "mic.slash.fill")
                                .foregroundStyle(.orange)
                        } else if let rtt = p.rttMs {
                            Text("\(rtt) ms")
                                .font(.caption.monospacedDigit())
                                .foregroundStyle(.secondary)
                        }
                    }
                    .padding(8)
                    .background(Color(.tertiarySystemBackground))
                    .clipShape(RoundedRectangle(cornerRadius: 10))
                }
            }

            Button(role: .destructive) {
                viewModel.sharedTableClient.leaveRoom()
            } label: {
                Text("Leave Table Room")
                    .frame(maxWidth: .infinity)
            }
            .buttonStyle(.borderedProminent)
            .tint(.red)
        }
        .padding()
        .background(Color(.secondarySystemBackground))
        .clipShape(RoundedRectangle(cornerRadius: 16))
    }
}
