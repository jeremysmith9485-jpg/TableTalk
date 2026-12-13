import assert from "node:assert/strict";
import test from "node:test";
import { WebSocket } from "ws";
import { buildIceServers } from "../src/protocol.js";
import { createSignalingServer, RunningSignalingServer } from "../src/server.js";

interface TestClient {
  ws: WebSocket;
  clientId: string;
  welcomeIceCount: number;
  jsonMessages: Array<Record<string, unknown>>;
  binaryMessages: Buffer[];
  nextJson(predicate?: (msg: Record<string, unknown>) => boolean): Promise<Record<string, unknown>>;
  nextBinary(): Promise<Buffer>;
  close(): Promise<void>;
}

async function connectTestClient(wsUrl: string): Promise<TestClient> {
  const ws = new WebSocket(wsUrl);
  const jsonQueue: Array<Record<string, unknown>> = [];
  const binaryQueue: Buffer[] = [];
  const jsonWaiters: Array<() => void> = [];
  const binaryWaiters: Array<() => void> = [];

  ws.on("message", (data, isBinary) => {
    if (isBinary) {
      const buf = Buffer.isBuffer(data) ? data : Buffer.from(data as ArrayBuffer);
      binaryQueue.push(buf);
      binaryWaiters.shift()?.();
    } else {
      const text = typeof data === "string" ? data : data.toString("utf8");
      const parsed = JSON.parse(text) as Record<string, unknown>;
      jsonQueue.push(parsed);
      while (jsonWaiters.length > 0) {
        jsonWaiters.shift()?.();
      }
    }
  });

  await new Promise<void>((resolve, reject) => {
    ws.once("open", () => resolve());
    ws.once("error", reject);
  });

  const nextJson = async (
    predicate: (msg: Record<string, unknown>) => boolean = () => true
  ): Promise<Record<string, unknown>> => {
    const deadline = Date.now() + 3000;
    while (true) {
      const idx = jsonQueue.findIndex(predicate);
      if (idx >= 0) {
        return jsonQueue.splice(idx, 1)[0];
      }
      if (Date.now() > deadline) {
        throw new Error(`Timed out waiting for JSON message. Queue=${JSON.stringify(jsonQueue)}`);
      }
      await new Promise<void>((resolve) => {
        const timer = setTimeout(resolve, 40);
        jsonWaiters.push(() => {
          clearTimeout(timer);
          resolve();
        });
      });
    }
  };

  const nextBinary = async (): Promise<Buffer> => {
    const deadline = Date.now() + 3000;
    while (binaryQueue.length === 0) {
      if (Date.now() > deadline) {
        throw new Error("Timed out waiting for binary message.");
      }
      await new Promise<void>((resolve) => {
        const timer = setTimeout(resolve, 40);
        binaryWaiters.push(() => {
          clearTimeout(timer);
          resolve();
        });
      });
    }
    return binaryQueue.shift()!;
  };

  const welcome = await nextJson((m) => m.type === "welcome");
  const clientId = String(welcome.clientId);
  const iceServers = Array.isArray(welcome.iceServers) ? welcome.iceServers : [];

  return {
    ws,
    clientId,
    welcomeIceCount: iceServers.length,
    jsonMessages: jsonQueue,
    binaryMessages: binaryQueue,
    nextJson,
    nextBinary,
    async close() {
      if (ws.readyState === WebSocket.CLOSED) return;
      await new Promise<void>((resolve) => {
        ws.once("close", () => resolve());
        ws.close();
      });
    },
  };
}

test("buildIceServers generates coturn HMAC-SHA1 ephemeral TURN credentials", () => {
  const servers = buildIceServers(
    {
      STUN_URLS: "stun:stun.l.google.com:19302",
      TURN_URLS: "turn:relay.example.com:3478?transport=udp",
      TURN_SHARED_SECRET: "super-secret",
      TURN_TTL_SECONDS: "3600",
    },
    1000
  );
  assert.equal(servers.length, 2);
  assert.deepEqual(servers[0].urls, ["stun:stun.l.google.com:19302"]);
  assert.equal(servers[1].username, "4600:tabletalk");
  assert.ok(typeof servers[1].credential === "string" && servers[1].credential.length > 10);
});

