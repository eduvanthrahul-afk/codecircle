import { test, before, after } from "node:test";
import assert from "node:assert/strict";
import http from "node:http";
import * as Y from "yjs";
import { WebsocketProvider } from "y-websocket";
import { createCollabServer, CLOSE } from "../src/server.js";
import { signJwt, verifyJwt } from "../src/jwt.js";

const SECRET = "test-secret-test-secret-test-secret-0123";
const HOST = "11111111-1111-1111-1111-111111111111";
const GUEST = "22222222-2222-2222-2222-222222222222";
const STRANGER = "33333333-3333-3333-3333-333333333333";
const members = [{ userId: HOST }, { userId: GUEST }];
const ROOMS = {
  STUDYA: { code: "STUDYA", kind: "STUDY", hostId: HOST, whiteboardLocked: false, members },
  LOCKED: { code: "LOCKED", kind: "STUDY", hostId: HOST, whiteboardLocked: true, members },
  BATTLE: { code: "BATTLE", kind: "BATTLE", hostId: HOST, whiteboardLocked: false, members },
};

const token = (sub, extra = {}) =>
  signJwt({ iss: "codecircle", sub, exp: Math.floor(Date.now() / 1000) + 600, ...extra }, SECRET);

let api, collab, url;
const open = [];

before(async () => {
  api = http.createServer((req, res) => {
    const code = req.url.split("/").pop();
    if (!ROOMS[code]) return res.writeHead(404).end();
    res.writeHead(200, { "Content-Type": "application/json" }).end(JSON.stringify(ROOMS[code]));
  });
  await new Promise((r) => api.listen(0, r));
  collab = createCollabServer({
    port: 0, jwtSecret: SECRET, coreApiUrl: `http://localhost:${api.address().port}`,
    log: { warn() {}, error() {} },
  });
  url = `ws://localhost:${await collab.listen()}`;
});

after(async () => {
  open.forEach((p) => { p.destroy(); p.awareness.destroy(); p.doc.destroy(); });
  await collab.close();
  api.closeAllConnections(); // fetch keeps connections alive
  await new Promise((r) => api.close(r));
});

function client(room, sub) {
  const doc = new Y.Doc();
  // disableBc: providers in one process would otherwise sync over BroadcastChannel, skipping the server.
  const provider = new WebsocketProvider(url, room, doc, { params: { token: token(sub) }, disableBc: true });
  open.push(provider);
  return { doc, provider };
}

async function until(check, ms = 3000) {
  const end = Date.now() + ms;
  while (Date.now() < end) {
    if (check()) return;
    await new Promise((r) => setTimeout(r, 25));
  }
  assert.fail("timed out waiting for condition");
}

const synced = (p) => until(() => p.synced);

function closeCodeFor(path, tok) {
  return new Promise((resolve) => {
    const ws = new WebSocket(`${url}/${path}?token=${tok}`);
    ws.onclose = (e) => resolve(e.code);
  });
}

test("edits to the shared code reach everyone in the room", async () => {
  const a = client("STUDYA/code", HOST);
  const b = client("STUDYA/code", GUEST);
  await synced(a.provider);
  await synced(b.provider);

  a.doc.getText("code").insert(0, "int main() {}");
  await until(() => b.doc.getText("code").toString() === "int main() {}");

  b.doc.getMap("meta").set("language", "cpp");
  await until(() => a.doc.getMap("meta").get("language") === "cpp");
});

test("someone joining later gets the current document", async () => {
  const a = client("STUDYA/board", HOST);
  await synced(a.provider);
  a.doc.getArray("strokes").push([{ id: "s1", points: [0, 0, 10, 10] }]);

  const late = client("STUDYA/board", GUEST);
  await until(() => late.doc.getArray("strokes").length === 1);
});

test("presence (cursors, names) is shared", async () => {
  const a = client("STUDYA/code", HOST);
  const b = client("STUDYA/code", GUEST);
  await synced(a.provider);
  await synced(b.provider);
  a.provider.awareness.setLocalStateField("user", { name: "host" });
  await until(() => [...b.provider.awareness.getStates().values()].some((s) => s.user?.name === "host"));
});

