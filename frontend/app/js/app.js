// CodeCircle web app: a tiny hash router plus one function per screen.

import { api, session, whenLoggedOut, ApiError, toDate } from "./api.js";
import { connectRoom } from "./live.js";
import { studyView } from "./study.js";

const view = document.getElementById("view");
const nav = document.getElementById("nav");
const toasts = document.getElementById("toasts");

// ---------------------------------------------------------------- helpers

const esc = (s) => String(s ?? "").replace(/[&<>"']/g, (c) =>
  ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[c]));

/** Cleanup callbacks for the current screen (sockets, timers), run on navigation. */
let cleanups = [];
const onLeave = (fn) => cleanups.push(fn);

function go(hash) {
  if (location.hash === hash) route(); else location.hash = hash;
}

function toast(message, kind = "info") {
  const el = document.createElement("div");
  el.className = `toast toast-${kind}`;
  el.setAttribute("role", kind === "bad" ? "alert" : "status");
  el.textContent = message;
  toasts.append(el);
  setTimeout(() => el.classList.add("out"), 3800);
  setTimeout(() => el.remove(), 4300);
}

function errorText(e) {
  return e instanceof ApiError ? e.message : "Something broke on our side. Try again.";
}

/** Wire clicks on [data-action] and submits of <form data-form> for the current screen. */
function bind(handlers) {
  view.onclick = (e) => {
    const el = e.target.closest("[data-action]");
    if (el && handlers[el.dataset.action]) handlers[el.dataset.action](el, e);
  };
  view.onsubmit = (e) => {
    const form = e.target.closest("form[data-form]");
    if (form && handlers[form.dataset.form]) {
      e.preventDefault();
      handlers[form.dataset.form](form, new FormData(form));
    }
  };
}

/** Disable a button while an async action runs, with a temporary label. */
async function busy(button, label, fn) {
  const old = button.innerHTML;
  button.disabled = true;
  button.textContent = label;
  try { return await fn(); } finally {
    if (button.isConnected) { button.disabled = false; button.innerHTML = old; }
  }
}

function clock(ms) {
  const s = Math.max(0, Math.floor(ms / 1000));
  const h = Math.floor(s / 3600), m = Math.floor((s % 3600) / 60), sec = s % 60;
  const pad = (n) => String(n).padStart(2, "0");
  return h ? `${h}:${pad(m)}:${pad(sec)}` : `${pad(m)}:${pad(sec)}`;
}

/** Update every [data-ends] element once a second. */
function startCountdowns() {
  const tick = () => view.querySelectorAll("[data-ends]").forEach((el) => {
    const left = Number(el.dataset.ends) - Date.now();
    el.textContent = clock(left);
    el.classList.toggle("hurry", left < 60_000);
  });
  tick();
  const id = setInterval(tick, 1000);
  onLeave(() => clearInterval(id));
}

const VERDICTS = {
  OK: ["Accepted", "ok"],
  WRONG_ANSWER: ["Wrong answer", "bad"],
  TIME_LIMIT_EXCEEDED: ["Time limit", "warn"],
  MEMORY_LIMIT_EXCEEDED: ["Memory limit", "warn"],
  RUNTIME_ERROR: ["Runtime error", "bad"],
  COMPILATION_ERROR: ["Compile error", "warn"],
  IDLENESS_LIMIT_EXCEEDED: ["Idleness limit", "warn"],
};
function verdictBadge(v) {
  const [label, kind] = VERDICTS[v] || [String(v).replaceAll("_", " ").toLowerCase(), "warn"];
  return `<span class="verdict verdict-${kind}">${esc(label)}</span>`;
}

const RATINGS = Array.from({ length: 28 }, (_, i) => 800 + i * 100);
const options = (values, selected) =>
  values.map((v) => `<option value="${v}"${v === selected ? " selected" : ""}>${v}</option>`).join("");

// ---------------------------------------------------------------- header

