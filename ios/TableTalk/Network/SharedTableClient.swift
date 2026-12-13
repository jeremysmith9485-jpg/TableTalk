import CoreImage
import CoreImage.CIFilterBuiltins
import Foundation
#if os(iOS)
import UIKit
#elseif os(macOS)
import AppKit
#endif

enum QrCodeGenerator {
    private static let context = CIContext()

    static func generate(from string: String) -> PlatformImage? {
        guard let data = string.data(using: .utf8) else { return nil }
        let filter = CIFilter.qrCodeGenerator()
        filter.setValue(data, forKey: "inputMessage")
        filter.setValue("M", forKey: "inputCorrectionLevel")
        guard let outputImage = filter.outputImage else { return nil }
        let transformed = outputImage.transformed(by: CGAffineTransform(scaleX: 10, y: 10))
        guard let cgImage = context.createCGImage(transformed, from: transformed.extent) else { return nil }
        #if os(iOS)
        return UIImage(cgImage: cgImage)
        #elseif os(macOS)
        return NSImage(cgImage: cgImage, size: NSSize(width: transformed.extent.width, height: transformed.extent.height))
        #endif
    }
}

final class SharedTableClient: NSObject, ObservableObject, URLSessionWebSocketDelegate, VoipSignalingTransport {
    @Published private(set) var uiState = SharedTableUiState()

    weak var voipSignalingListener: VoipSignalingListener?

    private let jitterBuffer: RemoteJitterBuffer
    private let localSampleRateProvider: () -> Int

    private var urlSession: URLSession!
    private var webSocketTask: URLSessionWebSocketTask?
    private var pingTimer: Timer?
    private var reconnectWorkItem: DispatchWorkItem?

    private let encoderState = SharedTableCodec.EncoderState()
    private var broadcastAccum = [Float](repeating: 0, count: 256)
    private var broadcastAccumCount = 0

    #if os(macOS)
    private static let defaultGuestName = "Mac Guest"
    private static let defaultHostName = "Mac Host"
    #else
    private static let defaultGuestName = "iOS Guest"
    private static let defaultHostName = "iOS Host"
    #endif

    private var activeServerOrigin: String = "https://tabletone.ai.studio"
    private var pendingAction: (() -> Void)?
    private var currentJoinRoomCode: String?
    private var currentParticipantName: String = SharedTableClient.defaultGuestName
    private var currentHeadphoneLabel: String = "Headphones"
    private var currentJoinRole: PeerRole = .player
    private var shouldStayConnected: Bool = false

    init(jitterBuffer: RemoteJitterBuffer, localSampleRateProvider: @escaping () -> Int) {
        self.jitterBuffer = jitterBuffer
        self.localSampleRateProvider = localSampleRateProvider
        super.init()
        let config = URLSessionConfiguration.default
        config.timeoutIntervalForRequest = 8
        self.urlSession = URLSession(configuration: config, delegate: self, delegateQueue: nil)
    }

    deinit {
        pingTimer?.invalidate()
        reconnectWorkItem?.cancel()
        webSocketTask?.cancel(with: .normalClosure, reason: nil)
        urlSession?.invalidateAndCancel()
    }

    func hostTable(
        serverOrigin: String,
        hostName: String,
        headphoneLabel: String,
        settings: DspSettings
    ) {
        shouldStayConnected = true
        currentJoinRoomCode = nil
        currentParticipantName = hostName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            ? Self.defaultHostName
            : hostName
        currentHeadphoneLabel = headphoneLabel
        pendingAction = { [weak self] in
            guard let self else { return }
            self.sendJson([
                "type": "room:create",
                "hostName": self.currentParticipantName,
                "headphoneLabel": self.currentHeadphoneLabel,
                "lowLatencyMode": settings.processingMode != .deepDenoise,
                "processingMode": settings.processingMode.wireValue,
                "audioFidelityMode": settings.fidelityMode.wireValue,
                "streamCodec": settings.streamCodec.rawValue,
            ])
        }
        connectOrReuse(serverOrigin: serverOrigin)
    }

