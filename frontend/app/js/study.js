// Study room: shared code editor + infinite whiteboard, synced by the collab server.

import { api, session, ApiError } from "./api.js";
import { connectRoom } from "./live.js";
import { Whiteboard } from "./whiteboard.js";

const COLLAB = (window.CODECIRCLE_COLLAB || "ws://localhost:1234").replace(/\/$/, "");

const TEMPLATES = {
  cpp: `#include <bits/stdc++.h>
using namespace std;

int main() {
    ios::sync_with_stdio(false);
    cin.tie(nullptr);

    return 0;
}
`,
  java: `import java.util.*;
import java.io.*;

public class Main {
    public static void main(String[] args) throws IOException {
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in));

    }
}
`,
  python: `import sys
input = sys.stdin.readline

def main():
    pass

main()
`,
};
const LANG_LABELS = { cpp: "C++", java: "Java", python: "Python" };
const COLORS = ["#FF3B3B", "#8B5CFF", "#2BD46B", "#FF9F1C", "#00A6FB", "#F72585", "#3A86FF", "#06D6A0"];
const INK = ["#000000", "#FF3B3B", "#2B6BFF", "#1FAF5A", "#8B5CFF", "#FF9F1C"];

/** Close codes from the collab server that mean "stop retrying". */
const FATAL = { 4401: "Your session ended. Log in again.", 4403: "You're not in this room.",
  4404: "This room doesn't exist.", 4410: "This room closed.", 4411: "You left this room." };

function colorFor(id) {
  let h = 0;
  for (const c of id) h = (h * 31 + c.charCodeAt(0)) | 0;
  return COLORS[Math.abs(h) % COLORS.length];
}

/** "1520B", "1520 b", or a Codeforces problem link → { contestId, index }, else null. */
export function parseProblem(text) {
  const s = String(text || "").trim();
  const m = s.match(/(?:problemset\/problem|contest|gym)\/(\d+)\/(?:problem\/)?([A-Za-z]\d?)\b/)
    || s.match(/^(\d+)\s*([A-Za-z]\d?)$/);
  return m ? { contestId: Number(m[1]), index: m[2].toUpperCase() } : null;
}

const EXT = { cpp: "cpp", java: "java", python: "py" };
const RATINGS = Array.from({ length: 28 }, (_, i) => 800 + i * 100);

