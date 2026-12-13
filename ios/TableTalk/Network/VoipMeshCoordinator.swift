import Combine
import Foundation

protocol VoipSignalingListener: AnyObject {
    func onIceServersUpdated(_ iceServers: [IceServerSpec])
    func onRoomState(localPeerId: String?, room: SharedTableRoomState)
    func onPeerLeft(peerId: String)
    func onRoomClosed()
    func onOfferReceived(fromPeerId: String, sdp: SessionDescription)
    func onAnswerReceived(fromPeerId: String, sdp: SessionDescription)
    func onIceCandidateReceived(fromPeerId: String, candidate: IceCandidateSpec)
}

protocol VoipSignalingTransport: AnyObject {
    func sendOffer(targetPeerId: String, sdp: SessionDescription)
    func sendAnswer(targetPeerId: String, sdp: SessionDescription)
    func sendIceCandidate(targetPeerId: String, candidate: IceCandidateSpec)
    func sendPeerRole(_ role: PeerRole, targetPeerId: String?)
    func sendRoomPermissions(_ permissions: RoomPermissions)
    func sendParticipantVoiceState(voipJoined: Bool, audioMuted: Bool, videoEnabled: Bool)
    func sendMapCamSharing(_ sharing: Bool)
}

extension VoipSignalingTransport {
    func sendMapCamSharing(_ sharing: Bool) {}
}

protocol RtcPeerSessionListener: AnyObject {
    func onLocalIceCandidate(peerId: String, candidate: IceCandidateSpec)
    func onConnectionStateChanged(peerId: String, state: PeerConnectionState)
    func onNegotiationNeeded(peerId: String)
    func onDataChannelOpen(peerId: String, channelLabel: String)
    func onDataChannelMessage(peerId: String, channelLabel: String, payload: String)
}

protocol VoipDataChannelListener: AnyObject {
    func onDataChannelOpen(peerId: String, channelLabel: String)
    func onDataChannelMessage(peerId: String, channelLabel: String, payload: String)
    func onPeerDisconnected(peerId: String)
}

protocol MapDataChannelTransport: AnyObject {
    @discardableResult
    func sendDataToPeer(peerId: String, channelLabel: String, payload: String) -> Bool
    @discardableResult
    func broadcastData(channelLabel: String, payload: String) -> Int
}

protocol RtcPeerSession: AnyObject {
    func configureMedia(sendAudio: Bool, receiveAudio: Bool, sendVideo: Bool)
    func applyVideoEncodingProfile(tier: VideoQualityTier, active: Bool)
    func applyMapVideoProfile(active: Bool, maxFps: Int, maxBitrateBps: Int)
    func sendDataChannelMessage(channelLabel: String, payload: String) -> Bool
    func isDataChannelOpen(channelLabel: String) -> Bool
    func createOffer() -> SessionDescription?
    func createAnswer() -> SessionDescription?
    func setLocalDescription(_ sdp: SessionDescription)
    func setRemoteDescription(_ sdp: SessionDescription)
    func rollbackLocalDescription()
    func addIceCandidate(_ candidate: IceCandidateSpec)
    func setReceiveAudioGain(_ gain: Float)
    func restartIce()
    func close()
}

extension RtcPeerSession {
    func applyVideoEncodingProfile(tier: VideoQualityTier, active: Bool) {}
    func applyMapVideoProfile(active: Bool, maxFps: Int, maxBitrateBps: Int) {}
    func sendDataChannelMessage(channelLabel: String, payload: String) -> Bool { false }
    func isDataChannelOpen(channelLabel: String) -> Bool { false }
}

protocol RtcPeerEngineFactory: AnyObject {
    func createSession(
        peerId: String,
        iceServers: [IceServerSpec],
        listener: RtcPeerSessionListener
    ) -> RtcPeerSession
}