    func joinTable(
        serverOrigin: String,
        roomCode: String,
        guestName: String,
        headphoneLabel: String,
        peerRole: PeerRole = .player
    ) {
        let cleanCode = roomCode.trimmingCharacters(in: .whitespacesAndNewlines).uppercased()
        guard cleanCode.count == 4 else {
            DispatchQueue.main.async {
                self.uiState.statusError = "Enter a 4-character table room code."
            }
            return
        }
        shouldStayConnected = true
        currentJoinRoomCode = cleanCode
        currentJoinRole = peerRole
        let fallbackName = (peerRole == .mapCam) ? "Map Cam" : Self.defaultGuestName
        currentParticipantName = guestName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? fallbackName : guestName
        currentHeadphoneLabel = headphoneLabel
        pendingAction = { [weak self] in
            guard let self else { return }
            self.sendJson([
                "type": "room:join",
                "roomCode": cleanCode,
                "name": self.currentParticipantName,
                "headphoneLabel": self.currentHeadphoneLabel,
                "peerRole": self.currentJoinRole.rawValue,
            ])
        }
        connectOrReuse(serverOrigin: serverOrigin)
    }

    func joinAsMapCam(serverOrigin: String, roomCode: String, camName: String = "Map Cam") {
        joinTable(
            serverOrigin: serverOrigin,
            roomCode: roomCode,
            guestName: camName,
            headphoneLabel: "Dedicated Map Cam",
            peerRole: .mapCam
        )
    }

    func leaveRoom(closeRoom: Bool = false) {
        shouldStayConnected = false
        pendingAction = nil
        currentJoinRoomCode = nil
        currentJoinRole = .player
        broadcastAccumCount = 0
        jitterBuffer.clear()
        sendJson(["type": "room:leave", "closeRoom": closeRoom])
        closeSocket()
        DispatchQueue.main.async {
            self.uiState = SharedTableUiState(connectionStatus: .ready)
            self.voipSignalingListener?.onRoomClosed()
        }
    }

    func sendOffer(targetPeerId: String, sdp: SessionDescription) {
        sendJson([
            "type": "rtc:offer",
            "targetPeerId": targetPeerId,
            "sdp": ["type": sdp.type.rawValue, "sdp": sdp.sdp],
        ])
    }

    func sendAnswer(targetPeerId: String, sdp: SessionDescription) {
        sendJson([
            "type": "rtc:answer",
            "targetPeerId": targetPeerId,
            "sdp": ["type": sdp.type.rawValue, "sdp": sdp.sdp],
        ])
    }

    func sendIceCandidate(targetPeerId: String, candidate: IceCandidateSpec) {
        sendJson([
            "type": "rtc:ice",
            "targetPeerId": targetPeerId,
            "candidate": [
                "sdpMid": candidate.sdpMid,
                "sdpMLineIndex": candidate.sdpMLineIndex,
                "candidate": candidate.candidate,
            ],
        ])
    }

    func sendPeerRole(_ role: PeerRole, targetPeerId: String?) {
        var payload: [String: Any] = [
            "type": "peer:role",
            "peerRole": role.rawValue,
        ]
        if let targetPeerId, !targetPeerId.isEmpty {
            payload["targetPeerId"] = targetPeerId
        }
        sendJson(payload)
    }

    func sendRoomPermissions(_ permissions: RoomPermissions) {
        sendJson([
            "type": "room:permissions",
            "allowPlayersToDraw": permissions.allowPlayersToDraw,
        ])
    }

    func sendParticipantVoiceState(voipJoined: Bool, audioMuted: Bool, videoEnabled: Bool) {
        guard uiState.room != nil else { return }
        sendJson([
            "type": "participant:update",
            "voipJoined": voipJoined,
            "audioMuted": audioMuted,
            "videoEnabled": videoEnabled,
        ])
    }

    func sendMapCamSharing(_ sharing: Bool) {
        guard uiState.room != nil else { return }
        sendJson([
            "type": "participant:update",
            "mapCamSharing": sharing,
        ])
    }

    func setListenerMuted(_ muted: Bool) {
        if muted { jitterBuffer.clear() }
        DispatchQueue.main.async {
            self.uiState.isListenerMuted = muted
        }
        sendJson([
            "type": "participant:update",
            "isMuted": muted,
        ])
    }

