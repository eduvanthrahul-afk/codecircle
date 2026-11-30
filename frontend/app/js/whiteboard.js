// Infinite shared whiteboard on a <canvas>, synced through a Yjs document.
//
// Finished strokes live in Y.Array "strokes" as plain objects in world coordinates.
// The stroke you're still drawing, and your pointer, travel through awareness, so
// others see them live without filling the document with half-finished lines.

const LOCAL = Symbol("local-board-edit");
const MIN_SCALE = 0.1, MAX_SCALE = 8;
const ERASER_RADIUS = 10;

export class Whiteboard {
  constructor(canvas, { Y, doc, awareness }) {
    this.canvas = canvas;
    this.ctx = canvas.getContext("2d");
    this.awareness = awareness;
    this.strokes = doc.getArray("strokes");
    this.doc = doc;
    this.undoManager = new Y.UndoManager(this.strokes, { trackedOrigins: new Set([LOCAL]) });

    this.view = { x: 0, y: 0, scale: 1 };   // screen = (world - view) * scale
    this.tool = "pen";
    this.color = "#000000";
    this.size = 4;
    this.readOnly = false;
    this.current = null;                    // stroke being drawn
    this.pan = null;
    this.spaceDown = false;
    this.lastAwareness = 0;
    this.dirty = true;

    this.strokes.observe(() => this.invalidate());
    awareness.on("change", () => this.invalidate());

    this.onPointerDown = this.onPointerDown.bind(this);
    this.onPointerMove = this.onPointerMove.bind(this);
    this.onPointerUp = this.onPointerUp.bind(this);
    this.onWheel = this.onWheel.bind(this);
    this.onKey = this.onKey.bind(this);
    canvas.addEventListener("pointerdown", this.onPointerDown);
    canvas.addEventListener("pointermove", this.onPointerMove);
    canvas.addEventListener("pointerup", this.onPointerUp);
    canvas.addEventListener("pointercancel", this.onPointerUp);
    canvas.addEventListener("pointerleave", () => this.publish({ pointer: null }));
    canvas.addEventListener("wheel", this.onWheel, { passive: false });
    window.addEventListener("keydown", this.onKey);
    window.addEventListener("keyup", this.onKey);

    this.resizeObserver = new ResizeObserver(() => this.resize());
    this.resizeObserver.observe(canvas);
    this.resize();
    this.frame = requestAnimationFrame(() => this.loop());
  }

  destroy() {
    cancelAnimationFrame(this.frame);
    this.resizeObserver.disconnect();
    window.removeEventListener("keydown", this.onKey);
    window.removeEventListener("keyup", this.onKey);
    this.undoManager.destroy();
  }

  // ------------------------------------------------------------ public controls

  setTool(tool) { this.tool = tool; this.updateCursor(); }
  setColor(color) { this.color = color; }
  setSize(size) { this.size = size; }
  setReadOnly(readOnly) {
    this.readOnly = readOnly;
    if (readOnly) { this.current = null; this.publish({ drawing: null }); }
    this.updateCursor();
  }
  undo() { if (!this.readOnly) this.undoManager.undo(); }
  redo() { if (!this.readOnly) this.undoManager.redo(); }
  clear() {
    if (this.readOnly || this.strokes.length === 0) return;
    this.doc.transact(() => this.strokes.delete(0, this.strokes.length), LOCAL);
  }
  resetView() { this.view = { x: 0, y: 0, scale: 1 }; this.invalidate(); }

  /** Every stroke on white, cropped to the drawing, as a PNG blob (null when the board is empty). */
  exportPng(padding = 40, maxSide = 4096) {
    let minX = Infinity, minY = Infinity, maxX = -Infinity, maxY = -Infinity;
    this.strokes.forEach((s) => {
      const p = s.pts || [], r = (s.size || 1) / 2;
      for (let i = 0; i + 1 < p.length; i += 2) {
        minX = Math.min(minX, p[i] - r); maxX = Math.max(maxX, p[i] + r);
        minY = Math.min(minY, p[i + 1] - r); maxY = Math.max(maxY, p[i + 1] + r);
      }
    });
    if (minX === Infinity) return Promise.resolve(null);
    const w = maxX - minX + padding * 2, h = maxY - minY + padding * 2;
    const scale = Math.min(2, maxSide / Math.max(w, h));   // sharp, but never a giant image
    const out = document.createElement("canvas");
    out.width = Math.ceil(w * scale);
    out.height = Math.ceil(h * scale);
    const ctx = out.getContext("2d");
    ctx.fillStyle = "#fff";
    ctx.fillRect(0, 0, out.width, out.height);
    ctx.setTransform(scale, 0, 0, scale, (padding - minX) * scale, (padding - minY) * scale);
    ctx.lineCap = "round";
    ctx.lineJoin = "round";
    this.strokes.forEach((s) => drawStroke(ctx, s));
    return new Promise((resolve) => out.toBlob(resolve, "image/png"));
  }
  zoomBy(factor) {
    const r = this.canvas.getBoundingClientRect();
    this.zoomAt(r.width / 2, r.height / 2, factor);
  }

