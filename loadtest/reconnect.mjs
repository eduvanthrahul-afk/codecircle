// Do rooms still get live updates after everyone reconnects at once? Every count should be 0.
// Run with: SCRIPT=reconnect.mjs ./loadtest/run.sh
import { createHmac } from "node:crypto";
import WebSocket from "ws";

const HOST = process.env.TARGET || "web:8080", ROOMS = 250, PER_ROOM = 4;
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const pad = (n, len) => String(n).padStart(len, "0");
const b64 = (o) => Buffer.from(JSON.stringify(o)).toString("base64url");
const issued = Math.floor(Date.now() / 1000);
function token(i) {
  const body = `${b64({ alg: "HS256" })}.${b64({ iss: "codecircle", sub: `00000000-0000-4000-8000-${pad(i, 12)}`, username: `lt_${i}`, iat: issued - 5, exp: issued + 7200 })}`;
  return `${body}.${createHmac("sha256", process.env.JWT_SECRET).update(body).digest("base64url")}`;
}

// Study rooms are the even ones (see seed.mjs); the first of each four users is the host.
const rooms = Array.from({ length: ROOMS }, (_, k) => ({ code: `LT${pad(k * 2, 4)}`, firstUser: k * 2 * PER_ROOM }));
let heard = new Set(), locked = false, failed = false;

const connect = (room, member) => new Promise((resolve) => {
  const ws = new WebSocket(`ws://${HOST}/ws/rooms/${room.code}?token=${token(room.firstUser + member)}`);
  ws.on("message", (d) => { if (d.toString().includes('"board_locked"')) heard.add(room.code); });
  ws.on("open", () => resolve(ws));
  ws.on("error", (e) => { console.log("connect failed:", e.message); failed = true; resolve(ws); });
});
const connectAll = () => Promise.all(rooms.flatMap((r) => Array.from({ length: PER_ROOM }, (_, m) => connect(r, m))));

/** Changes something in every room and counts the rooms where nobody heard about it. */
async function check(name) {
  await sleep(2500);
  heard = new Set();
  locked = !locked;
  await Promise.all(rooms.map((r) => fetch(`http://${HOST}/api/rooms/${r.code}/whiteboard-lock`, {
    method: "POST", headers: { "Content-Type": "application/json", Authorization: `Bearer ${token(r.firstUser)}` }, body: JSON.stringify({ locked }),
  })));
  await sleep(2500);
  const silent = ROOMS - heard.size;
  if (silent) failed = true;
  console.log(`${name.padEnd(28)} silent rooms: ${silent} of ${ROOMS}`);
}

let sockets = await connectAll();
await check("first connect");
for (const gap of [0, 100, 500, 500]) {
  sockets.forEach((ws) => ws.terminate());
  await sleep(gap);
  sockets = await connectAll();
  await check(`reconnect after ${gap} ms`);
}
process.exit(failed ? 1 : 0);
