// A player's profile: record, rating graph, recent battles and problems solved in battles.

import { api, session, ApiError, toDate } from "./api.js";

const RESULT = { WIN: ["win", "ok"], LOSS: ["loss", "bad"], DRAW: ["draw", "warn"] };

function ratingGraph(points, current, esc) {
  if (points.length === 0) {
    return `<p class="hint">No ranked matches yet, so no rating history. Rating starts at ${esc(current)}.</p>`;
  }
  const series = points;
  const W = 640, H = 220, padL = 46, padR = 14, padT = 14, padB = 26;
  const ratings = series.map((p) => p.rating);
  let lo = Math.min(...ratings), hi = Math.max(...ratings);
  if (hi - lo < 100) { const mid = (hi + lo) / 2; lo = mid - 50; hi = mid + 50; }
  lo = Math.floor(lo / 50) * 50; hi = Math.ceil(hi / 50) * 50;
  const x = (i) => padL + (series.length === 1 ? 0 : (i / (series.length - 1)) * (W - padL - padR));
  const y = (r) => padT + (1 - (r - lo) / (hi - lo)) * (H - padT - padB);
  const step = (hi - lo) / 4;
  const grid = [0, 1, 2, 3, 4].map((k) => {
    const r = Math.round(lo + k * step);
    return `<line x1="${padL}" x2="${W - padR}" y1="${y(r)}" y2="${y(r)}" class="g-grid"/>
            <text x="${padL - 6}" y="${y(r) + 4}" class="g-label" text-anchor="end">${r}</text>`;
  }).join("");
  const path = series.map((p, i) => `${i ? "L" : "M"}${x(i).toFixed(1)},${y(p.rating).toFixed(1)}`).join(" ");
  const dots = series.map((p, i) => {
    const kind = RESULT[p.result]?.[1] || "warn";
    const when = toDate(p.at)?.toLocaleDateString() || "";
    return `<circle cx="${x(i)}" cy="${y(p.rating)}" r="4.5" class="g-dot g-${kind}">
              <title>${esc(p.rating)} after a ${esc((p.result || "").toLowerCase())} · ${esc(when)}</title></circle>`;
  }).join("");
  const first = toDate(points[0].at)?.toLocaleDateString() || "";
  const last = toDate(points[points.length - 1].at)?.toLocaleDateString() || "";
  return `
    <svg class="graph" viewBox="0 0 ${W} ${H}" role="img"
         aria-label="Rating over ${points.length} ranked matches, now ${esc(current)}">
      ${grid}
      <path d="${path}" class="g-line"/>
      ${dots}
      <text x="${padL}" y="${H - 6}" class="g-label">${esc(first)}</text>
      <text x="${W - padR}" y="${H - 6}" class="g-label" text-anchor="end">${esc(last)}</text>
    </svg>`;
}