test("a locked whiteboard only accepts the host's strokes", async () => {
  const host = client("LOCKED/board", HOST);
  const guest = client("LOCKED/board", GUEST);
  await synced(host.provider);
  await synced(guest.provider);

  guest.doc.getArray("strokes").push([{ id: "guest" }]);
  host.doc.getArray("strokes").push([{ id: "host" }]);

  await until(() => guest.doc.getArray("strokes").toArray().some((s) => s.id === "host"));
  await new Promise((r) => setTimeout(r, 200));
  assert.deepEqual(host.doc.getArray("strokes").toArray().map((s) => s.id), ["host"]);
});

test("the shared code stays writable while the whiteboard is locked", async () => {
  const host = client("LOCKED/code", HOST);
  const guest = client("LOCKED/code", GUEST);
  await synced(host.provider);
  await synced(guest.provider);
  guest.doc.getText("code").insert(0, "x");
  await until(() => host.doc.getText("code").toString() === "x");
});

test("access rules", async () => {
  assert.equal(await closeCodeFor("STUDYA/code", "garbage"), CLOSE.UNAUTHORIZED);
  assert.equal(await closeCodeFor("STUDYA/code", token(HOST, { iss: "someone-else" })), CLOSE.UNAUTHORIZED);
  assert.equal(await closeCodeFor("STUDYA/code", token(STRANGER)), CLOSE.FORBIDDEN);
  assert.equal(await closeCodeFor("BATTLE/code", token(HOST)), CLOSE.FORBIDDEN);
  assert.equal(await closeCodeFor("NOROOM/code", token(HOST)), CLOSE.NOT_FOUND);
  assert.equal(await closeCodeFor("STUDYA/secrets", token(HOST)), CLOSE.NOT_FOUND);
});

test("jwt verification", () => {
  assert.equal(verifyJwt(token(HOST), SECRET).sub, HOST);
  assert.throws(() => verifyJwt(token(HOST), SECRET + "x"), /bad signature/);
  assert.throws(() => verifyJwt(token(HOST, { exp: 1 }), SECRET), /expired/);
  assert.throws(() => verifyJwt("a.b", SECRET), /malformed/);
});

// ---- saved documents

/** Just enough of node-redis: get can be made to fail or wait. */
function fakeRedis(saved) {
  const data = new Map(Object.entries(saved));
  const fake = { data, onGet: async () => {} };
  fake.client = {
    get: async (k) => { await fake.onGet(); return data.get(k) ?? null; },
    set: async (k, v) => { data.set(k, v); },
  };
  fake.subscriber = { subscribe: async () => {}, unsubscribe: async () => {} };
  return fake;
}

function savedCode(text) {
  const doc = new Y.Doc();
  doc.getText("code").insert(0, text);
  return Buffer.from(Y.encodeStateAsUpdate(doc)).toString("base64");
}

async function withServer(redis, run) {
  const server = createCollabServer({
    port: 0, jwtSecret: SECRET, coreApiUrl: `http://localhost:${api.address().port}`, redis,
    log: { warn() {}, error() {} },
  });
  const base = `ws://localhost:${await server.listen()}`;
  const mine = [];
  const join = (sub) => {
    const doc = new Y.Doc();
    const provider = new WebsocketProvider(base, "STUDYA/code", doc, { params: { token: token(sub) }, disableBc: true });
    mine.push(provider);
    return { doc, provider, text: () => doc.getText("code").toString() };
  };
  try { await run(join); } finally {
    mine.forEach((p) => { p.destroy(); p.awareness.destroy(); p.doc.destroy(); });
    await server.close();
  }
}

test("a failed load never overwrites the saved code", async () => {
  const before = savedCode("int important;");
  const redis = fakeRedis({ "collab:doc:STUDYA/code": before });
  let failures = 1;
  redis.onGet = async () => { if (failures-- > 0) throw new Error("redis is down"); };
  await withServer(redis, async (join) => {
    const a = join(HOST); // the first try is refused; the provider reconnects by itself
    await until(() => a.text() === "int important;", 5000);
  });
  const doc = new Y.Doc();
  Y.applyUpdate(doc, Buffer.from(redis.data.get("collab:doc:STUDYA/code"), "base64"));
  assert.equal(doc.getText("code").toString(), "int important;");
});

test("people who join while a document loads get all of it", async () => {
  const redis = fakeRedis({ "collab:doc:STUDYA/code": savedCode("int slow;") });
  redis.onGet = () => new Promise((r) => setTimeout(r, 300));
  await withServer(redis, async (join) => {
    const a = join(HOST), b = join(GUEST);
    await until(() => a.text() === "int slow;" && b.text() === "int slow;");
  });
});
