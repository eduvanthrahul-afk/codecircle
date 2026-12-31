// Yjs sync server for study rooms.
//
// Each study room has two documents, so the whiteboard can be locked on its own:
//   /<ROOM>/code   shared editor (Y.Text "code", Y.Map "meta" with the language)
//   /<ROOM>/board  whiteboard    (Y.Array "strokes")
//
// Clients speak the standard y-websocket protocol. On connect we check the JWT and ask
// core-api whether the user is a member of that study room. Live room changes (lock,
// members leaving, room closed) arrive on the same Redis channel core-api publishes to.

import http from "node:http";
import { WebSocketServer } from "ws";
import * as Y from "yjs";
import * as syncProtocol from "y-protocols/sync";
import * as awarenessProtocol from "y-protocols/awareness";
import * as encoding from "lib0/encoding";
import * as decoding from "lib0/decoding";
import { verifyJwt } from "./jwt.js";

const MESSAGE_SYNC = 0;
const MESSAGE_AWARENESS = 1;
const PING_EVERY_MS = 30_000;
const SAVE_DEBOUNCE_MS = 2_000;
const UNLOAD_AFTER_MS = 30_000;
const DOC_TTL_SECONDS = 7 * 24 * 3600;
const MAX_MESSAGE_BYTES = 1024 * 1024;

export const CLOSE = { UNAUTHORIZED: 4401, FORBIDDEN: 4403, NOT_FOUND: 4404, ROOM_CLOSED: 4410, REMOVED: 4411 };

const PATH = /^\/([A-Z0-9]{6})\/(code|board)$/;

