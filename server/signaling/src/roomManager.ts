import { randomInt, randomUUID } from "node:crypto";
import {
  IceServerSpec,
  ParticipantSnapshot,
  PeerRole,
  RoomPermissions,
  RoomSnapshot,
  normalizePeerRole,
} from "./protocol.js";

export interface ClientSocket {
  sendText(payload: string): void;
  sendBinary(payload: Buffer): void;
  bufferedAmount(): number;
}

interface ParticipantInternal {
  id: string;
  name: string;
  headphoneLabel: string;
  isMuted: boolean;
  rttMs: number | null;
  peerRole: PeerRole;
  voipJoined: boolean;
  audioMuted: boolean;
  videoEnabled: boolean;
  joinedOrder: number;
}

interface RoomInternal {
  roomCode: string;
  hostId: string;
  hostName: string;
  streamCodec: string;
  processingMode: string;
  audioFidelityMode: string;
  streamingActive: boolean;
  maxVoipPeers: number;
  voipEnabled: boolean;
  permissions: RoomPermissions;
  mapCamPeerId: string | null;
  participants: Map<string, ParticipantInternal>;
}

const CODE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
const MAGIC_PCM_16 = 0xa1;
const MAGIC_ADPCM_4 = 0xa2;
const MAGIC_MULTI_SENDER = 0xa3;
const MAX_SOCKET_BACKLOG_BYTES = 65536;
const MAX_TOTAL_PEERS_PER_ROOM = 8;

export class SignalingRoomManager {
  private readonly sockets = new Map<string, ClientSocket>();
  private readonly clientRooms = new Map<string, string>();
  private readonly rooms = new Map<string, RoomInternal>();
  private readonly iceServers: IceServerSpec[];
  private joinSeq = 0;

  constructor(iceServers: IceServerSpec[] = []) {
    this.iceServers = iceServers;
  }

  connectClient(socket: ClientSocket): string {
    const clientId = randomUUID();
    this.sockets.set(clientId, socket);
    socket.sendText(
      JSON.stringify({
        type: "welcome",
        clientId,
        protocolVersion: 2,
        iceServers: this.iceServers,
      })
    );
    return clientId;
  }

  disconnectClient(clientId: string): void {
    this.leaveCurrentRoom(clientId, false, "Host ended the Shared Table session.");
    this.sockets.delete(clientId);
  }

  handleText(clientId: string, rawText: string): void {
    let msg: Record<string, unknown>;
    try {
      const parsed = JSON.parse(rawText);
      if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
        this.sendError(clientId, "Invalid JSON payload.");
        return;
      }
      msg = parsed as Record<string, unknown>;
    } catch {
      this.sendError(clientId, "Malformed JSON message.");
      return;
    }