  // ------------------------------------------------------------ coordinates

  toWorld(sx, sy) {
    return [sx / this.view.scale + this.view.x, sy / this.view.scale + this.view.y];
  }

  local(e) {
    const r = this.canvas.getBoundingClientRect();
    return [e.clientX - r.left, e.clientY - r.top];
  }

  zoomAt(sx, sy, factor) {
    const [wx, wy] = this.toWorld(sx, sy);
    const scale = Math.min(MAX_SCALE, Math.max(MIN_SCALE, this.view.scale * factor));
    this.view = { scale, x: wx - sx / scale, y: wy - sy / scale };
    this.invalidate();
  }

  // ------------------------------------------------------------ input

  onKey(e) {
    if (e.target.closest?.("input, textarea, select, .cm-editor")) return;
    if (e.code === "Space") {
      this.spaceDown = e.type === "keydown";
      if (this.spaceDown) e.preventDefault();
      this.updateCursor();
    }
  }

  onPointerDown(e) {
    this.canvas.setPointerCapture(e.pointerId);
    const [sx, sy] = this.local(e);
    if (this.tool === "hand" || this.spaceDown || e.button === 1 || e.button === 2) {
      this.pan = { sx, sy, x: this.view.x, y: this.view.y };
      this.updateCursor(true);
      return;
    }
    if (this.readOnly || e.button !== 0) return;
    const [wx, wy] = this.toWorld(sx, sy);
    if (this.tool === "eraser") {
      this.erasing = true;
      this.eraseAt(wx, wy);
      return;
    }
    this.current = {
      id: crypto.randomUUID(), color: this.color, size: this.size,
      pts: [round(wx), round(wy)],
    };
    this.publish({ drawing: this.current }, true);
  }

  onPointerMove(e) {
    const [sx, sy] = this.local(e);
    const [wx, wy] = this.toWorld(sx, sy);
    if (this.pan) {
      this.view.x = this.pan.x - (sx - this.pan.sx) / this.view.scale;
      this.view.y = this.pan.y - (sy - this.pan.sy) / this.view.scale;
      this.invalidate();
      return;
    }
    if (this.erasing) this.eraseAt(wx, wy);
    if (this.current) {
      const pts = this.current.pts;
      const lx = pts[pts.length - 2], ly = pts[pts.length - 1];
      if (Math.hypot(wx - lx, wy - ly) * this.view.scale > 1.5) {   // skip jitter
        pts.push(round(wx), round(wy));
        this.invalidate();
      }
    }
    this.publish({ pointer: [round(wx), round(wy)], drawing: this.current });
  }

  onPointerUp() {
    if (this.pan) { this.pan = null; this.updateCursor(); return; }
    this.erasing = false;
    if (this.current) {
      const stroke = this.current;
      this.current = null;
      this.doc.transact(() => this.strokes.push([stroke]), LOCAL);
      this.publish({ drawing: null }, true);
    }
  }

  onWheel(e) {
    e.preventDefault();
    const [sx, sy] = this.local(e);
    if (e.ctrlKey || e.metaKey || Math.abs(e.deltaY) >= 40) {
      this.zoomAt(sx, sy, Math.exp(-e.deltaY * (e.ctrlKey ? 0.01 : 0.0015)));
    } else {
      // two-finger trackpad scroll pans
      this.view.x += e.deltaX / this.view.scale;
      this.view.y += e.deltaY / this.view.scale;
      this.invalidate();
    }
  }

  eraseAt(wx, wy) {
    const r = ERASER_RADIUS / this.view.scale;
    const hits = [];
    this.strokes.forEach((s, i) => {
      for (let p = 0; p < s.pts.length; p += 2) {
        if (Math.hypot(s.pts[p] - wx, s.pts[p + 1] - wy) <= r + s.size / 2) { hits.push(i); break; }
      }
    });
    if (hits.length) {
      this.doc.transact(() => hits.reverse().forEach((i) => this.strokes.delete(i, 1)), LOCAL);
    }
  }