function renderNav() {
  const u = session.user;
  nav.innerHTML = u
    ? `<a href="#/">Lobby</a>
       <a href="#/leaderboard">Leaderboard</a>
       <a href="#/link">Codeforces</a>
       <span class="chip" title="Your CodeCircle rating">${esc(u.username)} · ${esc(u.rating)}</span>
       <button class="btn btn-sm btn-ghost" id="logout" type="button">Log out</button>`
    : `<a href="#/login">Log in</a><a class="btn btn-sm" href="#/signup">Sign up</a>`;
  nav.querySelector("#logout")?.addEventListener("click", () => {
    session.clear();
    toast("Logged out.");
    go("#/login");
  });
}

// ---------------------------------------------------------------- auth

function authView(mode) {
  const signup = mode === "signup";
  view.innerHTML = `
    <section class="auth panel">
      <p class="caption">${signup ? "Claim your spot." : "Back for more?"}</p>
      <h1 class="title">${signup ? "Create your account" : "Log in"}</h1>
      <form data-form="auth" novalidate>
        ${signup ? `
          <label class="field"><span>Username</span>
            <input name="username" autocomplete="username" required maxlength="20" placeholder="dp_demon">
            <small class="err" data-err="username"></small></label>
          <label class="field"><span>Email</span>
            <input name="email" type="email" autocomplete="email" required>
            <small class="err" data-err="email"></small></label>`
        : `
          <label class="field"><span>Username or email</span>
            <input name="login" autocomplete="username" required></label>`}
        <label class="field"><span>Password</span>
          <input name="password" type="password" autocomplete="${signup ? "new-password" : "current-password"}"
                 required minlength="${signup ? 8 : 1}">
          <small class="err" data-err="password"></small></label>
        <p class="err form-err" data-err="form" role="alert"></p>
        <button class="btn btn-wide" type="submit">${signup ? "Create account" : "Log in"}</button>
      </form>
      <p class="switch">${signup
        ? `Have an account? <a href="#/login">Log in</a>`
        : `New here? <a href="#/signup">Create an account</a>`}</p>
    </section>`;
  view.querySelector("input")?.focus();

  bind({
    auth: async (form, data) => {
      form.querySelectorAll("[data-err]").forEach((el) => (el.textContent = ""));
      const button = form.querySelector("button[type=submit]");
      try {
        const auth = await busy(button, signup ? "Creating…" : "Logging in…", () => signup
          ? api.register(data.get("username").trim(), data.get("email").trim(), data.get("password"))
          : api.login(data.get("login").trim(), data.get("password")));
        session.save(auth);
        toast(signup ? `Welcome, ${auth.username}.` : `Welcome back, ${auth.username}.`, "ok");
        const next = sessionStorage.getItem("cc.next");
        sessionStorage.removeItem("cc.next");
        go(next || (signup ? "#/link" : "#/"));
      } catch (e) {
        const fields = e instanceof ApiError ? e.fields : {};
        Object.entries(fields).forEach(([k, msg]) => {
          const el = form.querySelector(`[data-err="${k}"]`);
          if (el) el.textContent = msg;
        });
        if (!Object.keys(fields).length) form.querySelector('[data-err="form"]').textContent = errorText(e);
      }
    },
  });
}

// ---------------------------------------------------------------- lobby

async function cfAccountOrNull() {
  try { return await api.cfAccount(); } catch (e) {
    if (e instanceof ApiError && e.code === "not_linked") return null;
    throw e;
  }
}