    func updateHostSettings(_ settings: DspSettings, streamingActive: Bool) {
        guard uiState.isHost, uiState.room != nil else { return }
        sendJson([
            "type": "host:settings",
            "lowLatencyMode": settings.processingMode != .deepDenoise,
            "processingMode": settings.processingMode.wireValue,
            "audioFidelityMode": settings.fidelityMode.wireValue,
            "streamCodec": settings.streamCodec.rawValue,
            "streamingActive": streamingActive,
        ])
    }

    func broadcastMonoSamples(
        _ samples: [Float],
        frameCount: Int,
        sampleRate: Int,
        codec: StreamCodec,
        lowLatencyFlag: Bool
    ) {
        guard let ws = webSocketTask, uiState.isHost, uiState.room != nil else { return }
        var offset = 0
        while offset < frameCount {
            let space = 256 - broadcastAccumCount
            let toCopy = min(space, frameCount - offset)
            for i in 0..<toCopy {
                broadcastAccum[broadcastAccumCount + i] = samples[offset + i]
            }
            broadcastAccumCount += toCopy
            offset += toCopy

            if broadcastAccumCount == 256 {
                let packet = SharedTableCodec.encodeFrame(
                    codec: codec,
                    samples: broadcastAccum,
                    frameCount: 256,
                    sampleRate: sampleRate,
                    state: encoderState,
                    lowLatencyFlag: lowLatencyFlag
                )
                ws.send(.data(packet)) { _ in }
                broadcastAccumCount = 0
            }
        }
    }

    private func connectOrReuse(serverOrigin: String) {
        let trimmed = serverOrigin.trimmingCharacters(in: .whitespacesAndNewlines)
        activeServerOrigin = trimmed.isEmpty ? "https://tabletone.ai.studio" : trimmed

        if webSocketTask != nil && uiState.connectionStatus == .connected {
            pendingAction?()
            pendingAction = nil
            return
        }

        closeSocket()
        guard let url = URL(string: toWsUrl(activeServerOrigin)) else {
            DispatchQueue.main.async {
                self.uiState.connectionStatus = .error
                self.uiState.statusError = "Invalid server URL."
            }
            return
        }

        DispatchQueue.main.async {
            self.uiState.connectionStatus = .connecting
            self.uiState.statusError = nil
        }

        let task = urlSession.webSocketTask(with: url)
        webSocketTask = task
        task.resume()
        receiveNext(on: task)
    }

    private func receiveNext(on task: URLSessionWebSocketTask) {
        task.receive { [weak self] result in
            guard let self else { return }
            switch result {
            case .success(let message):
                switch message {
                case .string(let text):
                    self.handleJsonMessage(text)
                case .data(let data):
                    let state = self.uiState
                    if !state.isHost && !state.isListenerMuted,
                       let decoded = SharedTableCodec.decode(data) {
                        let targetJitter: Float = decoded.lowLatencyFlag ? 8.0 : 32.0
                        self.jitterBuffer.pushPacket(
                            samples: decoded.samples,
                            sourceRate: decoded.sampleRate,
                            targetRate: self.localSampleRateProvider(),
                            targetJitterMs: targetJitter
                        )
                    }
                @unknown default:
                    break
                }
                if self.webSocketTask === task {
                    self.receiveNext(on: task)
                }
            case .failure(let error):
                if self.webSocketTask === task {
                    self.handleDisconnect(errorMessage: error.localizedDescription)
                }
            }
        }
    }

    func urlSession(
        _ session: URLSession,
        webSocketTask: URLSessionWebSocketTask,
        didOpenWithProtocol protocol: String?
    ) {
        DispatchQueue.main.async {
            self.uiState.connectionStatus = .connected
            self.uiState.statusError = nil
            self.startPingLoop()
            self.pendingAction?()
            self.pendingAction = nil
        }
    }

    func urlSession(
        _ session: URLSession,
        webSocketTask: URLSessionWebSocketTask,
        didCloseWith closeCode: URLSessionWebSocketTask.CloseCode,
        reason: Data?
    ) {
        handleDisconnect(errorMessage: nil)
    }

