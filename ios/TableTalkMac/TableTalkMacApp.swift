import AppKit
import SwiftUI

@main
struct TableTalkMacApp: App {
    @StateObject private var viewModel = TableTalkViewModel()

    var body: some Scene {
        WindowGroup {
            ContentView(viewModel: viewModel)
                .frame(minWidth: 960, minHeight: 680)
        }
        .commands {
            CommandGroup(after: .appSettings) {
                Button(viewModel.telemetry.isRunning ? "Stop Listening" : "Start Listening") {
                    viewModel.toggleListening()
                }
                .keyboardShortcut("m", modifiers: [.command, .shift])
            }
        }

        MenuBarExtra("TableTalk", systemImage: viewModel.telemetry.isRunning ? "waveform.circle.fill" : "waveform.badge.mic") {
            VStack(alignment: .leading, spacing: 10) {
                Button(viewModel.telemetry.isRunning ? "Stop Listening" : "Start Listening") {
                    viewModel.toggleListening()
                }
                .keyboardShortcut("m", modifiers: [.command, .shift])

                Divider()

                Picker("Mode", selection: Binding(
                    get: { viewModel.settings.processingMode },
                    set: { mode in viewModel.updateSettings { $0.processingMode = mode } }
                )) {
                    ForEach(ProcessingMode.allCases) { mode in
                        Text(mode.label).tag(mode)
                    }
                }

                Toggle("Headphone ANC", isOn: Binding(
                    get: { viewModel.settings.ancEnabled },
                    set: { enabled in viewModel.updateSettings { $0.ancEnabled = enabled } }
                ))

                Toggle("Exclusive Hog Mode", isOn: $viewModel.macHogMode)

                Divider()

                Button("Quit TableTalk") {
                    viewModel.stopListening()
                    NSApplication.shared.terminate(nil)
                }
            }
            .padding(10)
            .frame(width: 240)
        }
    }
}
