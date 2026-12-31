"use strict";
/* The tab "Screens": every screen of the PC as a box that can be dragged to where it really stands. The PC does the same sum
   (image: usr/lib/thinclient/screens) and has the last word, so a mistake here never leaves someone with a dark screen. */
const overlap = (a, b) => a.x < b.x + b.w && b.x < a.x + a.w && a.y < b.y + b.h && b.y < a.y + a.h;
const touching = (a, b) => ((a.x === b.x + b.w || a.x === b.x - a.w) && a.y < b.y + b.h && b.y < a.y + a.h) || ((a.y === b.y + b.h || a.y === b.y - a.h) && a.x < b.x + b.w && b.x < a.x + a.w);
const turned = s => s.rotate === "left" || s.rotate === "right";
/** How big Windows sees it; the same rule for "automatic" as on the PC. */
function measure(s) {
  const [w0, h0] = (s.mode || s.best).split("x").map(Number), fine = s.mm[0] > 150 && w0 >= 3000 && w0 / s.mm[0] * 25.4 > 170;
  const size = [w0, h0].map(v => Math.floor(Math.floor(v * 100 / (s.scale || (fine ? 200 : 100))) / 2) * 2);
  [s.w, s.h] = turned(s) ? size.reverse() : size;
  return s;
}
/** Every place against another screen where s fits, the nearest to where it was dropped. */
function settle(s, others) {
  if (!others.length) { s.x = s.y = 0; return; }
  const near = (v, options, d) => options.reduce((best, o) => (Math.abs(o - v) < Math.abs(best - v) && Math.abs(o - v) < d ? o : best), v), limit = (v, a, b) => Math.max(a, Math.min(b, v)), spots = [];
  for (const o of others) {
    const y = near(limit(s.y, o.y - s.h + 100, o.y + o.h - 100), [o.y, o.y + o.h - s.h, o.y + (o.h - s.h) / 2], 160), x = near(limit(s.x, o.x - s.w + 100, o.x + o.w - 100), [o.x, o.x + o.w - s.w, o.x + (o.w - s.w) / 2], 160);
    spots.push([o.x + o.w, y], [o.x - s.w, y], [x, o.y + o.h], [x, o.y - s.h]);
  }
  const free = spots.map(([x, y]) => ({ x: Math.round(x), y: Math.round(y), w: s.w, h: s.h })).filter(p => !others.some(o => overlap(p, o)));
  const best = free.sort((a, b) => Math.hypot(a.x - s.x, a.y - s.y) - Math.hypot(b.x - s.x, b.y - s.y))[0];
  if (best) { s.x = best.x; s.y = best.y; } else { s.x = Math.max(...others.map(o => o.x + o.w)); s.y = others[0].y; }
}
/** After a change: what no longer touches the rest moves against it. */
function together(all) {
  const main = all.find(s => s.main) || all[0], done = main ? [main] : [], todo = all.filter(s => s !== main);
  while (todo.length) {
    let i = todo.findIndex(s => done.some(d => touching(s, d)) && !done.some(d => overlap(s, d)));
    if (i < 0) { i = 0; settle(todo[0], done); }
    done.push(...todo.splice(i, 1));
  }
  const x = Math.min(...all.map(s => s.x)), y = Math.min(...all.map(s => s.y));
  for (const s of all) { s.x -= x; s.y -= y; }
}
/** What the PC reported, with what was saved here on top of it. */
function screensNow(c) {
  let saved = [];
  try { saved = JSON.parse(c.config.layout || "[]"); } catch (e) { /* nothing saved */ }
  const seen = c.report && Array.isArray(c.report.monitors) ? c.report.monitors : [];
  const all = seen.map(m => {
    const s = saved.find(x => x.id === m.id);
    return measure({ n: m.n, id: String(m.id), name: String(m.name || ""), mm: Array.isArray(m.mm) ? m.mm : [0, 0], best: String(m.best), modes: m.modes || [], mode: (s && s.mode) || "", scale: (s && s.scale) || 0, rotate: (s && s.rotate) || "normal",
      on: s ? s.on !== false : saved.length ? true : m.on !== false, main: s ? !!s.main : !saved.length && !!m.main, x: s ? s.x : m.on ? m.x : 1e4, y: s ? s.y : m.on ? m.y : 0 });
  });
  const used = all.filter(s => s.on);
  if (used.length && !used.some(s => s.main)) used[0].main = true;
  if (used.length) together(used);
  return { all, gone: saved.filter(s => !seen.some(m => m.id === s.id)) };
}
function screensOf(c) {
  const { all, gone } = screensNow(c);
  if (!all.length) return [el("div.side-body", null, el("p.empty", null, w("m_none")))];
  let now = all[0], form, drag = null, k = 1, ox = 0, oy = 0;
  const board = el("div.board", { role: "group", "aria-label": w("t_screens") }), details = el("div"), used = () => all.filter(s => s.on);
  const changed = () => { together(used()); draw(); form.dispatchEvent(new Event("input")); };
  function draw(keep) {
    const on = used(), W = board.clientWidth || 340, H = 230;
    if (!keep) {
      const width = Math.max(...on.map(s => s.x + s.w)), height = Math.max(...on.map(s => s.y + s.h));
      k = Math.min((W - 60) / width, (H - 50) / height); ox = (W - width * k) / 2; oy = (H - height * k) / 2;
    }
    const focus = document.activeElement && document.activeElement.dataset ? document.activeElement.dataset.screen : null;
    board.replaceChildren(...on.map(s => {
      const b = el("button.scr" + (s === now ? ".current" : "") + (s === drag ? ".drag" : ""), { type: "button", title: s.name || s.id, onclick: () => { now = s; draw(); }, onkeydown: e => arrow(e, s) }, el("b", null, String(s.n)), el("span", null, s.name || s.id), s.h * k > 74 || (s.h * k > 58 && !s.main) ? el("small", null, s.w + "×" + s.h) : null, s.main && on.length > 1 ? el("i", null, w("m_main")) : null);
      b.dataset.screen = s.id; b.setAttribute("aria-pressed", String(s === now));
      Object.assign(b.style, { left: ox + s.x * k + "px", top: oy + s.y * k + "px", width: s.w * k - 2 + "px", height: s.h * k - 2 + "px" });
      return b;
    }));
    if (focus && !keep) { const f = [...board.children].find(b => b.dataset.screen === focus); if (f) f.focus(); }
    if (!keep) fields();
  }
  function arrow(e, s) {
    const way = { ArrowLeft: [-1, 0], ArrowRight: [1, 0], ArrowUp: [0, -1], ArrowDown: [0, 1] }[e.key], rest = used().filter(o => o !== s);
    if (!way || !rest.length) return;
    e.preventDefault(); now = s;
    const x = way[0] < 0 ? Math.min(...rest.map(o => o.x)) - s.w : way[0] > 0 ? Math.max(...rest.map(o => o.x + o.w)) : rest[0].x, y = way[1] < 0 ? Math.min(...rest.map(o => o.y)) - s.h : way[1] > 0 ? Math.max(...rest.map(o => o.y + o.h)) : rest[0].y;
    s.x = x; s.y = y; settle(s, rest); changed();
  }
  board.onpointerdown = e => {
    const b = e.target.closest(".scr"), s = b && all.find(x => x.id === b.dataset.screen);
    if (!s || e.button) return;
    e.preventDefault(); board.setPointerCapture(e.pointerId);
    now = s; drag = s; board.from = { px: e.clientX, py: e.clientY, x: s.x, y: s.y, far: false }; draw();
    const f = [...board.children].find(x => x.dataset.screen === s.id); if (f) f.focus();
  };
  board.onpointermove = e => {
    if (!drag) return;
    const d = board.from; d.far = d.far || Math.hypot(e.clientX - d.px, e.clientY - d.py) > 4;
    if (!d.far) return;
    drag.x = d.x + (e.clientX - d.px) / k; drag.y = d.y + (e.clientY - d.py) / k; draw(true);
  };
  board.onpointerup = board.onpointercancel = () => {
    if (!drag) return;
    const s = drag, far = board.from.far; drag = null;
    if (far) { settle(s, used().filter(o => o !== s)); changed(); } else draw();
  };
  function choice(word, value, options, set) {
    const i = el("select", { onchange: () => { set(i.value); changed(); } }, options.map(([v, t]) => el("option", { value: v }, t))), id = "m" + (++fieldId);
    i.id = id; i.value = value; return el("div.field", null, el("label", { htmlFor: id }, w(word)), i);
  }
  function tick(word, checked, disabled, set) {
    const i = el("input", { type: "checkbox", checked, disabled, onchange: () => { set(i.checked); changed(); } });
    return el("div.field", null, el("label.tick", null, i, w(word)));
  }
  function fields() {
    const s = now, last = s.on && used().length === 1, off = all.filter(x => !x.on);
    details.replaceChildren(
      ...(off.length ? [el("p.quiet", null, w("m_off") + " ", off.map(x => el("button.small", { type: "button", onclick: () => { now = x; draw(); } }, x.n + " · " + (x.name || x.id))))] : []),
      el("h3", null, w("m_screen", s.n) + " · " + (s.name || s.id)), el("p.quiet", null, [s.id, s.w + "×" + s.h, s.mm[0] ? Math.round(Math.hypot(...s.mm) / 25.4) + "″" : ""].filter(Boolean).join(" · ")),
      tick("m_use", s.on, last, v => { s.on = v; if (v) { s.x = 1e5; settle(s, used().filter(o => o !== s)); } else if (s.main) { s.main = false; used()[0].main = true; } }),
      ...(s.on ? [tick("m_isMain", s.main, s.main, () => { for (const o of all) o.main = o === s; }),
        choice("m_mode", s.mode, [["", w("m_auto") + " (" + s.best + ")"], ...s.modes.map(m => [m, m])], v => { s.mode = v; measure(s); }),
        choice("m_scale", String(s.scale), [["0", w("m_auto")], ...[100, 125, 150, 175, 200].map(v => [String(v), v + " %"])], v => { s.scale = Number(v); measure(s); }),
        choice("m_rotate", s.rotate, ["normal", "left", "right", "inverted"].map(r => [r, w("r_" + r)]), v => { s.rotate = v; measure(s); })] : []));
  }
  const write = () => JSON.stringify([...all.map(s => ({ id: s.id, x: Math.round(s.x), y: Math.round(s.y), ...(s.mode ? { mode: s.mode } : {}), ...(s.scale ? { scale: s.scale } : {}), rotate: s.rotate, main: s.on && s.main, on: s.on })), ...gone.map(s => ({ ...s, main: false }))].slice(0, 8));
  const keepIt = async layout => {
    await api("PUT", "/clients/" + c.id, { label: c.label, config: { layout, ...(layout ? { screens: "all" } : {}) } });
    let word = "saved";
    if (live(c)) try { await api("POST", "/clients/" + c.id + "/action", { action: "reconnect", text: "" }); word = "m_applied"; } catch (e) { word = "m_later"; }
    toast(w(word));
  };
  const numbers = el("button", { type: "button", disabled: !live(c), onclick: () => act(c, "numbers") }, w("numbers"));
  const reset = el("button", { type: "button", hidden: !c.config.layout, disabled: !c.editable, onclick: () => sure(w("q_layout"), w("layoutText"), w("m_reset"), async () => {
    try { await keepIt(""); ui.dirty = false; drawn = sideDrawn = ""; refresh(); } catch (e) { toast(reason(e)); } }) }, w("m_reset"));
  const s = sheet("screensForm", [el("p.quiet", null, w("m_text")), c.config.screens === "first" ? el("p.warn", null, w("m_first")) : null, board, el("div.foot", null, numbers, reset), details], null, w("m_save"), false, c.editable, () => keepIt(write()));
  form = s[0];
  requestAnimationFrame(() => draw());
  if (screensOf.watch) screensOf.watch.disconnect();
  screensOf.watch = new ResizeObserver(() => { if (!drag) draw(); }); screensOf.watch.observe(board);
  return s;
}