export async function studyView(code, { view, esc, toast, go, onLeave, bind, busy, errorText, mountInvitePanel }) {
  const me = session.user;

  let room = await api.room(code).catch((e) => {
    if (e instanceof ApiError && e.code === "room_not_found") return null;
    throw e;
  });
  if (!room) {
    view.innerHTML = `
      <section class="panel narrow center">
        <h1 class="title">No room called ${esc(code)}</h1>
        <p>Check the code, or the room already closed.</p>
        <a class="btn" href="#/">Back to lobby</a>
      </section>`;
    return;
  }
  if (room.kind !== "STUDY") { go(`#/room/${code}`); return; }
  if (!room.members.some((m) => m.userId === me.id)) room = await api.joinRoom(code);

  view.innerHTML = `
    <section class="study" data-layout="both">
      <div class="study-bar panel">
        <p class="caption">Study room</p>
        <button class="code code-sm" data-action="copy-link" type="button" title="Copy invite link">${esc(code)}</button>
        <ul class="people" aria-label="People here"></ul>
        <div class="study-problem" aria-live="polite"></div>
        <div class="study-bar-right">
          <div class="pop-wrap">
            <button class="btn btn-sm btn-alt" data-action="toggle-invite" type="button" aria-expanded="false">Invite</button>
            <div class="panel pop invite-pop" hidden></div>
          </div>
          <div class="pop-wrap">
            <button class="btn btn-sm btn-ghost" data-action="toggle-export" type="button" aria-expanded="false">Save</button>
            <div class="panel pop export-pop" hidden>
              <button class="btn btn-sm btn-wide" data-action="save-code" type="button">Code file</button>
              <button class="btn btn-sm btn-wide" data-action="save-board" type="button">Board as PNG</button>
              <p class="hint">The room itself keeps code and board for a week.</p>
            </div>
          </div>
          <div class="seg" role="group" aria-label="Layout">
            <button type="button" data-action="layout" data-layout="code">Code</button>
            <button type="button" data-action="layout" data-layout="both" aria-pressed="true">Both</button>
            <button type="button" data-action="layout" data-layout="board">Board</button>
          </div>
          <button class="btn btn-sm btn-ghost" data-action="leave" type="button">Leave</button>
        </div>
      </div>
      <form class="panel problem-picker" data-form="problem" hidden>
        <label class="field"><span>Problem</span>
          <input name="problem" placeholder="1520B or a Codeforces link" autocomplete="off" spellcheck="false"></label>
        <button class="btn btn-sm" type="submit">Set</button>
        <span class="or">or random</span>
        <select name="min" aria-label="Lowest rating">${RATINGS.map((r) => `<option${r === 1200 ? " selected" : ""}>${r}</option>`).join("")}</select>
        <select name="max" aria-label="Highest rating">${RATINGS.map((r) => `<option${r === 1600 ? " selected" : ""}>${r}</option>`).join("")}</select>
        <button class="btn btn-sm btn-alt" data-action="random-problem" type="button">Random unsolved</button>
        <button class="btn btn-sm btn-ghost" data-action="clear-problem" type="button">Clear</button>
        <button class="icon-btn" data-action="toggle-picker" type="button" aria-label="Close">×</button>
      </form>
      <div class="study-split">
        <div class="panel pane pane-code">
          <div class="pane-head">
            <span class="pane-title">Code</span>
            <select class="lang" aria-label="Language">
              ${Object.entries(LANG_LABELS).map(([k, v]) => `<option value="${k}">${v}</option>`).join("")}
            </select>
            <button class="btn btn-sm run-btn" data-action="run" type="button" title="Run (Ctrl+Enter)">Run ▶</button>
            <span class="sync" data-sync="code">connecting…</span>
          </div>
          <div class="editor"></div>
          <div class="io">
            <div class="seg io-tabs" role="group" aria-label="Input and output">
              <button type="button" data-action="io-tab" data-tab="input" aria-pressed="true">Input</button>
              <button type="button" data-action="io-tab" data-tab="tests">Tests</button>
              <button type="button" data-action="io-tab" data-tab="output">Output</button>
            </div>
            <textarea class="stdin" spellcheck="false" aria-label="Program input"
                      placeholder="Input for the program (stdin). Only you see this box."></textarea>
            <div class="testcases" hidden>
              <div class="tests-list"></div>
              <div class="actions">
                <button class="btn btn-sm run-btn" data-action="run-tests" type="button">Run tests ▶</button>
                <button class="btn btn-sm btn-ghost" data-action="add-test" type="button">Add a test</button>
              </div>
            </div>
            <div class="output" hidden aria-live="polite">
              <p class="hint">Press Run. Everyone in the room sees the result.</p>
            </div>
          </div>
        </div>
        <div class="panel pane pane-board">
          <div class="pane-head tools">
            <span class="pane-title">Board</span>
            <div class="seg" role="group" aria-label="Tool">
              <button type="button" data-action="tool" data-tool="pen" aria-pressed="true" title="Pen (P)">Pen</button>
              <button type="button" data-action="tool" data-tool="eraser" title="Eraser (E)">Eraser</button>
              <button type="button" data-action="tool" data-tool="hand" title="Move (H, or hold Space)">Move</button>
            </div>
            <div class="swatches" role="group" aria-label="Color">
              ${INK.map((c, i) => `<button type="button" class="swatch" data-action="color" data-color="${c}" style="--c:${c}"
                 aria-label="Color ${c}"${i === 0 ? ' aria-pressed="true"' : ""}></button>`).join("")}
            </div>
            <select class="size" aria-label="Pen size">
              <option value="2">Thin</option><option value="4" selected>Medium</option><option value="9">Thick</option>
            </select>
            <button type="button" class="icon-btn" data-action="undo" title="Undo (Ctrl+Z)">↶</button>
            <button type="button" class="icon-btn" data-action="redo" title="Redo (Ctrl+Y)">↷</button>
            <button type="button" class="icon-btn" data-action="zoom-out" title="Zoom out">−</button>
            <button type="button" class="icon-btn" data-action="zoom-reset" title="Reset view">⌂</button>
            <button type="button" class="icon-btn" data-action="zoom-in" title="Zoom in">+</button>
            <button type="button" class="btn btn-sm btn-ghost" data-action="clear">Clear</button>
            <label class="lock" hidden><input type="checkbox" data-action="lock"> Lock for teaching</label>
            <span class="sync" data-sync="board">connecting…</span>
          </div>
          <div class="board-wrap">
            <canvas class="board" aria-label="Shared whiteboard"></canvas>
            <p class="locked-note" hidden>The host locked the board. Watch, or ask them to unlock it.</p>
          </div>
        </div>
      </div>
    </section>`;

  const $ = (sel) => view.querySelector(sel);
  const lib = await import("../vendor/collab.js");
  const { Y, WebsocketProvider, yCollab, EditorView, basicSetup, EditorState, Compartment, keymap, indentWithTab } = lib;
  const langs = { cpp: lib.cpp, java: lib.java, python: lib.python };

  const color = colorFor(me.id);
  const user = { id: me.id, name: me.username, color, colorLight: color + "33" };
  const params = { token: session.token };

  // ---------------------------------------------------------------- code editor
  const codeDoc = new Y.Doc();
  const codeProvider = new WebsocketProvider(COLLAB, `${code}/code`, codeDoc, { params, disableBc: true });
  codeProvider.awareness.setLocalStateField("user", user);
  const ytext = codeDoc.getText("code");
  const meta = codeDoc.getMap("meta");
  const undoManager = new Y.UndoManager(ytext);
  const language = new Compartment();
  const currentLang = () => meta.get("language") || "cpp";

  const editor = new EditorView({
    parent: $(".editor"),
    state: EditorState.create({
      doc: ytext.toString(),
      extensions: [
        basicSetup,
        keymap.of([indentWithTab]),
        language.of(langs[currentLang()]()),
        yCollab(ytext, codeProvider.awareness, { undoManager }),
        EditorView.theme({
          "&": { height: "100%", fontSize: "15px" },
          ".cm-scroller": { fontFamily: "ui-monospace, 'Cascadia Mono', Consolas, monospace" },
          ".cm-gutters": { background: "#FFFBE0", borderRight: "3px solid #000" },
          ".cm-ySelectionInfo": { fontFamily: "'Patrick Hand', sans-serif", fontSize: "13px", padding: "1px 4px", opacity: 1 },
        }),
      ],
    }),
  });

  const langSelect = $(".lang");
  langSelect.value = currentLang();
  langSelect.onchange = () => {
    const next = langSelect.value, prev = currentLang();
    codeDoc.transact(() => {
      // Swap the starter template if nobody has written anything yet.
      if (ytext.toString() === TEMPLATES[prev]) {
        ytext.delete(0, ytext.length);
        ytext.insert(0, TEMPLATES[next]);
      }
      meta.set("language", next);
    });
  };
  meta.observe(() => {
    langSelect.value = currentLang();
    editor.dispatch({ effects: language.reconfigure(langs[currentLang()]()) });
  });

  codeProvider.once("sync", () => {
    // First person into a fresh room sets it up. The host only, so two people can't both do it.
    if (!meta.get("language") && room.hostId === me.id && ytext.length === 0) {
      codeDoc.transact(() => { meta.set("language", "cpp"); ytext.insert(0, TEMPLATES.cpp); });
    }
  });

  // ---------------------------------------------------------------- whiteboard
  const boardDoc = new Y.Doc();
  const boardProvider = new WebsocketProvider(COLLAB, `${code}/board`, boardDoc, { params, disableBc: true });
  boardProvider.awareness.setLocalStateField("user", user);
  const board = new Whiteboard($(".board"), { Y, doc: boardDoc, awareness: boardProvider.awareness });

  // ---------------------------------------------------------------- presence + status
  function renderPeople() {
    const seen = new Map();
    codeProvider.awareness.getStates().forEach((s) => s.user && seen.set(s.user.id, s.user));
    $(".people").innerHTML = [...seen.values()].map((u) => `
      <li class="avatar" style="background:${esc(u.color)}" title="${esc(u.name)}${u.id === me.id ? " (you)" : ""}">
        ${esc(u.name.slice(0, 2))}</li>`).join("");
  }
  codeProvider.awareness.on("change", renderPeople);
  renderPeople();

  for (const [name, provider] of [["code", codeProvider], ["board", boardProvider]]) {
    const el = $(`[data-sync="${name}"]`);
    provider.on("status", ({ status }) => {
      el.textContent = status === "connected" ? "live" : "reconnecting…";
      el.classList.toggle("ok", status === "connected");
    });
    provider.on("connection-close", (event) => {
      const reason = event && FATAL[event.code];
      if (reason) {
        provider.disconnect();               // stop retrying
        el.textContent = "offline";
        toast(reason, "bad");
      }
    });
  }

  // ---------------------------------------------------------------- lock
  const lockLabel = $(".lock");
  function applyRoom(r) {
    room = r;
    const amHost = r.hostId === me.id;
    lockLabel.hidden = !amHost;
    lockLabel.querySelector("input").checked = r.whiteboardLocked;
    const readOnly = r.whiteboardLocked && !amHost;
    board.setReadOnly(readOnly);
    $(".locked-note").hidden = !readOnly;
    view.querySelectorAll(".tools [data-tool]:not([data-tool=hand]), .tools [data-action=clear], .tools [data-action=undo], .tools [data-action=redo]")
      .forEach((b) => (b.disabled = readOnly));
    if (readOnly) setTool("hand");
  }
  applyRoom(room);

  // ---------------------------------------------------------------- run
  const RUN_STATUS = {
    OK: ["Finished", "ok"], COMPILE_ERROR: ["Compile error", "warn"], RUNTIME_ERROR: ["Runtime error", "bad"],
    TIME_LIMIT: ["Time limit", "warn"], MEMORY_LIMIT: ["Memory limit", "warn"], SANDBOX_ERROR: ["Runner unavailable", "bad"],
    TESTS_FAILED: ["Some tests failed", "bad"], PASSED: ["Passed", "ok"], WRONG_ANSWER: ["Wrong answer", "bad"],
  };
  const output = $(".output"), stdinBox = $(".stdin");
  function showTab(tab) {
    stdinBox.hidden = tab !== "input";
    $(".testcases").hidden = tab !== "tests";
    output.hidden = tab !== "output";
    view.querySelectorAll("[data-tab]").forEach((b) => b.setAttribute("aria-pressed", String(b.dataset.tab === tab)));
  }
  let queueTimer = null;
  /** While a run waits, keep "N runs ahead" current. Stops when the next run event replaces it. */
  function watchQueue(runId, ahead) {
    const note = output.querySelector(".queue-note");
    const show = (n) => { note.textContent = n > 0 ? `${n} ${n === 1 ? "run" : "runs"} ahead` : ""; };
    show(ahead);
    if (!(ahead > 0)) return;
    const timer = queueTimer = setInterval(async () => {
      if (!note.isConnected) { clearInterval(timer); return; }
      try {
        const { ahead: n } = await api.runPosition(runId);
        show(n);
        if (n === 0) clearInterval(timer);
      } catch { /* the next tick tries again */ }
    }, 2000);
  }
  function showRun(ev) {
    const d = ev.detail;
    clearInterval(queueTimer);
    if (ev.type === "run_started") {
      output.innerHTML = `<p class="run-head"><span class="spinner" aria-hidden="true"></span>
        Running ${esc(d.username)}'s ${esc(LANG_LABELS[d.language] || d.language)}${d.tests ? ` on ${esc(d.tests)} tests` : ""}… <span class="queue-note hint-inline"></span></p>`;
      watchQueue(d.runId, d.ahead);
    } else if (d.tests && d.tests.length) {
      const [label, kind] = d.status === "OK" ? ["All tests passed", "ok"] : RUN_STATUS[d.status] || [d.status, "warn"];
      output.innerHTML = `
        <p class="run-head"><span class="verdict verdict-${kind}">${esc(label)}</span>
          ${d.tests.filter((t) => t.status === "PASSED").length}/${d.tests.length} · run by ${esc(d.username)}</p>
        <ol class="test-results">${d.tests.map((t) => {
          const [tl, tk] = RUN_STATUS[t.status] || [t.status, "warn"];
          const expected = lastTests[t.index]?.expected;
          return `<li>
            <p><strong>Test ${t.index + 1}</strong> <span class="verdict verdict-${tk}">${esc(tl)}</span> <span class="hint-inline">${esc(t.timeMs)} ms</span></p>
            ${t.status === "PASSED" ? "" : `
              <div class="diff">
                <div><small>Got</small><pre class="out">${esc(t.stdout) || "<em>nothing</em>"}</pre></div>
                ${expected != null && d.userId === me.id ? `<div><small>Expected</small><pre class="out">${esc(expected)}</pre></div>` : ""}
              </div>
              ${t.stderr ? `<pre class="err-out">${esc(t.stderr)}</pre>` : ""}`}
          </li>`; }).join("")}</ol>`;
    } else if (d.tests && d.status !== "OK") {
      const [label, kind] = RUN_STATUS[d.status] || [d.status, "warn"];
      output.innerHTML = `<p class="run-head"><span class="verdict verdict-${kind}">${esc(label)}</span> run by ${esc(d.username)}</p>
        ${d.stderr ? `<pre class="err-out">${esc(d.stderr)}</pre>` : ""}`;
    } else {
      const [label, kind] = RUN_STATUS[d.status] || [d.status, "warn"];
      output.innerHTML = `
        <p class="run-head"><span class="verdict verdict-${kind}">${esc(label)}</span>
          ${d.status === "RUNTIME_ERROR" ? `exit ${esc(d.exitCode)} · ` : ""}${d.timeMs ? `${esc(d.timeMs)} ms · ` : ""}run by ${esc(d.username)}</p>
        ${d.stdout ? `<pre class="out">${esc(d.stdout)}</pre>` : ""}
        ${d.stderr ? `<pre class="err-out">${esc(d.stderr)}</pre>` : ""}
        ${d.truncated ? `<p class="hint">Output was cut off: 64 KB of output and 16 KB of errors at most.</p>` : ""}
        ${!d.stdout && !d.stderr ? `<p class="hint">No output.</p>` : ""}`;
    }
    showTab("output");
  }
  async function runNow(button) {
    const source = ytext.toString();
    if (!source.trim()) { toast("Write some code first.", "bad"); return; }
    const go_ = () => api.runCode(code, currentLang(), source, stdinBox.value);
    try { button ? await busy(button, "Queued…", go_) : await go_(); }
    catch (e) { toast(errorText(e), "bad"); }
  }
  $(".editor").addEventListener("keydown", (e) => {
    if ((e.ctrlKey || e.metaKey) && e.key === "Enter") { e.preventDefault(); runNow($(".run-btn")); }
  });

  const live = connectRoom(code, {
    onEvent: (ev) => {
      if (ev.type === "closed" || !ev.room) { toast("This room closed."); go("#/"); return; }
      if (ev.type === "run_started" || ev.type === "run_result") showRun(ev);
      const wasLocked = room.whiteboardLocked;
      if (updateRoom(ev.room) && ev.type === "problem_set") {
        toast(ev.room.problem ? `Problem set: ${ev.room.problem.name}` : "Problem cleared.");
      }
      if (ev.type === "board_locked" && wasLocked !== ev.room.whiteboardLocked && ev.room.hostId !== me.id) {
        toast(ev.room.whiteboardLocked ? "The host locked the board." : "The board is open again.");
      }
    },
  });

  // ---------------------------------------------------------------- controls
  function setTool(tool) {
    board.setTool(tool);
    view.querySelectorAll("[data-tool]").forEach((b) => b.setAttribute("aria-pressed", String(b.dataset.tool === tool)));
  }
  $(".size").onchange = (e) => board.setSize(Number(e.target.value));

  const keys = (e) => {
    if (e.target.closest("input, textarea, select, .cm-editor")) return;
    const k = e.key.toLowerCase();
    if ((e.ctrlKey || e.metaKey) && k === "z") { e.preventDefault(); e.shiftKey ? board.redo() : board.undo(); }
    else if ((e.ctrlKey || e.metaKey) && k === "y") { e.preventDefault(); board.redo(); }
    else if (!e.ctrlKey && !e.metaKey && !board.readOnly) {
      if (k === "p") setTool("pen"); else if (k === "e") setTool("eraser");
    }
    if (!e.ctrlKey && !e.metaKey && k === "h") setTool("hand");
  };
  window.addEventListener("keydown", keys);

  // ---------------------------------------------------------------- problem + tests
  function problemKey(r) { return r.problem ? `${r.problem.contestId}${r.problem.index}` : ""; }

  /** Apply a newer room; reload the problem bar and samples if the problem changed. */
  function updateRoom(r) {
    const old = problemKey(room);
    applyRoom(r);
    if (problemKey(r) === old) return false;
    renderProblem();
    loadSamples();
    return true;
  }
  /** Tests are your own, like the input box: samples from Codeforces plus any you add. */
  let tests = [];
  let lastTests = [];

  function renderProblem() {
    const p = room.problem;
    $(".study-problem").innerHTML = p
      ? `<a href="${esc(p.url)}" target="_blank" rel="noopener" title="Open on Codeforces">
           <span class="mono">${esc(p.contestId)}${esc(p.index)}</span> ${esc(p.name)}</a>
         ${p.rating ? `<span class="tag">${esc(p.rating)}</span>` : ""}
         <button class="btn btn-sm btn-ghost" data-action="toggle-picker" type="button">Change</button>`
      : `<button class="btn btn-sm btn-ghost" data-action="toggle-picker" type="button">Pick a problem</button>`;
  }

  function renderTests() {
    $(".tests-list").innerHTML = tests.length ? tests.map((t, i) => `
      <div class="test" data-i="${i}">
        <div class="test-head"><strong>Test ${i + 1}</strong>${t.sample ? ` <span class="tag">sample</span>` : ""}
          <button class="icon-btn" type="button" data-action="remove-test" data-i="${i}" aria-label="Remove test ${i + 1}">×</button></div>
        <div class="test-io">
          <label><small>Input</small><textarea spellcheck="false" data-field="input" data-i="${i}">${esc(t.input)}</textarea></label>
          <label><small>Expected output</small><textarea spellcheck="false" data-field="expected" data-i="${i}">${esc(t.expected)}</textarea></label>
        </div>
      </div>`).join("")
      : `<p class="hint">${room.problem ? "Loading samples…" : "Pick a problem to load its samples, or add your own tests."}</p>`;
  }
  $(".tests-list").addEventListener("input", (e) => {
    const f = e.target.dataset.field;
    if (f) tests[Number(e.target.dataset.i)][f] = e.target.value;
  });

  async function loadSamples() {
    tests = tests.filter((t) => !t.sample);
    const p = room.problem;
    renderTests();
    if (!p) return;
    try {
      const res = await api.samples(p.contestId, p.index);
      if (problemKey(room) !== `${p.contestId}${p.index}`) return; // changed meanwhile
      tests = [...res.samples.map((s) => ({ input: s.input, expected: s.output, sample: true })), ...tests];
      if (!res.samples.length) toast("This problem has no sample tests to run (interactive?).");
    } catch (e) { toast(errorText(e), "bad"); }
    renderTests();
  }

  async function runTests(button) {
    const source = ytext.toString();
    if (!source.trim()) { toast("Write some code first.", "bad"); return; }
    if (!tests.length) { toast("No tests yet. Pick a problem or add one.", "bad"); return; }
    lastTests = tests.map((t) => ({ input: t.input, expected: t.expected }));
    try { await busy(button, "Queued…", () => api.runCode(code, currentLang(), source, "", lastTests)); }
    catch (e) { toast(errorText(e), "bad"); }
  }

  function download(name, blob) {
    const a = document.createElement("a");
    a.href = URL.createObjectURL(blob);
    a.download = name;
    a.click();
    setTimeout(() => URL.revokeObjectURL(a.href), 1000);
  }

  function togglePop(sel, button) {
    const pop = $(sel);
    pop.hidden = !pop.hidden;
    button.setAttribute("aria-expanded", String(!pop.hidden));
  }
  let invitesMounted = false;

  renderProblem();
  loadSamples();

  bind({
    "toggle-picker": () => {
      const form = $(".problem-picker");
      form.hidden = !form.hidden;
      if (!form.hidden) form.querySelector("input").focus();
    },
    problem: async (form, data) => {
      const p = parseProblem(data.get("problem"));
      if (!p) { toast("Write it like 1520B, or paste the problem link.", "bad"); return; }
      try {
        updateRoom(await busy(form.querySelector("button[type=submit]"), "…", () => api.setStudyProblem(code, p.contestId, p.index)));
        form.hidden = true;
        form.reset();
      } catch (e) { toast(errorText(e), "bad"); }
    },
    "random-problem": (b) => busy(b, "Picking…", async () => {
      const form = $(".problem-picker");
      const min = Number(form.elements.min.value), max = Number(form.elements.max.value);
      if (min > max) { toast("The lowest rating is above the highest.", "bad"); return; }
      try { updateRoom(await api.randomStudyProblem(code, min, max, [])); form.hidden = true; }
      catch (e) { toast(errorText(e), "bad"); }
    }),
    "clear-problem": async () => {
      try { updateRoom(await api.clearStudyProblem(code)); $(".problem-picker").hidden = true; }
      catch (e) { toast(errorText(e), "bad"); }
    },
    "run-tests": (b) => runTests(b),
    "add-test": () => { tests.push({ input: "", expected: "", sample: false }); renderTests(); },
    "remove-test": (b) => { tests.splice(Number(b.dataset.i), 1); renderTests(); },
    "toggle-invite": (b) => {
      togglePop(".invite-pop", b);
      if (!invitesMounted) { invitesMounted = true; mountInvitePanel($(".invite-pop"), code, { esc, toast, errorText, onLeave }); }
    },
    "toggle-export": (b) => togglePop(".export-pop", b),
    "save-code": () => {
      download(`codecircle-${code}.${EXT[currentLang()] || "txt"}`, new Blob([ytext.toString()], { type: "text/plain" }));
    },
    "save-board": async () => {
      const blob = await board.exportPng();
      if (!blob) { toast("The board is empty.", "bad"); return; }
      download(`codecircle-${code}-board.png`, blob);
    },
    run: (b) => runNow(b),
    "io-tab": (b) => showTab(b.dataset.tab),
    tool: (b) => setTool(b.dataset.tool),
    color: (b) => {
      board.setColor(b.dataset.color);
      view.querySelectorAll("[data-color]").forEach((s) => s.setAttribute("aria-pressed", String(s === b)));
      if (board.tool !== "pen") setTool("pen");
    },
    undo: () => board.undo(),
    redo: () => board.redo(),
    "zoom-in": () => board.zoomBy(1.25),
    "zoom-out": () => board.zoomBy(0.8),
    "zoom-reset": () => board.resetView(),
    clear: () => { if (confirm("Clear the whole board for everyone?")) board.clear(); },
    lock: async (input) => {
      try { applyRoom(await api.lockWhiteboard(code, input.checked)); }
      catch (e) { input.checked = !input.checked; toast(errorText(e), "bad"); }
    },
    layout: (b) => {
      view.querySelector(".study").dataset.layout = b.dataset.layout;
      view.querySelectorAll("[data-layout]").forEach((x) => x.tagName === "BUTTON" &&
        x.setAttribute("aria-pressed", String(x === b)));
      board.resize();
    },
    "copy-link": async () => {
      const link = `${location.origin}${location.pathname}#/study/${code}`;
      try { await navigator.clipboard.writeText(link); toast("Invite link copied.", "ok"); }
      catch { prompt("Copy this:", link); }
    },
    leave: (b) => busy(b, "Leaving…", async () => {
      try { await api.leaveRoom(code); go("#/"); } catch (e) { toast(errorText(e), "bad"); }
    }),
  });

  onLeave(() => {
    window.removeEventListener("keydown", keys);
    live.close();
    board.destroy();
    editor.destroy();
    for (const p of [codeProvider, boardProvider]) { p.awareness.destroy(); p.destroy(); }
    codeDoc.destroy();
    boardDoc.destroy();
  });
}
