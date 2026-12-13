import SwiftUI
#if os(macOS)
import AppKit
#endif

struct ContentView: View {
    @ObservedObject var viewModel: TableTalkViewModel
    @State private var audioSubPane: AudioSubPane = .amplifier

    private var versionLabel: String {
        let ver = Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "1.3.7"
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

            GeometryReader { geo in
                let isWide = geo.size.width >= 720
                if isWide {
                    HStack(spacing: 0) {
                        leftWorkspaceRail
                        Divider()
                        ZStack {
                            wideWorkspaceContent
                                .frame(maxWidth: .infinity, maxHeight: .infinity)
                            sessionBannerOverlay
                            FloatingSheetOverlay(
                                viewModel: viewModel,
                                onExpandFullScreen: { viewModel.activeWorkspace = .sheetAndNotes }
                            )
                        }
                    }
                } else {
                    ZStack {
                        TabView(selection: $viewModel.activeWorkspace) {
                            compactAudioTab
                                .tabItem {
                                    Label(TableWorkspace.audio.compactLabel, systemImage: TableWorkspace.audio.systemImage)
                                }
                                .tag(TableWorkspace.audio)

                            CallAndMapWorkspaceView(viewModel: viewModel, isWide: false)
                                .tabItem {
                                    Label(TableWorkspace.callAndMap.compactLabel, systemImage: TableWorkspace.callAndMap.systemImage)
                                }
                                .tag(TableWorkspace.callAndMap)

                            SheetScannerView(viewModel: viewModel)
                                .tabItem {
                                    Label(TableWorkspace.sheetAndNotes.compactLabel, systemImage: TableWorkspace.sheetAndNotes.systemImage)
                                }
                                .tag(TableWorkspace.sheetAndNotes)

                            compactSetupTab
                                .tabItem {
                                    Label(TableWorkspace.setup.compactLabel, systemImage: TableWorkspace.setup.systemImage)
                                }
                                .tag(TableWorkspace.setup)
                        }
                        .tint(.teal)

                        FloatingSheetOverlay(
                            viewModel: viewModel,
                            onExpandFullScreen: { viewModel.activeWorkspace = .sheetAndNotes }
                        )

                        sessionBannerOverlay
                    }
                }
            }
        }
        .preferredColorScheme(viewModel.settings.darkThemeMode ? .dark : .light)
        .onChange(of: viewModel.activeWorkspace) { ws in
            if ws != .callAndMap {
                viewModel.spaceHoldToPoint = false
            }
        }
        .onChange(of: viewModel.showQuickMapSetup) { open in
            if open { viewModel.spaceHoldToPoint = false }
        }
        .onChange(of: viewModel.calibratingMapCam) { cal in
            if cal { viewModel.spaceHoldToPoint = false }
        }
        .onChange(of: viewModel.voipState.inVoiceCall) { inCall in
            if !inCall { viewModel.setPushToTalkPressed(false) }
        }
        .onChange(of: viewModel.settings.pushToTalkEnabled) { pttOn in
            if !pttOn { viewModel.setPushToTalkPressed(false) }
        }
        #if os(macOS)
        .modifier(MacSpaceHoldMonitorModifier(viewModel: viewModel))
        #endif
    }

    @ViewBuilder
    private var sessionBannerOverlay: some View {
        if let banner = viewModel.sessionBanner {
            VStack {
                Button {
                    viewModel.dismissSessionBanner()
                } label: {
                    HStack(spacing: 8) {
                        Image(systemName: banner.kind == .warning ? "exclamationmark.triangle.fill" : (banner.kind == .success ? "checkmark.circle.fill" : "info.circle.fill"))
                            .font(.caption.weight(.semibold))
                        Text(banner.message)
                            .font(.caption.weight(.semibold))
                            .lineLimit(1)
                    }
                    .padding(.horizontal, 12)
                    .padding(.vertical, 7)
                    .foregroundStyle(.white)
                    .background(
                        Capsule().fill(
                            banner.kind == .warning ? Color.orange.opacity(0.92)
                                : (banner.kind == .success ? Color.teal.opacity(0.92) : Color.accentColor.opacity(0.92))
                        )
                    )
                    .shadow(color: Color.black.opacity(0.18), radius: 6, y: 2)
                }
                .buttonStyle(.plain)
                .padding(.top, 10)
                .padding(.horizontal, 16)
                Spacer()
            }
            .transition(.move(edge: .top).combined(with: .opacity))
            .animation(.easeOut(duration: 0.2), value: banner.id)
        }
    }

    private var leftWorkspaceRail: some View {
        VStack(spacing: 10) {
            Spacer().frame(height: 8)
            ForEach(TableWorkspace.allCases) { ws in
                let selected = viewModel.activeWorkspace == ws
                Button {
                    viewModel.activeWorkspace = ws
                } label: {
                    VStack(spacing: 4) {
                        ZStack(alignment: .topTrailing) {
                            Image(systemName: ws.systemImage)
                                .font(.system(size: 18, weight: .semibold))
                                .frame(width: 34, height: 26)
                            if (ws == .callAndMap && viewModel.voipState.inVoiceCall) ||
                                (ws == .sheetAndNotes && viewModel.floatingMiniSheet.isPinned) {
                                Circle()
                                    .fill(ws == .callAndMap ? Color.green : Color.teal)
                                    .frame(width: 7, height: 7)
                            }
                        }
                        Text(ws.compactLabel)
                            .font(.caption2.weight(.semibold))
                            .lineLimit(1)
                    }
                    .frame(width: 66, height: 54)
                    .foregroundStyle(selected ? Color.teal : Color.secondary)
                    .background(selected ? Color.teal.opacity(0.15) : Color.clear)
                    .clipShape(RoundedRectangle(cornerRadius: 12))
                }
                .buttonStyle(.plain)
            }
            Spacer()
        }
        .padding(.horizontal, 6)
        .frame(width: 78)
        .background(Color.ttSurfaceBackground)
    }

    @ViewBuilder
    private var wideWorkspaceContent: some View {
        switch viewModel.activeWorkspace {
        case .audio:
            HStack(alignment: .top, spacing: 14) {
                AmplifierView(viewModel: viewModel)
                    .frame(maxWidth: .infinity)
                EqualizerView(viewModel: viewModel)
                    .frame(maxWidth: .infinity)
            }
            .padding(.horizontal, 6)

        case .callAndMap:
            CallAndMapWorkspaceView(viewModel: viewModel, isWide: true)

        case .sheetAndNotes:
            SheetScannerView(viewModel: viewModel)

        case .setup:
            HStack(alignment: .top, spacing: 14) {
                ScrollView {
                    RoomSetupCardView(
                        viewModel: viewModel,
                        onOpenCallAndMap: { viewModel.activeWorkspace = .callAndMap }
                    )
                    .padding()
                }
                .frame(maxWidth: .infinity)

                TabletopGuideView(viewModel: viewModel)
                    .frame(maxWidth: .infinity)
            }
        }
    }

    private var compactAudioTab: some View {
        VStack(spacing: 0) {
            Picker("Audio View", selection: $audioSubPane) {
                ForEach(AudioSubPane.allCases) { pane in
                    Text(pane.rawValue).tag(pane)
                }
            }
            .pickerStyle(.segmented)
            .padding(.horizontal)
            .padding(.top, 10)
            .padding(.bottom, 4)

            if audioSubPane == .amplifier {
                AmplifierView(viewModel: viewModel)
            } else {
                EqualizerView(viewModel: viewModel)
            }
        }
    }

    private var compactSetupTab: some View {
        ScrollView {
            VStack(spacing: 16) {
                RoomSetupCardView(
                    viewModel: viewModel,
                    onOpenCallAndMap: { viewModel.activeWorkspace = .callAndMap }
                )
                TabletopGuideView(viewModel: viewModel)
            }
            .padding()
        }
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
                     : viewModel.activeWorkspace.subtitle)
                    .font(.caption2)
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
            }

            Spacer()

            if let room = viewModel.sharedTableClient.uiState.room {
                Button {
                    viewModel.activeWorkspace = .callAndMap
                } label: {
                    Text(viewModel.voipState.inVoiceCall ? "In Call · \(room.roomCode)" : "Room \(room.roomCode)")
                        .font(.caption2.weight(.semibold))
                        .padding(.horizontal, 8)
                        .padding(.vertical, 4)
                        .background(viewModel.voipState.inVoiceCall ? Color.green.opacity(0.18) : Color.teal.opacity(0.15))
                        .foregroundStyle(viewModel.voipState.inVoiceCall ? Color.green : Color.teal)
                        .clipShape(Capsule())
                }
                .buttonStyle(.plain)
            }

            if viewModel.floatingMiniSheet.isPinned || viewModel.sheetLibrary.activePage != nil {
                Button {
                    viewModel.toggleFloatingMiniSheetShortcut()
                } label: {
                    Image(systemName: "pin.fill")
                        .foregroundStyle(viewModel.floatingMiniSheet.isPinned && !viewModel.floatingMiniSheet.isCollapsed ? Color.teal : Color.secondary)
                }
                .buttonStyle(.plain)
            }

            Button {
                viewModel.updateSettings { $0.darkThemeMode.toggle() }
            } label: {
                Image(systemName: viewModel.settings.darkThemeMode ? "sun.max.fill" : "moon.fill")
                    .foregroundStyle(.secondary)
            }
            .buttonStyle(.plain)

            Button(viewModel.telemetry.isRunning
                   ? "Stop Audio"
                   : ((viewModel.sharedTableClient.uiState.room != nil && !viewModel.sharedTableClient.uiState.isHost) ? "Listen" : "Start Audio")) {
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

#if os(macOS)
private struct MacSpaceHoldMonitorModifier: ViewModifier {
    @ObservedObject var viewModel: TableTalkViewModel
    @State private var monitor: Any? = nil

    func body(content: Content) -> some View {
        content
            .onAppear {
                guard monitor == nil else { return }
                monitor = NSEvent.addLocalMonitorForEvents(matching: [.keyDown, .keyUp]) { event in
                    let mods = event.modifierFlags.intersection([.command, .control, .option, .shift])
                    if event.keyCode == 9 {
                        if event.type == .keyUp && viewModel.pushToTalkPressed {
                            viewModel.setPushToTalkPressed(false)
                            return nil
                        }
                        guard mods.isEmpty else { return event }
                        if NSApp.keyWindow?.firstResponder is NSText {
                            return event
                        }
                        if viewModel.settings.pushToTalkEnabled &&
                            viewModel.voipState.inVoiceCall &&
                            viewModel.voipState.localRole != .mapCam {
                            if event.type == .keyDown {
                                viewModel.setPushToTalkPressed(true)
                                return nil
                            } else if event.type == .keyUp {
                                viewModel.setPushToTalkPressed(false)
                                return nil
                            }
                        }
                        return event
                    }
                    guard event.keyCode == 49 else { return event }
                    guard mods.isEmpty else { return event }
                    if NSApp.keyWindow?.firstResponder is NSText {
                        return event
                    }
                    let allowed = viewModel.activeWorkspace == .callAndMap &&
                        !viewModel.showQuickMapSetup &&
                        !viewModel.calibratingMapCam &&
                        !viewModel.floatingMiniSheet.quickEditInk
                    if event.type == .keyDown && allowed {
                        viewModel.spaceHoldToPoint = true
                        return nil
                    }
                    if event.type == .keyUp && viewModel.spaceHoldToPoint {
                        viewModel.spaceHoldToPoint = false
                        return nil
                    }
                    return event
                }
            }
            .onDisappear {
                if let monitor {
                    NSEvent.removeMonitor(monitor)
                }
                monitor = nil
            }
    }
}
#endif