export async function profileView(username, { view, esc, toast, bind, busy, errorText }) {
  let p;
  try {
    p = await api.profile(username);
  } catch (e) {
    if (e instanceof ApiError && e.code === "user_not_found") {
      view.innerHTML = `
        <section class="panel narrow center">
          <h1 class="title">No player called ${esc(username)}</h1>
          <a class="btn" href="#/leaderboard">See the leaderboard</a>
        </section>`;
      return;
    }
    throw e;
  }
  const me = session.user.id === p.userId;
  const r = p.record;

  const friendButton = () => ({
    SELF: `<a class="btn btn-sm btn-ghost" href="#/friends">Your friends</a>`,
    NONE: `<button class="btn btn-sm" data-action="add" type="button">Add friend</button>`,
    OUTGOING: `<span class="chip">Request sent</span>`,
    INCOMING: `<button class="btn btn-sm" data-action="add" type="button">Accept friend request</button>`,
    FRIENDS: `<span class="chip">Friends</span>`,
  }[p.relation] || "");

  const tile = (label, value, extra = "") =>
    `<div class="stat ${extra}"><span class="stat-value">${esc(value)}</span><span class="stat-label">${esc(label)}</span></div>`;
  const winRate = r.battles ? Math.round((r.wins / r.battles) * 100) + "%" : "–";

  view.innerHTML = `
    <section class="profile">
      <div class="profile-head">
        <span class="avatar avatar-big" aria-hidden="true">${esc(p.username.slice(0, 2))}</span>
        <div class="profile-name">
          <h1 class="title">${esc(p.username)}${me ? " <em class=\"you\">(you)</em>" : ""}</h1>
          <p class="meta">Rating <strong>${esc(p.rating)}</strong>
            ${p.cfHandle ? ` · Codeforces <a href="https://codeforces.com/profile/${encodeURIComponent(p.cfHandle)}" target="_blank" rel="noopener">${esc(p.cfHandle)}</a>${p.cfRating ? ` (${esc(p.cfRating)})` : ""}` : ""}
            · joined ${esc(toDate(p.joinedAt)?.toLocaleDateString())}</p>
        </div>
        <div class="profile-actions">${friendButton()}</div>
      </div>

      <div class="stats">
        ${tile("Battles", r.battles)}
        ${tile("Wins", r.wins, "stat-ok")}
        ${tile("Losses", r.losses, "stat-bad")}
        ${tile("Draws", r.draws)}
        ${tile("Win rate", winRate)}
        ${tile("Ranked W-L-D", `${r.rankedWins}-${r.rankedLosses}-${r.rankedDraws}`)}
        ${tile("Solved in battles", p.solvedCount)}
      </div>

      <div class="profile-grid">
        <div class="panel">
          <p class="caption">Rating</p>
          ${ratingGraph(p.ratingHistory, p.rating, esc)}
        </div>
        <div class="panel">
          <p class="caption caption-alt">Strongest tags</p>
          ${p.topTags.length ? `<ul class="tag-bars">${p.topTags.map((t) => `
            <li><span class="tag-name">${esc(t.tag)}</span>
              <span class="bar" style="--w:${Math.round((t.solved / p.topTags[0].solved) * 100)}%"></span>
              <span class="mono">${esc(t.solved)}</span></li>`).join("")}</ul>`
          : `<p class="hint">Solve problems in battles and your best topics show up here.</p>`}
        </div>
        <div class="panel">
          <p class="caption">Recent battles</p>
          ${p.recent.length ? `<ol class="history-list">${p.recent.map((b) => {
            const [label, kind] = RESULT[b.result];
            const d = b.ratingDelta;
            return `<li>
              <span class="verdict verdict-${kind}">${label}</span>
              <a class="who" href="#/room/${esc(b.roomCode)}/watch" title="Open the battle">
                ${b.ranked ? "Ranked · " : ""}${b.problems > 1 ? `${esc(b.problems)} problems` : esc(b.problemName || "battle")}</a>
              <span class="hint-inline">${b.result === "LOSS" && b.winner ? `${esc(b.winner)} won` : `${esc(b.players)} players`}</span>
              ${d == null ? "" : `<span class="delta ${d >= 0 ? "up" : "down"}">${d >= 0 ? "+" : ""}${esc(d)}</span>`}
            </li>`; }).join("")}</ol>`
          : `<p class="hint">No finished battles yet.</p>`}
        </div>
        <div class="panel">
          <p class="caption caption-alt">Solved in battles</p>
          ${p.solved.length ? `<ul class="solved-list">${p.solved.map((s) => `
            <li><a href="https://codeforces.com/problemset/problem/${esc(s.contestId)}/${esc(s.index)}" target="_blank" rel="noopener">
              <span class="mono">${esc(s.contestId)}${esc(s.index)}</span> ${esc(s.name)}</a>
              <span class="tag">${esc(s.rating)}</span></li>`).join("")}</ul>`
          : `<p class="hint">Nothing yet. Every Accepted in a battle lands here.</p>`}
        </div>
      </div>
    </section>`;

  bind({
    add: (b) => busy(b, "Sending…", async () => {
      try {
        const res = await api.addFriendById(p.userId);
        toast(res.relation === "FRIENDS" ? `You and ${p.username} are friends now.` : "Friend request sent.", "ok");
        profileView(username, { view, esc, toast, bind, busy, errorText });
      } catch (e) { toast(errorText(e), "bad"); }
    }),
  });
}
