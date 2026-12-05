# TableTalk WebRTC Signaling & `/ws-table` Relay Server

Lightweight TypeScript WebSocket signaling server for TableTalk (`v0.3+`), backward-compatible with legacy Shared Table binary audio relay (`0xA1` PCM16, `0xA2` IMA-ADPCM, `0xA3` Multi-Sender) while adding targeted WebRTC P2P signaling (`2–6` voice players + dedicated muted `map_cam` devices) and TURN credential vending.

## Quick Start

```bash
npm install
npm test
npm start
```

Endpoints:
- `WS /ws-table` — room management, WebRTC signaling (`rtc:offer`, `rtc:answer`, `rtc:ice`), role/permission updates, and legacy binary audio relay
- `GET /health` — liveness & active room count
- `GET /ice-config` — STUN + time-limited HMAC-SHA1 TURN ICE configuration

## Environment Variables

| Variable | Default | Purpose |
| :--- | :--- | :--- |
| `PORT` | `8787` | HTTP / WebSocket listen port |
| `STUN_URLS` | `stun:stun.l.google.com:19302` | Comma-separated STUN URLs |
| `TURN_URLS` | *(unset)* | Comma-separated TURN URLs (`turn:...`) |
| `TURN_SHARED_SECRET` | *(unset)* | Shared HMAC secret matching `coturn --static-auth-secret` |
| `TURN_TTL_SECONDS` | `86400` | Ephemeral TURN credential lifetime |

## Self-Host with Docker + coturn

```bash
TURN_SHARED_SECRET="your-strong-random-secret" TURN_URLS="turn:your.domain.com:3478?transport=udp" docker compose up -d --build
```
