import CoreGraphics
import Foundation

struct CameraDeviceOption: Identifiable, Equatable, Codable {
    let id: String
    let label: String
    var isBackFacing: Bool = false
    var isExternal: Bool = false
    var isVirtual: Bool = false
    var capabilityCount: Int = 0
}

enum CameraDeviceRanker {
    private static let virtualTokens = [
        "privacy view",
        "virtual camera",
        "virtual cam",
        "obs virtual",
        "obs-camera",
        "snap camera",
        "manycam",
        "xsplit",
        "vcam",
        "vcamdevapi",
        "droidcam",
        "iriun",
        "epoccam",
        "v4l2loopback",
        "dummy",
        "ndi",
        "youcam",
        "splitcam"
    ]

    private static let stubTokens = [
        "privacy view",
        "dummy",
        "blank",
        "placeholder"
    ]

    private static let externalUsbTokens = [
        "usb",
        "uvc",
        "webcam",
        "logitech",
        "brio",
        "nexigo",
        "elgato",
        "razer",
        "anker",
        "c920",
        "c922",
        "external",
        "continuity"
    ]

    static func isLikelyVirtualCamera(label: String, id: String = "") -> Bool {
        let hay = "\(label.lowercased()) \(id.lowercased())"
        return virtualTokens.contains { hay.contains($0) }
    }

    static func isLikelyStubCamera(label: String) -> Bool {
        let lower = label.lowercased()
        return stubTokens.contains { lower.contains($0) }
    }

    static func isLikelyUsbOrExternal(label: String, id: String = "") -> Bool {
        if isLikelyVirtualCamera(label: label, id: id) { return false }
        let hay = "\(label.lowercased()) \(id.lowercased())"
        return externalUsbTokens.contains { hay.contains($0) }
    }

    static func rankForMapCam(_ cameras: [CameraDeviceOption], preferBackFacing: Bool = false) -> [CameraDeviceOption] {
        return cameras.enumerated().map { (idx, cam) -> (CameraDeviceOption, Int, Int) in
            let isVirt = cam.isVirtual || isLikelyVirtualCamera(label: cam.label, id: cam.id)
            let isStub = isLikelyStubCamera(label: cam.label)
            let isExt = cam.isExternal || (!isVirt && isLikelyUsbOrExternal(label: cam.label, id: cam.id))
            var normalized = cam
            normalized.isVirtual = isVirt
            normalized.isExternal = isExt
            let tier: Int
            if isVirt && isStub {
                tier = 4
            } else if isVirt {
                tier = 3
            } else if preferBackFacing {
                if normalized.isBackFacing {
                    tier = 0
                } else if normalized.isExternal {
                    tier = 1
                } else {
                    tier = 2
                }
            } else {
                tier = normalized.isExternal ? 0 : 1
            }
            return (normalized, tier, idx)
        }
        .sorted { a, b in
            if a.1 != b.1 { return a.1 < b.1 }
            if a.0.capabilityCount != b.0.capabilityCount { return a.0.capabilityCount > b.0.capabilityCount }
            return a.2 < b.2
        }
        .map { $0.0 }
    }

    static func pickPreferredCameraId(
        _ cameras: [CameraDeviceOption],
        currentCameraId: String,
        preferBackFacing: Bool = false
    ) -> String? {
        guard !cameras.isEmpty else { return nil }
        let trimmed = currentCameraId.trimmingCharacters(in: .whitespacesAndNewlines)
        if !trimmed.isEmpty && trimmed != "default" && cameras.contains(where: { $0.id == trimmed }) {
            return trimmed
        }
        return rankForMapCam(cameras, preferBackFacing: preferBackFacing).first?.id
    }
}

struct ResolvedMapCamState {
    var activeFrame: CGImage? = nil
    var broadcasterPeerId: String? = nil
    var broadcasterName: String? = nil
    var isLocalBroadcaster: Bool = false
    var isViewingRemoteBroadcaster: Bool = false
}

enum MapCamFrameResolver {
    static func resolve(
        inRoom: Bool,
        localPeerId: String?,
        room: SharedTableRoomState?,
        voipState: VoipMeshUiState,
        localMapCamActive: Bool,
        videoFrames: [String: CGImage]
    ) -> ResolvedMapCamState {
        if !inRoom || room == nil {
            return ResolvedMapCamState(
                activeFrame: videoFrames["map_local"],
                broadcasterPeerId: nil,
                broadcasterName: nil,
                isLocalBroadcaster: localMapCamActive,
                isViewingRemoteBroadcaster: false
            )
        }

        let roomCam = room?.mapCamPeerId?.trimmingCharacters(in: .whitespacesAndNewlines)
        let voipCam = voipState.mapCamPeerId?.trimmingCharacters(in: .whitespacesAndNewlines)
        let broadcasterId = (roomCam?.isEmpty == false ? roomCam : nil) ?? (voipCam?.isEmpty == false ? voipCam : nil)

        if let broadcasterId, broadcasterId != localPeerId {
            let broadcaster = room?.participants.first(where: { $0.id == broadcasterId })
            let frame: CGImage? = videoFrames["map:\(broadcasterId)"]
                ?? videoFrames["map"]
                ?? (broadcaster?.peerRole == .mapCam ? videoFrames[broadcasterId] : nil)
            let name = broadcaster?.name.trimmingCharacters(in: .whitespacesAndNewlines)
            return ResolvedMapCamState(
                activeFrame: frame,
                broadcasterPeerId: broadcasterId,
                broadcasterName: (name?.isEmpty == false ? name : nil) ?? "Table Map Cam",
                isLocalBroadcaster: false,
                isViewingRemoteBroadcaster: true
            )
        }

        let localIsBroadcaster = (broadcasterId != nil && broadcasterId == localPeerId) ||
            voipState.mapCamStreaming ||
            voipState.localRole == .mapCam
        if localIsBroadcaster {
            let localName = room?.participants.first(where: { $0.id == localPeerId })?.name.trimmingCharacters(in: .whitespacesAndNewlines)
            return ResolvedMapCamState(
                activeFrame: videoFrames["map_local"],
                broadcasterPeerId: localPeerId,
                broadcasterName: (localName?.isEmpty == false ? localName : nil) ?? "You",
                isLocalBroadcaster: true,
                isViewingRemoteBroadcaster: false
            )
        }

        if let arriving = videoFrames.first(where: { $0.key.hasPrefix("map:") && $0.key != "map:\(localPeerId ?? "")" }) {
            let peerId = String(arriving.key.dropFirst(4))
            let name = room?.participants.first(where: { $0.id == peerId })?.name.trimmingCharacters(in: .whitespacesAndNewlines)
            return ResolvedMapCamState(
                activeFrame: arriving.value,
                broadcasterPeerId: peerId,
                broadcasterName: (name?.isEmpty == false ? name : nil) ?? "Table Map Cam",
                isLocalBroadcaster: false,
                isViewingRemoteBroadcaster: true
            )
        }

        return ResolvedMapCamState()
    }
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
