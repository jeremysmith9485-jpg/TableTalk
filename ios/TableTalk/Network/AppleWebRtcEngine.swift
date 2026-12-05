import Foundation
import WebRTC

/// Full-duplex Apple (iOS & macOS) WebRTC Opus engine powered by `stasel/WebRTC` and
/// [TableTalkRtcAudioDevice], keeping `CoreAudioEngine` / `MacCoreAudioEngine` in sole charge
/// of hardware mic/speaker streams, route-aware `TableTalkAec`, and Headphone ANC.
final class AppleWebRtcEngine: NSObject, RtcPeerEngineFactory {
    private static var sslInitialized = false
    private static let sslLock = NSLock()

    var onPeerAudioLevel: ((String, Float) -> Void)?

    #if os(iOS)
    private let audioDevice: TableTalkRtcAudioDevice
    #endif
    private let factory: RTCPeerConnectionFactory
    private let sharedAudioSource: RTCAudioSource
    private let signalQueue = DispatchQueue(label: "com.tabletalk.voip.signal")

    init(
        popNearEndTx: @escaping (UnsafeMutablePointer<Float>, UInt32) -> UInt32,
        pushFarEndRx: @escaping (UnsafePointer<Float>, UInt32) -> UInt32
    ) {
        Self.sslLock.lock()
        if !Self.sslInitialized {
            RTCInitializeSSL()
            Self.sslInitialized = true
        }
        Self.sslLock.unlock()

        let encoderFactory = RTCDefaultVideoEncoderFactory()
        let decoderFactory = RTCDefaultVideoDecoderFactory()
        #if os(iOS)
        let device = TableTalkRtcAudioDevice(popNearEndTx: popNearEndTx, pushFarEndRx: pushFarEndRx)
        self.audioDevice = device
        let pcFactory = RTCPeerConnectionFactory(
            encoderFactory: encoderFactory,
            decoderFactory: decoderFactory,
            audioDevice: device
        )
        #else
        let pcFactory = RTCPeerConnectionFactory(
            encoderFactory: encoderFactory,
            decoderFactory: decoderFactory
        )
        #endif
        self.factory = pcFactory

        let audioConstraints = RTCMediaConstraints(
            mandatoryConstraints: [
                "googEchoCancellation": kRTCMediaConstraintsValueFalse,
                "googAutoGainControl": kRTCMediaConstraintsValueFalse,
                "googNoiseSuppression": kRTCMediaConstraintsValueFalse,
                "googHighpassFilter": kRTCMediaConstraintsValueFalse,
                "googTypingNoiseDetection": kRTCMediaConstraintsValueFalse
            ],
            optionalConstraints: nil
        )
        self.sharedAudioSource = pcFactory.audioSource(with: audioConstraints)
        super.init()
    }

    func createSession(
        peerId: String,
        iceServers: [IceServerSpec],
        listener: RtcPeerSessionListener
    ) -> RtcPeerSession {
        AppleRtcPeerSession(
            peerId: peerId,
            iceServers: iceServers,
            listener: listener,
            factory: factory,
            sharedAudioSource: sharedAudioSource,
            signalQueue: signalQueue,
            onPeerAudioLevel: { [weak self] id, db in
                self?.onPeerAudioLevel?(id, db)
            }
        )
    }

    deinit {
        #if os(iOS)
        _ = audioDevice.terminateDevice()
        #endif
    }
}

private final class AppleRtcPeerSession: NSObject, RtcPeerSession, RTCPeerConnectionDelegate {
    private let peerId: String
    private weak var listener: RtcPeerSessionListener?
    private let signalQueue: DispatchQueue
    private let onPeerAudioLevel: (String, Float) -> Void

    private var peerConnection: RTCPeerConnection?
    private let localAudioTrack: RTCAudioTrack
    private var remoteAudioTrack: RTCAudioTrack?
    private var remoteAudioReceiver: RTCRtpReceiver?

    private let lock = NSLock()
    private var closed = false
    private var initialized = false
    private var pendingIceRestart = false
    private var allowReceiveAudio = true
    private var receiveGain: Float = 1.0
    private var statsTimer: DispatchSourceTimer?

