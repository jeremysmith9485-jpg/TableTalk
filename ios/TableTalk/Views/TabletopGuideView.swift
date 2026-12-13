import SwiftUI

struct TabletopGuideView: View {
    @ObservedObject var viewModel: TableTalkViewModel

    private var s: DspSettings { viewModel.settings }

    var body: some View {
        ScrollView {
            VStack(spacing: 16) {
                hardwareTuningCard
                #if os(iOS)
                guideCard(
                    title: "Wired USB-C / Lightning Headsets",
                    icon: "cable.connector",
                    points: [
                        "TableTalk locks capture to the built-in bottom microphone by default (AVAudioSessionPortBuiltInMic).",
                        "Place your iPhone or iPad flat on the table between conversation partners rather than wearing a headset mic.",
                        "Zero wireless air delay (~3–6 ms total CoreAudio + USB DAC round-trip)."
                    ]
                )
                guideCard(
                    title: "Bluetooth & AirPods Setup",
                    icon: "airpodspro",
                    points: [
                        "AAC / A2DP (High Clarity) keeps crisp Bluetooth playback paired with the built-in tabletop mic.",
                        "Bluetooth HFP (Low-Lag) trades bandwidth for faster voice air link (~32 ms) when immediacy matters most.",
                        "Enable Force Feedback Howl Notch Guard if you are close to a speaker or open-back headphone."
                    ]
                )
                #endif
                #if os(macOS)
                guideCard(
                    title: "USB-C & Thunderbolt Audio Interfaces",
                    icon: "cable.connector",
                    points: [
                        "Select your tabletop microphone and wired headphones in macOS CoreAudio Devices above.",
                        "Enable Exclusive CoreAudio Hog Mode (64 frames · 1.3 ms) with Mach real-time thread priority for direct interface routing."
                    ]
                )
                guideCard(
                    title: "macOS Bluetooth & AirPods Routing",
                    icon: "airpodspro",
                    points: [
                        "Pair a dedicated Mac or USB tabletop input microphone with Bluetooth headphones so macOS stays in high-clarity AAC output instead of bidirectional HFP.",
                        "Enable Force Feedback Howl Notch Guard if monitoring near open speakers."
                    ]
                )
                guideCard(
                    title: "Desktop Keyboard Shortcuts",
                    icon: "keyboard",
                    points: [
                        "Cmd + Shift + M — Mute / Unmute Mic (or Toggle Listening)",
                        "V (Hold in Call) — Push-to-Talk (when PTT mode is enabled)",
                        "Cmd + Shift + F — Toggle Floating Quick-Reference Mini-Sheet",
                        "Space (Hold on Map) — Temporary Laser Pointer (click to ping)",
                        "Cmd + 1..4 — Switch Workspaces (Audio, Call & Map, Sheets, Setup)"
                    ]
                )
                #endif
            }
            .padding()
        }
    }

    private var hardwareTuningCard: some View {
        VStack(alignment: .leading, spacing: 14) {
            Text("CoreAudio Hardware & Latency")
                .font(.headline)

            VStack(alignment: .leading, spacing: 6) {
                Text("IO Buffer Profile")
                    .font(.subheadline.weight(.semibold))
                Picker("IO Buffer", selection: Binding(
                    get: { s.bufferProfile },
                    set: { prof in viewModel.updateSettings({ $0.bufferProfile = prof }, requiresRestart: true) }
                )) {
                    ForEach(BufferProfile.allCases) { prof in
                        Text(prof.label).tag(prof)
                    }
                }
                .pickerStyle(.segmented)
            }

            #if os(iOS)
            VStack(alignment: .leading, spacing: 6) {
                Text("iOS Mic Session Mode")
                    .font(.subheadline.weight(.semibold))
                Picker("Mic Profile", selection: Binding(
                    get: { s.micCaptureProfile },
                    set: { prof in viewModel.updateSettings({ $0.micCaptureProfile = prof }, requiresRestart: true) }
                )) {
                    ForEach(MicCaptureProfile.allCases) { prof in
                        Text(prof.label).tag(prof)
                    }
                }
                .pickerStyle(.segmented)
                Text(s.micCaptureProfile.subtitle)
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }

            VStack(alignment: .leading, spacing: 6) {
                Text("Bluetooth Output Mode")
                    .font(.subheadline.weight(.semibold))
                Picker("BT Route", selection: Binding(
                    get: { s.btRouteProfile == .scoVoice ? .scoVoice : .auto },
                    set: { route in viewModel.updateSettings({ $0.btRouteProfile = route }, requiresRestart: true) }
                )) {
                    ForEach(BtRouteProfile.supportedCases) { route in
                        Text(route.label).tag(route)
                    }
                }
                .pickerStyle(.segmented)
            }

            Toggle("Lock Built-In Tabletop Mic (Anti-Squeak)", isOn: Binding(
                get: { s.lockBuiltInMic },
                set: { val in viewModel.updateSettings({ $0.lockBuiltInMic = val }, requiresRestart: true) }
            ))
            #endif

            Toggle("Multi-Mic Stereo Beamforming", isOn: Binding(
                get: { s.beamformingEnabled },
                set: { val in viewModel.updateSettings { $0.beamformingEnabled = val } }
            ))

            Toggle("Force Feedback Howl Notch Guard", isOn: Binding(
                get: { s.feedbackGuardOverride },
                set: { val in viewModel.updateSettings { $0.feedbackGuardOverride = val } }
            ))

            #if os(iOS)
            Toggle("Keep Screen Awake", isOn: Binding(
                get: { s.keepScreenOn },
                set: { val in viewModel.updateSettings { $0.keepScreenOn = val } }
            ))
            #endif

            #if os(macOS)
            Divider()
            VStack(alignment: .leading, spacing: 8) {
                HStack {
                    Text("macOS CoreAudio Devices")
                        .font(.subheadline.weight(.semibold))
                    Spacer()
                    Button("Refresh") { viewModel.refreshMacDevices() }
                        .font(.caption)
                }
                Picker("Input Mic", selection: $viewModel.selectedMacInputId) {
                    Text("System Default").tag(UInt32(0))
                    ForEach(viewModel.macInputDevices, id: \.deviceId) { d in
                        Text(d.name).tag(d.deviceId)
                    }
                }
                Picker("Output Headphones", selection: $viewModel.selectedMacOutputId) {
                    Text("System Default").tag(UInt32(0))
                    ForEach(viewModel.macOutputDevices, id: \.deviceId) { d in
                        Text(d.name).tag(d.deviceId)
                    }
                }
                Toggle("Exclusive CoreAudio Hog Mode (1.3 ms)", isOn: $viewModel.macHogMode)
            }
            #endif
        }
        .padding()
        .background(Color.ttCardBackground)
        .clipShape(RoundedRectangle(cornerRadius: 16))
    }

    private func guideCard(title: String, icon: String, points: [String]) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            Label(title, systemImage: icon)
                .font(.subheadline.weight(.semibold))
            ForEach(points, id: \.self) { point in
                Text("• \(point)")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding()
        .background(Color.ttCardBackground)
        .clipShape(RoundedRectangle(cornerRadius: 16))
    }
}