/// Swift mirror of `VoipMeshCoordinator.kt`: manages a 2-6 peer WebRTC mesh with
/// W3C Perfect Negotiation (`isPolite = localPeerId < remotePeerId`), early ICE queueing,
/// automatic ICE restart recovery, speaking hysteresis, and Dedicated `map_cam` rules.
final class VoipMeshCoordinator: ObservableObject, VoipSignalingListener, MapDataChannelTransport {
    static let maxTotalVoipPeers = 6
    static let maxRemoteVoicePeers = maxTotalVoipPeers - 1
    static let maxIceRestartAttempts = 3
    static let mapEphemeralChannel = "map-ephemeral"
    static let mapStateChannel = "map-state"
    private static let speakOnThresholdDb: Float = -48.0
    private static let speakOffThresholdDb: Float = -54.0

    weak var dataChannelListener: VoipDataChannelListener?

    private final class PeerSlot {
        let session: RtcPeerSession
        var displayName: String
        var role: PeerRole
        var connectionState: PeerConnectionState = .new
        var signalingState: SignalingState = .stable
        var makingOffer = false
        var ignoreOffer = false
        var hasRemoteDescription = false
        var pendingRemoteIce: [IceCandidateSpec] = []
        var sendAudio = true
        var receiveAudio = true
        var sendVideo = false
        var localMuted = false
        var remoteAudioMuted = false
        var remoteVideoEnabled = false
        var volumeGain: Float = 1.0
        var rmsDb: Float = -85.0
        var isSpeaking = false
        var iceRestartCount = 0

        init(session: RtcPeerSession, displayName: String, role: PeerRole, remoteAudioMuted: Bool, remoteVideoEnabled: Bool) {
            self.session = session
            self.displayName = displayName
            self.role = role
            self.remoteAudioMuted = remoteAudioMuted
            self.remoteVideoEnabled = remoteVideoEnabled
        }
    }

    private final class SessionAdapter: RtcPeerSessionListener {
        weak var owner: VoipMeshCoordinator?
        init(owner: VoipMeshCoordinator) { self.owner = owner }

        func onLocalIceCandidate(peerId: String, candidate: IceCandidateSpec) {
            owner?.signaling.sendIceCandidate(targetPeerId: peerId, candidate: candidate)
        }

        func onConnectionStateChanged(peerId: String, state: PeerConnectionState) {
            owner?.handleConnectionStateChanged(peerId: peerId, state: state)
        }

        func onNegotiationNeeded(peerId: String) {
            owner?.initiateOffer(peerId: peerId)
        }

        func onDataChannelOpen(peerId: String, channelLabel: String) {
            owner?.dataChannelListener?.onDataChannelOpen(peerId: peerId, channelLabel: channelLabel)
        }

        func onDataChannelMessage(peerId: String, channelLabel: String, payload: String) {
            owner?.dataChannelListener?.onDataChannelMessage(peerId: peerId, channelLabel: channelLabel, payload: payload)
        }
    }

    @Published private(set) var state = VoipMeshUiState()

    private let signaling: VoipSignalingTransport
    private let engineFactory: RtcPeerEngineFactory
    private let lock = NSRecursiveLock()
    private var peerSlots: [String: PeerSlot] = [:]

    private var iceServers: [IceServerSpec] = []
    private var localPeerId: String?
    private var currentRoom: SharedTableRoomState?
    private var inVoiceCall = false
    private var localRole: PeerRole = .player
    private var localMicMuted = false
    private var audioOnlySaver = false
    private var localCameraEnabled = false
    private var mapCamSharing = false
    private var mapSyncActive = false
    private var mapTargetFps = 20
    private let adaptiveVideo = AdaptiveVideoController()

    func setMapSyncActive(_ active: Bool) {
        lock.lock()
        if mapSyncActive == active {
            lock.unlock()
            return
        }
        mapSyncActive = active
        let toNegotiate = reconcileSessionsLocked()
        updateMediaConfigsLocked()
        emitStateLocked()
        lock.unlock()

        for peerId in toNegotiate {
            initiateOffer(peerId: peerId)
        }
    }

    @discardableResult
    func sendDataToPeer(peerId: String, channelLabel: String, payload: String) -> Bool {
        lock.lock()
        let session = peerSlots[peerId]?.session
        lock.unlock()
        guard let session else { return false }
        return session.sendDataChannelMessage(channelLabel: channelLabel, payload: payload)
    }

