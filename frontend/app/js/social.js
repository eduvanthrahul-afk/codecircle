// Friends, presence and room invites.
//
// While the app is open it sends a heartbeat every 20 s saying where you are (lobby, a
// battle, a study room). The answer carries new room invites and the number of friend
// requests waiting, so there's no extra socket to keep alive.

import { api, session } from "./api.js";

const BEAT_MS = 20_000;
const ACTIVITY = { battle: "in a battle", study: "in a study room", online: "online" };

let beatTimer = null;
let onRequests = () => {};
const shownInvites = new Set();

/** Where the user is right now, from the URL. */
function whereAmI() {
  const m = location.hash.match(/^#\/(room|study)\/([A-Za-z0-9]{6})/);
  if (!m) return { activity: "online", roomCode: null };
  return { activity: m[1] === "room" ? "battle" : "study", roomCode: m[2].toUpperCase() };
}

/**
 * Starts the heartbeat (idempotent). ctx: { esc, toast, go }; onRequestCount(n) updates the nav badge.
 */
export function startPresence(ctx, onRequestCount) {
  onRequests = onRequestCount;
  if (beatTimer) { beat(ctx); return; }
  const tick = () => beat(ctx);
  tick();
  beatTimer = setInterval(tick, BEAT_MS);
  window.addEventListener("hashchange", tick);
  document.addEventListener("visibilitychange", () => { if (!document.hidden) tick(); });
}

export function stopPresence() {
  clearInterval(beatTimer);
  beatTimer = null;
  document.getElementById("invites")?.replaceChildren();
  shownInvites.clear();
}

async function beat(ctx) {
  if (!session.token) return;
  const { activity, roomCode } = whereAmI();
  try {
    const res = await api.heartbeat(activity, roomCode);
    onRequests(res.friendRequests);
    renderInvites(ctx, res.invites.filter((i) => i.roomCode !== roomCode));
  } catch { /* offline for a moment; the next beat tries again */ }
}

function renderInvites({ esc, toast, go }, invites) {
  const tray = document.getElementById("invites");
  if (!tray) return;
  tray.innerHTML = invites.map((i) => `
    <div class="invite panel" role="status" data-code="${esc(i.roomCode)}" data-kind="${esc(i.kind)}">
      <p><strong>${esc(i.fromUsername)}</strong> invited you to
        ${i.kind === "STUDY" ? "a study room" : "a battle"} <span class="mono">${esc(i.roomCode)}</span>.</p>
      <div class="actions">
        <button class="btn btn-sm" data-invite="join" type="button">Join</button>
        <button class="btn btn-sm btn-ghost" data-invite="dismiss" type="button">Not now</button>
      </div>
    </div>`).join("");
  invites.forEach((i) => {
    if (!shownInvites.has(i.roomCode)) { shownInvites.add(i.roomCode); toast(`${i.fromUsername} invited you.`, "ok"); }
  });
  tray.onclick = async (e) => {
    const btn = e.target.closest("[data-invite]");
    if (!btn) return;
    const card = btn.closest(".invite");
    const code = card.dataset.code;
    card.remove();
    api.dismissInvite(code).catch(() => {});
    if (btn.dataset.invite === "join") go(card.dataset.kind === "STUDY" ? `#/study/${code}` : `#/room/${code}`);
  };
}

// ---------------------------------------------------------------- invite friends (rooms)

/**
 * A small list of online friends with Invite buttons, mounted into `el`. Refreshes itself
 * every 20 s while the room screen is open.
 */
export function mountInvitePanel(el, code, { esc, toast, errorText, onLeave }) {
  const invited = new Set();
  async function load() {
    let data;
    try { data = await api.friends(); } catch { return; }
    if (!el.isConnected) return;
    const online = data.friends.filter((f) => f.activity && f.roomCode !== code);
    el.innerHTML = `
      <p class="caption caption-small">Invite friends</p>
      ${data.friends.length === 0
        ? `<p class="hint">No friends yet. <a href="#/friends">Add some</a> and invite them in one click.</p>`
        : online.length === 0
          ? `<p class="hint">None of your friends are online right now.</p>`
          : `<ul class="friend-mini">${online.map((f) => `
              <li><span class="dot dot-on" aria-hidden="true"></span>
                <span class="who">${esc(f.username)}</span>
                <button class="btn btn-sm ${invited.has(f.userId) ? "btn-ghost" : ""}" type="button"
                        data-invite-user="${esc(f.userId)}"${invited.has(f.userId) ? " disabled" : ""}>
                  ${invited.has(f.userId) ? "Invited" : "Invite"}</button></li>`).join("")}</ul>`}`;
  }
  el.addEventListener("click", async (e) => {
    const b = e.target.closest("[data-invite-user]");
    if (!b) return;
    b.disabled = true;
    try {
      await api.invite(code, b.dataset.inviteUser);
      invited.add(b.dataset.inviteUser);
      b.textContent = "Invited";
      b.classList.add("btn-ghost");
      toast("Invite sent.", "ok");
    } catch (err) { b.disabled = false; toast(errorText(err), "bad"); }
  });
  load();
  const id = setInterval(load, BEAT_MS);
  onLeave(() => clearInterval(id));
}

// ---------------------------------------------------------------- friends page

export async function friendsView({ view, esc, toast, bind, busy, errorText }) {
  let data = await api.friends();

  function render() {
    const status = (f) => f.activity
      ? `<span class="dot dot-on" aria-hidden="true"></span> ${esc(ACTIVITY[f.activity] || "online")}`
      : `<span class="dot" aria-hidden="true"></span> offline`;
    const roomLink = (f) => !f.roomCode ? "" : f.activity === "study"
      ? `<a class="btn btn-sm btn-alt" href="#/study/${esc(f.roomCode)}">Join</a>`
      : `<a class="btn btn-sm btn-alt" href="#/room/${esc(f.roomCode)}/watch">Watch</a>`;
    view.innerHTML = `
      <section class="friends">
        <h1 class="title">Friends</h1>
        <div class="friends-grid">
          <div class="panel">
            <p class="caption">Your friends</p>
            ${data.friends.length ? `<ul class="friend-list">${data.friends.map((f) => `
              <li>
                <span class="avatar" aria-hidden="true">${esc(f.username.slice(0, 2))}</span>
                <span class="pname"><a href="#/u/${esc(f.username)}">${esc(f.username)}</a>
                  <small>${esc(f.rating)} · ${status(f)}</small></span>
                ${roomLink(f)}
                <button class="icon-btn" type="button" title="Remove friend" aria-label="Remove ${esc(f.username)}"
                        data-action="remove" data-id="${esc(f.userId)}" data-name="${esc(f.username)}">×</button>
              </li>`).join("")}</ul>`
            : `<p class="hint">No friends yet. Add the people you battle with, then invite them straight into rooms.</p>`}
          </div>
          <div class="friends-side">
            <form class="panel" data-form="add" autocomplete="off">
              <p class="caption caption-alt">Add a friend</p>
              <label class="field"><span>Username</span>
                <input name="username" list="user-suggest" maxlength="20" required spellcheck="false" placeholder="dp_demon">
                <datalist id="user-suggest"></datalist></label>
              <p class="err" data-err="add" role="alert"></p>
              <button class="btn btn-wide" type="submit">Send request</button>
            </form>
            ${data.incoming.length ? `
              <div class="panel">
                <p class="caption caption-red">Requests for you</p>
                <ul class="friend-list">${data.incoming.map((u) => `
                  <li><span class="pname"><a href="#/u/${esc(u.username)}">${esc(u.username)}</a><small>${esc(u.rating)}</small></span>
                    <button class="btn btn-sm" type="button" data-action="accept" data-id="${esc(u.userId)}">Accept</button>
                    <button class="btn btn-sm btn-ghost" type="button" data-action="decline" data-id="${esc(u.userId)}">Decline</button>
                  </li>`).join("")}</ul>
              </div>` : ""}
            ${data.outgoing.length ? `
              <div class="panel">
                <p class="caption caption-small">Waiting on them</p>
                <ul class="friend-list">${data.outgoing.map((u) => `
                  <li><span class="pname"><a href="#/u/${esc(u.username)}">${esc(u.username)}</a></span>
                    <button class="btn btn-sm btn-ghost" type="button" data-action="cancel" data-id="${esc(u.userId)}">Cancel</button>
                  </li>`).join("")}</ul>
              </div>` : ""}
          </div>
        </div>
      </section>`;

    const input = view.querySelector("input[name=username]");
    let searchTimer = null;
    input.addEventListener("input", () => {
      clearTimeout(searchTimer);
      const q = input.value.trim();
      if (q.length < 2) return;
      searchTimer = setTimeout(async () => {
        const users = await api.searchUsers(q).catch(() => []);
        const list = view.querySelector("#user-suggest");
        if (list) list.innerHTML = users.map((u) => `<option value="${esc(u.username)}">`).join("");
      }, 250);
    });
  }

  async function refresh() { data = await api.friends(); render(); }
  render();

  const act = (label, fn, msg) => async (b) => {
    try { await busy(b, label, fn(b)); if (msg) toast(msg(b), "ok"); await refresh(); }
    catch (e) { toast(errorText(e), "bad"); }
  };
  bind({
    add: async (form, fd) => {
      const err = form.querySelector('[data-err="add"]');
      err.textContent = "";
      try {
        const name = String(fd.get("username")).trim();
        const res = await busy(form.querySelector("button"), "Sending…", () => api.addFriend(name));
        toast(res.relation === "FRIENDS" ? `You and ${name} are friends now.` : `Request sent to ${name}.`, "ok");
        await refresh();
      } catch (e) { err.textContent = errorText(e); }
    },
    accept: act("…", (b) => () => api.acceptFriend(b.dataset.id), () => "Friend added."),
    decline: act("…", (b) => () => api.removeFriend(b.dataset.id)),
    cancel: act("…", (b) => () => api.removeFriend(b.dataset.id)),
    remove: (b) => {
      if (!confirm(`Remove ${b.dataset.name} from your friends?`)) return;
      act("…", () => () => api.removeFriend(b.dataset.id))(b);
    },
  });
}
