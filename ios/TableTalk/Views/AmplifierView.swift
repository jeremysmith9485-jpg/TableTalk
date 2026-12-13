import SwiftUI

struct AmplifierView: View {
    @ObservedObject var viewModel: TableTalkViewModel
    @State private var advancedDspExpanded: Bool = false

    private var t: AudioTelemetry { viewModel.telemetry }
    private var s: DspSettings { viewModel.settings }

    var body: some View {
        ScrollView {
            VStack(spacing: 16) {
                heroControlCard
                metersCard
                controlsCard
                advancedDspCard
            }
            .padding()
        }
    }

    private var karaokePracticeCard: some View {
        let isKaraoke = (s.processingMode == .karaoke)
        return Toggle(isOn: Binding(
            get: { isKaraoke },
            set: { _ in viewModel.toggleKaraokeMode() }
        )) {
            VStack(alignment: .leading, spacing: 2) {
                Label("Karaoke / Vocal Practice", systemImage: "music.mic")
                    .font(.subheadline.weight(.semibold))
                Text("Clean full-range monitor · mixes with Spotify/YouTube backing tracks")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
        }
        .tint(.teal)
        .padding()
        .background(isKaraoke ? Color.teal.opacity(0.12) : Color.ttCardBackground)
        .clipShape(RoundedRectangle(cornerRadius: 16))
    }

    private var heroControlCard: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack {
                VStack(alignment: .leading, spacing: 4) {
                    Text(t.isRunning ? "Tabletop Amplifier Live" : "Ready to Isolate Table Speech")
                        .font(.headline)
                    Text(t.isRunning
                         ? "\(t.activeOutputRouteLabel) · Mic: \(t.activeInputRouteLabel)"
                         : "Uses shared zero-lookahead 5-band crowd Wiener DSP")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
                Spacer()
                Button {
                    viewModel.triggerChime()
                } label: {
                    Label("Chime", systemImage: "bell.fill")
                        .font(.caption.weight(.semibold))
                }
                .buttonStyle(.bordered)
                .disabled(!t.isRunning)
            }

            Button {
                viewModel.toggleListening()
            } label: {
                HStack {
                    Image(systemName: t.isRunning ? "stop.circle.fill" : "ear.and.waveform")
                        .font(.title3)
                    Text(t.isRunning ? "Stop Audio" : "Start Audio")
                        .font(.headline)
                }
                .frame(maxWidth: .infinity)
                .padding(.vertical, 12)
            }
            .buttonStyle(.borderedProminent)
            .tint(t.isRunning ? .red : .teal)

            // Mini 24-bar level visualizer
            HStack(alignment: .bottom, spacing: 3) {
                ForEach(0..<viewModel.spectrumBins.count, id: \.self) { idx in
                    RoundedRectangle(cornerRadius: 2)
                        .fill(t.isClipping ? Color.red : Color.teal.opacity(0.85))
                        .frame(height: max(4, CGFloat(viewModel.spectrumBins[idx]) * 36))
                        .frame(maxWidth: .infinity)
                }
            }
            .frame(height: 38)
            .animation(.easeOut(duration: 0.08), value: viewModel.spectrumBins)
        }
        .padding()
        .background(Color.ttCardBackground)
        .clipShape(RoundedRectangle(cornerRadius: 16))
    }

