// End-to-end check against the running stack: npm run e2e
// Needs core-api, collab-server, Redis and the smoke_host / smoke_guest test users.
import * as Y from "yjs";
import { WebsocketProvider } from "y-websocket";

const API = "http://localhost:8080", COLLAB = "ws://localhost:1234";
const post = async (path, token, body) => {
  const r = await fetch(API + path, { method: "POST", headers: { "Content-Type": "application/json", ...(token && { Authorization: "Bearer " + token }) }, body: body && JSON.stringify(body) });
  return { status: r.status, json: await r.json().catch(() => null) };
};
const login = async (u) => (await post("/api/auth/login", null, { login: u, password: "smoke-pass-123" })).json.token;
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const until = async (f, ms = 4000) => { const end = Date.now() + ms; while (Date.now() < end) { if (f()) return true; await sleep(25); } return false; };

const host = await login("smoke_host"), guest = await login("smoke_guest");
const room = (await post("/api/rooms", host, { kind: "STUDY" })).json;
console.log("study room:", room.code, room.kind);
console.log("battle start in study room:", (await post(`/api/rooms/${room.code}/start`, host)).json?.code);
console.log("guest join:", (await post(`/api/rooms/${room.code}/join`, guest)).status);

const mk = (doc, name, token) => new WebsocketProvider(COLLAB, `${room.code}/${name}`, doc, { params: { token }, disableBc: true });
const hc = new Y.Doc(), gc = new Y.Doc(), hb = new Y.Doc(), gb = new Y.Doc();
const ps = [mk(hc, "code", host), mk(gc, "code", guest), mk(hb, "board", host), mk(gb, "board", guest)];
await until(() => ps.every((p) => p.synced));

gc.getText("code").insert(0, "int x = 42;");
console.log("code synced to host:", await until(() => hc.getText("code").toString() === "int x = 42;"));
gb.getArray("strokes").push([{ id: "g1" }]);
console.log("unlocked: guest stroke reached host:", await until(() => hb.getArray("strokes").length === 1));

console.log("guest tries to lock:", (await post(`/api/rooms/${room.code}/whiteboard-lock`, guest, { locked: true })).json?.code);
console.log("host locks:", (await post(`/api/rooms/${room.code}/whiteboard-lock`, host, { locked: true })).json?.whiteboardLocked);
await sleep(300); // lock travels core-api -> Redis -> collab-server
gb.getArray("strokes").push([{ id: "g2" }]);
hb.getArray("strokes").push([{ id: "h1" }]);
await until(() => gb.getArray("strokes").toArray().some((s) => s.id === "h1"));
await sleep(300);
console.log("locked: host board =", JSON.stringify(hb.getArray("strokes").toArray().map((s) => s.id)), "(g2 must be missing)");

await post(`/api/rooms/${room.code}/whiteboard-lock`, host, { locked: false });
await sleep(300);
const fresh = new Y.Doc();
const p5 = mk(fresh, "board", guest); ps.push(p5);
await until(() => p5.synced);
fresh.getArray("strokes").push([{ id: "g3" }]);
console.log("unlocked again: guest stroke reached host:", await until(() => hb.getArray("strokes").toArray().some((s) => s.id === "g3")));

const closes = [];
ps[1].on("connection-close", (e) => e && closes.push(e.code));
console.log("guest leaves:", (await post(`/api/rooms/${room.code}/leave`, guest)).status);
console.log("guest socket closed with:", await until(() => closes.includes(4411)) ? 4411 : closes);

ps.forEach((p) => { p.destroy(); p.awareness.destroy(); });
await sleep(2500); // let the debounced save land
console.log("ROOM", room.code);
process.exit(0);