test("WebSocket signaling enforces 6 voice peer cap, muted map_cam role, targeted SDP/ICE, permissions, GM transfer & binary audio relay", async () => {
  const server: RunningSignalingServer = await createSignalingServer({
    port: 0,
    host: "127.0.0.1",
    iceServers: [{ urls: ["stun:stun.l.google.com:19302"] }],
  });

  const clients: TestClient[] = [];
  try {
    const gm = await connectTestClient(server.wsUrl);
    clients.push(gm);
    assert.equal(gm.welcomeIceCount, 1);

    gm.ws.send(JSON.stringify({ type: "room:create", hostName: "GM Alice", voipJoined: true }));
    const created = await gm.nextJson((m) => m.type === "room:state");
    const room = created.room as Record<string, unknown>;
    const roomCode = String(room.roomCode);
    assert.equal(roomCode.length, 4);
    assert.equal(room.hostId, gm.clientId);

    // Join 5 more voice players (reaching maxVoipPeers = 6)
    const players: TestClient[] = [];
    for (let i = 1; i <= 5; i++) {
      const p = await connectTestClient(server.wsUrl);
      clients.push(p);
      players.push(p);
      p.ws.send(
        JSON.stringify({
          type: "room:join",
          roomCode,
          name: `Player ${i}`,
          peerRole: "player",
          voipJoined: true,
        })
      );
      await p.nextJson((m) => m.type === "room:state");
    }

    // 7th voice player is rejected
    const extraPlayer = await connectTestClient(server.wsUrl);
    clients.push(extraPlayer);
    extraPlayer.ws.send(
      JSON.stringify({ type: "room:join", roomCode, name: "Too Many", peerRole: "player" })
    );
    const fullErr = await extraPlayer.nextJson((m) => m.type === "room:error");
    assert.match(String(fullErr.message), /maximum 6 voice participants/i);

    // Dedicated Map Cam can still join muted without taking a voice slot
    const mapCam = await connectTestClient(server.wsUrl);
    clients.push(mapCam);
    mapCam.ws.send(
      JSON.stringify({ type: "room:join", roomCode, name: "Overhead Cam", peerRole: "map_cam" })
    );
    const mapState = await mapCam.nextJson((m) => m.type === "room:state");
    const mapRoom = mapState.room as Record<string, unknown>;
    assert.equal(mapRoom.mapCamPeerId, mapCam.clientId);
    const participants = mapRoom.participants as Array<Record<string, unknown>>;
    const camEntry = participants.find((p) => p.id === mapCam.clientId)!;
    assert.equal(camEntry.peerRole, "map_cam");
    assert.equal(camEntry.isMuted, true);
    assert.equal(camEntry.voipJoined, false);

    // Targeted WebRTC signaling: gm -> players[0] does not leak to players[1]
    gm.ws.send(
      JSON.stringify({
        type: "rtc:offer",
        targetPeerId: players[0].clientId,
        sdp: { type: "offer", sdp: "v=0\r\nm=audio 9 UDP/TLS/RTP/SAVPF 111\r\n" },
      })
    );
    const offerMsg = await players[0].nextJson((m) => m.type === "rtc:offer");
    assert.equal(offerMsg.fromPeerId, gm.clientId);
    assert.equal((offerMsg.sdp as Record<string, unknown>).type, "offer");
    assert.equal(
      players[1].jsonMessages.some((m) => m.type === "rtc:offer"),
      false
    );

    players[0].ws.send(
      JSON.stringify({
        type: "rtc:ice",
        targetPeerId: gm.clientId,
        candidate: { sdpMid: "0", sdpMLineIndex: 0, candidate: "candidate:1 1 UDP 2122 127.0.0.1 9 typ host" },
      })
    );
    const iceMsg = await gm.nextJson((m) => m.type === "rtc:ice");
    assert.equal(iceMsg.fromPeerId, players[0].clientId);

    // Non-host permission mutation rejected; host permission mutation syncs across connected peers in < 150 ms
    players[0].ws.send(JSON.stringify({ type: "room:permissions", allowPlayersToDraw: true }));
    const permErr = await players[0].nextJson((m) => m.type === "room:error");
    assert.match(String(permErr.message), /Only the GM\/Host/i);

    const permStartMs = performance.now();
    gm.ws.send(JSON.stringify({ type: "room:permissions", allowPlayersToDraw: true }));
    const [permP0, permP4] = await Promise.all([
      players[0].nextJson(
        (m) =>
          m.type === "room:state" &&
          ((m.room as Record<string, unknown>).permissions as Record<string, unknown>)
            .allowPlayersToDraw === true
      ),
      players[4].nextJson(
        (m) =>
          m.type === "room:state" &&
          ((m.room as Record<string, unknown>).permissions as Record<string, unknown>)
            .allowPlayersToDraw === true
      ),
    ]);
    const permLatencyMs = performance.now() - permStartMs;
    assert.ok(permP0 && permP4);
    assert.ok(permLatencyMs < 150, `Expected permission sync < 150 ms, got ${permLatencyMs} ms`);

    const lockStartMs = performance.now();
    gm.ws.send(JSON.stringify({ type: "room:permissions", allowPlayersToDraw: false }));
    const lockedP0 = await players[0].nextJson(
      (m) =>
        m.type === "room:state" &&
        ((m.room as Record<string, unknown>).permissions as Record<string, unknown>)
          .allowPlayersToDraw === false
    );
    const lockLatencyMs = performance.now() - lockStartMs;
    assert.ok(lockedP0);
    assert.ok(lockLatencyMs < 150, `Expected lock sync < 150 ms, got ${lockLatencyMs} ms`);

    // Legacy 0xA2 binary audio from host reaches unmuted player, NOT map_cam
    const dummyAdpcm = Buffer.alloc(16, 0x42);
    dummyAdpcm[0] = 0xa2;
    gm.ws.send(dummyAdpcm);
    const receivedAudio = await players[0].nextBinary();
    assert.equal(receivedAudio[0], 0xa2);
    await new Promise((r) => setTimeout(r, 40));
    assert.equal(mapCam.binaryMessages.length, 0);

    // Disconnecting GM without closeRoom transfers GM cleanly to earliest player (players[0])
    await gm.close();
    const transferState = await players[0].nextJson(
      (m) =>
        m.type === "room:state" &&
        (m.room as Record<string, unknown>).hostId === players[0].clientId
    );
    assert.ok(transferState);
    const leftNotice = await players[1].nextJson(
      (m) => m.type === "peer:left" && m.peerId === gm.clientId
    );
    assert.equal(leftNotice.peerId, gm.clientId);

    // Explicit closeRoom sends room:closed to remaining peers
    players[0].ws.send(JSON.stringify({ type: "room:leave", closeRoom: true }));
    const closed = await players[1].nextJson((m) => m.type === "room:closed");
    assert.equal(closed.type, "room:closed");
  } finally {
    await Promise.all(clients.map((c) => c.close()));
    await server.close();
  }
});

