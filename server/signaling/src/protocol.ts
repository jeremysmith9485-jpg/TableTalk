import { createHmac } from "node:crypto";

export type PeerRole = "gm" | "player" | "map_cam";

export interface RoomPermissions {
  allowPlayersToDraw: boolean;
}

export interface IceServerSpec {
  urls: string[];
  username?: string;
  credential?: string;
}

export interface ParticipantSnapshot {
  id: string;
  name: string;
  /** Legacy v1 field preserved for backward compatibility ("host" | "listener"). */
  role: "host" | "listener";
  headphoneLabel: string;
  isMuted: boolean;
  rttMs: number | null;
  /** v2 WebRTC VoIP / VTT role. */
  peerRole: PeerRole;
  voipJoined: boolean;
  audioMuted: boolean;
  videoEnabled: boolean;
}

export interface RoomSnapshot {
  roomCode: string;
  hostId: string;
  hostName: string;
  streamCodec: string;
  processingMode: string;
  audioFidelityMode: string;
  streamingActive: boolean;
  participants: ParticipantSnapshot[];
  /** v2 VoIP + permissions fields. */
  maxVoipPeers: number;
  voipEnabled: boolean;
  permissions: RoomPermissions;
  mapCamPeerId: string | null;
}

export function normalizePeerRole(raw: unknown): PeerRole {
  if (raw === "gm" || raw === "player" || raw === "map_cam") {
    return raw;
  }
  return "player";
}

/**
 * Builds ICE server list for `welcome` & `/ice-config`.
 * Always includes a default public STUN server unless `STUN_URLS` is explicitly empty,
 * and derives coturn time-limited REST credentials (`use-auth-secret`) when
 * `TURN_URLS` and `TURN_SHARED_SECRET` are provided.
 */
export function buildIceServers(
  env: NodeJS.ProcessEnv = process.env,
  nowEpochSec: number = Math.floor(Date.now() / 1000)
): IceServerSpec[] {
  const servers: IceServerSpec[] = [];

  const stunRaw =
    env.STUN_URLS !== undefined ? env.STUN_URLS : "stun:stun.l.google.com:19302";
  const stunUrls = stunRaw
    .split(",")
    .map((s) => s.trim())
    .filter((s) => s.length > 0);
  if (stunUrls.length > 0) {
    servers.push({ urls: stunUrls });
  }

  const turnRaw = env.TURN_URLS ?? "";
  const turnUrls = turnRaw
    .split(",")
    .map((s) => s.trim())
    .filter((s) => s.length > 0);
  const secret = env.TURN_SHARED_SECRET ?? "";
  if (turnUrls.length > 0) {
    if (secret.length > 0) {
      const ttl = Number.parseInt(env.TURN_TTL_SECONDS ?? "86400", 10);
      const safeTtl = Number.isFinite(ttl) && ttl > 0 ? ttl : 86400;
      const username = `${nowEpochSec + safeTtl}:tabletalk`;
      const credential = createHmac("sha1", secret).update(username).digest("base64");
      servers.push({ urls: turnUrls, username, credential });
    } else if (env.TURN_USERNAME && env.TURN_CREDENTIAL) {
      servers.push({
        urls: turnUrls,
        username: env.TURN_USERNAME,
        credential: env.TURN_CREDENTIAL,
      });
    } else {
      servers.push({ urls: turnUrls });
    }
  }

  return servers;
}