    private func handleDisconnect(errorMessage: String?) {
        DispatchQueue.main.async {
            self.pingTimer?.invalidate()
            self.pingTimer = nil
            self.webSocketTask = nil
            self.uiState.connectionStatus = errorMessage != nil ? .error : .disconnected
            self.uiState.statusError = errorMessage

            guard self.shouldStayConnected else { return }
            self.reconnectWorkItem?.cancel()
            let item = DispatchWorkItem { [weak self] in
                guard let self, self.shouldStayConnected else { return }
                let code = self.uiState.room?.roomCode ?? self.currentJoinRoomCode
                if let code, !self.uiState.isHost {
                    self.pendingAction = { [weak self] in
                        guard let self else { return }
                        self.sendJson([
                            "type": "room:join",
                            "roomCode": code,
                            "name": self.currentParticipantName,
                            "headphoneLabel": self.currentHeadphoneLabel,
                            "peerRole": self.currentJoinRole.rawValue,
                        ])
                    }
                }
                self.connectOrReuse(serverOrigin: self.activeServerOrigin)
            }
            self.reconnectWorkItem = item
            DispatchQueue.main.asyncAfter(deadline: .now() + 1.8, execute: item)
        }
    }

    private func handleJsonMessage(_ raw: String) {
        guard let data = raw.data(using: .utf8),
              let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let type = json["type"] as? String else { return }

        DispatchQueue.main.async {
            switch type {
            case "welcome":
                self.uiState.myClientId = json["clientId"] as? String
                let rawIce = json["iceServers"] as? [[String: Any]] ?? []
                let parsedIce: [IceServerSpec] = rawIce.compactMap { item in
                    var urls: [String] = []
                    if let arr = item["urls"] as? [String] {
                        urls = arr
                    } else if let u = item["url"] as? String {
                        urls = [u]
                    }
                    guard !urls.isEmpty else { return nil }
                    return IceServerSpec(
                        urls: urls,
                        username: item["username"] as? String,
                        credential: item["credential"] as? String
                    )
                }
                self.uiState.iceServers = parsedIce
                self.voipSignalingListener?.onIceServersUpdated(parsedIce)

            case "pong":
                if let ts = json["clientTs"] as? Int64, ts > 0 {
                    let nowMs = Int64(Date().timeIntervalSince1970 * 1000)
                    let rtt = max(1, min(9999, Int(nowMs - ts)))
                    self.uiState.rttMs = rtt
                    self.sendJson([
                        "type": "participant:update",
                        "rttMs": rtt,
                    ])
                }

            case "room:state":
                guard let roomObj = json["room"] as? [String: Any] else { return }
                let partsRaw = roomObj["participants"] as? [[String: Any]] ?? []
                let participants = partsRaw.map { p -> SharedTableParticipant in
                    let legacyRole = p["role"] as? String ?? "listener"
                    let muted = p["isMuted"] as? Bool ?? false
                    let resolvedPeerRole: PeerRole = (p["peerRole"] as? String).map { PeerRole.fromWire($0) }
                        ?? (legacyRole == "host" ? .gm : .player)
                    return SharedTableParticipant(
                        id: p["id"] as? String ?? UUID().uuidString,
                        name: p["name"] as? String ?? "Guest",
                        role: legacyRole,
                        headphoneLabel: p["headphoneLabel"] as? String ?? "Headphones",
                        isMuted: muted,
                        rttMs: p["rttMs"] as? Int,
                        peerRole: resolvedPeerRole,
                        voipJoined: p["voipJoined"] as? Bool ?? false,
                        audioMuted: p["audioMuted"] as? Bool ?? muted,
                        videoEnabled: p["videoEnabled"] as? Bool ?? false
                    )
                }
                let permObj = roomObj["permissions"] as? [String: Any]
                let permissions = RoomPermissions(
                    allowPlayersToDraw: permObj?["allowPlayersToDraw"] as? Bool ?? false
                )
                let room = SharedTableRoomState(
                    roomCode: roomObj["roomCode"] as? String ?? "",
                    hostId: roomObj["hostId"] as? String ?? "",
                    hostName: roomObj["hostName"] as? String ?? "",
                    streamCodec: StreamCodec.fromWire(roomObj["streamCodec"] as? String),
                    processingMode: ProcessingMode.fromWire(roomObj["processingMode"] as? String),
                    fidelityMode: AudioFidelityMode.fromWire(roomObj["audioFidelityMode"] as? String),
                    streamingActive: roomObj["streamingActive"] as? Bool ?? false,
                    participants: participants,
                    maxVoipPeers: roomObj["maxVoipPeers"] as? Int ?? 6,
                    voipEnabled: roomObj["voipEnabled"] as? Bool ?? true,
                    permissions: permissions,
                    mapCamPeerId: roomObj["mapCamPeerId"] as? String
                )
                let myId = self.uiState.myClientId
                self.uiState.room = room
                self.uiState.isHost = (myId != nil && myId == room.hostId)
                self.uiState.statusError = nil
                self.voipSignalingListener?.onRoomState(localPeerId: myId, room: room)

            case "peer:left":
                if let peerId = json["peerId"] as? String, !peerId.isEmpty {
                    self.voipSignalingListener?.onPeerLeft(peerId: peerId)
                }

            case "rtc:offer":
                if let fromPeerId = json["fromPeerId"] as? String,
                   let sdpObj = json["sdp"] as? [String: Any],
                   let sdpStr = sdpObj["sdp"] as? String {
                    let sdp = SessionDescription(
                        type: SdpType.fromWire(sdpObj["type"] as? String),
                        sdp: sdpStr
                    )
                    self.voipSignalingListener?.onOfferReceived(fromPeerId: fromPeerId, sdp: sdp)
                }

            case "rtc:answer":
                if let fromPeerId = json["fromPeerId"] as? String,
                   let sdpObj = json["sdp"] as? [String: Any],
                   let sdpStr = sdpObj["sdp"] as? String {
                    let sdp = SessionDescription(
                        type: SdpType.fromWire(sdpObj["type"] as? String),
                        sdp: sdpStr
                    )
                    self.voipSignalingListener?.onAnswerReceived(fromPeerId: fromPeerId, sdp: sdp)
                }

            case "rtc:ice":
                if let fromPeerId = json["fromPeerId"] as? String,
                   let candObj = json["candidate"] as? [String: Any],
                   let cand = candObj["candidate"] as? String {
                    let ice = IceCandidateSpec(
                        sdpMid: candObj["sdpMid"] as? String ?? "0",
                        sdpMLineIndex: candObj["sdpMLineIndex"] as? Int ?? 0,
                        candidate: cand
                    )
                    self.voipSignalingListener?.onIceCandidateReceived(fromPeerId: fromPeerId, candidate: ice)
                }

            case "room:error":
                self.uiState.statusError = json["message"] as? String ?? "Shared Table error"

            case "room:closed":
                let reason = json["reason"] as? String ?? "Host ended the Shared Table session."
                self.shouldStayConnected = false
                self.jitterBuffer.clear()
                self.uiState = SharedTableUiState(
                    connectionStatus: .ready,
                    statusError: reason,
                    iceServers: self.uiState.iceServers
                )
                self.voipSignalingListener?.onRoomClosed()

            default:
                break
            }
        }
    }