test("3-device tabletop rehearsal over /ws-table & /health: Alexa Tab 8 GM + Dedicated Map-Cam + Windows Desktop player", async () => {
  const server: RunningSignalingServer = await createSignalingServer({
    port: 0,
    host: "127.0.0.1",
    iceServers: [{ urls: ["stun:stun.l.google.com:19302"] }],
  });

  const clients: TestClient[] = [];
  try {
    const healthRes = await fetch(`http://127.0.0.1:${server.port}/health`);
    assert.equal(healthRes.status, 200);
    const healthJson = (await healthRes.json()) as Record<string, unknown>;
    assert.equal(healthJson.ok, true);

    const alexaTabGm = await connectTestClient(server.wsUrl);
    const mapCamPhone = await connectTestClient(server.wsUrl);
    const windowsDesktop = await connectTestClient(server.wsUrl);
    clients.push(alexaTabGm, mapCamPhone, windowsDesktop);

    alexaTabGm.ws.send(JSON.stringify({ type: "room:create", hostName: "Alexa Tab 8 GM", voipJoined: true }));
    const created = await alexaTabGm.nextJson((m) => m.type === "room:state");
    const roomCode = String((created.room as Record<string, unknown>).roomCode);

    mapCamPhone.ws.send(
      JSON.stringify({ type: "room:join", roomCode, name: "Tripod Phone", peerRole: "map_cam" })
    );
    const camRoomState = await mapCamPhone.nextJson((m) => m.type === "room:state");
    assert.equal((camRoomState.room as Record<string, unknown>).mapCamPeerId, mapCamPhone.clientId);

    windowsDesktop.ws.send(
      JSON.stringify({ type: "room:join", roomCode, name: "Windows Desktop", peerRole: "player", voipJoined: true })
    );
    const desktopRoomState = await windowsDesktop.nextJson((m) => m.type === "room:state");
    assert.equal(((desktopRoomState.room as Record<string, unknown>).participants as unknown[]).length, 3);

    // Targeted WebRTC signaling across all 3 devices (GM <-> Desktop audio+video, Map-Cam -> Desktop video)
    alexaTabGm.ws.send(
      JSON.stringify({
        type: "rtc:offer",
        targetPeerId: windowsDesktop.clientId,
        sdp: { type: "offer", sdp: "v=0\r\nm=audio 9\r\n" },
      })
    );
    const offerFromGm = await windowsDesktop.nextJson((m) => m.type === "rtc:offer" && m.fromPeerId === alexaTabGm.clientId);
    assert.equal((offerFromGm.sdp as Record<string, unknown>).type, "offer");

    windowsDesktop.ws.send(
      JSON.stringify({
        type: "rtc:answer",
        targetPeerId: alexaTabGm.clientId,
        sdp: { type: "answer", sdp: "v=0\r\nm=audio 9\r\n" },
      })
    );
    const ansToGm = await alexaTabGm.nextJson((m) => m.type === "rtc:answer" && m.fromPeerId === windowsDesktop.clientId);
    assert.equal((ansToGm.sdp as Record<string, unknown>).type, "answer");

    mapCamPhone.ws.send(
      JSON.stringify({
        type: "rtc:offer",
        targetPeerId: windowsDesktop.clientId,
        sdp: { type: "offer", sdp: "v=0\r\nm=video 9\r\n" },
      })
    );
    const camOffer = await windowsDesktop.nextJson((m) => m.type === "rtc:offer" && m.fromPeerId === mapCamPhone.clientId);
    assert.equal((camOffer.sdp as Record<string, unknown>).type, "offer");

    // GM unlocks player drawing and both other devices receive synchronized permissions
    alexaTabGm.ws.send(JSON.stringify({ type: "room:permissions", allowPlayersToDraw: true }));
    const [deskPerm, camPerm] = await Promise.all([
      windowsDesktop.nextJson(
        (m) =>
          m.type === "room:state" &&
          ((m.room as Record<string, unknown>).permissions as Record<string, unknown>).allowPlayersToDraw === true
      ),
      mapCamPhone.nextJson(
        (m) =>
          m.type === "room:state" &&
          ((m.room as Record<string, unknown>).permissions as Record<string, unknown>).allowPlayersToDraw === true
      ),
    ]);
    assert.ok(deskPerm && camPerm);
  } finally {
    await Promise.all(clients.map((c) => c.close()));
    await server.close();
  }
});