  /** Share pointer / in-progress stroke, throttled to ~30 updates a second. */
  publish(fields, force = false) {
    const now = performance.now();
    if (!force && now - this.lastAwareness < 33) return;
    this.lastAwareness = now;
    const next = { ...(this.awareness.getLocalState() || {}), ...fields };
    if (next.drawing) next.drawing = { ...next.drawing, pts: [...next.drawing.pts] }; // snapshot, not a live array
    this.awareness.setLocalState(next);
  }

  updateCursor(grabbing = false) {
    const c = this.canvas.style;
    if (grabbing) c.cursor = "grabbing";
    else if (this.tool === "hand" || this.spaceDown) c.cursor = "grab";
    else if (this.readOnly) c.cursor = "not-allowed";
    else c.cursor = this.tool === "eraser" ? "cell" : "crosshair";
  }

  // ------------------------------------------------------------ drawing

  resize() {
    const r = this.canvas.getBoundingClientRect();
    const dpr = window.devicePixelRatio || 1;
    this.canvas.width = Math.max(1, Math.round(r.width * dpr));
    this.canvas.height = Math.max(1, Math.round(r.height * dpr));
    this.dpr = dpr;
    this.invalidate();
  }

  invalidate() { this.dirty = true; }

  loop() {
    if (this.dirty) { this.dirty = false; this.draw(); }
    this.frame = requestAnimationFrame(() => this.loop());
  }

  draw() {
    const { ctx, canvas, view, dpr } = this;
    ctx.setTransform(1, 0, 0, 1, 0, 0);
    ctx.clearRect(0, 0, canvas.width, canvas.height);

    // Dot grid, so panning and zooming read as movement on an endless sheet.
    const step = 24 * view.scale;
    if (step > 6) {
      ctx.fillStyle = "rgba(0,0,0,.16)";
      const ox = (-view.x * view.scale) % step, oy = (-view.y * view.scale) % step;
      const r = Math.max(1, view.scale) * dpr;
      for (let x = ox; x < canvas.width / dpr; x += step) {
        for (let y = oy; y < canvas.height / dpr; y += step) ctx.fillRect(x * dpr, y * dpr, r, r);
      }
    }

    ctx.setTransform(view.scale * dpr, 0, 0, view.scale * dpr, -view.x * view.scale * dpr, -view.y * view.scale * dpr);
    ctx.lineCap = "round";
    ctx.lineJoin = "round";
    this.strokes.forEach((s) => drawStroke(ctx, s));

    const mine = this.awareness.clientID;
    this.awareness.getStates().forEach((st, id) => {
      if (id !== mine && st.drawing) drawStroke(ctx, st.drawing);
    });
    if (this.current) drawStroke(ctx, this.current);

    // Other people's pointers, with names.
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    this.awareness.getStates().forEach((st, id) => {
      if (id === mine || !st.pointer || !st.user) return;
      const sx = (st.pointer[0] - view.x) * view.scale, sy = (st.pointer[1] - view.y) * view.scale;
      ctx.fillStyle = st.user.color;
      ctx.strokeStyle = "#000";
      ctx.lineWidth = 2;
      ctx.beginPath();
      ctx.moveTo(sx, sy); ctx.lineTo(sx + 4, sy + 16); ctx.lineTo(sx + 12, sy + 11); ctx.closePath();
      ctx.fill(); ctx.stroke();
      ctx.font = "15px 'Patrick Hand', sans-serif";
      const w = ctx.measureText(st.user.name).width + 10;
      ctx.fillRect(sx + 12, sy + 14, w, 20);
      ctx.strokeRect(sx + 12, sy + 14, w, 20);
      ctx.fillStyle = "#000";
      ctx.fillText(st.user.name, sx + 17, sy + 29);
    });
  }
}

function drawStroke(ctx, s) {
  const p = s.pts;
  if (!p || p.length < 2) return;
  ctx.strokeStyle = s.color;
  ctx.fillStyle = s.color;
  ctx.lineWidth = s.size;
  if (p.length === 2) {                      // a dot
    ctx.beginPath(); ctx.arc(p[0], p[1], s.size / 2, 0, Math.PI * 2); ctx.fill();
    return;
  }
  ctx.beginPath();
  ctx.moveTo(p[0], p[1]);
  for (let i = 2; i < p.length - 2; i += 2) {   // smooth through midpoints
    ctx.quadraticCurveTo(p[i], p[i + 1], (p[i] + p[i + 2]) / 2, (p[i + 1] + p[i + 3]) / 2);
  }
  ctx.lineTo(p[p.length - 2], p[p.length - 1]);
  ctx.stroke();
}

const round = (n) => Math.round(n * 10) / 10;