    @discardableResult
    func broadcastData(channelLabel: String, payload: String) -> Int {
        lock.lock()
        let sessions = peerSlots.values.map { $0.session }
        lock.unlock()
        var count = 0
        for session in sessions {
            if session.sendDataChannelMessage(channelLabel: channelLabel, payload: payload) {
                count += 1
            }
        }
        return count
    }

    init(signaling: VoipSignalingTransport, engineFactory: RtcPeerEngineFactory) {
        self.signaling = signaling
        self.engineFactory = engineFactory
    }

    func joinVoiceCall(startMuted: Bool? = nil) {
        lock.lock()
        if localRole == .mapCam {
            inVoiceCall = false
            localMicMuted = true
            lock.unlock()
            return
        }
        inVoiceCall = true
        if let startMuted {
            localMicMuted = startMuted
        }
        let toNegotiate = reconcileSessionsLocked()
        let shouldPublish = currentRoom != nil
        let micMuted = localMicMuted
        let videoOn = localCameraEnabled && !audioOnlySaver && adaptiveVideo.currentDecision().videoActive
        emitStateLocked()
        lock.unlock()

        if shouldPublish {
            signaling.sendParticipantVoiceState(voipJoined: true, audioMuted: micMuted, videoEnabled: videoOn)
        }
        for peerId in toNegotiate {
            initiateOffer(peerId: peerId)
        }
    }

    func leaveVoiceCall() {
        lock.lock()
        inVoiceCall = false
        let toNegotiate = reconcileSessionsLocked()
        let shouldPublish = currentRoom != nil
        let micMuted = localMicMuted || localRole == .mapCam
        let videoOn = (localRole == .mapCam) || mapCamSharing
        emitStateLocked()
        lock.unlock()

        if shouldPublish {
            signaling.sendParticipantVoiceState(voipJoined: false, audioMuted: micMuted, videoEnabled: videoOn)
        }
        for peerId in toNegotiate {
            initiateOffer(peerId: peerId)
        }
    }

    func setLocalMicMuted(_ muted: Bool) {
        lock.lock()
        localMicMuted = (localRole == .mapCam) ? true : muted
        updateMediaConfigsLocked()
        let effectiveMuted = localMicMuted
        let hasRoom = currentRoom != nil
        let joined = inVoiceCall && localRole != .mapCam
        let videoOn = (localRole == .mapCam) ||
            (inVoiceCall && localCameraEnabled && !audioOnlySaver && adaptiveVideo.currentDecision().videoActive)
        emitStateLocked()
        lock.unlock()

        if hasRoom {
            signaling.sendParticipantVoiceState(voipJoined: joined, audioMuted: effectiveMuted, videoEnabled: videoOn)
        }
    }

    func setAudioOnlySaver(_ enabled: Bool) {
        lock.lock()
        audioOnlySaver = enabled
        adaptiveVideo.setAudioOnlySaver(enabled)
        updateMediaConfigsLocked()
        let hasRoom = currentRoom != nil
        let joined = inVoiceCall && localRole != .mapCam
        let muted = localMicMuted || localRole == .mapCam
        let videoOn = (localRole == .mapCam) ||
            (inVoiceCall && localCameraEnabled && !audioOnlySaver && adaptiveVideo.currentDecision().videoActive)
        emitStateLocked()
        lock.unlock()

        if hasRoom {
            signaling.sendParticipantVoiceState(voipJoined: joined, audioMuted: muted, videoEnabled: videoOn)
        }
    }

    func setLocalCameraEnabled(_ enabled: Bool) {
        lock.lock()
        localCameraEnabled = (localRole == .mapCam) ? false : enabled
        updateMediaConfigsLocked()
        let hasRoom = currentRoom != nil
        let joined = inVoiceCall && localRole != .mapCam
        let muted = localMicMuted || localRole == .mapCam
        let videoOn = (localRole == .mapCam) ||
            (inVoiceCall && localCameraEnabled && !audioOnlySaver && adaptiveVideo.currentDecision().videoActive)
        emitStateLocked()
        lock.unlock()

        if hasRoom {
            signaling.sendParticipantVoiceState(voipJoined: joined, audioMuted: muted, videoEnabled: videoOn)
        }
    }

