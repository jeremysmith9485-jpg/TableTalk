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
                Button(viewModel.voipState.inVoiceCall
                       ? (viewModel.voipState.localMicMuted ? "Unmute Mic" : "Mute Mic")
                       : (viewModel.telemetry.isRunning ? "Stop Listening" : "Start Listening")) {
                    viewModel.toggleShortcutMute()
                }
                .keyboardShortcut("m", modifiers: [.command, .shift])

                Button("Toggle Floating Mini-Sheet") {
                    viewModel.toggleFloatingMiniSheetShortcut()
                }
                .keyboardShortcut("f", modifiers: [.command, .shift])
            }

            CommandMenu("Workspace") {
                Button("Audio") { viewModel.activeWorkspace = .audio }
                    .keyboardShortcut("1", modifiers: .command)
                Button("Call & Map") { viewModel.activeWorkspace = .callAndMap }
                    .keyboardShortcut("2", modifiers: .command)
                Button("Sheet & Notes") { viewModel.activeWorkspace = .sheetAndNotes }
                    .keyboardShortcut("3", modifiers: .command)
                Button("Setup") { viewModel.activeWorkspace = .setup }
                    .keyboardShortcut("4", modifiers: .command)
            }
        }

        MenuBarExtra("TableTalk", systemImage: viewModel.telemetry.isRunning ? "waveform.circle.fill" : "waveform.badge.mic") {
            VStack(alignment: .leading, spacing: 10) {
                Button(viewModel.voipState.inVoiceCall
                       ? (viewModel.voipState.localMicMuted ? "Unmute Mic" : "Mute Mic")
                       : (viewModel.telemetry.isRunning ? "Stop Listening" : "Start Listening")) {
                    viewModel.toggleShortcutMute()
                }
                .keyboardShortcut("m", modifiers: [.command, .shift])

                Button("Toggle Floating Mini-Sheet") {
                    viewModel.toggleFloatingMiniSheetShortcut()
                }
                .keyboardShortcut("f", modifiers: [.command, .shift])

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
