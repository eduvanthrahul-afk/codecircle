// Thin client for the core-api REST endpoints. Stores the JWT in localStorage.

const API = (window.CODECIRCLE_API || "http://localhost:8080").replace(/\/$/, "");
const TOKEN_KEY = "cc.token";
const USER_KEY = "cc.user";

export class ApiError extends Error {
  constructor(status, code, message, fields = {}) {
    super(message);
    this.status = status;
    this.code = code;
    this.fields = fields;
  }
}

export const session = {
  get token() { return localStorage.getItem(TOKEN_KEY); },
  get user() {
    try { return JSON.parse(localStorage.getItem(USER_KEY)); } catch { return null; }
  },
  save(auth) {
    localStorage.setItem(TOKEN_KEY, auth.token);
    localStorage.setItem(USER_KEY, JSON.stringify({
      id: auth.userId, username: auth.username, rating: auth.rating,
    }));
  },
  update(user) { localStorage.setItem(USER_KEY, JSON.stringify(user)); },
  clear() {
    localStorage.removeItem(TOKEN_KEY);
    localStorage.removeItem(USER_KEY);
  },
};

/** Listeners called when the server rejects our token (expired or invalid). */
const onUnauthorized = new Set();
export function whenLoggedOut(fn) { onUnauthorized.add(fn); }

async function request(method, path, body) {
  const headers = {};
  if (body !== undefined) headers["Content-Type"] = "application/json";
  if (session.token) headers["Authorization"] = "Bearer " + session.token;

  let res;
  try {
    res = await fetch(API + path, {
      method, headers, body: body === undefined ? undefined : JSON.stringify(body),
    });
  } catch {
    throw new ApiError(0, "offline", "Can't reach the server. Is the backend running?");
  }

  if (res.status === 401 && session.token) {
    session.clear();
    onUnauthorized.forEach((fn) => fn());
    throw new ApiError(401, "unauthorized", "Your session ended. Log in again.");
  }
  if (res.status === 204) return null;

  const text = await res.text();
  const data = text ? safeJson(text) : null;
  if (!res.ok) {
    throw new ApiError(res.status, data?.code || "error",
      data?.message || `Something went wrong (${res.status}).`, data?.fields || {});
  }
  return data;
}

function safeJson(text) {
  try { return JSON.parse(text); } catch { return null; }
}

export const api = {
  register: (username, email, password) => request("POST", "/api/auth/register", { username, email, password }),
  login: (login, password) => request("POST", "/api/auth/login", { login, password }),
  me: () => request("GET", "/api/me"),

  cfAccount: () => request("GET", "/api/codeforces/account"),
  cfStartLink: (handle) => request("POST", "/api/codeforces/link", { handle }),
  cfConfirmLink: () => request("POST", "/api/codeforces/link/confirm"),
  cfUnlink: () => request("DELETE", "/api/codeforces/account"),

  createRoom: (minRating, maxRating, durationMinutes) =>
    request("POST", "/api/rooms", { minRating, maxRating, durationMinutes }),
  queueRanked: () => request("POST", "/api/matchmaking/queue"),
  leaveQueue: () => request("DELETE", "/api/matchmaking/queue"),
  queueStatus: () => request("GET", "/api/matchmaking/status"),
  ackMatch: () => request("POST", "/api/matchmaking/ack"),
  leaderboard: (offset = 0, limit = 50) => request("GET", `/api/leaderboard?offset=${offset}&limit=${limit}`),
  myMatches: () => request("GET", "/api/me/matches"),

  runCode: (code, language, source, stdin) =>
    request("POST", `/api/rooms/${encodeURIComponent(code)}/runs`, { language, source, stdin }),
  createStudyRoom: () => request("POST", "/api/rooms", { kind: "STUDY" }),
  lockWhiteboard: (code, locked) =>
    request("POST", `/api/rooms/${encodeURIComponent(code)}/whiteboard-lock`, { locked }),
  room: (code) => request("GET", `/api/rooms/${encodeURIComponent(code)}`),
  joinRoom: (code) => request("POST", `/api/rooms/${encodeURIComponent(code)}/join`),
  leaveRoom: (code) => request("POST", `/api/rooms/${encodeURIComponent(code)}/leave`),
  startRoom: (code) => request("POST", `/api/rooms/${encodeURIComponent(code)}/start`),
  submissions: (code) => request("GET", `/api/rooms/${encodeURIComponent(code)}/submissions`),
};

/** ws://host/ws/rooms/CODE?token=... built from the API base URL. */
export function roomSocketUrl(code) {
  const base = API.replace(/^http/, "ws");
  return `${base}/ws/rooms/${encodeURIComponent(code)}?token=${encodeURIComponent(session.token)}`;
}

/** The server may send Instants as ISO strings or epoch seconds; accept both. */
export function toDate(v) {
  if (v == null) return null;
  return typeof v === "number" ? new Date(v * 1000) : new Date(v);
}