async function lobbyView() {
  const account = await cfAccountOrNull();
  const u = session.user;
  view.innerHTML = `
    <section class="lobby">
      <h1 class="title">Ready, ${esc(u.username)}?</h1>
      ${account
        ? `<p class="linked">Battling as <strong>${esc(account.handle)}</strong>${account.cfRating ? ` (${account.cfRating})` : ""} on Codeforces.</p>`
        : `<div class="panel notice">
             <p><strong>Link your Codeforces handle first.</strong> Verdicts come from Codeforces, so we need to know which account is yours.</p>
             <a class="btn btn-sm" href="#/link">Link handle</a>
           </div>`}
      <div class="lobby-grid">
        <div class="panel card ranked-card">
          <p class="caption caption-red">Ranked 1v1</p>
          <div class="ranked-body" aria-live="polite"></div>
        </div>
        <form class="panel card" data-form="create">
          <p class="caption">Friend battle</p>
          <div class="row">
            <label class="field"><span>Min rating</span><select name="min">${options(RATINGS, 1000)}</select></label>
            <label class="field"><span>Max rating</span><select name="max">${options(RATINGS, 1400)}</select></label>
          </div>
          <fieldset class="field durations"><legend>Time limit</legend>
            ${[15, 30, 45, 60, 90].map((m) => `
              <label class="pick"><input type="radio" name="duration" value="${m}"${m === 30 ? " checked" : ""}><span>${m} min</span></label>`).join("")}
          </fieldset>
          <p class="err" data-err="create" role="alert"></p>
          <button class="btn btn-wide" type="submit">Create room</button>
        </form>
        <form class="panel card" data-form="join">
          <p class="caption caption-alt">Got a code?</p>
          <label class="field"><span>Room code</span>
            <input name="code" class="code-input" maxlength="6" autocomplete="off" spellcheck="false"
                   placeholder="ABC234" required pattern="[A-Za-z0-9]{6}"></label>
          <p class="hint">Six characters. Your friend has it.</p>
          <button class="btn btn-wide btn-alt" type="submit">Join room</button>
        </form>
        <div class="panel card study-card">
          <p class="caption">Study room</p>
          <p>No clock. A shared editor everyone types in, and an endless whiteboard to work it out together.</p>
          <button class="btn btn-wide btn-ghost" data-action="study" type="button">Open a study room</button>
        </div>
      </div>
    </section>`;

  // ---- ranked queue: poll status while searching (the matchmaker runs every second)
  const rankedBody = view.querySelector(".ranked-body");
  let poll = null;
  const stopPolling = () => { clearInterval(poll); poll = null; };
  onLeave(stopPolling);

  function renderRanked(s) {
    if (!account) {
      rankedBody.innerHTML = `<p>Matched against someone at your level. Wins move your rating, and beating stronger players pays more.</p>
        <p class="hint">Link your Codeforces handle to play ranked.</p>`;
      return;
    }
    if (s.state === "QUEUED") {
      rankedBody.innerHTML = `
        <div class="searching">
          <span class="radar" aria-hidden="true"></span>
          <div><strong>Finding an opponent… <span class="mono">${clock(s.waitedSeconds * 1000)}</span></strong>
            <p class="hint">Looking within ±${s.window} of ${s.rating}. The range widens the longer you wait. ${s.queueSize} in queue.</p></div>
          <button class="btn btn-sm btn-ghost" data-action="cancel-queue" type="button">Cancel</button>
        </div>`;
      return;
    }
    rankedBody.innerHTML = `
      <div class="ranked-idle">
        <p>Matched against someone at your level. Wins move your rating, and beating stronger players pays more.
           <a href="#/leaderboard">See the leaderboard</a>.</p>
        <button class="btn" data-action="queue" type="button">Find a match</button>
      </div>`;
  }

  async function refresh() {
    try {
      const s = await api.queueStatus();
      if (s.state === "MATCHED") {
        stopPolling();
        await api.ackMatch().catch(() => {});
        toast("Match found. Go.", "ok");
        go(`#/room/${s.roomCode}`);
        return;
      }
      renderRanked(s);
      if (s.state === "QUEUED" && !poll) poll = setInterval(refresh, 2000);
      if (s.state !== "QUEUED") stopPolling();
    } catch (e) { stopPolling(); toast(errorText(e), "bad"); }
  }
  renderRanked({ state: "IDLE" });
  if (account) refresh();

  bind({
    queue: (b) => busy(b, "Joining…", async () => {
      try { await api.queueRanked(); await refresh(); } catch (e) { toast(errorText(e), "bad"); }
    }),
    "cancel-queue": async () => {
      stopPolling();
      await api.leaveQueue().catch(() => {});
      refresh();
    },
    create: async (form, data) => {
      const min = Number(data.get("min")), max = Number(data.get("max"));
      const err = form.querySelector('[data-err="create"]');
      err.textContent = "";
      if (min > max) { err.textContent = "Min rating can't be above max rating."; return; }
      try {
        const room = await busy(form.querySelector("button"), "Creating…",
          () => api.createRoom(min, max, Number(data.get("duration"))));
        go(`#/room/${room.code}`);
      } catch (e) { err.textContent = errorText(e); }
    },
    study: (b) => busy(b, "Opening…", async () => {
      try { const room = await api.createStudyRoom(); go(`#/study/${room.code}`); }
      catch (e) { toast(errorText(e), "bad"); }
    }),
    join: (form, data) => {
      const code = String(data.get("code") || "").trim().toUpperCase();
      if (!/^[A-Z0-9]{6}$/.test(code)) { toast("Room codes are 6 letters and digits.", "bad"); return; }
      go(`#/room/${code}`);
    },
  });
}