test("Room tracks single active mapCamSharing broadcaster across GM, Player, and Dedicated Map Cam", async () => {
  const server: RunningSignalingServer = await createSignalingServer({
    port: 0,
    host: "127.0.0.1",
    iceServers: [{ urls: ["stun:stun.l.google.com:19302"] }],
  });

  const clients: TestClient[] = [];
  try {
    const gm = await connectTestClient(server.wsUrl);
    const player = await connectTestClient(server.wsUrl);
    clients.push(gm, player);

    gm.ws.send(JSON.stringify({ type: "room:create", hostName: "GM", voipJoined: true }));
    const created = await gm.nextJson((m) => m.type === "room:state");
    const roomCode = String((created.room as Record<string, unknown>).roomCode);

    player.ws.send(JSON.stringify({ type: "room:join", roomCode, name: "Player", peerRole: "player", voipJoined: true }));
    await player.nextJson((m) => m.type === "room:state");

    // 1. GM shares Map Cam -> room.mapCamPeerId becomes gm.clientId
    gm.ws.send(JSON.stringify({ type: "participant:update", mapCamSharing: true, videoEnabled: true }));
    const [gmSawGmCam, playerSawGmCam] = await Promise.all([
      gm.nextJson((m) => m.type === "room:state" && (m.room as Record<string, unknown>).mapCamPeerId === gm.clientId),
      player.nextJson((m) => m.type === "room:state" && (m.room as Record<string, unknown>).mapCamPeerId === gm.clientId),
    ]);
    assert.ok(gmSawGmCam && playerSawGmCam);

    // 2. Player takes over Map Cam -> room.mapCamPeerId replaces GM with player.clientId
    player.ws.send(JSON.stringify({ type: "participant:update", mapCamSharing: true, videoEnabled: true }));
    const [gmSawPlayerCam, playerSawPlayerCam] = await Promise.all([
      gm.nextJson((m) => m.type === "room:state" && (m.room as Record<string, unknown>).mapCamPeerId === player.clientId),
      player.nextJson((m) => m.type === "room:state" && (m.room as Record<string, unknown>).mapCamPeerId === player.clientId),
    ]);
    assert.ok(gmSawPlayerCam && playerSawPlayerCam);

    // 3. Player stops sharing -> room.mapCamPeerId returns to null when no map_cam peer exists
    player.ws.send(JSON.stringify({ type: "participant:update", mapCamSharing: false }));
    const cleared = await gm.nextJson(
      (m) => m.type === "room:state" && (m.room as Record<string, unknown>).mapCamPeerId === null
    );
    assert.ok(cleared);
  } finally {
    await Promise.all(clients.map((c) => c.close()));
    await server.close();
  }
});