    const type = typeof msg.type === "string" ? msg.type : "";
    switch (type) {
      case "ping": {
        this.sendJson(clientId, {
          type: "pong",
          clientTs: typeof msg.clientTs === "number" ? msg.clientTs : 0,
        });
        break;
      }
      case "room:create":
        this.handleRoomCreate(clientId, msg);
        break;
      case "room:join":
        this.handleRoomJoin(clientId, msg);
        break;
      case "room:leave":
        this.leaveCurrentRoom(
          clientId,
          msg.closeRoom === true,
          "Host ended the Shared Table session."
        );
        break;
      case "host:settings":
        this.handleHostSettings(clientId, msg);
        break;
      case "participant:update":
        this.handleParticipantUpdate(clientId, msg);
        break;
      case "peer:role":
        this.handlePeerRole(clientId, msg);
        break;
      case "room:permissions":
        this.handleRoomPermissions(clientId, msg);
        break;
      case "rtc:offer":
      case "rtc:answer":
      case "rtc:ice":
        this.handleRtcSignal(clientId, type, msg);
        break;
      default:
        this.sendError(clientId, `Unknown signaling message type: ${type}`);
        break;
    }
  }

  handleBinary(clientId: string, data: Buffer): void {
    if (data.length < 8) return;
    const roomCode = this.clientRooms.get(clientId);
    if (!roomCode) return;
    const room = this.rooms.get(roomCode);
    if (!room) return;
    const sender = room.participants.get(clientId);
    if (!sender) return;

    const magic = data[0] & 0xff;
    if (magic === MAGIC_PCM_16 || magic === MAGIC_ADPCM_4) {
      if (sender.id !== room.hostId) return;
    } else if (magic === MAGIC_MULTI_SENDER) {
      if (sender.peerRole === "map_cam") return;
    } else {
      return;
    }

    for (const [peerId, participant] of room.participants) {
      if (peerId === clientId) continue;
      if (participant.isMuted || participant.peerRole === "map_cam") continue;
      const peerSocket = this.sockets.get(peerId);
      if (!peerSocket || peerSocket.bufferedAmount() >= MAX_SOCKET_BACKLOG_BYTES) {
        continue;
      }
      peerSocket.sendBinary(data);
    }
  }

  getRoomSnapshot(roomCode: string): RoomSnapshot | null {
    const room = this.rooms.get(roomCode.toUpperCase());
    return room ? this.toRoomSnapshot(room) : null;
  }

  getRoomCount(): number {
    return this.rooms.size;
  }

  private handleRoomCreate(clientId: string, msg: Record<string, unknown>): void {
    this.leaveCurrentRoom(clientId, false, "Host started a new session.");
    const roomCode = this.generateUniqueRoomCode();
    const hostName = this.sanitizeName(msg.hostName, "Table Host");
    const headphoneLabel = this.sanitizeLabel(msg.headphoneLabel, "Headphones");

    const host: ParticipantInternal = {
      id: clientId,
      name: hostName,
      headphoneLabel,
      isMuted: false,
      rttMs: null,
      peerRole: "gm",
      voipJoined: msg.voipJoined === true,
      audioMuted: msg.audioMuted === true,
      videoEnabled: msg.videoEnabled === true,
      joinedOrder: ++this.joinSeq,
    };

    const room: RoomInternal = {
      roomCode,
      hostId: clientId,
      hostName,
      streamCodec: this.sanitizeCodec(msg.streamCodec),
      processingMode: this.sanitizeString(msg.processingMode, "low_latency"),
      audioFidelityMode: this.sanitizeString(msg.audioFidelityMode, "speech_fast"),
      streamingActive: msg.streamingActive === true,
      maxVoipPeers: 6,
      voipEnabled: msg.voipEnabled !== false,
      permissions: { allowPlayersToDraw: false },
      mapCamPeerId: null,
      participants: new Map([[clientId, host]]),
    };

    this.rooms.set(roomCode, room);
    this.clientRooms.set(clientId, roomCode);
    this.broadcastRoomState(room);
  }

  private handleRoomJoin(clientId: string, msg: Record<string, unknown>): void {
    const rawCode = typeof msg.roomCode === "string" ? msg.roomCode.trim().toUpperCase() : "";
    const room = this.rooms.get(rawCode);
    if (!room) {
      this.sendError(clientId, `Room ${rawCode || "?"} does not exist.`);
      return;
    }

    const existingRoomCode = this.clientRooms.get(clientId);
    if (existingRoomCode && existingRoomCode !== rawCode) {
      this.leaveCurrentRoom(clientId, false, "Joined another room.");
    }

    const requestedRole = normalizePeerRole(msg.peerRole);
    const assignedRole: PeerRole = requestedRole === "gm" ? "player" : requestedRole;

    if (!room.participants.has(clientId)) {
      if (room.participants.size >= MAX_TOTAL_PEERS_PER_ROOM) {
        this.sendError(clientId, "Room capacity reached.");
        return;
      }
      if (assignedRole !== "map_cam") {
        const voiceCount = this.countVoicePeers(room);
        if (voiceCount >= room.maxVoipPeers) {
          this.sendError(clientId, `Room is full (maximum ${room.maxVoipPeers} voice participants).`);
          return;
        }
      }
    }

    const isMapCam = assignedRole === "map_cam";
    const name = this.sanitizeName(msg.name, isMapCam ? "Map Cam" : "Table Guest");
    const headphoneLabel = this.sanitizeLabel(msg.headphoneLabel, "Headphones");

    const participant: ParticipantInternal = {
      id: clientId,
      name,
      headphoneLabel,
      isMuted: isMapCam,
      rttMs: null,
      peerRole: assignedRole,
      voipJoined: !isMapCam && msg.voipJoined === true,
      audioMuted: isMapCam || msg.audioMuted === true,
      videoEnabled: isMapCam || msg.videoEnabled === true,
      joinedOrder: room.participants.get(clientId)?.joinedOrder ?? ++this.joinSeq,
    };

    room.participants.set(clientId, participant);
    if (isMapCam) {
      room.mapCamPeerId = clientId;
    } else if (room.mapCamPeerId === clientId) {
      room.mapCamPeerId = this.findRemainingMapCamId(room);
    }
    this.clientRooms.set(clientId, rawCode);
    this.broadcastRoomState(room);
  }

  private handleHostSettings(clientId: string, msg: Record<string, unknown>): void {
    const room = this.requireRoom(clientId);
    if (!room) return;
    if (room.hostId !== clientId) {
      this.sendError(clientId, "Only the GM/Host can change host settings.");
      return;
    }

    if (typeof msg.streamCodec === "string") {
      room.streamCodec = this.sanitizeCodec(msg.streamCodec);
    }
    if (typeof msg.processingMode === "string") {
      room.processingMode = this.sanitizeString(msg.processingMode, room.processingMode);
    }
    if (typeof msg.audioFidelityMode === "string") {
      room.audioFidelityMode = this.sanitizeString(msg.audioFidelityMode, room.audioFidelityMode);
    }
    if (typeof msg.streamingActive === "boolean") {
      room.streamingActive = msg.streamingActive;
    }
    this.broadcastRoomState(room);
  }

  private handleParticipantUpdate(clientId: string, msg: Record<string, unknown>): void {
    const room = this.requireRoom(clientId);
    if (!room) return;
    const p = room.participants.get(clientId);
    if (!p) return;

    if (typeof msg.headphoneLabel === "string") {
      p.headphoneLabel = this.sanitizeLabel(msg.headphoneLabel, p.headphoneLabel);
    }
    if (typeof msg.rttMs === "number" && Number.isFinite(msg.rttMs)) {
      p.rttMs = Math.max(1, Math.min(9999, Math.round(msg.rttMs)));
    }
    if (p.peerRole === "map_cam") {
      p.isMuted = true;
      p.audioMuted = true;
      p.voipJoined = false;
      if (typeof msg.videoEnabled === "boolean") {
        p.videoEnabled = msg.videoEnabled;
      }
      if (msg.mapCamSharing === true) {
        room.mapCamPeerId = clientId;
        p.videoEnabled = true;
      }
    } else {
      if (typeof msg.isMuted === "boolean") p.isMuted = msg.isMuted;
      if (typeof msg.voipJoined === "boolean") p.voipJoined = msg.voipJoined;
      if (typeof msg.audioMuted === "boolean") p.audioMuted = msg.audioMuted;
      if (typeof msg.videoEnabled === "boolean") p.videoEnabled = msg.videoEnabled;
      if (msg.mapCamSharing === true) {
        room.mapCamPeerId = clientId;
        p.videoEnabled = true;
      } else if (msg.mapCamSharing === false) {
        if (room.mapCamPeerId === clientId) {
          room.mapCamPeerId = this.findRemainingMapCamId(room);
        }
      }
    }

    this.broadcastRoomState(room);
  }

  private handlePeerRole(clientId: string, msg: Record<string, unknown>): void {
    const room = this.requireRoom(clientId);
    if (!room) return;
    const targetPeerId =
      typeof msg.targetPeerId === "string" && msg.targetPeerId.length > 0
        ? msg.targetPeerId
        : clientId;
    const target = room.participants.get(targetPeerId);
    if (!target) {
      this.sendError(clientId, "Target peer is not in the room.");
      return;
    }

    const nextRole = normalizePeerRole(msg.peerRole);
    const isSelf = targetPeerId === clientId;
    const callerIsHost = room.hostId === clientId;

    if ((!isSelf || nextRole === "gm") && !callerIsHost) {
      this.sendError(clientId, "Only the GM/Host can assign GM or modify another peer's role.");
      return;
    }

    if (nextRole !== "map_cam" && target.peerRole === "map_cam") {
      if (this.countVoicePeers(room) >= room.maxVoipPeers) {
        this.sendError(clientId, `Room is full (maximum ${room.maxVoipPeers} voice participants).`);
        return;
      }
    }

    if (nextRole === "gm") {
      const prevHost = room.participants.get(room.hostId);
      if (prevHost && prevHost.id !== targetPeerId) {
        prevHost.peerRole = "player";
      }
      room.hostId = targetPeerId;
      room.hostName = target.name;
      target.peerRole = "gm";
      target.isMuted = false;
      if (room.mapCamPeerId === targetPeerId) {
        room.mapCamPeerId = this.findRemainingMapCamId(room);
      }
    } else if (nextRole === "map_cam") {
      if (targetPeerId === room.hostId) {
        this.sendError(clientId, "Transfer GM role before switching host to Map Cam.");
        return;
      }
      target.peerRole = "map_cam";
      target.isMuted = true;
      target.audioMuted = true;
      target.voipJoined = false;
      room.mapCamPeerId = targetPeerId;
    } else {
      if (targetPeerId === room.hostId) {
        this.sendError(clientId, "Transfer GM role before demoting the active host.");
        return;
      }
      target.peerRole = "player";
      target.isMuted = false;
      if (room.mapCamPeerId === targetPeerId) {
        room.mapCamPeerId = this.findRemainingMapCamId(room);
      }
    }

    this.broadcastRoomState(room);
  }

  private handleRoomPermissions(clientId: string, msg: Record<string, unknown>): void {
    const room = this.requireRoom(clientId);
    if (!room) return;
    if (room.hostId !== clientId) {
      this.sendError(clientId, "Only the GM/Host can update room permissions.");
      return;
    }
    if (typeof msg.allowPlayersToDraw === "boolean") {
      room.permissions.allowPlayersToDraw = msg.allowPlayersToDraw;
    }
    if (typeof msg.voipEnabled === "boolean") {
      room.voipEnabled = msg.voipEnabled;
    }
    this.broadcastRoomState(room);
  }

  private handleRtcSignal(
    clientId: string,
    type: "rtc:offer" | "rtc:answer" | "rtc:ice",
    msg: Record<string, unknown>
  ): void {
    const room = this.requireRoom(clientId);
    if (!room) return;
    const targetPeerId = typeof msg.targetPeerId === "string" ? msg.targetPeerId : "";
    if (!targetPeerId || targetPeerId === clientId) {
      this.sendError(clientId, "Invalid targetPeerId for WebRTC signaling.");
      return;
    }
    if (!room.participants.has(targetPeerId)) {
      this.sendError(clientId, `Peer ${targetPeerId} is not in room ${room.roomCode}.`);
      return;
    }

    const outbound: Record<string, unknown> = {
      type,
      fromPeerId: clientId,
      targetPeerId,
    };
    if (type === "rtc:ice") {
      outbound.candidate = msg.candidate;
    } else {
      outbound.sdp = msg.sdp;
    }
    this.sendJson(targetPeerId, outbound);
  }

  private leaveCurrentRoom(clientId: string, closeRoom: boolean, reason: string): void {
    const roomCode = this.clientRooms.get(clientId);
    if (!roomCode) return;
    this.clientRooms.delete(clientId);

    const room = this.rooms.get(roomCode);
    if (!room) return;
    const wasHost = room.hostId === clientId;
    room.participants.delete(clientId);
    if (room.mapCamPeerId === clientId) {
      room.mapCamPeerId = this.findRemainingMapCamId(room);
    }

    if (room.participants.size === 0) {
      this.rooms.delete(roomCode);
      return;
    }

    if (wasHost) {
      const nextHost = closeRoom ? null : this.findNextHost(room);
      if (!nextHost) {
        for (const peerId of room.participants.keys()) {
          this.clientRooms.delete(peerId);
          this.sendJson(peerId, { type: "room:closed", reason });
        }
        room.participants.clear();
        this.rooms.delete(roomCode);
        return;
      }
      room.hostId = nextHost.id;
      room.hostName = nextHost.name;
      nextHost.peerRole = "gm";
      nextHost.isMuted = false;
    }

    for (const peerId of room.participants.keys()) {
      this.sendJson(peerId, { type: "peer:left", peerId: clientId });
    }
    this.broadcastRoomState(room);
  }

  private findNextHost(room: RoomInternal): ParticipantInternal | null {
    let best: ParticipantInternal | null = null;
    for (const p of room.participants.values()) {
      if (p.peerRole === "map_cam") continue;
      if (!best || p.joinedOrder < best.joinedOrder) {
        best = p;
      }
    }
    return best;
  }

  private findRemainingMapCamId(room: RoomInternal): string | null {
    for (const p of room.participants.values()) {
      if (p.peerRole === "map_cam") return p.id;
    }
    return null;
  }

  private countVoicePeers(room: RoomInternal): number {
    let count = 0;
    for (const p of room.participants.values()) {
      if (p.peerRole !== "map_cam") count++;
    }
    return count;
  }

  private broadcastRoomState(room: RoomInternal): void {
    const payload = JSON.stringify({
      type: "room:state",
      room: this.toRoomSnapshot(room),
    });
    for (const peerId of room.participants.keys()) {
      this.sockets.get(peerId)?.sendText(payload);
    }
  }

  private toRoomSnapshot(room: RoomInternal): RoomSnapshot {
    const participants: ParticipantSnapshot[] = [];
    for (const p of room.participants.values()) {
      participants.push({
        id: p.id,
        name: p.name,
        role: p.id === room.hostId ? "host" : "listener",
        headphoneLabel: p.headphoneLabel,
        isMuted: p.isMuted,
        rttMs: p.rttMs,
        peerRole: p.peerRole,
        voipJoined: p.voipJoined,
        audioMuted: p.audioMuted,
        videoEnabled: p.videoEnabled,
      });
    }
    return {
      roomCode: room.roomCode,
      hostId: room.hostId,
      hostName: room.hostName,
      streamCodec: room.streamCodec,
      processingMode: room.processingMode,
      audioFidelityMode: room.audioFidelityMode,
      streamingActive: room.streamingActive,
      participants,
      maxVoipPeers: room.maxVoipPeers,
      voipEnabled: room.voipEnabled,
      permissions: { ...room.permissions },
      mapCamPeerId: room.mapCamPeerId,
    };
  }

  private requireRoom(clientId: string): RoomInternal | null {
    const code = this.clientRooms.get(clientId);
    if (!code) {
      this.sendError(clientId, "You are not currently in a room.");
      return null;
    }
    const room = this.rooms.get(code);
    if (!room) {
      this.sendError(clientId, "Room no longer exists.");
      return null;
    }
    return room;
  }

  private sendJson(clientId: string, payload: Record<string, unknown>): void {
    this.sockets.get(clientId)?.sendText(JSON.stringify(payload));
  }

  private sendError(clientId: string, message: string): void {
    this.sendJson(clientId, { type: "room:error", message });
  }

  private generateUniqueRoomCode(): string {
    for (let attempt = 0; attempt < 64; attempt++) {
      let code = "";
      for (let i = 0; i < 4; i++) {
        code += CODE_ALPHABET[randomInt(CODE_ALPHABET.length)];
      }
      if (!this.rooms.has(code)) return code;
    }
    return randomUUID().slice(0, 4).toUpperCase();
  }

  private sanitizeName(value: unknown, fallback: string): string {
    if (typeof value !== "string") return fallback;
    const trimmed = value.trim();
    return trimmed.length > 0 ? trimmed.slice(0, 48) : fallback;
  }

  private sanitizeLabel(value: unknown, fallback: string): string {
    if (typeof value !== "string") return fallback;
    const trimmed = value.trim();
    return trimmed.length > 0 ? trimmed.slice(0, 64) : fallback;
  }

  private sanitizeCodec(value: unknown): string {
    return typeof value === "string" && value.trim().length > 0
      ? value.trim()
      : "auto_optimal";
  }

  private sanitizeString(value: unknown, fallback: string): string {
    return typeof value === "string" && value.trim().length > 0 ? value.trim() : fallback;
  }
}
