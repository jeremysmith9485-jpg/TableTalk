import Foundation

struct CameraDeviceOption: Identifiable, Equatable, Codable {
    let id: String
    let label: String
    var isBackFacing: Bool = false
}

struct MapCamCalibrationConfig: Equatable, Codable {
    var cameraId: String = "default"
    var presetName: String = "Default Tabletop"
    var corners: QuadCorners = QuadCorners()
    var aspectPreset: AspectRatioPreset = .widescreen16_9
    var quarterTurns: Int = 0
    var focusExposureLocked: Bool = false
    var targetFps: Int = 20
    var targetMaxDim: Int = 1920
    var dimScreenWhenDedicated: Bool = true
    var lockLandscape: Bool = true

    func clamped() -> MapCamCalibrationConfig {
        var copy = self
        if copy.cameraId.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            copy.cameraId = "default"
        }
        if copy.presetName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            copy.presetName = "Default Tabletop"
        }
        copy.corners = HomographySolver.orderAndClampConvex(copy.corners, minMargin: 0.01)
        copy.quarterTurns = ((copy.quarterTurns % 4) + 4) % 4
        copy.targetFps = max(15, min(24, copy.targetFps))
        copy.targetMaxDim = max(640, min(1920, copy.targetMaxDim))
        return copy
    }
}

enum MapCamPresetStore {
    private static let key = "tabletalk_map_cam_presets_v1"

    static func loadPresets() -> [String: MapCamCalibrationConfig] {
        guard let data = UserDefaults.standard.data(forKey: key),
              let decoded = try? JSONDecoder().decode([String: MapCamCalibrationConfig].self, from: data) else {
            return [:]
        }
        var out: [String: MapCamCalibrationConfig] = [:]
        for (k, v) in decoded {
            out[k] = v.clamped()
        }
        return out
    }

    static func savePresets(_ presets: [String: MapCamCalibrationConfig]) {
        var normalized: [String: MapCamCalibrationConfig] = [:]
        for (k, v) in presets {
            normalized[k] = v.clamped()
        }
        if let data = try? JSONEncoder().encode(normalized) {
            UserDefaults.standard.set(data, forKey: key)
        }
    }
}