    func setMapCamSharing(_ enabled: Bool, targetFps: Int? = nil) {
        lock.lock()
        mapCamSharing = enabled
        if let targetFps {
            mapTargetFps = max(15, min(24, targetFps))
        }
        if let myId = localPeerId, var room = currentRoom {
            if enabled {
                room.mapCamPeerId = myId
            } else if room.mapCamPeerId == myId && localRole != .mapCam {
                room.mapCamPeerId = nil
            }
            currentRoom = room
        }
        let toNegotiate = reconcileSessionsLocked()
        updateMediaConfigsLocked()
        let hasRoom = currentRoom != nil
        let joined = inVoiceCall && localRole != .mapCam
        let muted = localMicMuted || localRole == .mapCam
        let videoOn = (localRole == .mapCam) || mapCamSharing ||
            (inVoiceCall && localCameraEnabled && !audioOnlySaver && adaptiveVideo.currentDecision().videoActive)
        emitStateLocked()
        lock.unlock()

        if hasRoom {
            signaling.sendMapCamSharing(enabled)
            signaling.sendParticipantVoiceState(voipJoined: joined, audioMuted: muted, videoEnabled: videoOn)
        }
        for peerId in toNegotiate {
            initiateOffer(peerId: peerId)
        }
    }

    func setMapTargetFps(_ targetFps: Int) {
        lock.lock()
        mapTargetFps = max(15, min(24, targetFps))
        updateMediaConfigsLocked()
        emitStateLocked()
        lock.unlock()
    }

    @discardableResult
    func reportNetworkQuality(_ sample: NetworkQualitySample) -> AdaptiveVideoDecision {
        lock.lock()
        let decision = adaptiveVideo.evaluate(sample)
        updateMediaConfigsLocked()
        let hasRoom = currentRoom != nil
        let joined = inVoiceCall && localRole != .mapCam
        let muted = localMicMuted || localRole == .mapCam
        let videoOn = (localRole == .mapCam) ||
            (inVoiceCall && localCameraEnabled && !audioOnlySaver && decision.videoActive)
        emitStateLocked()
        lock.unlock()

        if hasRoom {
            signaling.sendParticipantVoiceState(voipJoined: joined, audioMuted: muted, videoEnabled: videoOn)
        }
        return decision
    }

    func setPeerVolume(peerId: String, gain: Float) {
        let clamped = max(0.0, min(2.0, gain))
        lock.lock()
        if let slot = peerSlots[peerId] {
            slot.volumeGain = clamped
            slot.session.setReceiveAudioGain((slot.localMuted || !slot.receiveAudio) ? 0.0 : clamped)
            emitStateLocked()
        }
        lock.unlock()
    }

    func setPeerLocalMuted(peerId: String, muted: Bool) {
        lock.lock()
        if let slot = peerSlots[peerId] {
            slot.localMuted = muted
            slot.session.setReceiveAudioGain((muted || !slot.receiveAudio) ? 0.0 : slot.volumeGain)
            emitStateLocked()
        }
        lock.unlock()
    }

    func updatePeerAudioLevel(peerId: String, rmsDb: Float) {
        lock.lock()
        if let slot = peerSlots[peerId] {
            slot.rmsDb = rmsDb
            if slot.localMuted || !slot.receiveAudio || slot.remoteAudioMuted {
                slot.isSpeaking = false
            } else if slot.isSpeaking {
                slot.isSpeaking = rmsDb >= Self.speakOffThresholdDb
            } else {
                slot.isSpeaking = rmsDb >= Self.speakOnThresholdDb
            }
            emitStateLocked()
        }
        lock.unlock()
    }

    func setRoomPermissions(_ permissions: RoomPermissions) {
        lock.lock()
        guard localRole == .gm else {
            lock.unlock()
            return
        }
        if var room = currentRoom {
            room.permissions = permissions
            currentRoom = room
        }
        emitStateLocked()
        lock.unlock()
        signaling.sendRoomPermissions(permissions)
    }

    func requestPeerRole(_ role: PeerRole, targetPeerId: String? = nil) {
        signaling.sendPeerRole(role, targetPeerId: targetPeerId)
    }

    func onIceServersUpdated(_ iceServers: [IceServerSpec]) {
        lock.lock()
        self.iceServers = iceServers
        lock.unlock()
    }

