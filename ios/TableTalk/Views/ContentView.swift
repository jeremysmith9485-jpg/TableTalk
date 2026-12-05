import SwiftUI

struct ContentView: View {
    @ObservedObject var viewModel: TableTalkViewModel

    private var versionLabel: String {
        let ver = Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "0.1.1"
        return "v\(ver)"
    }

    var body: some View {
        VStack(spacing: 0) {
            headerBar

            if let err = viewModel.errorBanner {
                Text(err)
                    .font(.caption)
                    .foregroundStyle(.white)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.horizontal, 16)
                    .padding(.vertical, 8)
                    .background(Color.red.opacity(0.9))
            }

            TabView {
                AmplifierView(viewModel: viewModel)
                    .tabItem {
                        Label("Amplifier", systemImage: "waveform")
                    }

                EqualizerView(viewModel: viewModel)
                    .tabItem {
                        Label("Vocal EQ", systemImage: "slider.vertical.3")
                    }

                SharedTableView(viewModel: viewModel)
                    .tabItem {
                        Label("Shared Table", systemImage: "person.2.wave.2")
                    }

                SheetScannerView(viewModel: viewModel)
                    .tabItem {
                        Label("Sheets", systemImage: "doc.text.viewfinder")
                    }

                TabletopGuideView(viewModel: viewModel)
                    .tabItem {
                        Label("Tabletop", systemImage: "headphones")
                    }
            }
            .tint(.teal)
        }
        .preferredColorScheme(viewModel.settings.darkThemeMode ? .dark : nil)
    }

    private var headerBar: some View {
        HStack(spacing: 10) {
            Circle()
                .fill(viewModel.telemetry.isRunning ? Color.green : Color.secondary.opacity(0.4))
                .frame(width: 10, height: 10)

            VStack(alignment: .leading, spacing: 1) {
                HStack(spacing: 6) {
                    Text("TableTalk")
                        .font(.headline.weight(.bold))
                    Text(versionLabel)
                        .font(.caption2.monospacedDigit().weight(.semibold))
                        .padding(.horizontal, 6)
                        .padding(.vertical, 2)
                        .background(Color.teal.opacity(0.15))
                        .foregroundStyle(.teal)
                        .clipShape(Capsule())
                }
                Text(viewModel.telemetry.isRunning
                     ? String(format: "%.1f ms · %d kHz", viewModel.telemetry.totalLatencyMs, viewModel.telemetry.sampleRate / 1000)
                     : "Ultra-Low-Lag Tabletop Hearing Aid")
                    .font(.caption2)
                    .foregroundStyle(.secondary)
            }

            Spacer()

            Button {
                viewModel.updateSettings { $0.darkThemeMode.toggle() }
            } label: {
                Image(systemName: viewModel.settings.darkThemeMode ? "sun.max.fill" : "moon.fill")
                    .foregroundStyle(.secondary)
            }
            .buttonStyle(.plain)

            Button(viewModel.telemetry.isRunning ? "Stop" : "Start") {
                viewModel.toggleListening()
            }
            .buttonStyle(.borderedProminent)
            .controlSize(.small)
            .tint(viewModel.telemetry.isRunning ? .red : .teal)
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 10)
        .background(Color.ttSurfaceBackground)
        .overlay(Divider(), alignment: .bottom)
    }
}
