// Live room connection with automatic reconnect.
//
// The server sends {type, room, detail} JSON events. On every (re)connect the first
// event is a "snapshot" with the whole room, so a reconnect never leaves stale state.

import { roomSocketUrl } from "./api.js";

const PING_EVERY_MS = 25_000;
const MAX_BACKOFF_MS = 15_000;

export function connectRoom(code, { onEvent, onStatus }) {
  let ws = null;
  let closedByUs = false;
  let attempt = 0;
  let pingTimer = null;
  let retryTimer = null;

  function open() {
    onStatus?.(attempt === 0 ? "connecting" : "reconnecting");
    ws = new WebSocket(roomSocketUrl(code));

    ws.onopen = () => {
      attempt = 0;
      onStatus?.("live");
      pingTimer = setInterval(() => ws.readyState === WebSocket.OPEN && ws.send("ping"), PING_EVERY_MS);
    };

    ws.onmessage = (msg) => {
      if (msg.data === "pong") return;
      try { onEvent(JSON.parse(msg.data)); } catch (e) { console.warn("Bad room event", e); }
    };

    ws.onclose = (e) => {
      clearInterval(pingTimer);
      if (closedByUs) return;
      if (e.code === 4404) {               // room doesn't exist any more
        onEvent({ type: "closed", room: null });
        return;
      }
      if (e.code === 4403) {               // players-only battle, and we're not playing
        onEvent({ type: "forbidden", room: null });
        return;
      }
      onStatus?.("reconnecting");
      const delay = Math.min(MAX_BACKOFF_MS, 500 * 2 ** attempt++) + Math.random() * 300;
      retryTimer = setTimeout(open, delay);
    };
  }

  open();

  return {
    close() {
      closedByUs = true;
      clearInterval(pingTimer);
      clearTimeout(retryTimer);
      ws?.close();
    },
  };
}