    func onRoomState(localPeerId: String?, room: SharedTableRoomState) {
        lock.lock()
        self.localPeerId = localPeerId
        self.currentRoom = room
        if let myId = localPeerId, let me = room.participants.first(where: { $0.id == myId }) {
            localRole = me.peerRole
            if me.peerRole == .mapCam {
                inVoiceCall = false
                localMicMuted = true
            }
        } else if let myId = localPeerId, myId == room.hostId {
            localRole = .gm
        }
        if mapCamSharing && localRole != .mapCam,
           let camId = room.mapCamPeerId,
           !camId.isEmpty,
           camId != localPeerId {
            mapCamSharing = false
        }
        let toNegotiate = reconcileSessionsLocked()
        updateMediaConfigsLocked()
        emitStateLocked()
        lock.unlock()

        for peerId in toNegotiate {
            initiateOffer(peerId: peerId)
        }
    }

    func onPeerLeft(peerId: String) {
        lock.lock()
        let removed = peerSlots.removeValue(forKey: peerId)
        removed?.session.close()
        if let room = currentRoom {
            currentRoom = SharedTableRoomState(
                roomCode: room.roomCode,
                hostId: room.hostId,
                hostName: room.hostName,
                streamCodec: room.streamCodec,
                processingMode: room.processingMode,
                fidelityMode: room.fidelityMode,
                streamingActive: room.streamingActive,
                participants: room.participants.filter { $0.id != peerId },
                maxVoipPeers: room.maxVoipPeers,
                voipEnabled: room.voipEnabled,
                permissions: room.permissions,
                mapCamPeerId: room.mapCamPeerId == peerId ? nil : room.mapCamPeerId
            )
        }
        emitStateLocked()
        lock.unlock()
        if removed != nil {
            dataChannelListener?.onPeerDisconnected(peerId: peerId)
        }
    }

    func onRoomClosed() {
        lock.lock()
        let ids = Array(peerSlots.keys)
        inVoiceCall = false
        mapSyncActive = false
        currentRoom = nil
        closeAllSessionsLocked()
        emitStateLocked()
        lock.unlock()
        for id in ids {
            dataChannelListener?.onPeerDisconnected(peerId: id)
        }
    }

    func onOfferReceived(fromPeerId: String, sdp: SessionDescription) {
        lock.lock()
        guard let myId = localPeerId, let slot = ensureSessionForSignalLocked(fromPeerId: fromPeerId) else {
            lock.unlock()
            return
        }
        let isPolite = myId < fromPeerId
        let offerCollision = slot.makingOffer || slot.signalingState != .stable
        slot.ignoreOffer = !isPolite && offerCollision
        if slot.ignoreOffer {
            lock.unlock()
            return
        }
        if offerCollision {
            slot.session.rollbackLocalDescription()
            slot.signalingState = .stable
        }
        slot.session.setRemoteDescription(sdp)
        slot.hasRemoteDescription = true
        slot.signalingState = .haveRemoteOffer
        let buffered = slot.pendingRemoteIce
        slot.pendingRemoteIce.removeAll()
        let answer = slot.session.createAnswer()
        if let answer {
            slot.session.setLocalDescription(answer)
            slot.signalingState = .stable
        }
        emitStateLocked()
        lock.unlock()

        for c in buffered {
            slot.session.addIceCandidate(c)
        }
        if let answer {
            signaling.sendAnswer(targetPeerId: fromPeerId, sdp: answer)
        }
    }

    func onAnswerReceived(fromPeerId: String, sdp: SessionDescription) {
        lock.lock()
        guard let slot = peerSlots[fromPeerId],
              slot.signalingState == .haveLocalOffer else {
            lock.unlock()
            return
        }
        slot.ignoreOffer = false
        slot.session.setRemoteDescription(sdp)
        slot.hasRemoteDescription = true
        slot.signalingState = .stable
        let buffered = slot.pendingRemoteIce
        slot.pendingRemoteIce.removeAll()
        emitStateLocked()
        lock.unlock()

        for c in buffered {
            slot.session.addIceCandidate(c)
        }
    }