// ---------------------------------------------------------------- leaderboard

const PAGE = 50;

async function leaderboardView(offset = 0) {
  const [board, matches] = await Promise.all([api.leaderboard(offset, PAGE), api.myMatches()]);
  const me = session.user.id;
  const row = (e) => `
    <tr class="${e.userId === me ? "is-me" : ""}">
      <td class="rank">${e.rank <= 3 ? `<span class="medal medal-${e.rank}">${e.rank}</span>` : e.rank}</td>
      <td>${esc(e.username)}${e.userId === me ? " <em>(you)</em>" : ""}</td>
      <td class="num">${e.rating}</td>
      <td class="num">${e.games}</td>
    </tr>`;
  const onPage = board.entries.some((e) => e.userId === me);

  view.innerHTML = `
    <section class="leaderboard">
      <h1 class="title">Leaderboard</h1>
      <p class="lede-line">${board.me
        ? `You're <strong>#${board.me.rank}</strong> of ${board.total} with <strong>${board.me.rating}</strong>.`
        : `Play a ranked match to get on the board. ${board.total} players so far.`}</p>
      <div class="board-grid">
        <div class="panel">
          <p class="caption">Global</p>
          ${board.entries.length ? `
            <table class="lb">
              <thead><tr><th>#</th><th>Player</th><th class="num">Rating</th><th class="num">Ranked games</th></tr></thead>
              <tbody>${board.entries.map(row).join("")}
                ${board.me && !onPage ? `<tr class="gap"><td colspan="4">…</td></tr>${row(board.me)}` : ""}</tbody>
            </table>
            <div class="actions">
              ${offset > 0 ? `<button class="btn btn-sm btn-ghost" data-action="page" data-offset="${Math.max(0, offset - PAGE)}" type="button">Previous</button>` : ""}
              ${offset + PAGE < board.total ? `<button class="btn btn-sm btn-ghost" data-action="page" data-offset="${offset + PAGE}" type="button">Next</button>` : ""}
            </div>`
          : `<p class="hint">Nobody has played ranked yet. Be first.</p>`}
        </div>
        <div class="panel history">
          <p class="caption caption-alt">Your last matches</p>
          ${matches.length ? `<ol class="history-list">${matches.map((m) => {
            const d = m.ratingAfter - m.ratingBefore;
            return `<li>
              <span class="verdict verdict-${m.result === "WIN" ? "ok" : m.result === "LOSS" ? "bad" : "warn"}">${m.result.toLowerCase()}</span>
              <span class="who">vs ${esc(m.opponent || "someone")}</span>
              <span class="delta ${d >= 0 ? "up" : "down"}">${d >= 0 ? "+" : ""}${d}</span>
              <span class="mono">${m.ratingAfter}</span>
            </li>`; }).join("")}</ol>`
          : `<p class="hint">No ranked matches yet.</p><a class="btn btn-sm" href="#/">Find a match</a>`}
        </div>
      </div>
    </section>`;
  bind({ page: (b) => leaderboardView(Number(b.dataset.offset)) });
}

// ---------------------------------------------------------------- codeforces link

const CHALLENGE_KEY = "cc.challenge";

async function linkView() {
  const account = await cfAccountOrNull();

  if (account) {
    view.innerHTML = `
      <section class="panel narrow">
        <p class="caption">Codeforces</p>
        <h1 class="title">Linked as ${esc(account.handle)}</h1>
        <p>${account.cfRating ? `Codeforces rating ${esc(account.cfRating)}. ` : ""}Verified ${esc(toDate(account.verifiedAt)?.toLocaleDateString())}.</p>
        <div class="actions">
          <a class="btn" href="#/">Go battle</a>
          <button class="btn btn-ghost" data-action="unlink" type="button">Unlink</button>
        </div>
      </section>`;
    bind({
      unlink: async (b) => {
        if (!confirm(`Unlink ${account.handle}? You can link it again later.`)) return;
        try { await busy(b, "Unlinking…", () => api.cfUnlink()); toast("Handle unlinked."); linkView(); }
        catch (e) { toast(errorText(e), "bad"); }
      },
    });
    return;
  }

  let challenge = null;
  try { challenge = JSON.parse(sessionStorage.getItem(CHALLENGE_KEY)); } catch { /* ignore */ }
  if (challenge && toDate(challenge.deadline) < new Date()) {
    sessionStorage.removeItem(CHALLENGE_KEY);
    challenge = null;
  }
  challenge ? renderChallenge(challenge) : renderHandleStep();
}

function renderHandleStep() {
  view.innerHTML = `
    <section class="panel narrow">
      <p class="caption">Step 1 of 2</p>
      <h1 class="title">Link your Codeforces handle</h1>
      <p>You solve on Codeforces like always. We read your verdicts from there.</p>
      <form data-form="handle">
        <label class="field"><span>Codeforces handle</span>
          <input name="handle" required maxlength="24" autocomplete="off" spellcheck="false" placeholder="tourist"></label>
        <p class="err" data-err="handle" role="alert"></p>
        <button class="btn btn-wide" type="submit">Next</button>
      </form>
    </section>`;
  view.querySelector("input").focus();
  bind({
    handle: async (form, data) => {
      const err = form.querySelector('[data-err="handle"]');
      err.textContent = "";
      try {
        const c = await busy(form.querySelector("button"), "Checking…",
          () => api.cfStartLink(String(data.get("handle")).trim()));
        sessionStorage.setItem(CHALLENGE_KEY, JSON.stringify(c));
        renderChallenge(c);
      } catch (e) { err.textContent = errorText(e); }
    },
  });
}

function renderChallenge(c) {
  const deadline = toDate(c.deadline).getTime();
  view.innerHTML = `
    <section class="panel narrow">
      <p class="caption">Step 2 of 2</p>
      <h1 class="title">Prove it's you</h1>
      <ol class="steps">
        <li>Log in to Codeforces as <strong>${esc(c.handle)}</strong>.</li>
        <li>Open the problem and submit code that <strong>doesn't compile</strong>.</li>
        <li>Come back and press the button below.</li>
      </ol>
      <p class="hint">${esc(c.instructions)}</p>
      <p class="timer-line">Time left: <span class="countdown" data-ends="${deadline}"></span></p>
      <p class="err" data-err="confirm" role="alert"></p>
      <div class="actions">
        <a class="btn btn-alt" href="${esc(c.problemUrl)}" target="_blank" rel="noopener">Open the problem ↗</a>
        <button class="btn" data-action="confirm" type="button">I submitted it</button>
      </div>
      <p class="switch"><a href="#" data-action="restart">Use a different handle</a></p>
    </section>`;
  startCountdowns();
  bind({
    confirm: async (b) => {
      const err = view.querySelector('[data-err="confirm"]');
      err.textContent = "";
      try {
        const account = await busy(b, "Checking Codeforces…", () => api.cfConfirmLink());
        sessionStorage.removeItem(CHALLENGE_KEY);
        toast(`Linked as ${account.handle}.`, "ok");
        go("#/");
      } catch (e) {
        if (e instanceof ApiError && e.code === "no_pending_verification") sessionStorage.removeItem(CHALLENGE_KEY);
        err.textContent = errorText(e);
      }
    },
    restart: (_, e) => {
      e.preventDefault();
      sessionStorage.removeItem(CHALLENGE_KEY);
      renderHandleStep();
    },
  });
}

// ---------------------------------------------------------------- room

async function roomView(code) {
  const me = session.user.id;
  const state = { room: null, subs: [], live: "connecting" };

  try {
    state.room = await api.room(code);
  } catch (e) {
    if (e instanceof ApiError && e.code === "room_not_found") {
      view.innerHTML = `
        <section class="panel narrow center">
          <div class="burst burst-sm">404</div>
          <h1 class="title">No room called ${esc(code)}</h1>
          <p>Check the code, or the room already closed.</p>
          <a class="btn" href="#/">Back to lobby</a>
        </section>`;
      return;
    }
    throw e;
  }
  if (state.room.kind === "STUDY") { go(`#/study/${code}`); return; }

  const isMember = () => state.room?.members.some((m) => m.userId === me);
  if (!isMember() && state.room.status === "WAITING") {
    try { state.room = await api.joinRoom(code); } catch (e) { toast(errorText(e), "bad"); }
  }
  if (state.room.status !== "WAITING") state.subs = await api.submissions(code);
  if (state.room.ranked && state.room.status === "FINISHED") {
    const past = (await api.myMatches().catch(() => [])).find((m) => m.roomCode === code);
    if (past) state.rated = [{ userId: me, before: past.ratingBefore, after: past.ratingAfter }];
  }

  function render() {
    const r = state.room;
    const host = r.members.find((m) => m.host);
    view.innerHTML = `
      <section class="room">
        <div class="room-main">${stage(r, host)}${r.status !== "WAITING" ? feed(r) : ""}</div>
        <aside class="room-side">${players(r)}</aside>
      </section>`;
  }

  function stage(r, host) {
    const amHost = r.hostId === me;
    if (r.status === "WAITING") {
      const unlinked = r.members.filter((m) => !m.cfHandle);
      const canStart = r.members.length >= 2 && unlinked.length === 0;
      return `
        <div class="panel stage">
          <p class="caption">Waiting room</p>
          <div class="code-block">
            <span class="code" aria-label="Room code">${esc(r.code)}</span>
            <div class="actions">
              <button class="btn btn-sm btn-alt" data-action="copy-code" type="button">Copy code</button>
              <button class="btn btn-sm btn-ghost" data-action="copy-link" type="button">Copy invite link</button>
            </div>
          </div>
          <p class="meta">Rated ${r.minRating}–${r.maxRating} · ${r.durationMinutes} minutes · up to 8 players</p>
          ${amHost ? `
            <button class="btn btn-big" data-action="start" type="button"${canStart ? "" : " disabled"}>Start battle</button>
            <p class="hint">${r.members.length < 2 ? "Need at least 2 players."
              : unlinked.length ? `Waiting on ${unlinked.map((m) => esc(m.username)).join(", ")} to link Codeforces.`
              : "Everyone's in. Hit start."}</p>`
          : `<p class="hint big-hint">Waiting for ${esc(host?.username)} to start.</p>`}
          ${isMember() ? "" : `<p class="err">You're not in this room.</p>`}
        </div>`;
    }

    const p = r.problem;
    if (r.status === "RUNNING") {
      return `
        <div class="panel stage running">
          <div class="stage-top">
            <p class="caption ${r.ranked ? "caption-red" : ""}">${r.ranked ? "Ranked 1v1" : "The problem"}</p>
            <span class="countdown countdown-big" data-ends="${toDate(r.endsAt).getTime()}" aria-label="Time left"></span>
          </div>
          <h1 class="problem-name">${esc(p.name)}</h1>
          <p class="meta">Codeforces ${esc(p.contestId)}${esc(p.index)} · rated ${esc(p.rating)}</p>
          <a class="btn btn-big" href="${esc(p.url)}" target="_blank" rel="noopener">Open on Codeforces ↗</a>
          <p class="hint">Submit there. Verdicts show up here within a few seconds. First Accepted wins.</p>
        </div>`;
    }

    // FINISHED
    const winner = r.members.find((m) => m.userId === r.winnerId);
    const iWon = r.winnerId === me;
    return `
      <div class="panel stage finished">
        <div class="burst">${r.winnerId ? (iWon ? "You win." : `${esc(winner?.username || "Someone")} wins.`) : "Time's up."}</div>
        <p class="result-line">${r.winnerId
          ? (iWon ? "Fastest Accepted in the room." : "First Accepted takes it.")
          : "Nobody got Accepted this time."}</p>
        ${r.ranked ? ratingLine() : ""}
        <p class="meta">${esc(p.name)} · <a href="${esc(p.url)}" target="_blank" rel="noopener">see the problem ↗</a></p>
        <div class="actions">
          ${r.ranked
            ? `<a class="btn" href="#/">Queue again</a><a class="btn btn-ghost" href="#/leaderboard">Leaderboard</a>`
            : `<button class="btn" data-action="rematch" type="button">Run it back</button>
               <a class="btn btn-ghost" href="#/">Back to lobby</a>`}
        </div>
      </div>`;
  }

  function ratingLine() {
    const mine = state.rated?.find((c) => c.userId === me);
    if (!mine) return `<p class="rating-line pending">Updating ratings…</p>`;
    const d = mine.after - mine.before;
    return `<p class="rating-line ${d >= 0 ? "up" : "down"}">Rating ${mine.before} → <strong>${mine.after}</strong>
      <span class="delta">${d >= 0 ? "+" : ""}${d}</span></p>`;
  }

  function feed(r) {
    const start = toDate(r.startedAt).getTime();
    const rows = [...state.subs].sort((a, b) => toDate(b.submittedAt) - toDate(a.submittedAt));
    return `
      <div class="panel feed">
        <p class="caption caption-alt">Verdicts</p>
        ${rows.length ? `<ol class="feed-list">${rows.map((s) => `
          <li class="${s.verdict === "OK" ? "is-ok" : ""}">
            <span class="at">+${clock(toDate(s.submittedAt).getTime() - start)}</span>
            <span class="who">${esc(s.handle)}</span>
            ${verdictBadge(s.verdict)}
            ${s.verdict === "OK" ? "" : `<span class="tests">passed ${esc(s.passedTests)}</span>`}
          </li>`).join("")}</ol>`
        : `<p class="hint">No submissions yet. ${r.status === "RUNNING" ? "Someone has to go first." : ""}</p>`}
      </div>`;
  }

  function players(r) {
    const tries = {};
    state.subs.forEach((s) => (tries[s.userId] = (tries[s.userId] || 0) + 1));
    return `
      <div class="panel players">
        <div class="players-head">
          <p class="caption caption-small">Players ${r.members.length}/${r.ranked ? 2 : 8}</p>
          <span class="live live-${state.live}" title="Live updates">${state.live === "live" ? "live" : state.live + "…"}</span>
        </div>
        <ul>${r.members.map((m) => `
          <li class="${m.userId === r.winnerId ? "winner" : ""}">
            <span class="avatar" aria-hidden="true">${esc(m.username.slice(0, 2))}</span>
            <span class="pname">${esc(m.username)}${m.userId === me ? ` <em>(you)</em>` : ""}
              <small>${m.cfHandle ? esc(m.cfHandle) : `<span class="missing">no handle yet</span>`}</small></span>
            ${m.host && !r.ranked ? `<span class="tag" title="Host">host</span>` : ""}
            ${r.status !== "WAITING" && tries[m.userId] ? `<span class="tries">${tries[m.userId]} tr${tries[m.userId] === 1 ? "y" : "ies"}</span>` : ""}
          </li>`).join("")}</ul>
        ${isMember() && r.status !== "FINISHED" && !(r.ranked && r.status === "RUNNING")
          ? `<button class="btn btn-sm btn-ghost btn-wide" data-action="leave" type="button">Leave room</button>` : ""}
      </div>`;
  }

  render();
  startCountdowns();

  const conn = connectRoom(code, {
    onStatus: (s) => {
      state.live = s;
      const el = view.querySelector(".live");
      if (el) { el.className = `live live-${s}`; el.textContent = s === "live" ? "live" : s + "…"; }
    },
    onEvent: async (ev) => {
      if (ev.type === "closed" || !ev.room) {
        toast("This room closed.");
        go("#/");
        return;
      }
      const before = state.room.status;
      state.room = ev.room;
      if (ev.type === "verdict" && ev.detail && !state.subs.some((s) => s.id === ev.detail.id)) {
        state.subs.push(ev.detail);
        if (ev.detail.userId !== me && ev.detail.verdict !== "OK") {
          toast(`${ev.detail.handle}: ${VERDICTS[ev.detail.verdict]?.[0] || ev.detail.verdict}`);
        }
      }
      if (ev.type === "snapshot" && ev.room.status !== "WAITING") {
        state.subs = await api.submissions(code).catch(() => state.subs); // catch up after a reconnect
      }
      if (ev.type === "started" || (before === "WAITING" && ev.room.status === "RUNNING")) {
        state.subs = [];
        toast("Go. The problem is live.", "ok");
      }
      if (ev.type === "joined") toast("Someone joined.");
      if (ev.type === "rated" && ev.detail?.changes) {
        state.rated = ev.detail.changes;
        const mine = state.rated.find((c) => c.userId === me);
        if (mine) {
          const d = mine.after - mine.before;
          toast(`Rating ${d >= 0 ? "+" : ""}${d}. Now ${mine.after}.`, d >= 0 ? "ok" : "info");
          session.update({ ...session.user, rating: mine.after });
          renderNav();
        }
      }
      if (ev.type === "finished") {
        document.body.classList.add("shake");
        setTimeout(() => document.body.classList.remove("shake"), 500);
      }
      render();
    },
  });
  onLeave(() => conn.close());

  const inviteLink = () => `${location.origin}${location.pathname}#/room/${code}`;
  const copy = async (text, msg) => {
    try { await navigator.clipboard.writeText(text); toast(msg, "ok"); }
    catch { prompt("Copy this:", text); }
  };

  bind({
    "copy-code": () => copy(code, "Code copied."),
    "copy-link": () => copy(inviteLink(), "Invite link copied."),
    start: (b) => busy(b, "Picking a problem…", async () => {
      try { state.room = await api.startRoom(code); state.subs = []; render(); }
      catch (e) { toast(errorText(e), "bad"); }
    }),
    leave: async (b) => {
      if (state.room.status === "RUNNING" && !confirm("Leave mid-battle? You can't win if you leave.")) return;
      try { await busy(b, "Leaving…", () => api.leaveRoom(code)); go("#/"); }
      catch (e) { toast(errorText(e), "bad"); }
    },
    rematch: (b) => busy(b, "Creating…", async () => {
      try {
        const r = state.room;
        const next = await api.createRoom(r.minRating, r.maxRating, r.durationMinutes);
        toast(`New room ${next.code}. Send it to the others.`, "ok");
        go(`#/room/${next.code}`);
      } catch (e) { toast(errorText(e), "bad"); }
    }),
  });
}

// ---------------------------------------------------------------- router

const routes = [
  [/^#\/login$/, () => authView("login"), true],
  [/^#\/signup$/, () => authView("signup"), true],
  [/^#\/link$/, linkView],
  [/^#\/leaderboard$/, () => leaderboardView(0)],
  [/^#\/room\/([A-Za-z0-9]{6})$/, (m) => roomView(m[1].toUpperCase())],
  [/^#\/study\/([A-Za-z0-9]{6})$/, (m) => studyView(m[1].toUpperCase(),
    { view, esc, toast, go, onLeave, bind, busy, errorText })],
  [/^#\/$/, lobbyView],
];

async function route() {
  cleanups.forEach((fn) => fn());
  cleanups = [];
  view.onclick = view.onsubmit = null;

  const hash = location.hash || "#/";
  const match = routes.find(([re]) => re.test(hash));
  if (!match) { go("#/"); return; }
  const [re, screen, isPublic] = match;

  if (!isPublic && !session.token) {
    sessionStorage.setItem("cc.next", hash);
    go("#/login");
    return;
  }
  if (isPublic && session.token) { go("#/"); return; }

  renderNav();
  view.innerHTML = `<p class="loading">Loading…</p>`;
  try {
    await screen(hash.match(re));
  } catch (e) {
    view.innerHTML = `
      <section class="panel narrow center">
        <h1 class="title">That didn't work</h1>
        <p>${esc(errorText(e))}</p>
        <button class="btn" type="button" onclick="location.reload()">Try again</button>
      </section>`;
  }
  window.scrollTo(0, 0);
}

whenLoggedOut(() => { toast("Your session ended. Log in again.", "bad"); go("#/login"); });
window.addEventListener("hashchange", route);

// Refresh the cached profile (rating may have changed) without blocking the first render.
if (session.token) api.me().then((me) => { session.update({ id: me.id, username: me.username, rating: me.rating }); renderNav(); }).catch(() => {});

route();
