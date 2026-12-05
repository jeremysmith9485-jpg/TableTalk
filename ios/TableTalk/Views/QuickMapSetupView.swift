import SwiftUI

struct QuickMapSetupView: View {
    let initialSpec: GridSpec
    let onLaunchQuickMap: (GridSpec) -> Void
    let onCancel: () -> Void

    @State private var draft: GridSpec

    private let sizePresets: [(Int, Int)] = [(12, 8), (20, 14), (28, 18), (40, 28)]

    init(initialSpec: GridSpec, onLaunchQuickMap: @escaping (GridSpec) -> Void, onCancel: @escaping () -> Void) {
        self.initialSpec = initialSpec
        self.onLaunchQuickMap = onLaunchQuickMap
        self.onCancel = onCancel
        _draft = State(initialValue: initialSpec.clamped())
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                Label("Quick Map Setup", systemImage: "square.grid.3x3")
                    .font(.subheadline.weight(.semibold))
                Spacer()
                Text("\(draft.columns) × \(draft.rows)")
                    .font(.caption.monospacedDigit().weight(.semibold))
                    .foregroundStyle(.teal)
            }

            Picker("Grid Type", selection: $draft.type) {
                ForEach(GridType.allCases) { t in
                    Text(t.label).tag(t)
                }
            }
            .pickerStyle(.segmented)

            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) {
                    ForEach(sizePresets, id: \.0) { cols, rows in
                        let selected = draft.columns == cols && draft.rows == rows
                        Button("\(cols)×\(rows)") {
                            draft.columns = cols
                            draft.rows = rows
                        }
                        .font(.caption.monospacedDigit().weight(.semibold))
                        .buttonStyle(.bordered)
                        .tint(selected ? .teal : .secondary)
                    }
                }
            }

            VStack(spacing: 4) {
                HStack {
                    Text("Columns")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                    Spacer()
                    Text("\(draft.columns)")
                        .font(.caption.monospacedDigit())
                }
                Slider(
                    value: Binding(
                        get: { Double(draft.columns) },
                        set: { draft.columns = max(8, min(40, Int($0.rounded()))) }
                    ),
                    in: 8...40,
                    step: 1
                )

                HStack {
                    Text("Rows")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                    Spacer()
                    Text("\(draft.rows)")
                        .font(.caption.monospacedDigit())
                }
                Slider(
                    value: Binding(
                        get: { Double(draft.rows) },
                        set: { draft.rows = max(8, min(40, Int($0.rounded()))) }
                    ),
                    in: 8...40,
                    step: 1
                )
            }

            HStack(spacing: 8) {
                ForEach(CanvasTheme.allCases) { theme in
                    let selected = draft.canvasTheme == theme
                    Button {
                        draft.canvasTheme = theme
                        draft.lineColorArgb = theme.defaultGridArgb
                    } label: {
                        HStack(spacing: 6) {
                            Circle()
                                .fill(Color(argb: theme.backgroundArgb))
                                .frame(width: 14, height: 14)
                                .overlay(Circle().stroke(Color.secondary.opacity(0.45), lineWidth: 1))
                            Text(theme.label)
                                .font(.caption2.weight(.semibold))
                        }
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 6)
                        .background(selected ? Color.teal.opacity(0.18) : Color.secondary.opacity(0.12))
                        .clipShape(RoundedRectangle(cornerRadius: 8))
                    }
                    .buttonStyle(.plain)
                }
            }

            HStack {
                Text("Grid Opacity")
                    .font(.caption)
                    .foregroundStyle(.secondary)
                Slider(
                    value: Binding(
                        get: { Double(draft.opacity) },
                        set: { draft.opacity = Float($0) }
                    ),
                    in: 0.1...0.95
                )
                Text("\(Int((draft.opacity * 100.0).rounded()))%")
                    .font(.caption2.monospacedDigit())
                    .frame(width: 34, alignment: .trailing)
            }

            Toggle("Overlay Grid on Camera Feed", isOn: $draft.showOverCamera)
                .font(.caption)

            HStack(spacing: 10) {
                Button("Cancel") {
                    onCancel()
                }
                .buttonStyle(.bordered)
                .frame(maxWidth: .infinity)

                Button("Launch Quick Map") {
                    onLaunchQuickMap(draft.clamped())
                }
                .buttonStyle(.borderedProminent)
                .tint(.teal)
                .frame(maxWidth: .infinity)
            }
        }
        .padding(12)
        .background(Color.ttTertiaryBackground)
        .clipShape(RoundedRectangle(cornerRadius: 14))
    }
}