    private var latencyBreakdownCard: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                Label("CoreAudio Latency & Route", systemImage: "bolt.horizontal.fill")
                    .font(.subheadline.weight(.semibold))
                Spacer()
                Text(String(format: "%.1f ms est.", t.totalLatencyMs))
                    .font(.subheadline.monospacedDigit().weight(.bold))
                    .foregroundStyle(.teal)
            }

            HStack(spacing: 8) {
                statusPill(title: "Sample Rate", value: "\(t.sampleRate / 1000) kHz")
                statusPill(title: "IO Buffer", value: String(format: "%df (%.1fms)", t.bufferFrames, t.ioBufferMs))
                statusPill(title: "DSP Delay", value: String(format: "%.1f ms", t.dspLookaheadMs))
            }

            HStack(spacing: 8) {
                #if os(iOS)
                if t.builtInMicLocked {
                    badgeTag("Built-In Mic Locked", color: .teal)
                }
                #endif
                if t.isWiredOrUsb {
                    badgeTag("Wired / USB-C", color: .green)
                } else if t.isBtSco {
                    badgeTag("Bluetooth HFP (Low-Lag)", color: .orange)
                } else if t.isBluetooth {
                    badgeTag("Bluetooth AAC / A2DP", color: .blue)
                }
                if t.feedbackGuardClamped {
                    badgeTag("Howl Notch Active", color: .orange)
                }
            }
        }
        .padding()
        .background(Color.ttCardBackground)
        .clipShape(RoundedRectangle(cornerRadius: 16))
    }

    private var metersCard: some View {
        VStack(alignment: .leading, spacing: 10) {
            meterRow(label: "Input Level", db: t.inputDb, accent: .blue)
            meterRow(label: "Output Level", db: t.outputDb, accent: t.isClipping ? .red : .teal)
            HStack {
                Text("Crowd Attenuation")
                    .font(.caption)
                    .foregroundStyle(.secondary)
                Spacer()
                Text(String(format: "-%.1f dB · Floor %.0f dBFS", t.gateAttenuationDb, t.noiseFloorDb))
                    .font(.caption.monospacedDigit())
                    .foregroundStyle(.secondary)
            }
        }
        .padding()
        .background(Color.ttCardBackground)
        .clipShape(RoundedRectangle(cornerRadius: 16))
    }

    private var controlsCard: some View {
        VStack(alignment: .leading, spacing: 14) {
            VStack(alignment: .leading, spacing: 8) {
                Text("Processing Mode")
                    .font(.subheadline.weight(.semibold))
                Picker("Processing Mode", selection: Binding(
                    get: { s.processingMode },
                    set: { mode in viewModel.updateSettings { $0.processingMode = mode } }
                )) {
                    ForEach(ProcessingMode.allCases) { mode in
                        Text(mode.label).tag(mode)
                    }
                }
                .pickerStyle(.segmented)

                Text("\(s.processingMode.badge) — \(s.processingMode.detail)")
                    .font(.caption)
                    .foregroundStyle(.secondary)

                if s.processingMode == .neuralFocus {
                    Toggle("Lock Primary Speaker Pitch (F0*)", isOn: Binding(
                        get: { s.neuralVoiceLock },
                        set: { locked in viewModel.updateSettings { $0.neuralVoiceLock = locked } }
                    ))
                    .font(.caption.weight(.semibold))
                    .tint(.teal)
                }
            }

            Divider()

            VStack(alignment: .leading, spacing: 4) {
                HStack {
                    Text("Input Gain (Mic Preamp)")
                        .font(.subheadline.weight(.semibold))
                    Spacer()
                    if s.micGainDb != 0 {
                        Button("0 dB") {
                            viewModel.updateSettings { $0.micGainDb = 0 }
                        }
                        .font(.caption.weight(.semibold))
                        .buttonStyle(.borderless)
                    }
                    Text(String(format: "%@%.1f dB", s.micGainDb > 0 ? "+" : "", s.micGainDb))
                        .font(.subheadline.monospacedDigit())
                        .foregroundStyle(.teal)
                }
                Slider(
                    value: Binding(
                        get: { Double(s.micGainDb) },
                        set: { val in viewModel.updateSettings { $0.micGainDb = Float(val) } }
                    ),
                    in: -12...18,
                    step: 0.5
                )
                .tint(.teal)
                Text("Pre-DSP mic trim · keep Input Level below -6 dB for cleanest quality")
                    .font(.caption2)
                    .foregroundStyle(.secondary)
            }

            VStack(alignment: .leading, spacing: 4) {
                HStack {
                    Text(s.processingMode == .karaoke ? "Vocal Monitor Boost" : "Voice Boost")
                        .font(.subheadline.weight(.semibold))
                    Spacer()
                    Text(String(format: "+%.1f dB", s.voiceGainDb))
                        .font(.subheadline.monospacedDigit())
                        .foregroundStyle(.teal)
                }
                Slider(
                    value: Binding(
                        get: { Double(s.voiceGainDb) },
                        set: { val in viewModel.updateSettings { $0.voiceGainDb = Float(val) } }
                    ),
                    in: 0...24,
                    step: 0.5
                )
                .tint(.teal)
                Text("Post-DSP output lift · amplifies denoised voice independently")
                    .font(.caption2)
                    .foregroundStyle(.secondary)
            }

            let nrEnabled = (s.processingMode != .unprocessed && s.processingMode != .karaoke)
            VStack(alignment: .leading, spacing: 4) {
                HStack {
                    Text("Background Crowd Cancellation")
                        .font(.subheadline.weight(.semibold))
                    Spacer()
                    Text(nrEnabled ? "\(s.noiseReductionPercent)%" : "Bypassed")
                        .font(.subheadline.monospacedDigit())
                        .foregroundStyle(nrEnabled ? .teal : .secondary)
                }
                Slider(
                    value: Binding(
                        get: { Double(s.noiseReductionPercent) },
                        set: { val in viewModel.updateSettings { $0.noiseReductionPercent = Int(val) } }
                    ),
                    in: 0...100,
                    step: 5
                )
                .tint(.teal)
                .disabled(!nrEnabled)
            }

            Divider()

            Toggle(isOn: Binding(
                get: { s.ancEnabled },
                set: { enabled in viewModel.updateSettings { $0.ancEnabled = enabled } }
            )) {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Headphone Active Noise Cancellation")
                        .font(.subheadline.weight(.semibold))
                    Text(s.ancEnabled
                         ? String(format: "Active · Hum Lock +%.1f dB", t.ancLockDb)
                         : "Tunable phase-inverted anti-noise for non-ANC headphones")
                        .font(.caption2)
                        .foregroundStyle(s.ancEnabled ? .teal : .secondary)
                }
            }
            .tint(.teal)

            if s.ancEnabled {
                HStack {
                    Spacer()
                    Button("Fine-tune ANC in Advanced DSP →") {
                        advancedDspExpanded = true
                    }
                    .font(.caption.weight(.semibold))
                    .buttonStyle(.borderless)
                }
            }
        }
        .padding()
        .background(Color.ttCardBackground)
        .clipShape(RoundedRectangle(cornerRadius: 16))
    }

    private var advancedDspCard: some View {
        DisclosureGroup("Advanced DSP & Tuning", isExpanded: $advancedDspExpanded) {
            VStack(alignment: .leading, spacing: 14) {
                captureSourceAndModeCard

                let compEnabled = (s.processingMode != .unprocessed)
                VStack(alignment: .leading, spacing: 4) {
                    HStack {
                        Text("Spike Compressor")
                            .font(.subheadline.weight(.semibold))
                        Spacer()
                        let grSuffix = (compEnabled && s.compressorPercent > 0 && t.compGainReductionDb >= 0.5)
                            ? String(format: " (-%.1f dB)", t.compGainReductionDb)
                            : ""
                        Text(!compEnabled ? "Bypassed" : (s.compressorPercent == 0 ? "Off" : "\(s.compressorPercent)%\(grSuffix)"))
                            .font(.subheadline.monospacedDigit())
                            .foregroundStyle(!compEnabled ? Color.secondary : (t.compGainReductionDb >= 3.0 ? Color.orange : Color.teal))
                    }
                    Slider(
                        value: Binding(
                            get: { Double(s.compressorPercent) },
                            set: { val in viewModel.updateSettings { $0.compressorPercent = Int(val) } }
                        ),
                        in: 0...100,
                        step: 5
                    )
                    .tint(.teal)
                    .disabled(!compEnabled)
                    Text("0.05 ms 5-band zero-ducking peak tamer · clamps clanks without dipping speech")
                        .font(.caption2)
                        .foregroundStyle(.secondary)
                }

                let wdrcAllowed = (s.processingMode != .unprocessed && s.processingMode != .karaoke)
                Toggle(isOn: Binding(
                    get: { s.wdrcEnabled && wdrcAllowed },
                    set: { enabled in viewModel.updateSettings { $0.wdrcEnabled = enabled } }
                )) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Soft Speech Lift (5-Band WDRC)")
                            .font(.caption.weight(.semibold))
                        Text("0.0 ms lift on soft consonants without raising room rumble")
                            .font(.caption2)
                            .foregroundStyle(.secondary)
                    }
                }
                .tint(.teal)
                .disabled(!wdrcAllowed)

                VStack(alignment: .leading, spacing: 4) {
                    HStack {
                        Text("Left / Right Balance")
                            .font(.subheadline.weight(.semibold))
                        Spacer()
                        Text(s.stereoBalancePercent == 0 ? "Center" : "\(s.stereoBalancePercent)%")
                            .font(.subheadline.monospacedDigit())
                            .foregroundStyle(.secondary)
                    }
                    Slider(
                        value: Binding(
                            get: { Double(s.stereoBalancePercent) },
                            set: { val in viewModel.updateSettings { $0.stereoBalancePercent = Int(val) } }
                        ),
                        in: -100...100,
                        step: 5
                    )
                    .tint(.teal)
                }

                if s.ancEnabled {
                    Divider()
                    VStack(alignment: .leading, spacing: 10) {
                        Text("ANC Fine-Tuning")
                            .font(.subheadline.weight(.semibold))

                        Picker("ANC Mode", selection: Binding(
                            get: { s.ancMode },
                            set: { mode in viewModel.updateSettings { $0.ancMode = mode } }
                        )) {
                            ForEach(AncMode.allCases) { mode in
                                Text(mode.label).tag(mode)
                            }
                        }
                        .pickerStyle(.segmented)

                        Text(s.ancMode.detail)
                            .font(.caption2)
                            .foregroundStyle(.secondary)

                        Toggle("Pure Quiet (Mute Voice Monitor)", isOn: Binding(
                            get: { s.ancMuteVoice },
                            set: { muted in viewModel.updateSettings { $0.ancMuteVoice = muted } }
                        ))
                        .font(.caption.weight(.medium))
                        .tint(.teal)

                        VStack(alignment: .leading, spacing: 4) {
                            HStack {
                                Text("Anti-Noise Strength")
                                    .font(.caption.weight(.semibold))
                                Spacer()
                                Text("\(s.ancStrengthPercent)%")
                                    .font(.caption.monospacedDigit())
                                    .foregroundStyle(.teal)
                            }
                            Slider(
                                value: Binding(
                                    get: { Double(s.ancStrengthPercent) },
                                    set: { val in viewModel.updateSettings { $0.ancStrengthPercent = Int(val) } }
                                ),
                                in: 0...100,
                                step: 5
                            )
                            .tint(.teal)
                        }

                        VStack(alignment: .leading, spacing: 4) {
                            HStack {
                                Text("Latency Match")
                                    .font(.caption.weight(.semibold))
                                Spacer()
                                Button("Sync HW Delay") {
                                    viewModel.syncAncDelayToHardware()
                                }
                                .font(.caption2.weight(.semibold))
                                .buttonStyle(.borderless)
                                Text(String(format: "%.1f ms", s.ancDelayMs))
                                    .font(.caption.monospacedDigit())
                                    .foregroundStyle(.teal)
                            }
                            Slider(
                                value: Binding(
                                    get: { Double(s.ancDelayMs) },
                                    set: { val in viewModel.updateSettings { $0.ancDelayMs = Float(val) } }
                                ),
                                in: 0...25,
                                step: 0.5
                            )
                            .tint(.teal)
                        }

                        VStack(alignment: .leading, spacing: 4) {
                            HStack {
                                Text("Phase Trim")
                                    .font(.caption.weight(.semibold))
                                Spacer()
                                if s.ancPhaseDeg != 0 {
                                    Button("0°") {
                                        viewModel.updateSettings { $0.ancPhaseDeg = 0 }
                                    }
                                    .font(.caption2.weight(.semibold))
                                    .buttonStyle(.borderless)
                                }
                                Text(String(format: "%@%.0f°", s.ancPhaseDeg > 0 ? "+" : "", s.ancPhaseDeg))
                                    .font(.caption.monospacedDigit())
                                    .foregroundStyle(.teal)
                            }
                            Slider(
                                value: Binding(
                                    get: { Double(s.ancPhaseDeg) },
                                    set: { val in viewModel.updateSettings { $0.ancPhaseDeg = Float(val) } }
                                ),
                                in: -180...180,
                                step: 5
                            )
                            .tint(.teal)
                        }

                        VStack(alignment: .leading, spacing: 4) {
                            HStack {
                                Text("ANC Cutoff")
                                    .font(.caption.weight(.semibold))
                                Spacer()
                                Text("\(Int(s.ancCutoffHz)) Hz")
                                    .font(.caption.monospacedDigit())
                                    .foregroundStyle(.teal)
                            }
                            Slider(
                                value: Binding(
                                    get: { Double(s.ancCutoffHz) },
                                    set: { val in viewModel.updateSettings { $0.ancCutoffHz = Float(val) } }
                                ),
                                in: 80...600,
                                step: 20
                            )
                            .tint(.teal)
                        }
                    }
                }

                latencyBreakdownCard
                karaokePracticeCard
            }
            .padding(.top, 8)
        }
        .font(.subheadline.weight(.semibold))
        .padding()
        .background(Color.ttCardBackground)
        .clipShape(RoundedRectangle(cornerRadius: 16))
    }

    private var captureSourceAndModeCard: some View {
        VStack(alignment: .leading, spacing: 12) {
            Picker("Fidelity Mode", selection: Binding(
                get: { s.fidelityMode },
                set: { mode in viewModel.updateSettings { $0.fidelityMode = mode } }
            )) {
                ForEach(AudioFidelityMode.allCases) { mode in
                    Text(mode.label).tag(mode)
                }
            }
            .pickerStyle(.segmented)

            Picker("Input Source", selection: Binding(
                get: { s.captureSource },
                set: { src in viewModel.updateSettings { $0.captureSource = src } }
            )) {
                ForEach(CaptureSource.allCases) { src in
                    Text(src.label).tag(src)
                }
            }
            .pickerStyle(.segmented)
        }
    }

    private func statusPill(title: String, value: String) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(title)
                .font(.caption2)
                .foregroundStyle(.secondary)
            Text(value)
                .font(.caption.monospacedDigit().weight(.semibold))
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(8)
        .background(Color.ttTertiaryBackground)
        .clipShape(RoundedRectangle(cornerRadius: 10))
    }

    private func badgeTag(_ text: String, color: Color) -> some View {
        Text(text)
            .font(.caption2.weight(.semibold))
            .padding(.horizontal, 8)
            .padding(.vertical, 4)
            .background(color.opacity(0.16))
            .foregroundStyle(color)
            .clipShape(Capsule())
    }

    private func meterRow(label: String, db: Float, accent: Color) -> some View {
        let norm = max(0, min(1, (db + 85.0) / 85.0))
        return VStack(alignment: .leading, spacing: 4) {
            HStack {
                Text(label).font(.caption)
                Spacer()
                Text(String(format: "%.0f dBFS", db))
                    .font(.caption.monospacedDigit())
                    .foregroundStyle(.secondary)
            }
            GeometryReader { geo in
                ZStack(alignment: .leading) {
                    Capsule().fill(Color.ttTertiaryBackground)
                    Capsule()
                        .fill(accent)
                        .frame(width: geo.size.width * CGFloat(norm))
                }
            }
            .frame(height: 8)
        }
    }
}
