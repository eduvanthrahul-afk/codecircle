// Simulates 2,000 people using CodeCircle. Runs inside the load-test network (see run.sh).
//
// Each user loads the app (me, room, friends), keeps a live room socket open, sends the 20 s
// heartbeat and opens a page every 5-15 s. Study-room users also open the editor and whiteboard
// sockets, and one person per study room types a character a second. Then come three bursts:
// everyone's live socket drops at once, 60 people press Run together, 300 people log in together.
import { createHmac } from "node:crypto";
import { monitorEventLoopDelay } from "node:perf_hooks";
import WebSocket from "ws";
import * as Y from "yjs";

const HOST = process.env.TARGET || "web:8080";
const STAGES = JSON.parse(process.env.STAGES || "[[500,10],[1000,10],[2000,20]]"); // [users, seconds held]
const USERS = 2000, RUN_BURST = 60, LOGIN_BURST = 300, TIMEOUT_MS = 20_000, RUN_WAIT_MS = 60_000;

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const now = () => performance.now();
const pad = (n, len) => String(n).padStart(len, "0");

// ---- tokens, signed the way core-api does (logging 2,000 users in would only measure bcrypt)
const b64 = (o) => Buffer.from(JSON.stringify(o)).toString("base64url");
const issued = Math.floor(Date.now() / 1000);
function token(i) {
  const body = `${b64({ alg: "HS256" })}.${b64({ iss: "codecircle", sub: `00000000-0000-4000-8000-${pad(i, 12)}`, username: `lt_${i}`, iat: issued - 5, exp: issued + 7200 })}`;
  return `${body}.${createHmac("sha256", process.env.JWT_SECRET).update(body).digest("base64url")}`;
}

// ---- measurements
let times = {}, errors = {};
const lag = monitorEventLoopDelay({ resolution: 10 });
lag.enable();
const record = (name, ms) => (times[name] ??= []).push(ms);
const fail = (name) => { errors[name] = (errors[name] || 0) + 1; };
function report(title, seconds) {
  console.log(`\n== ${title}`);
  let http = 0;
  for (const [name, list] of Object.entries(times).sort()) {
    list.sort((a, b) => a - b);
    if (/^(GET|POST)/.test(name)) http += list.length;
    const q = (p) => list[Math.min(list.length - 1, Math.floor(list.length * p))].toFixed(0);
    console.log(`${name.padEnd(22)} n=${String(list.length).padEnd(6)} p50=${q(.5)} p95=${q(.95)} p99=${q(.99)} max=${q(1)} ms`);
  }
  console.log(`${Math.round(http / seconds)} requests/s | errors ${JSON.stringify(errors)} | generator lag p99 ${(lag.percentile(99) / 1e6).toFixed(0)} ms`);
  times = {}; errors = {}; lag.reset();
}

// ---- talking to the app
async function call(name, method, path, user, body) {
  const start = now();
  try {
    const res = await fetch(`http://${HOST}${path}`, {
      method, signal: AbortSignal.timeout(TIMEOUT_MS), body: body && JSON.stringify(body),
      headers: { "Content-Type": "application/json", ...(user && { Authorization: `Bearer ${user.token}` }) },
    });
    const text = await res.text();
    if (!res.ok) fail(`${name} ${res.status}`);
    return res.ok && text ? JSON.parse(text) : null;
  } catch (e) {
    fail(`${name} ${e.cause?.code || e.name}`);
    return null;
  } finally {
    record(name, now() - start);
  }
}

let expectDrops = false;
function connect(name, path, user, onMessage) {
  return new Promise((resolve) => {
    const start = now();
    const ws = new WebSocket(`ws://${HOST}${path}?token=${user.token}`, { handshakeTimeout: TIMEOUT_MS });
    let opened = false;
    ws.on("open", () => { opened = true; record(`connect ${name}`, now() - start); resolve(ws); });
    ws.on("error", (e) => { fail(`connect ${name}: ${e.message}`); resolve(ws); });
    ws.on("close", (code) => { if (opened && !expectDrops) fail(`dropped ${name} ${code}`); });
    if (onMessage) ws.on("message", onMessage);
  });
}

// ---- users
const users = [], lockSentAt = new Map(), typedAt = new Map(), runs = new Map();
const isUpdate = (d) => d[0] === 0 && d[1] === 2; // y-websocket: sync message, document update

function onLive(user) {
  return (data) => {
    const text = data.toString();
    if (text.includes('"board_locked"')) {
      const at = lockSentAt.get(user.room);
      if (at) record("live event", now() - at);
    } else if (text.includes('"run_result"')) {
      const { detail } = JSON.parse(text);
      const run = runs.get(detail.runId) || {};
      if (!run.done) runs.set(detail.runId, { done: now(), status: detail.status });
    }
  };
}
const openLive = async (u) => { u.live = await connect("live", `/ws/rooms/${u.room}`, u, onLive(u)); };

