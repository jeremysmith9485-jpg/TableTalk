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

final class SharedTableClient: NSObject, ObservableObject, URLSessionWebSocketDelegate {
    @Published private(set) var uiState = SharedTableUiState()

    private let jitterBuffer: RemoteJitterBuffer
    private let localSampleRateProvider: () -> Int

    private var urlSession: URLSession!
    private var webSocketTask: URLSessionWebSocketTask?
    private var pingTimer: Timer?
    private var reconnectWorkItem: DispatchWorkItem?

    private let encoderState = SharedTableCodec.EncoderState()
    private var broadcastAccum = [Float](repeating: 0, count: 256)
    private var broadcastAccumCount = 0

    private var activeServerOrigin: String = "https://tabletone.ai.studio"
    private var pendingAction: (() -> Void)?
    private var currentJoinRoomCode: String?
    private var currentParticipantName: String = "iPhone Guest"
    private var currentHeadphoneLabel: String = "Headphones"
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
        currentParticipantName = hostName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? "iPhone Host" : hostName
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
        headphoneLabel: String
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
        currentParticipantName = guestName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? "iPhone Guest" : guestName
        currentHeadphoneLabel = headphoneLabel
        pendingAction = { [weak self] in
            guard let self else { return }
            self.sendJson([
                "type": "room:join",
                "roomCode": cleanCode,
                "name": self.currentParticipantName,
                "headphoneLabel": self.currentHeadphoneLabel,
            ])
        }
        connectOrReuse(serverOrigin: serverOrigin)
    }

    func leaveRoom() {
        shouldStayConnected = false
        pendingAction = nil
        currentJoinRoomCode = nil
        broadcastAccumCount = 0
        jitterBuffer.clear()
        sendJson(["type": "room:leave"])
        closeSocket()
        DispatchQueue.main.async {
            self.uiState = SharedTableUiState(connectionStatus: .ready)
        }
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
                let participants = partsRaw.map { p in
                    SharedTableParticipant(
                        id: p["id"] as? String ?? UUID().uuidString,
                        name: p["name"] as? String ?? "Guest",
                        role: p["role"] as? String ?? "listener",
                        headphoneLabel: p["headphoneLabel"] as? String ?? "Headphones",
                        isMuted: p["isMuted"] as? Bool ?? false,
                        rttMs: p["rttMs"] as? Int
                    )
                }
                let room = SharedTableRoomState(
                    roomCode: roomObj["roomCode"] as? String ?? "",
                    hostId: roomObj["hostId"] as? String ?? "",
                    hostName: roomObj["hostName"] as? String ?? "",
                    streamCodec: StreamCodec.fromWire(roomObj["streamCodec"] as? String),
                    processingMode: ProcessingMode.fromWire(roomObj["processingMode"] as? String),
                    fidelityMode: AudioFidelityMode.fromWire(roomObj["audioFidelityMode"] as? String),
                    streamingActive: roomObj["streamingActive"] as? Bool ?? false,
                    participants: participants
                )
                let myId = self.uiState.myClientId
                self.uiState.room = room
                self.uiState.isHost = (myId != nil && myId == room.hostId)
                self.uiState.statusError = nil

            case "room:error":
                self.uiState.statusError = json["message"] as? String ?? "Shared Table error"

            case "room:closed":
                let reason = json["reason"] as? String ?? "Host ended the Shared Table session."
                self.shouldStayConnected = false
                self.jitterBuffer.clear()
                self.uiState = SharedTableUiState(connectionStatus: .ready, statusError: reason)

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