    private func startPingLoop() {
        pingTimer?.invalidate()
        pingTimer = Timer.scheduledTimer(withTimeInterval: 4.0, repeats: true) { [weak self] _ in
            guard let self, self.webSocketTask != nil else { return }
            let nowMs = Int64(Date().timeIntervalSince1970 * 1000)
            self.sendJson([
                "type": "ping",
                "clientTs": nowMs,
            ])
        }
    }

    private func sendJson(_ dict: [String: Any]) {
        guard let ws = webSocketTask,
              let data = try? JSONSerialization.data(withJSONObject: dict),
              let text = String(data: data, encoding: .utf8) else { return }
        ws.send(.string(text)) { _ in }
    }

    private func closeSocket() {
        pingTimer?.invalidate()
        pingTimer = nil
        reconnectWorkItem?.cancel()
        webSocketTask?.cancel(with: .normalClosure, reason: nil)
        webSocketTask = nil
    }

    private func toWsUrl(_ origin: String) -> String {
        var clean = origin
        while clean.hasSuffix("/") { clean.removeLast() }
        if clean.hasPrefix("https://") {
            clean = "wss://" + clean.dropFirst("https://".count)
        } else if clean.hasPrefix("http://") {
            clean = "ws://" + clean.dropFirst("http://".count)
        } else if !clean.hasPrefix("wss://") && !clean.hasPrefix("ws://") {
            clean = "wss://" + clean
        }
        return clean + "/ws-table"
    }
}