async function join(i) {
  const roomNo = Math.floor(i / 4);
  const u = { i, token: token(i), room: `LT${pad(roomNo, 4)}`, study: roomNo % 2 === 0, host: i % 4 === 0 };
  users.push(u);
  await Promise.all([call("GET me", "GET", "/api/me", u), call("GET room", "GET", `/api/rooms/${u.room}`, u), call("GET friends", "GET", "/api/friends", u)]);
  await openLive(u);
  if (u.study) {
    const editor = await connect("collab", `/collab/${u.room}/code`, u, (d) => { if (isUpdate(d) && typedAt.has(u.room)) record("typing sync", now() - typedAt.get(u.room)); });
    await connect("collab", `/collab/${u.room}/board`, u);
    if (u.host) type(u, editor);
  }
  heartbeat(u);
  browse(u);
}

async function type(u, ws) {
  const doc = new Y.Doc(), text = doc.getText("code");
  doc.on("update", (update) => {
    if (ws.readyState !== WebSocket.OPEN) return;
    const size = [];
    let n = update.length;
    while (n > 127) { size.push((n & 127) | 128); n >>= 7; }
    typedAt.set(u.room, now());
    ws.send(Buffer.concat([Buffer.from([0, 2, ...size, n]), update]));
  });
  await sleep(Math.random() * 1000);
  for (;;) { text.insert(text.length, "x"); await sleep(1000); }
}

async function heartbeat(u) {
  await sleep(Math.random() * 20_000);
  for (;;) { call("POST heartbeat", "POST", "/api/presence", u, { activity: u.study ? "study" : "battle", roomCode: u.room }); await sleep(20_000); }
}

async function browse(u) {
  for (;;) {
    await sleep(5000 + Math.random() * 10_000);
    const dice = Math.random();
    if (dice < .35) await call("GET leaderboard", "GET", "/api/leaderboard?offset=0&limit=50", u);
    else if (dice < .6) await call("GET friends", "GET", "/api/friends", u);
    else if (dice < .8) await call("GET room", "GET", `/api/rooms/${u.room}`, u);
    else await call("GET profile", "GET", `/api/users/lt_${Math.floor(Math.random() * USERS)}`, u);
  }
}

/** Hosts lock and unlock whiteboards, 5 a second in all, to time live events. */
let locking = false;
(async () => {
  for (;;) {
    await sleep(200);
    if (!locking) continue;
    const hosts = users.filter((u) => u.study && u.host);
    const u = hosts[Math.floor(Math.random() * hosts.length)];
    u.locked = !u.locked;
    lockSentAt.set(u.room, now());
    call("POST lock", "POST", `/api/rooms/${u.room}/whiteboard-lock`, u, { locked: u.locked });
  }
})();

// ---- the test
for (const [target, hold] of STAGES) {
  const from = users.length, start = now(), joining = [];
  for (let i = from; i < target; i++) { joining.push(join(i)); if (i % 10 === 9) await sleep(100); }
  await Promise.all(joining);
  report(`JOINING ${from} -> ${target} users`, (now() - start) / 1000);
  locking = true;
  await sleep(hold * 1000);
  locking = false;
  report(`STEADY ${target} users`, hold);
}

expectDrops = true;
users.forEach((u) => u.live.terminate());
await sleep(500);
times = {}; errors = {};
let start = now();
await Promise.all(users.map(openLive));
expectDrops = false;
report(`ALL ${users.length} LIVE SOCKETS RECONNECT AT ONCE: ${((now() - start) / 1000).toFixed(1)} s`, (now() - start) / 1000);

const PROGRAMS = [
  ["cpp", "#include <bits/stdc++.h>\nint main(){std::cout<<42;}"], ["python", "print(42)"],
  ["cpp", "#include <bits/stdc++.h>\nint main(){std::cout<<7;}"], ["java", "public class Main{public static void main(String[] a){System.out.print(42);}}"],
  ["cpp", "#include <bits/stdc++.h>\nint main(){}"], ["python", "print(1)"],
];
start = now();
const queued = [];
await Promise.all(users.filter((u) => u.study && u.host).slice(0, RUN_BURST).map(async (u, k) => {
  const [language, source] = PROGRAMS[k % PROGRAMS.length];
  const run = await call("POST run", "POST", `/api/rooms/${u.room}/runs`, u, { language, source, stdin: "" });
  if (run) queued.push(run.runId);
}));
while (queued.some((id) => !runs.get(id)?.done) && now() - start < RUN_WAIT_MS) await sleep(50);
const waits = queued.map((id) => runs.get(id)?.done).filter(Boolean).map((t) => (t - start) / 1000).sort((a, b) => a - b);
const statuses = {};
for (const id of queued) { const s = runs.get(id)?.status || "NOT FINISHED"; statuses[s] = (statuses[s] || 0) + 1; }
report(`${RUN_BURST} RUNS AT ONCE: ${waits.length} finished, median wait ${waits[Math.floor(waits.length / 2)]?.toFixed(1)} s, last ${waits.at(-1)?.toFixed(1)} s, ${JSON.stringify(statuses)}`, (now() - start) / 1000);

start = now();
await Promise.all(Array.from({ length: LOGIN_BURST }, (_, i) => call("POST login", "POST", "/api/auth/login", null, { login: `lt_${i}`, password: "local-test-123" })));
report(`${LOGIN_BURST} LOGINS AT ONCE: ${((now() - start) / 1000).toFixed(1)} s`, (now() - start) / 1000);
process.exit(0);