    init(
        peerId: String,
        iceServers: [IceServerSpec],
        listener: RtcPeerSessionListener,
        factory: RTCPeerConnectionFactory,
        sharedAudioSource: RTCAudioSource,
        signalQueue: DispatchQueue,
        onPeerAudioLevel: @escaping (String, Float) -> Void
    ) {
        self.peerId = peerId
        self.listener = listener
        self.signalQueue = signalQueue
        self.onPeerAudioLevel = onPeerAudioLevel
        self.localAudioTrack = factory.audioTrack(with: sharedAudioSource, trackId: "tabletalk-mic-\(peerId)")
        super.init()

        let rtcServers: [RTCIceServer] = iceServers.compactMap { spec in
            guard !spec.urls.isEmpty else { return nil }
            return RTCIceServer(urlStrings: spec.urls, username: spec.username, credential: spec.credential)
        }
        let config = RTCConfiguration()
        config.iceServers = rtcServers
        config.sdpSemantics = .unifiedPlan
        config.continualGatheringPolicy = .gatherContinually

        let constraints = RTCMediaConstraints(mandatoryConstraints: nil, optionalConstraints: nil)
        let pc = factory.peerConnection(with: config, constraints: constraints, delegate: self)
        self.peerConnection = pc
        _ = pc?.add(localAudioTrack, streamIds: ["tabletalk-voip"])

        lock.lock()
        initialized = true
        lock.unlock()
    }

    deinit {
        close()
    }

    func configureMedia(sendAudio: Bool, receiveAudio: Bool, sendVideo: Bool) {
        lock.lock()
        let isClosed = closed
        allowReceiveAudio = receiveAudio
        let gain = receiveGain
        let remoteTrack = remoteAudioTrack
        lock.unlock()
        if isClosed { return }

        localAudioTrack.isEnabled = sendAudio
        remoteTrack?.isEnabled = receiveAudio
        remoteTrack?.source.volume = receiveAudio ? Double(gain) : 0.0
    }

    func createOffer() -> SessionDescription? {
        guard let pc = activePeerConnection() else { return nil }
        lock.lock()
        let restart = pendingIceRestart
        pendingIceRestart = false
        lock.unlock()

        var mandatory: [String: String] = [
            kRTCMediaConstraintsOfferToReceiveAudio: kRTCMediaConstraintsValueTrue,
            kRTCMediaConstraintsOfferToReceiveVideo: kRTCMediaConstraintsValueFalse
        ]
        if restart {
            mandatory[kRTCMediaConstraintsIceRestart] = kRTCMediaConstraintsValueTrue
        }
        let constraints = RTCMediaConstraints(mandatoryConstraints: mandatory, optionalConstraints: nil)
        let sem = DispatchSemaphore(value: 0)
        var result: SessionDescription?
        pc.offer(for: constraints) { sdp, _ in
            if let sdp {
                let t: SdpType = (sdp.type == .answer) ? .answer : .offer
                result = SessionDescription(type: t, sdp: sdp.sdp)
            }
            sem.signal()
        }
        _ = sem.wait(timeout: .now() + 3.0)
        return result
    }

    func createAnswer() -> SessionDescription? {
        guard let pc = activePeerConnection() else { return nil }
        let constraints = RTCMediaConstraints(
            mandatoryConstraints: [
                kRTCMediaConstraintsOfferToReceiveAudio: kRTCMediaConstraintsValueTrue,
                kRTCMediaConstraintsOfferToReceiveVideo: kRTCMediaConstraintsValueFalse
            ],
            optionalConstraints: nil
        )
        let sem = DispatchSemaphore(value: 0)
        var result: SessionDescription?
        pc.answer(for: constraints) { sdp, _ in
            if let sdp {
                let t: SdpType = (sdp.type == .answer) ? .answer : .offer
                result = SessionDescription(type: t, sdp: sdp.sdp)
            }
            sem.signal()
        }
        _ = sem.wait(timeout: .now() + 3.0)
        return result
    }

