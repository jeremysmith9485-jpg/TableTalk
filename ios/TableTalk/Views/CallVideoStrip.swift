import CoreGraphics
import SwiftUI

struct CallVideoStrip: View {
    @ObservedObject var viewModel: TableTalkViewModel
    @State private var collapsed = false

    var body: some View {
        let voip = viewModel.voipState
        let remotePeers = voip.peers.values
            .filter { $0.role != .mapCam }
            .sorted { $0.displayName.localizedCaseInsensitiveCompare($1.displayName) == .orderedAscending }

        VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 8) {
                Button {
                    withAnimation(.easeInOut(duration: 0.18)) {
                        collapsed.toggle()
                    }
                } label: {
                    HStack(spacing: 6) {
                        Image(systemName: collapsed ? "chevron.right" : "chevron.down")
                            .font(.caption.weight(.semibold))
                        Text("Face Cams")
                            .font(.caption.weight(.semibold))
                    }
                }
                .buttonStyle(.plain)

                Text(voip.videoTier.label)
                    .font(.caption2.monospaced())
                    .padding(.horizontal, 7)
                    .padding(.vertical, 3)
                    .background(voip.localVideoActive ? Color.teal.opacity(0.18) : Color.secondary.opacity(0.14))
                    .clipShape(Capsule())

                Spacer()

                Button {
                    viewModel.toggleLocalCamera()
                } label: {
                    Label(
                        voip.localCameraEnabled ? "Cam On" : "Cam Off",
                        systemImage: voip.localCameraEnabled ? "video.fill" : "video.slash.fill"
                    )
                    .font(.caption2.weight(.semibold))
                }
                .buttonStyle(.bordered)
                .tint(voip.localCameraEnabled ? .teal : .secondary)
                .disabled(voip.localRole == .mapCam || !voip.inVoiceCall)
            }

            if !collapsed {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 10) {
                        videoTile(
                            name: viewModel.settings.userName.isEmpty ? "You" : "\(viewModel.settings.userName) (You)",
                            frame: viewModel.videoFrames["local"],
                            isSpeaking: false,
                            isMuted: voip.localMicMuted,
                            videoEnabled: voip.localVideoActive
                        )

                        ForEach(remotePeers) { peer in
                            videoTile(
                                name: peer.displayName,
                                frame: viewModel.videoFrames[peer.peerId],
                                isSpeaking: peer.isSpeaking,
                                isMuted: peer.localMuted || peer.remoteAudioMuted,
                                videoEnabled: peer.remoteVideoEnabled
                            )
                        }
                    }
                    .padding(.vertical, 2)
                }
            }
        }
        .padding(10)
        .background(Color.ttTertiaryBackground)
        .clipShape(RoundedRectangle(cornerRadius: 12))
    }

    private func videoTile(
        name: String,
        frame: CGImage?,
        isSpeaking: Bool,
        isMuted: Bool,
        videoEnabled: Bool
    ) -> some View {
        ZStack(alignment: .bottomLeading) {
            if let frame, videoEnabled || frame.width > 0 {
                Image(decorative: frame, scale: 1.0)
                    .resizable()
                    .scaledToFill()
                    .frame(width: 132, height: 92)
                    .clipped()
            } else {
                ZStack {
                    Color.black.opacity(0.75)
                    Text(String(name.prefix(2)).uppercased())
                        .font(.headline.weight(.bold))
                        .foregroundStyle(.white.opacity(0.78))
                }
                .frame(width: 132, height: 92)
            }

            HStack(spacing: 4) {
                Text(name)
                    .font(.caption2.weight(.semibold))
                    .foregroundStyle(.white)
                    .lineLimit(1)
                Spacer(minLength: 2)
                if isMuted {
                    Image(systemName: "mic.slash.fill")
                        .font(.caption2)
                        .foregroundStyle(.orange)
                }
            }
            .padding(.horizontal, 6)
            .padding(.vertical, 4)
            .background(Color.black.opacity(0.55))
        }
        .frame(width: 132, height: 92)
        .clipShape(RoundedRectangle(cornerRadius: 10))
        .overlay(
            RoundedRectangle(cornerRadius: 10)
                .stroke(isSpeaking ? Color.green : Color.secondary.opacity(0.25), lineWidth: isSpeaking ? 2.5 : 1)
        )
    }
}