    func onIceCandidateReceived(fromPeerId: String, candidate: IceCandidateSpec) {
        lock.lock()
        guard let slot = peerSlots[fromPeerId], !slot.ignoreOffer else {
            lock.unlock()
            return
        }
        if !slot.hasRemoteDescription {
            slot.pendingRemoteIce.append(candidate)
            lock.unlock()
            return
        }
        lock.unlock()
        slot.session.addIceCandidate(candidate)
    }

    private func handleConnectionStateChanged(peerId: String, state: PeerConnectionState) {
        lock.lock()
        guard let slot = peerSlots[peerId] else {
            lock.unlock()
            return
        }
        slot.connectionState = state
        var shouldRestart = false
        if state == .connected {
            slot.iceRestartCount = 0
        } else if (state == .disconnected || state == .failed) && slot.iceRestartCount < Self.maxIceRestartAttempts {
            slot.iceRestartCount += 1
            slot.session.restartIce()
            let isPolite = (localPeerId ?? "") < peerId
            shouldRestart = !isPolite || slot.signalingState == .stable
        }
        emitStateLocked()
        lock.unlock()

        if shouldRestart {
            initiateOffer(peerId: peerId)
        }
    }

    private func initiateOffer(peerId: String) {
        lock.lock()
        guard let slot = peerSlots[peerId], !slot.makingOffer, slot.signalingState == .stable else {
            lock.unlock()
            return
        }
        slot.makingOffer = true
        let offer = slot.session.createOffer()
        if let offer {
            slot.session.setLocalDescription(offer)
            slot.signalingState = .haveLocalOffer
            emitStateLocked()
        }
        slot.makingOffer = false
        lock.unlock()

        if let offer {
            signaling.sendOffer(targetPeerId: peerId, sdp: offer)
        }
    }

    private func reconcileSessionsLocked() -> [String] {
        guard let room = currentRoom, let myId = localPeerId else {
            closeAllSessionsLocked()
            return []
        }

        let publishingMap = (localRole == .mapCam) || mapCamSharing
        var desired: [SharedTableParticipant] = []
        if !inVoiceCall && !publishingMap && !mapSyncActive {
            if let camId = room.mapCamPeerId, camId != myId,
               let camParticipant = room.participants.first(where: { $0.id == camId }) {
                desired.append(camParticipant)
            }
        } else {
            var voiceUsed = 0
            for p in room.participants where p.id != myId {
                if p.peerRole == .mapCam {
                    desired.append(p)
                } else if voiceUsed < Self.maxRemoteVoicePeers {
                    desired.append(p)
                    voiceUsed += 1
                }
            }
        }

        let desiredIds = Set(desired.map { $0.id })
        for existingId in Array(peerSlots.keys) where !desiredIds.contains(existingId) {
            peerSlots.removeValue(forKey: existingId)?.session.close()
        }

        var newlyCreated: [String] = []
        for p in desired {
            if let existing = peerSlots[p.id] {
                existing.displayName = p.name
                existing.role = p.peerRole
                existing.remoteAudioMuted = p.audioMuted
                existing.remoteVideoEnabled = p.videoEnabled
                applyMediaFlagsLocked(existing)
            } else {
                peerSlots[p.id] = createPeerSlotLocked(p)
                newlyCreated.append(p.id)
            }
        }
        return newlyCreated
    }

    private func ensureSessionForSignalLocked(fromPeerId: String) -> PeerSlot? {
        if let existing = peerSlots[fromPeerId] { return existing }
        guard let room = currentRoom,
              let participant = room.participants.first(where: { $0.id == fromPeerId }) else {
            return nil
        }
        let publishingMap = (localRole == .mapCam) || mapCamSharing
        let receiveOnlyMap = !inVoiceCall && !publishingMap &&
            (participant.peerRole == .mapCam || participant.id == room.mapCamPeerId)
        guard inVoiceCall || publishingMap || mapSyncActive || receiveOnlyMap else {
            return nil
        }
        if participant.peerRole != .mapCam {
            let used = peerSlots.values.filter { $0.role != .mapCam }.count
            if used >= Self.maxRemoteVoicePeers { return nil }
        }
        let slot = createPeerSlotLocked(participant)
        peerSlots[fromPeerId] = slot
        return slot
    }