    func setLocalDescription(_ sdp: SessionDescription) {
        guard let pc = activePeerConnection() else { return }
        let rtcType: RTCSdpType = (sdp.type == .answer) ? .answer : .offer
        let rtcSdp = RTCSessionDescription(type: rtcType, sdp: sdp.sdp)
        let sem = DispatchSemaphore(value: 0)
        pc.setLocalDescription(rtcSdp) { _ in sem.signal() }
        _ = sem.wait(timeout: .now() + 3.0)
    }

    func setRemoteDescription(_ sdp: SessionDescription) {
        guard let pc = activePeerConnection() else { return }
        let rtcType: RTCSdpType = (sdp.type == .answer) ? .answer : .offer
        let rtcSdp = RTCSessionDescription(type: rtcType, sdp: sdp.sdp)
        let sem = DispatchSemaphore(value: 0)
        pc.setRemoteDescription(rtcSdp) { _ in sem.signal() }
        _ = sem.wait(timeout: .now() + 3.0)
    }

    func rollbackLocalDescription() {
        guard let pc = activePeerConnection() else { return }
        let rollback = RTCSessionDescription(type: .rollback, sdp: "")
        let sem = DispatchSemaphore(value: 0)
        pc.setLocalDescription(rollback) { _ in sem.signal() }
        _ = sem.wait(timeout: .now() + 3.0)
    }

    func addIceCandidate(_ candidate: IceCandidateSpec) {
        guard let pc = activePeerConnection() else { return }
        let rtcCandidate = RTCIceCandidate(
            sdp: candidate.candidate,
            sdpMLineIndex: Int32(candidate.sdpMLineIndex),
            sdpMid: candidate.sdpMid
        )
        pc.add(rtcCandidate) { _ in }
    }

    func setReceiveAudioGain(_ gain: Float) {
        let clamped = max(0.0, min(2.0, gain))
        lock.lock()
        receiveGain = clamped
        let allow = allowReceiveAudio
        let track = remoteAudioTrack
        lock.unlock()
        track?.source.volume = allow ? Double(clamped) : 0.0
    }

    func restartIce() {
        guard let pc = activePeerConnection() else { return }
        lock.lock()
        pendingIceRestart = true
        lock.unlock()
        pc.restartIce()
    }

    func close() {
        lock.lock()
        if closed {
            lock.unlock()
            return
        }
        closed = true
        let timer = statsTimer
        statsTimer = nil
        let pc = peerConnection
        peerConnection = nil
        remoteAudioTrack = nil
        remoteAudioReceiver = nil
        lock.unlock()

        timer?.cancel()
        pc?.close()
    }

    // MARK: - RTCPeerConnectionDelegate

    func peerConnection(_ peerConnection: RTCPeerConnection, didChange stateChanged: RTCSignalingState) {}

    func peerConnection(_ peerConnection: RTCPeerConnection, didAdd stream: RTCMediaStream) {
        if let audio = stream.audioTracks.first {
            attachRemoteAudioTrack(audio, receiver: nil)
        }
    }

    func peerConnection(_ peerConnection: RTCPeerConnection, didRemove stream: RTCMediaStream) {}

    func peerConnectionShouldNegotiate(_ peerConnection: RTCPeerConnection) {
        lock.lock()
        let ok = !closed && initialized
        lock.unlock()
        guard ok else { return }
        let id = peerId
        signalQueue.async { [weak self] in
            self?.listener?.onNegotiationNeeded(peerId: id)
        }
    }

    func peerConnection(_ peerConnection: RTCPeerConnection, didChange newState: RTCIceConnectionState) {}

    func peerConnection(_ peerConnection: RTCPeerConnection, didChange newState: RTCPeerConnectionState) {
        lock.lock()
        let isClosed = closed
        lock.unlock()
        if isClosed { return }

        let mapped: PeerConnectionState
        switch newState {
        case .new: mapped = .new
        case .connecting: mapped = .connecting
        case .connected: mapped = .connected
        case .disconnected: mapped = .disconnected
        case .failed: mapped = .failed
        case .closed: mapped = .closed
        @unknown default: mapped = .connecting
        }

        if mapped == .connected {
            startStatsMetering()
        } else if mapped == .closed || mapped == .failed {
            stopStatsMetering()
        }

        let id = peerId
        signalQueue.async { [weak self] in
            self?.listener?.onConnectionStateChanged(peerId: id, state: mapped)
        }
    }

