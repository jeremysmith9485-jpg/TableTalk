import { createServer, IncomingMessage, ServerResponse } from "node:http";
import { AddressInfo } from "node:net";
import { pathToFileURL } from "node:url";
import { WebSocket, WebSocketServer } from "ws";
import { buildIceServers, IceServerSpec } from "./protocol.js";
import { ClientSocket, SignalingRoomManager } from "./roomManager.js";

export interface SignalingServerOptions {
  port?: number;
  host?: string;
  iceServers?: IceServerSpec[];
}

export interface RunningSignalingServer {
  port: number;
  wsUrl: string;
  manager: SignalingRoomManager;
  close(): Promise<void>;
}

export async function createSignalingServer(
  options: SignalingServerOptions = {}
): Promise<RunningSignalingServer> {
  const iceServers = options.iceServers ?? buildIceServers();
  const manager = new SignalingRoomManager(iceServers);

  const httpServer = createServer((req: IncomingMessage, res: ServerResponse) => {
    const reqUrl = new URL(req.url ?? "/", "http://localhost");
    if (req.method === "GET" && reqUrl.pathname === "/health") {
      res.writeHead(200, { "content-type": "application/json" });
      res.end(
        JSON.stringify({
          ok: true,
          rooms: manager.getRoomCount(),
          protocolVersion: 2,
        })
      );
      return;
    }
    if (req.method === "GET" && reqUrl.pathname === "/ice-config") {
      res.writeHead(200, { "content-type": "application/json" });
      res.end(JSON.stringify({ iceServers }));
      return;
    }
    res.writeHead(404, { "content-type": "application/json" });
    res.end(JSON.stringify({ error: "Not found" }));
  });

  const wss = new WebSocketServer({ server: httpServer, path: "/ws-table" });

  wss.on("connection", (ws: WebSocket) => {
    const adapter: ClientSocket = {
      sendText(payload: string) {
        if (ws.readyState === WebSocket.OPEN) {
          ws.send(payload);
        }
      },
      sendBinary(payload: Buffer) {
        if (ws.readyState === WebSocket.OPEN) {
          ws.send(payload, { binary: true });
        }
      },
      bufferedAmount(): number {
        return ws.bufferedAmount;
      },
    };

    const clientId = manager.connectClient(adapter);

    ws.on("message", (data: Buffer | ArrayBuffer | Buffer[], isBinary: boolean) => {
      if (isBinary) {
        const buf = Array.isArray(data)
          ? Buffer.concat(data)
          : data instanceof ArrayBuffer
            ? Buffer.from(data)
            : data;
        manager.handleBinary(clientId, buf);
      } else {
        const text =
          typeof data === "string"
            ? data
            : Array.isArray(data)
              ? Buffer.concat(data).toString("utf8")
              : data instanceof ArrayBuffer
                ? Buffer.from(data).toString("utf8")
                : data.toString("utf8");
        manager.handleText(clientId, text);
      }
    });

    ws.on("close", () => {
      manager.disconnectClient(clientId);
    });

    ws.on("error", () => {
      manager.disconnectClient(clientId);
    });
  });

  const port = options.port ?? 0;
  const host = options.host ?? "0.0.0.0";
  await new Promise<void>((resolve, reject) => {
    httpServer.once("error", reject);
    httpServer.listen(port, host, () => resolve());
  });

  const addr = httpServer.address() as AddressInfo;
  const boundPort = addr.port;

  return {
    port: boundPort,
    wsUrl: `ws://127.0.0.1:${boundPort}/ws-table`,
    manager,
    async close(): Promise<void> {
      for (const client of wss.clients) {
        client.terminate();
      }
      await new Promise<void>((resolve) => wss.close(() => resolve()));
      await new Promise<void>((resolve) => httpServer.close(() => resolve()));
    },
  };
}

const isEntryPoint =
  process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href;

if (isEntryPoint) {
  const port = Number.parseInt(process.env.PORT ?? "8787", 10);
  const host = process.env.HOST ?? "0.0.0.0";
  createSignalingServer({ port, host })
    .then((srv) => {
      console.log(`TableTalk Signaling listening on ${host}:${srv.port} (/ws-table)`);
    })
    .catch((err) => {
      console.error("Failed to start TableTalk Signaling:", err);
      process.exitCode = 1;
    });
}