    private func createPeerSlotLocked(_ p: SharedTableParticipant) -> PeerSlot {
        let adapter = SessionAdapter(owner: self)
        let session = engineFactory.createSession(peerId: p.id, iceServers: iceServers, listener: adapter)
        let slot = PeerSlot(
            session: session,
            displayName: p.name,
            role: p.peerRole,
            remoteAudioMuted: p.audioMuted,
            remoteVideoEnabled: p.videoEnabled
        )
        applyMediaFlagsLocked(slot)
        return slot
    }

    private func updateMediaConfigsLocked() {
        for slot in peerSlots.values {
            applyMediaFlagsLocked(slot)
        }
    }

    private func applyMediaFlagsLocked(_ slot: PeerSlot) {
        let localMap = localRole == .mapCam
        let remoteMap = slot.role == .mapCam
        let decision = adaptiveVideo.currentDecision()
        let sendAudio = !localMap && !remoteMap && inVoiceCall && !localMicMuted
        let receiveAudio = !localMap && !remoteMap && inVoiceCall
        let sendFaceVideo = !localMap && inVoiceCall && localCameraEnabled && !audioOnlySaver && decision.videoActive
        let sendMapVideo = (localMap || mapCamSharing) && !remoteMap
        slot.sendAudio = sendAudio
        slot.receiveAudio = receiveAudio
        slot.sendVideo = sendFaceVideo || sendMapVideo
        slot.session.configureMedia(sendAudio: sendAudio, receiveAudio: receiveAudio, sendVideo: sendFaceVideo)
        slot.session.applyVideoEncodingProfile(tier: decision.tier, active: sendFaceVideo)
        slot.session.applyMapVideoProfile(active: sendMapVideo, maxFps: mapTargetFps, maxBitrateBps: 2_000_000)
        slot.session.setReceiveAudioGain((slot.localMuted || !receiveAudio) ? 0.0 : slot.volumeGain)
    }

    private func closeAllSessionsLocked() {
        for slot in peerSlots.values {
            slot.session.close()
        }
        peerSlots.removeAll()
    }

    private func emitStateLocked() {
        var loudestId: String?
        var loudestDb = Self.speakOffThresholdDb
        var peerSnapshots: [String: VoipPeerState] = [:]
        for (peerId, s) in peerSlots {
            if s.isSpeaking && s.rmsDb >= loudestDb {
                loudestDb = s.rmsDb
                loudestId = peerId
            }
            peerSnapshots[peerId] = VoipPeerState(
                peerId: peerId,
                displayName: s.displayName,
                role: s.role,
                connectionState: s.connectionState,
                signalingState: s.signalingState,
                sendAudio: s.sendAudio,
                receiveAudio: s.receiveAudio,
                sendVideo: s.sendVideo,
                localMuted: s.localMuted,
                remoteAudioMuted: s.remoteAudioMuted,
                remoteVideoEnabled: s.remoteVideoEnabled,
                volumeGain: s.volumeGain,
                rmsDb: s.rmsDb,
                isSpeaking: s.isSpeaking,
                iceRestartCount: s.iceRestartCount
            )
        }

        let decision = adaptiveVideo.currentDecision()
        let effectiveVideoActive = (localRole == .mapCam) ||
            (inVoiceCall && localCameraEnabled && !audioOnlySaver && decision.videoActive)

        let next = VoipMeshUiState(
            inVoiceCall: inVoiceCall && localRole != .mapCam,
            localPeerId: localPeerId,
            localRole: localRole,
            localMicMuted: localMicMuted || localRole == .mapCam,
            audioOnlySaver: audioOnlySaver,
            localCameraEnabled: localCameraEnabled && localRole != .mapCam,
            localVideoActive: effectiveVideoActive,
            videoTier: decision.tier,
            videoTierReason: decision.reason,
            mapCamStreaming: (localRole == .mapCam) || mapCamSharing,
            permissions: currentRoom?.permissions ?? RoomPermissions(),
            mapCamPeerId: currentRoom?.mapCamPeerId,
            activeSpeakerPeerId: loudestId,
            peers: peerSnapshots
        )
        if Thread.isMainThread {
            state = next
        } else {
            DispatchQueue.main.async {
                self.state = next
            }
        }
    }
}