export function createCollabServer({
  port = 1234,
  jwtSecret,
  coreApiUrl = "http://localhost:8080",
  allowedOrigins = [/^http:\/\/(localhost|127\.0\.0\.1)(:\d+)?$/],
  redis = null,          // { client, subscriber } from node-redis, or null to run without persistence
  log = console,
} = {}) {
  if (!jwtSecret || Buffer.byteLength(jwtSecret) < 32) throw new Error("JWT secret must be at least 32 bytes");

  /** name -> { doc, awareness, conns: Map<ws, Set<clientId>>, code, kind, saveTimer, unloadTimer } */
  const docs = new Map();
  /** room code -> { hostId, locked, members:Set } */
  const rooms = new Map();

  // ------------------------------------------------------------------ room state

  async function fetchRoom(code, token) {
    const res = await fetch(`${coreApiUrl}/api/rooms/${code}`, { headers: { Authorization: `Bearer ${token}` } });
    if (res.status === 404) return null;
    if (!res.ok) throw new Error(`core-api answered ${res.status}`);
    return res.json();
  }

  function applyRoomView(code, view) {
    const state = { hostId: view.hostId, locked: !!view.whiteboardLocked, members: new Set(view.members.map((m) => m.userId)) };
    rooms.set(code, state);
    return state;
  }

  async function watchRoom(code) {
    if (!redis) return;
    await redis.subscriber.subscribe(`room:${code}`, (message) => {
      let ev;
      try { ev = JSON.parse(message); } catch { return; }
      if (ev.type === "closed" || !ev.room) {
        closeRoom(code, CLOSE.ROOM_CLOSED, "room closed");
        return;
      }
      const state = applyRoomView(code, ev.room);
      // Anyone who left the room loses access to its documents right away.
      for (const shared of docsOf(code)) {
        for (const ws of shared.conns.keys()) {
          if (!state.members.has(ws.userId)) ws.close(CLOSE.REMOVED, "left the room");
        }
      }
    });
  }

  async function unwatchRoom(code) {
    rooms.delete(code);
    if (redis) await redis.subscriber.unsubscribe(`room:${code}`).catch(() => {});
  }

  const docsOf = (code) => [...docs.values()].filter((d) => d.code === code);

  function closeRoom(code, closeCode, reason) {
    for (const shared of docsOf(code)) for (const ws of shared.conns.keys()) ws.close(closeCode, reason);
  }

  /** The whiteboard is read-only for everyone but the host while it's locked. */
  function canWrite(shared, ws) {
    if (shared.kind !== "board") return true;
    const room = rooms.get(shared.code);
    return !room?.locked || room.hostId === ws.userId;
  }

  // ------------------------------------------------------------------ documents

  /**
   * Reads the saved document. If that fails, forget it and let the client reconnect: opening it
   * empty would show people a blank room, and the next save would overwrite their work.
   */
  async function load(shared) {
    try {
      if (redis) {
        const saved = await redis.client.get(`collab:doc:${shared.name}`); // base64 of the full document state
        if (saved) Y.applyUpdate(shared.doc, Buffer.from(saved, "base64"), "load");
      }
      shared.loaded = true;
    } catch (e) {
      docs.delete(shared.name);
      shared.awareness.destroy();
      shared.doc.destroy();
      throw e;
    }
  }

  async function getDoc(name, code, kind) {
    let shared = docs.get(name);
    if (shared) {
      clearTimeout(shared.unloadTimer);
      await shared.ready; // someone else is still loading it
      return shared;
    }
    const doc = new Y.Doc({ gc: true });
    const awareness = new awarenessProtocol.Awareness(doc);
    awareness.setLocalState(null); // the server has no presence of its own
    shared = { name, code, kind, doc, awareness, conns: new Map(), saveTimer: null, unloadTimer: null, loaded: false, ready: null };
    docs.set(name, shared);
    shared.ready = load(shared);
    await shared.ready;

    doc.on("update", (update, origin) => {
      const encoder = encoding.createEncoder();
      encoding.writeVarUint(encoder, MESSAGE_SYNC);
      syncProtocol.writeUpdate(encoder, update);
      const msg = encoding.toUint8Array(encoder);
      for (const ws of shared.conns.keys()) send(ws, msg);
      if (origin !== "load") scheduleSave(shared);
    });

    awareness.on("update", ({ added, updated, removed }, origin) => {
      const changed = added.concat(updated, removed);
      const ids = shared.conns.get(origin);
      if (ids) {
        added.forEach((id) => ids.add(id));
        removed.forEach((id) => ids.delete(id));
      }
      const encoder = encoding.createEncoder();
      encoding.writeVarUint(encoder, MESSAGE_AWARENESS);
      encoding.writeVarUint8Array(encoder, awarenessProtocol.encodeAwarenessUpdate(awareness, changed));
      const msg = encoding.toUint8Array(encoder);
      for (const ws of shared.conns.keys()) send(ws, msg);
    });

    return shared;
  }

  function scheduleSave(shared) {
    if (!redis || shared.saveTimer) return;
    shared.saveTimer = setTimeout(() => save(shared), SAVE_DEBOUNCE_MS);
    shared.saveTimer.unref();
  }

  async function save(shared) {
    clearTimeout(shared.saveTimer);
    shared.saveTimer = null;
    if (!redis || !shared.loaded) return;
    const state = Buffer.from(Y.encodeStateAsUpdate(shared.doc)).toString("base64");
    await redis.client.set(`collab:doc:${shared.name}`, state, { EX: DOC_TTL_SECONDS })
      .catch((e) => log.warn(`save ${shared.name} failed: ${e.message}`));
  }

  function maybeUnload(shared) {
    if (shared.conns.size > 0) return;
    clearTimeout(shared.unloadTimer);
    shared.unloadTimer = setTimeout(async () => {
      if (shared.conns.size > 0) return;
      await save(shared);
      if (shared.conns.size > 0) return; // someone came back while we were saving
      shared.awareness.destroy();
      shared.doc.destroy();
      docs.delete(shared.name);
      if (docsOf(shared.code).length === 0) await unwatchRoom(shared.code);
    }, UNLOAD_AFTER_MS);
    shared.unloadTimer.unref();
  }

  // ------------------------------------------------------------------ connections

  function send(ws, msg) {
    if (ws.readyState !== ws.OPEN) return;
    ws.send(msg, (err) => { if (err) ws.terminate(); });
  }

  function onMessage(shared, ws, data) {
    const decoder = decoding.createDecoder(new Uint8Array(data));
    const encoder = encoding.createEncoder();
    const type = decoding.readVarUint(decoder);
    if (type === MESSAGE_SYNC) {
      const syncType = decoding.peekVarUint(decoder);
      // Step 1 only asks for state, so read-only clients may send it. Anything else writes.
      if (syncType !== syncProtocol.messageYjsSyncStep1 && !canWrite(shared, ws)) return;
      encoding.writeVarUint(encoder, MESSAGE_SYNC);
      syncProtocol.readSyncMessage(decoder, encoder, shared.doc, ws);
      if (encoding.length(encoder) > 1) send(ws, encoding.toUint8Array(encoder));
    } else if (type === MESSAGE_AWARENESS) {
      awarenessProtocol.applyAwarenessUpdate(shared.awareness, decoding.readVarUint8Array(decoder), ws);
    }
  }

  function onClose(shared, ws) {
    const ids = shared.conns.get(ws);
    shared.conns.delete(ws);
    if (ids?.size) awarenessProtocol.removeAwarenessStates(shared.awareness, [...ids], null);
    maybeUnload(shared);
  }

  async function onConnection(ws, req) {
    const url = new URL(req.url, "http://x");
    const match = url.pathname.match(PATH);
    if (!match) return ws.close(CLOSE.NOT_FOUND, "unknown document");
    const [, code, kind] = match;

    // Hold messages that arrive while we authenticate, then replay them.
    const early = [];
    ws.on("message", (d) => early.push(d));

    let claims;
    try { claims = verifyJwt(url.searchParams.get("token"), jwtSecret); }
    catch { return ws.close(CLOSE.UNAUTHORIZED, "invalid token"); }

    let view;
    try { view = await fetchRoom(code, url.searchParams.get("token")); }
    catch (e) { log.warn(`room lookup failed: ${e.message}`); return ws.close(1011, "try again"); }
    if (!view) return ws.close(CLOSE.NOT_FOUND, "no such room");
    if (view.kind !== "STUDY") return ws.close(CLOSE.FORBIDDEN, "not a study room");
    if (!view.members.some((m) => m.userId === claims.sub)) return ws.close(CLOSE.FORBIDDEN, "join the room first");

    const firstForRoom = !rooms.has(code);
    applyRoomView(code, view);
    if (firstForRoom) await watchRoom(code);
    if (ws.readyState !== ws.OPEN) return;

    ws.userId = claims.sub;
    let shared;
    try { shared = await getDoc(`${code}/${kind}`, code, kind); }
    catch (e) { log.warn(`load ${code}/${kind} failed: ${e.message}`); return ws.close(1011, "try again"); }
    if (ws.readyState !== ws.OPEN) return maybeUnload(shared); // left while it was loading
    shared.conns.set(ws, new Set());

    ws.removeAllListeners("message");
    ws.on("message", (d) => {
      try { onMessage(shared, ws, d); } catch (e) { log.warn(`bad message: ${e.message}`); ws.close(1003, "bad message"); }
    });
    ws.on("close", () => onClose(shared, ws));
    ws.isAlive = true;
    ws.on("pong", () => (ws.isAlive = true));

    // Start the sync: send our state vector, and current presence.
    const encoder = encoding.createEncoder();
    encoding.writeVarUint(encoder, MESSAGE_SYNC);
    syncProtocol.writeSyncStep1(encoder, shared.doc);
    send(ws, encoding.toUint8Array(encoder));
    const states = shared.awareness.getStates();
    if (states.size > 0) {
      const enc = encoding.createEncoder();
      encoding.writeVarUint(enc, MESSAGE_AWARENESS);
      encoding.writeVarUint8Array(enc, awarenessProtocol.encodeAwarenessUpdate(shared.awareness, [...states.keys()]));
      send(ws, encoding.toUint8Array(enc));
    }
    early.forEach((d) => onMessage(shared, ws, d));
  }

  // ------------------------------------------------------------------ http + ws

  const server = http.createServer((req, res) => {
    if (req.url === "/health") {
      res.writeHead(200, { "Content-Type": "application/json" });
      let sockets = 0;
      docs.forEach((d) => (sockets += d.conns.size));
      res.end(JSON.stringify({ status: "UP", documents: docs.size, sockets }));
      return;
    }
    res.writeHead(404).end();
  });

  const wss = new WebSocketServer({
    server,
    maxPayload: MAX_MESSAGE_BYTES,
    verifyClient: ({ origin }) => !origin || allowedOrigins.some((o) => o.test(origin)),
  });
  wss.on("connection", (ws, req) => onConnection(ws, req).catch((e) => {
    log.error(e);
    ws.close(1011, "server error");
  }));

  const heartbeat = setInterval(() => {
    wss.clients.forEach((ws) => {
      if (ws.isAlive === false) return ws.terminate();
      ws.isAlive = false;
      ws.ping();
    });
  }, PING_EVERY_MS);

  return {
    listen: () => new Promise((resolve) => server.listen(port, () => resolve(server.address().port))),
    async close() {
      clearInterval(heartbeat);
      for (const shared of docs.values()) {
        clearTimeout(shared.unloadTimer);
        await save(shared);
      }
      wss.clients.forEach((ws) => ws.terminate());
      server.closeAllConnections();
      await new Promise((resolve) => server.close(resolve));
      for (const shared of docs.values()) {
        shared.awareness.destroy(); // stops its cleanup interval
        shared.doc.destroy();
      }
      docs.clear();
    },
    stats: () => ({ documents: docs.size }),
  };
}