    func peerConnection(_ peerConnection: RTCPeerConnection, didChange newState: RTCIceGatheringState) {}

    func peerConnection(_ peerConnection: RTCPeerConnection, didGenerate candidate: RTCIceCandidate) {
        lock.lock()
        let isClosed = closed
        lock.unlock()
        if isClosed { return }

        let spec = IceCandidateSpec(
            sdpMid: candidate.sdpMid ?? "0",
            sdpMLineIndex: Int(candidate.sdpMLineIndex),
            candidate: candidate.sdp
        )
        let id = peerId
        signalQueue.async { [weak self] in
            self?.listener?.onLocalIceCandidate(peerId: id, candidate: spec)
        }
    }

    func peerConnection(_ peerConnection: RTCPeerConnection, didRemove candidates: [RTCIceCandidate]) {}

    func peerConnection(_ peerConnection: RTCPeerConnection, didOpen dataChannel: RTCDataChannel) {}

    func peerConnection(_ peerConnection: RTCPeerConnection, didStartReceivingOn transceiver: RTCRtpTransceiver) {
        if let audio = transceiver.receiver.track as? RTCAudioTrack {
            attachRemoteAudioTrack(audio, receiver: transceiver.receiver)
        }
    }

    func peerConnection(_ peerConnection: RTCPeerConnection, didAdd rtpReceiver: RTCRtpReceiver, streams mediaStreams: [RTCMediaStream]) {
        if let audio = rtpReceiver.track as? RTCAudioTrack {
            attachRemoteAudioTrack(audio, receiver: rtpReceiver)
        }
    }

    private func attachRemoteAudioTrack(_ track: RTCAudioTrack, receiver: RTCRtpReceiver?) {
        lock.lock()
        if closed {
            lock.unlock()
            return
        }
        remoteAudioTrack = track
        if let receiver {
            remoteAudioReceiver = receiver
        }
        let allow = allowReceiveAudio
        let gain = receiveGain
        lock.unlock()

        track.isEnabled = allow
        track.source.volume = allow ? Double(gain) : 0.0
    }

    private func startStatsMetering() {
        lock.lock()
        if closed || statsTimer != nil {
            lock.unlock()
            return
        }
        let timer = DispatchSource.makeTimerSource(queue: signalQueue)
        timer.schedule(deadline: .now() + .milliseconds(120), repeating: .milliseconds(120))
        timer.setEventHandler { [weak self] in
            self?.pollAudioLevelStats()
        }
        statsTimer = timer
        lock.unlock()
        timer.resume()
    }

    private func stopStatsMetering() {
        lock.lock()
        let timer = statsTimer
        statsTimer = nil
        lock.unlock()
        timer?.cancel()
    }

    private func pollAudioLevelStats() {
        lock.lock()
        let pc = peerConnection
        let recv = remoteAudioReceiver
        let isClosed = closed
        lock.unlock()
        guard !isClosed, let pc, let recv else { return }

        pc.statistics(for: recv) { [weak self] report in
            guard let self else { return }
            var bestLevel: Double = 0.0
            for stat in report.statistics.values where stat.type == "inbound-rtp" || stat.type == "media-source" {
                if let level = (stat.values["audioLevel"] as? NSNumber)?.doubleValue {
                    bestLevel = max(bestLevel, level)
                }
            }
            let db = Float(max(-85.0, min(0.0, 20.0 * log10(bestLevel + 1e-5))))
            self.onPeerAudioLevel(self.peerId, db)
        }
    }

    private func activePeerConnection() -> RTCPeerConnection? {
        lock.lock()
        defer { lock.unlock() }
        return closed ? nil : peerConnection
    }
}
