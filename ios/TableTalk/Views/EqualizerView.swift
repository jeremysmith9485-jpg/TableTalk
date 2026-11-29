import SwiftUI

struct EqualizerView: View {
    @ObservedObject var viewModel: TableTalkViewModel
    @State private var selectedEar: Int = 0 // 0 = Left, 1 = Right

    private var gains: [Float] {
        let g = (viewModel.settings.perEarEqEnabled && selectedEar == 1)
            ? viewModel.settings.rightEqGains
            : viewModel.settings.eqGains
        return g.count == 6 ? g : VocalProfile.conference.gainsDb
    }

    var body: some View {
        ScrollView {
            VStack(spacing: 16) {
                profileSelectorCard
                responseCurveCard
                slidersCard
            }
            .padding()
        }
    }

    private var profileSelectorCard: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("Vocal EQ Focus")
                .font(.headline)
            Text(viewModel.settings.vocalProfile.description)
                .font(.caption)
                .foregroundStyle(.secondary)

            LazyVGrid(columns: [GridItem(.adaptive(minimum: 130), spacing: 8)], spacing: 8) {
                ForEach(VocalProfile.allCases) { profile in
                    let selected = viewModel.settings.vocalProfile == profile
                    Button {
                        viewModel.selectVocalProfile(profile)
                    } label: {
                        Text(profile.label)
                            .font(.caption.weight(.semibold))
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 8)
                    }
                    .buttonStyle(.borderedProminent)
                    .tint(selected ? .teal : Color.ttChipFill)
                    .foregroundStyle(selected ? .white : .primary)
                }
            }
        }
        .padding()
        .background(Color.ttCardBackground)
        .clipShape(RoundedRectangle(cornerRadius: 16))
    }

    private var responseCurveCard: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Text("6-Band Speech Contour")
                    .font(.subheadline.weight(.semibold))
                Spacer()
                Text("-12 dB to +12 dB")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }

            Canvas { ctx, size in
                let midY = size.height / 2
                var zeroLine = Path()
                zeroLine.move(to: CGPoint(x: 0, y: midY))
                zeroLine.addLine(to: CGPoint(x: size.width, y: midY))
                ctx.stroke(zeroLine, with: .color(.secondary.opacity(0.35)), style: StrokeStyle(lineWidth: 1, dash: [4, 4]))

                let pts: [CGPoint] = gains.enumerated().map { idx, db in
                    let x = CGFloat(idx) / CGFloat(max(1, gains.count - 1)) * (size.width - 16) + 8
                    let norm = CGFloat((12.0 - max(-12, min(12, db))) / 24.0)
                    let y = norm * (size.height - 16) + 8
                    return CGPoint(x: x, y: y)
                }

                var curve = Path()
                if let first = pts.first {
                    curve.move(to: first)
                    for i in 1..<pts.count {
                        let prev = pts[i - 1]
                        let cur = pts[i]
                        let midX = (prev.x + cur.x) / 2
                        curve.addCurve(to: cur, control1: CGPoint(x: midX, y: prev.y), control2: CGPoint(x: midX, y: cur.y))
                    }
                }
                ctx.stroke(curve, with: .color(.teal), lineWidth: 3)

                for pt in pts {
                    let dot = CGRect(x: pt.x - 4, y: pt.y - 4, width: 8, height: 8)
                    ctx.fill(Path(ellipseIn: dot), with: .color(.teal))
                }
            }
            .frame(height: 110)
        }
        .padding()
        .background(Color.ttCardBackground)
        .clipShape(RoundedRectangle(cornerRadius: 16))
    }

    private var slidersCard: some View {
        VStack(spacing: 12) {
            Toggle("Per-Ear Audiogram (Independent L / R)", isOn: Binding(
                get: { viewModel.settings.perEarEqEnabled },
                set: { enabled in
                    viewModel.updateSettings { s in
                        s.perEarEqEnabled = enabled
                        if enabled && s.rightEqGains.count != 6 {
                            s.rightEqGains = s.eqGains
                        }
                    }
                }
            ))
            .font(.subheadline.weight(.semibold))
            .tint(.teal)

            if viewModel.settings.perEarEqEnabled {
                Picker("Ear Channel", selection: $selectedEar) {
                    Text("Left Ear").tag(0)
                    Text("Right Ear").tag(1)
                }
                .pickerStyle(.segmented)
            }

            ForEach(EqBandSpec.all) { band in
                let value = gains[band.index]
                VStack(alignment: .leading, spacing: 2) {
                    HStack {
                        Text("\(band.shortFreq) · \(band.roleLabel)")
                            .font(.subheadline.weight(.medium))
                        Spacer()
                        Text(String(format: "%+.1f dB", value))
                            .font(.subheadline.monospacedDigit())
                            .foregroundStyle(value >= 0 ? .teal : .orange)
                    }
                    Slider(
                        value: Binding(
                            get: { Double(value) },
                            set: { val in
                                if viewModel.settings.perEarEqEnabled && selectedEar == 1 {
                                    viewModel.setRightEqBand(index: band.index, gainDb: Float(val))
                                } else {
                                    viewModel.setEqBand(index: band.index, gainDb: Float(val))
                                }
                            }
                        ),
                        in: -12...12,
                        step: 0.5
                    )
                    .tint(.teal)
                }
            }
        }
        .padding()
        .background(Color.ttCardBackground)
        .clipShape(RoundedRectangle(cornerRadius: 16))
    }
}
