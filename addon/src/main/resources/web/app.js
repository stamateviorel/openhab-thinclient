"use strict";
const $ = s => document.querySelector(s);
/** el("p.quiet", {title: "x"}, "text", child): text is always set as text, so names can never become HTML. */
function el(spec, props, ...kids) {
  const [tag, ...cls] = spec.split(".");
  const e = document.createElement(tag);
  if (cls.length) e.className = cls.join(" ");
  for (const [k, v] of Object.entries(props || {})) {
    if (v === undefined) continue;
    if (k.startsWith("on")) e.addEventListener(k.slice(2), v); else if (k in e) e[k] = v; else e.setAttribute(k, v);
  }
  e.append(...kids.flat(Infinity).filter(k => k !== null && k !== undefined && k !== false));
  return e;
}
/** The viewer's own choice, otherwise what openHAB's pages use, otherwise the system's. */
function theme() {
  const t = keep.get("theme") || keep.raw("openhab.ui:theme.dark") || "auto";
  document.documentElement.dataset.theme = t === "dark" || (t !== "light" && matchMedia("(prefers-color-scheme: dark)").matches) ? "dark" : "light";
}
const keep = {
  raw(k) { try { return localStorage.getItem(k); } catch (e) { return null; } },
  get(k) { return this.raw("thinclient:" + k); },
  set(k, v) { try { localStorage.setItem("thinclient:" + k, v); } catch (e) { /* no storage */ } }
};
theme();
function toast(text) {
  const t = $("#toast");
  t.textContent = text; t.classList.add("show");
  clearTimeout(toast.timer); toast.timer = setTimeout(() => t.classList.remove("show"), 4500);
}

// ---------------------------------------------------------------- login: the one of openHAB itself
const APP = location.origin + "/thinclient/index.html";
const store = {
  get(k) { try { return localStorage.getItem(k) || sessionStorage.getItem(k); } catch (e) { return null; } },
  set(k, v) { try { sessionStorage.setItem(k, v); } catch (e) { /* no storage */ } },
  del(k) { try { sessionStorage.removeItem(k); } catch (e) { /* no storage */ } }
};
const auth = { token: null, until: 0, refresh: null, client: null };
async function tokenCall(fields) {
  const r = await fetch("/rest/auth/token", { method: "POST", headers: { "Content-Type": "application/x-www-form-urlencoded" }, body: new URLSearchParams(fields) });
  if (!r.ok) return false;
  const t = await r.json();
  auth.token = t.access_token; auth.until = Date.now() + (t.expires_in - 60) * 1000;
  if (t.refresh_token) auth.refresh = t.refresh_token;
  return true;
}
async function token() {
  if (auth.token && Date.now() < auth.until) return auth.token;
  auth.token = null;
  const options = [[auth.refresh, auth.client], [store.get("thinclient:refresh"), APP], [store.get("openhab.ui:refreshToken"), location.origin]];
  for (const [refresh, client] of options) {
    if (refresh && await tokenCall({ grant_type: "refresh_token", client_id: client, redirect_uri: client, refresh_token: refresh })) {
      auth.refresh = refresh; auth.client = client;
      return auth.token;
    }
  }
  return null;
}
const b64url = bytes => btoa(String.fromCharCode(...bytes)).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
function sha256(text) { // crypto.subtle does not exist on plain http, where openHAB usually runs
  const K = [], H = []; let n = 2, c = 0;
  const frac = x => ((x - Math.floor(x)) * 4294967296) | 0;
  while (c < 64) { let prime = true; for (let i = 2; i * i <= n; i++) if (n % i === 0) { prime = false; break; } if (prime) { if (c < 8) H[c] = frac(Math.sqrt(n)); K[c++] = frac(Math.cbrt(n)); } n++; }
  const m = [...new TextEncoder().encode(text)], bits = m.length * 8; m.push(128); while (m.length % 64 !== 56) m.push(0);
  for (let i = 7; i >= 0; i--) m.push(Math.floor(bits / 2 ** (8 * i)) & 255);
  const rr = (x, k) => (x >>> k) | (x << (32 - k));
  for (let o = 0; o < m.length; o += 64) {
    const W = []; let [a, b, d0, d, e, f, g, h] = H;
    for (let i = 0; i < 64; i++) {
      if (i < 16) W[i] = (m[o + 4 * i] << 24) | (m[o + 4 * i + 1] << 16) | (m[o + 4 * i + 2] << 8) | m[o + 4 * i + 3];
      else { const x = W[i - 15], y = W[i - 2]; W[i] = (W[i - 16] + (rr(x, 7) ^ rr(x, 18) ^ (x >>> 3)) + W[i - 7] + (rr(y, 17) ^ rr(y, 19) ^ (y >>> 10))) | 0; }
      const t1 = (h + (rr(e, 6) ^ rr(e, 11) ^ rr(e, 25)) + ((e & f) ^ (~e & g)) + K[i] + W[i]) | 0;
      const t2 = ((rr(a, 2) ^ rr(a, 13) ^ rr(a, 22)) + ((a & b) ^ (a & d0) ^ (b & d0))) | 0;
      h = g; g = f; f = e; e = (d + t1) | 0; d = d0; d0 = b; b = a; a = (t1 + t2) | 0;
    }
    [a, b, d0, d, e, f, g, h].forEach((v, i) => { H[i] = (H[i] + v) | 0; });
  }
  return H.flatMap(v => [v >>> 24 & 255, v >>> 16 & 255, v >>> 8 & 255, v & 255]);
}
function login() {
  const v = b64url(crypto.getRandomValues(new Uint8Array(48))), state = b64url(crypto.getRandomValues(new Uint8Array(12)));
  store.set("thinclient:verifier", v); store.set("thinclient:state", state);
  location.href = "/auth?" + new URLSearchParams({ response_type: "code", client_id: APP, redirect_uri: APP, scope: "admin", code_challenge_method: "S256", code_challenge: b64url(sha256(v)), state });
}
async function finishLogin() {
  const q = new URLSearchParams(location.search), code = q.get("code");
  if (!code) return;
  history.replaceState(null, "", APP);
  if (q.get("state") !== store.get("thinclient:state")) return;
  if (await tokenCall({ grant_type: "authorization_code", client_id: APP, redirect_uri: APP, code, code_verifier: store.get("thinclient:verifier") })) {
    auth.client = APP; store.set("thinclient:refresh", auth.refresh);
  }
  store.del("thinclient:verifier"); store.del("thinclient:state");
}
class Refused extends Error { constructor(code, text, status) { super(code); this.code = code; this.text = text; this.status = status; } }
async function api(method, path, body) {
  const t = await token();
  if (!t) throw new Refused("login", "", 401);
  const r = await fetch("/rest/thinclient" + path, { method, headers: { Authorization: "Bearer " + t, ...(body ? { "Content-Type": "application/json" } : {}) }, body: body ? JSON.stringify(body) : undefined });
  const j = await r.json().catch(() => ({}));
  if (!r.ok) throw new Refused(typeof j.error === "string" ? j.error : "other", typeof j.text === "string" ? j.text : "", r.status);
  return j;
}
const reason = e => (e instanceof Refused ? w(has("e_" + e.code) ? "e_" + e.code : "e_other") + (e.text ? " (" + e.text + ")" : "") : w("noOpenhab"));

// ---------------------------------------------------------------- the page: a bar with tabs, a list, properties beside it
const ICONS = {
  add: "M7 2v10M2 7h10", startHere: "M7 1.5v7M4 5.5l3 3 3-3M2 12.5h10", wake: "M7 1.5v5M4 3.4a5 5 0 1 0 6 0", reboot: "M11.5 7a4.5 4.5 0 1 1-1.4-3.2M11.5 1.5v3h-3",
  shutdown: "M3 3h8v8H3z", reconnect: "M5.5 8.5l3-3M6 4.5l1.6-1.6a2.4 2.4 0 0 1 3.5 3.5L9.5 8M8 9.5l-1.6 1.6a2.4 2.4 0 0 1-3.5-3.5L4.5 6", message: "M2 3h10v7H7l-3 2.5V10H2z",
  shell: "M1.5 2.5h11v9h-11zM4 5.5L6 7 4 8.5M7 9h3", screen: "M1.5 2.5h11v7.5h-11zM4.5 12.5h5M7 10v2.5", close: "M3 3l8 8M11 3l-8 8"
};
function icon(name) {
  const s = document.createElementNS("http://www.w3.org/2000/svg", "svg"), p = document.createElementNS("http://www.w3.org/2000/svg", "path");
  s.setAttribute("viewBox", "0 0 14 14"); s.setAttribute("class", "icon"); s.setAttribute("aria-hidden", "true"); p.setAttribute("d", ICONS[name]); s.append(p);
  return s;
}
const time = (t, seconds) => new Date(t).toLocaleString(["nl-BE", "fr-BE", "en-GB"][LANG], { day: "2-digit", month: "2-digit", hour: "2-digit", minute: "2-digit", second: seconds ? "2-digit" : undefined });
const DOT = { connected: "on", ready: "on", login: "on", starting: "busy", connecting: "busy", error: "bad" };
const dot = c => el("span.dot." + (live(c) && wrong(c) ? "bad" : DOT[c.state] || "off"));
const live = c => !["off", "asleep", "starting"].includes(c.state);
const number = (c, k, unit) => live(c) && c.report && Number.isFinite(c.report[k]) && (k !== "temperature" || c.report[k]) ? Math.round(c.report[k]) + unit : "";
const since = c => live(c) && c.report && c.report.uptime ? Date.now() - c.report.uptime * 1000 : 0;
const COLUMNS = [
  ["state", "t_status", c => [dot(c), w("st_" + c.state), c.leftAlone ? el("span.mark.warn", null, w("otherServer")) : wrong(c) ? el("span.mark.warn", null, w("st_error")) : null], c => w("st_" + c.state)],
  ["name", "f_label", c => c.label],
  ["windows", "windowsPc", c => nowOn(c) || nameOf(c) || c.config.rdpHost || ""],
  ["user", "f_user", c => c.config.user || ""],
  ["ip", "address", c => c.ip || ""],
  ["screens", "screens", c => (live(c) && c.report && c.report.screens ? String(c.report.screens) : "")],
  ["load", "processor", c => number(c, "load", " %")],
  ["memory", "memory", c => number(c, "memory", " %")],
  ["temperature", "temperature", c => number(c, "temperature", " °C")],
  ["since", "since", c => (since(c) ? time(since(c)) : ""), since],
  ["mac", "mac", c => c.config.mac || ""],
  ["model", "model", c => (c.report && c.report.model ? String(c.report.model) : "")]
];
/** The Windows PCs people may choose from: "name = address[:port] user; ..." in the server's settings. */
const windowsPcs = () => String((data.server.config || {}).windowsPcs || "").split(";").map(x => /^\s*([^=]+?)\s*=\s*(\S+)\s*(.*?)\s*$/.exec(x)).filter(Boolean).map(m => ({ name: m[1], address: m[2], user: m[3] }));
const addressOf = c => c.config.rdpHost + (c.config.rdpPort && c.config.rdpPort !== 3389 ? ":" + c.config.rdpPort : "");
const nameOf = c => (windowsPcs().find(p => p.address.toLowerCase() === addressOf(c).toLowerCase()) || { name: "" }).name;
const nowOn = c => (c.state === "connected" && c.report && c.report.windows ? String(c.report.windows) : "");
/** What is wrong with a PC, in words; "" when nothing is. */
function wrong(c) {
  if (c.detail && c.detail !== "idle" && has("d_" + c.detail)) return w("d_" + c.detail);
  if (c.problem && !/^offline\.(off|asleep)/.test(c.problem) && c.status !== "ONLINE") return has("p_" + c.problem) ? w("p_" + c.problem) : c.problem;
  return "";
}

const VIEWS = ["pcs", "windows", "log", "server"];
let data = null, drawn = "", sideDrawn = "", serverDrawn = "", windowsDrawn = "";
const ui = { pick: null, tab: "status", dirty: false, sort: "name", down: false };
const view = () => (VIEWS.includes(location.hash.slice(1)) ? location.hash.slice(1) : "pcs");
const picked = () => (data && data.clients.find(c => c.id === ui.pick)) || null;
const found = () => (data && data.unknown.find(u => "new:" + u.mac === ui.pick)) || null;

async function refresh() {
  theme();
  try {
    data = await api("GET", "");
    $("#alert").textContent = "";
    draw();
  } catch (e) {
    if (e instanceof Refused && (e.status === 401 || e.status === 403)) {
      showLogin(e.status === 403 && auth.token);
      return false;
    }
    $("#alert").textContent = w("noOpenhab");
  }
  return true;
}
function showLogin(notAdmin) {
  data = null; drawn = "";
  document.body.classList.remove("in"); ui.dirty = false;
  $("#gate").replaceChildren(el("div.gate", null, el("h2", null, "Thin clients"), el("p", null, w(notAdmin ? "notAdmin" : "loginText")), el("button.primary", { onclick: login }, w("login"))));
}
/** Goes on when nothing would be lost, otherwise asks first. */
function leave(f) {
  if (!ui.dirty) f(); else sure(w("q_drop"), w("dropText"), w("drop"), () => { ui.dirty = false; f(); });
}
function pick(id, tab) {
  if (id === ui.pick && (!tab || tab === ui.tab)) return;
  leave(() => { ui.pick = id; if (tab) ui.tab = tab; drawn = sideDrawn = ""; draw(); });
}

const TOOLS = [
  ["add", () => true, () => pick("new")], null,
  ["wake", c => c && ["off", "asleep"].includes(c.state), c => act(c, "wake")],
  ["reboot", c => c && live(c), c => sure(w("q_reboot", c.label), w("stays"), w("reboot"), () => act(c, "reboot"))],
  ["shutdown", c => c && live(c), c => sure(w("q_shutdown", c.label), w("stays"), w("shutdown"), () => act(c, "shutdown"))], null,
  ["reconnect", c => c && live(c), c => act(c, "reconnect")],
  ["message", c => c && live(c), c => messageForm(c)],
  ["screen", c => c && live(c), c => look(c)],
  ["shell", c => c && live(c), c => shell(c)]
];
function build() {
  $("#home").textContent = "openHAB";
  $("nav").replaceChildren(...VIEWS.map(v => el("a", { href: "#" + v, id: "to-" + v }, w("v_" + v))));
  $("#theme").replaceChildren(...["auto", "light", "dark"].map(t => el("button", { onclick: () => { keep.set("theme", t === "auto" ? "" : t); theme(); marks(); } , "data-t": t }, w("th_" + t))));
  $("#tools").replaceChildren(...TOOLS.map(t => {
    if (!t) return el("span.gap");
    const b = el("button.tool" + (t[0] === "add" ? ".primary" : ""), { title: w(t[0]), onclick: () => t[2](picked()) }, icon(t[0]), el("span.label", null, w(t[0])));
    b.dataset.tool = t[0];
    return b;
  }), el("span.grow"), el("input", { type: "search", id: "find", placeholder: w("find"), "aria-label": w("find"), oninput: () => { drawn = ""; draw(); } }));
  splitter($("#side-split"), "side", x => innerWidth - x, "--side", 260, () => innerWidth * 0.6);
  splitter($("#shell-split"), "shell", (x, y) => $("#halves").getBoundingClientRect().bottom - y, "--shell", 160, () => $("#halves").clientHeight - 120);
  marks();
}
const marks = () => { for (const b of $("#theme").children) b.setAttribute("aria-pressed", String((keep.get("theme") || "auto") === b.dataset.t)); };
/** A line that can be dragged, or moved with the arrow keys. */
function splitter(line, name, size, variable, min, max) {
  const set = v => { v = Math.round(Math.max(min, Math.min(max(), v))); document.documentElement.style.setProperty(variable, v + "px"); keep.set(name, v); return v; };
  if (Number(keep.get(name))) document.documentElement.style.setProperty(variable, Number(keep.get(name)) + "px");
  line.onpointerdown = e => { line.setPointerCapture(e.pointerId); e.preventDefault(); };
  line.onpointermove = e => { if (line.hasPointerCapture(e.pointerId)) set(size(e.clientX, e.clientY)); };
  line.onkeydown = e => {
    const way = { ArrowLeft: 1, ArrowUp: 1, ArrowRight: -1, ArrowDown: -1 }[e.key]; if (!way) return;
    e.preventDefault(); const r = line.getBoundingClientRect(); set(size(r.x, r.y) + way * 20);
  };
}

function draw() {
  if (!data) return;
  const v = view(), s = data.server, ok = s.exists && s.status === "ONLINE", problem = s.exists ? s.problem : "", c = picked();
  if (ui.pick === null && data.clients.length) { ui.pick = data.clients[0].id; return draw(); }
  if (ui.pick !== null && !c && !found() && ui.pick !== "new" && !ui.dirty) { ui.pick = null; if (data.clients.length) return draw(); }
  document.body.classList.add("in");
  const same = JSON.stringify([data, v, ui.pick, ui.tab, ui.sort, ui.down]);
  if (same === drawn) return; // leaves the focus and a half-made click alone
  drawn = same;
  const focus = document.activeElement && document.activeElement.dataset ? document.activeElement.dataset.key : null;
  for (const a of $("nav").children) { const on = a.id === "to-" + v; a.classList.toggle("current", on); if (on) a.setAttribute("aria-current", "page"); else a.removeAttribute("aria-current"); }
  for (const p of VIEWS) $("#" + p + "-view").hidden = p !== v;
  $("#server").replaceChildren(el("span.dot." + (ok && !problem ? "on" : s.exists ? "bad" : "off")), w(!s.exists ? "serverNone" : ok ? "serverOn" : "serverOff"));
  const key = "p_" + String(problem || "").split(" ")[0];
  $("#problem").textContent = problem ? (has(key) ? w(key) : problem) : "";
  for (const t of TOOLS) if (t) $('[data-tool="' + t[0] + '"]').disabled = !s.exists || !t[1](c);
  $("#status").replaceChildren(el("span.selection", null, c ? [c.label, c.config.rdpHost, c.ip].filter(Boolean).join(" · ") : ""),
    el("span", null, w("count", data.clients.length, data.clients.filter(x => x.state === "connected").length)));
  if (v === "pcs") { list(); side(); } else if (v === "log") log(); else if (v === "windows") windowsView(); else serverView();
  if (focus) { const f = document.querySelector('[data-key="' + CSS.escape(focus) + '"]'); if (f) f.focus(); }
}
function list() {
  const s = data.server, want = $("#find").value.trim().toLowerCase();
  if (!s.exists) { $("#list").replaceChildren(el("div.gate", null, el("h2", null, w("serverSetup")), el("p", null, w("setupText")), el("button.primary", { onclick: () => { location.hash = "server"; } }, w("serverSetup")))); return; }
  const [, , text, value] = COLUMNS.find(k => k[0] === ui.sort), of = value || text;
  const rows = data.clients.filter(c => !want || [c.label, c.config.rdpHost, nameOf(c), nowOn(c), c.config.user, c.config.mac, c.ip].join(" ").toLowerCase().includes(want))
    .sort((a, b) => { const x = of(a), y = of(b); return (typeof x === "number" ? x - y : String(x).localeCompare(String(y), undefined, { numeric: true })) * (ui.down ? -1 : 1); });
  const row = (id, cells, cls, open) => {
    const r = el("tr" + cls + (ui.pick === id ? ".selected" : ""), { tabIndex: ui.pick === id ? 0 : -1, onclick: () => pick(id), ondblclick: open }, cells);
    r.dataset.key = r.dataset.id = id; r.setAttribute("aria-selected", String(ui.pick === id));
    return r;
  };
  const body = el("tbody", { onkeydown: move });
  if (data.unknown.length) {
    body.append(el("tr.group", null, el("td", { colSpan: COLUMNS.length }, w("newPcs"))));
    body.append(...data.unknown.map(u => row("new:" + u.mac, COLUMNS.map(([k]) => el("td.c-" + k, null, { state: [el("span.dot.busy"), w("isNew")], name: el("span.mono", null, u.mac), ip: u.ip, model: u.model, mac: u.mac, since: time(u.last) }[k] || "")), ".newpc")));
    if (rows.length) body.append(el("tr.group", null, el("td", { colSpan: COLUMNS.length }, "Thin clients")));
  }
  body.append(...rows.map(c => row(c.id, COLUMNS.map(([k, , f]) => el("td.c-" + k, null, f(c))), ".pc", () => pick(c.id, "settings"))));
  const head = el("tr", null, COLUMNS.map(([k, word]) => {
    const b = el("button.sort", { onclick: () => { ui.down = ui.sort === k && !ui.down; ui.sort = k; draw(); } }, w(word)), t = el("th.c-" + k, { scope: "col" }, b);
    b.dataset.key = "sort:" + k; if (ui.sort === k) t.setAttribute("aria-sort", ui.down ? "descending" : "ascending");
    return t;
  }));
  $("#list").replaceChildren(el("table.rows", { "aria-label": "Thin clients" }, el("thead", null, head), body), ...(data.clients.length || data.unknown.length ? [] : [el("p.empty", null, w("noClients"))]));
}
function move(e) {
  const rows = [...document.querySelectorAll("#list tr[data-id]")], i = rows.indexOf(e.target), to = { ArrowDown: i + 1, ArrowUp: i - 1, Home: 0, End: rows.length - 1 }[e.key];
  if (e.key === "Enter" && i >= 0 && picked()) { e.preventDefault(); pick(ui.pick, "settings"); }
  if (to === undefined || i < 0 || !rows[to]) return;
  e.preventDefault(); const id = rows[to].dataset.id; pick(id);
  const now = document.querySelector('#list tr[data-id="' + CSS.escape(id) + '"]'); if (now) now.focus();
}
function what(e) { return w("ev_" + e.event) + (e.event === "ACTION" ? ": " + w(e.detail) : has("d_" + e.detail) ? ": " + w("d_" + e.detail) : ""); }
const TINT = { CONNECTED: "good", ACTION: "done", NEW_PC: "new", LOGIN_FAILED: "wrong" };
function log() {
  const row = e => el("tr." + (TINT[e.event] || "plain"), null, el("td.when", null, time(e.at, true)), el("td", null, e.label), el("td.what", null, what(e)));
  $("#log-view").replaceChildren(el("table.rows", null, el("thead", null, el("tr", null, ["l_when", "l_pc", "l_what"].map(k => el("th", { scope: "col" }, w(k))))), el("tbody", null, data.events.map(row))), data.events.length ? "" : el("p.empty", null, w("nothing")));
}

// ---------------------------------------------------------------- properties of the PC that is picked
function side() {
  const box = $("#side"), c = picked(), u = found(), adding = !c && (u || ui.pick === "new");
  box.hidden = $("#side-split").hidden = !data.server.exists;
  if (ui.dirty) return; // never under someone's hands
  const key = JSON.stringify(adding ? ["add", ui.pick] : !c ? ["none"] : ui.tab === "settings" ? ["settings", c.id, c.label, c.config, c.editable] : ui.tab === "screens" ? ["screens", c.id, c.label, c.config, c.editable, live(c), c.report && c.report.monitors] : ui.tab === "bluetooth" ? ["bluetooth", c.id, c.label, live(c), c.report && c.report.bluetooth] : [ui.tab, c, ui.tab === "history" ? data.events : 0]);
  if (key === sideDrawn) return;
  sideDrawn = key;
  if (adding) return box.replaceChildren(el("div.subject", null, el("span.name", null, w("f_new"))), ...clientForm(null, u));
  if (!c) return box.replaceChildren(el("p.empty", null, w("pick")));
  const tab = (name, word) => {
    const b = el("button.prop-tab" + (ui.tab === name ? ".current" : ""), { onclick: () => pick(c.id, name) }, w(word));
    b.setAttribute("aria-pressed", String(ui.tab === name)); b.dataset.key = "tab:" + name;
    return b;
  };
  box.replaceChildren(el("div.subject", null, el("span.name", null, c.label), el("span.state", null, dot(c), w("st_" + c.state))),
    el("div.prop-tabs", null, tab("status", "t_status"), tab("screens", "t_screens"), tab("bluetooth", "t_bluetooth"), tab("settings", "settings"), tab("history", "t_history")),
    ...(ui.tab === "settings" ? clientForm(c) : ui.tab === "screens" ? screensOf(c) : ui.tab === "bluetooth" ? bluetoothOf(c) : ui.tab === "history" ? [eventsOf(c)] : [statusOf(c)]));
  box.scrollTop = 0;
}
function statusOf(c) {
  const r = c.report || {}, up = live(c), fact = (k, v) => (v ? [el("dt", null, w(k)), el("dd", null, v)] : []);
  const bar = (k, n, unit, full) => {
    if (!up || !Number.isFinite(n) || (k === "temperature" && !n)) return [];
    const i = el("i"); i.style.width = Math.max(0, Math.min(100, n / full * 100)) + "%"; if (n / full > 0.85) i.className = "high";
    return [el("dt", null, w(k)), el("dd.meter", null, el("span.track", null, i), el("span", null, Math.round(n) + unit))];
  };
  const here = c.leftAlone ? el("button.primary", { onclick: () => sure(w("q_startHere", c.label), w("startHereText"), w("startHere"), () => startHere(c)) }, icon("startHere"), w("startHere")) : null;
  if (here) here.dataset.key = "startHere";
  return el("div.side-body", null,
    c.leftAlone ? el("div.warn", null, el("p", null, w("leftAlone")), here) : null,
    wrong(c) ? el("p.warn.problem", null, wrong(c)) : null,
    el("h3", null, w("windowsPc")), el("dl.props", null, nowOn(c) && nowOn(c) !== nameOf(c) && nowOn(c) !== c.config.rdpHost ? fact("nowOn", nowOn(c)) : [], fact("f_label", nameOf(c)), fact("address", c.config.rdpHost), fact("f_user", c.config.user), up && r.screens ? fact("screens", String(r.screens)) : []),
    el("h3", null, "Thin client"), el("dl.props", null, fact("address", c.ip), fact("mac", c.config.mac), fact("model", r.model ? String(r.model) : ""), fact("since", since(c) ? time(since(c)) : ""), fact("version", up && r.image ? String(r.image) : "")),
    r.hw ? [el("h3", null, w("h_title")), el("dl.props", null, fact("h_net", netOf(r.hw)), fact("h_test", testOf(c)), fact("h_graphics", String(r.hw.graphics || "")), fact("h_sound", String(r.hw.sound || w("h_no"))), fact("h_camera", String(r.hw.camera || w("h_no"))), fact("h_reader", w(r.hw.reader ? "h_yes" : "h_no")), r.bluetooth ? fact("t_bluetooth", r.bluetooth.adapter || w("h_no")) : [], fact("h_bios", String(r.hw.bios || ""))),
      up ? el("button.apart", { type: "button", onclick: () => sure(w("q_sleeptest", c.label), w("sleeptestText"), w("sleeptest"), () => act(c, "sleeptest")) }, w("sleeptest")) : null] : null,
    up && Number.isFinite(r.load) ? [el("h3", null, w("load")), el("dl.props", null, bar("processor", r.load, " %", 100), bar("memory", r.memory, " %", 100), bar("temperature", r.temperature, " °C", 100))] : null);
}
/** "e1000e +": the driver of the card, and whether it will listen for a wake signal. */
const netOf = hw => String(hw.net || "").split(", ").filter(Boolean).map(n => n.slice(0, -2) + " (" + w(n.endsWith("+") ? "h_armed" : "h_deaf") + (hw.sleep ? ", " + hw.sleep : "") + ")").join(", ");
function testOf(c) {
  const t = c.report && c.report.sleepTest;
  return t && ["network", "clock", "none", "early"].includes(t.by) ? time(t.at) + ": " + w("h_by_" + t.by, t.slept) : "";
}
function eventsOf(c) {
  const mine = data.events.filter(e => e.client === c.id);
  return el("div.side-body", null, mine.length ? el("ul.events", null, mine.map(e => el("li." + (TINT[e.event] || "plain"), null, el("span.when", null, time(e.at)), what(e)))) : el("p.empty", null, w("nothing")));
}
async function startHere(c) {
  try { await api("POST", "/clients/" + c.id + "/start-here"); toast(w("done_startHere", c.label)); refresh(); } catch (e) { toast(reason(e)); }
}
async function act(c, name, text) {
  try { await api("POST", "/clients/" + c.id + "/action", { action: name, text: text || "" }); toast(w("done_" + name, c.label)); refresh(); return true; } catch (e) { toast(reason(e)); return false; }
}

// ---------------------------------------------------------------- questions
function sure(title, text, yes, f) {
  const d = $("#ask");
  d.replaceChildren(el("h2", null, title), el("p", null, text), el("div.foot", null, el("span.grow"), el("button", { onclick: () => d.close() }, w("cancel")), el("button.primary", { onclick: () => { d.close(); f(); } }, yes)));
  d.showModal();
}
function messageForm(c) {
  const d = $("#ask"), i = el("input", { type: "text", maxLength: 300, required: true });
  d.replaceChildren(el("form", { onsubmit: async ev => { ev.preventDefault(); if (await act(c, "message", i.value)) d.close(); } }, el("h2", null, w("messageTo", c.label)), i,
    el("div.foot", null, el("span.grow"), el("button", { type: "button", onclick: () => d.close() }, w("cancel")), el("button.primary", null, w("send")))));
  d.showModal(); i.focus();
}

// ---------------------------------------------------------------- settings
let fieldId = 0;
function field(name, label, value, o = {}) {
  const id = "f" + (++fieldId), help = o.help ? el("small", { id: id + "h" }, o.help) : null;
  let i;
  if (o.options) { i = el("select", { id, name }, o.options.map(([v, t]) => el("option", { value: v }, t))); i.value = value; }
  else if (typeof value === "boolean") i = el("input", { id, name, type: "checkbox", checked: value });
  else i = el("input", { id, name, type: o.type || (typeof value === "number" ? "number" : "text"), value: value ?? "", autocomplete: o.type === "password" ? "new-password" : "off", spellcheck: false, required: !!o.required });
  if (o.type !== "password" && typeof value === "number") { i.min = 0; i.max = 65535; }
  if (o.placeholder) i.placeholder = o.placeholder;
  if (help) i.setAttribute("aria-describedby", help.id);
  return typeof value === "boolean" ? el("div.field", null, el("label.tick", { htmlFor: id }, i, label), help) : el("div.field", null, el("label", { htmlFor: id }, label), i, help);
}
function read(form, skip = []) {
  const out = {};
  for (const i of form.elements) if (i.name && !skip.includes(i.name)) out[i.name] = i.type === "checkbox" ? i.checked : i.type === "number" ? Number(i.value) : i.value.trim();
  return out;
}
const part = (title, ...fields) => el("fieldset", null, el("legend", null, title), fields);
/** A form with its buttons under it; save() may throw, then the reason stands above the buttons. */
function sheet(id, fields, buttons, yes, fresh, may, save) {
  const problem = el("p.warn", { hidden: true, role: "alert" }), go = el("button.primary", { type: "submit", disabled: !may || !fresh }, yes), undo = el("button", { type: "button", hidden: !fresh }, w("cancel"));
  const touched = () => { if (may) { ui.dirty = true; go.disabled = false; undo.hidden = false; } };
  const f = el("form", { id, oninput: touched, onchange: touched, onsubmit: async ev => {
    ev.preventDefault(); problem.hidden = true; go.disabled = true;
    try { await save(read(f)); ui.dirty = false; drawn = sideDrawn = serverDrawn = windowsDrawn = ""; refresh(); } catch (e) { problem.textContent = reason(e); problem.hidden = false; go.disabled = false; }
  } }, el("div.fields", null, fields));
  undo.onclick = () => { ui.dirty = false; if (fresh) ui.pick = null; drawn = sideDrawn = serverDrawn = windowsDrawn = ""; draw(); };
  go.setAttribute("form", id);
  return [f, el("div.sheet-foot", null, problem, el("div.foot", null, buttons, el("span.grow"), undo, go))];
}
const DEFAULTS = { mac: "", rdpHost: "", rdpPort: 3389, domain: "", user: "", autoLogin: false, screens: "all", resolution: "", keyboard: "be", language: "nl", sound: true, microphone: true, camera: true, usbDrives: true, cardReader: true, clipboard: true, chooseWindows: true, screenOffMinutes: 5, loginAfterScreenOff: true, sleepMinutes: 30, extraOptions: "" };
function clientForm(c, u) {
  const v = { ...DEFAULTS, ...(c ? c.config : {}), ...(u ? { mac: u.mac } : {}) }, pcs = windowsPcs(), address = field("rdpHost", w("f_rdpHost"), v.rdpHost, { required: true, placeholder: "192.168.50.135" });
  const own = pcs.find(p => c && p.address.toLowerCase() === addressOf(c).toLowerCase()), which = pcs.length ? field("windowsPc", w("f_windowsPc"), own ? own.address : c ? "" : null, { options: [...pcs.map(p => [p.address, p.name + "  (" + p.address + ")"]), ["", w("o_otherAddress")]] }) : null;
  if (which) {
    const choice = which.querySelector("select"), show = () => { address.hidden = choice.value !== ""; };
    if (!c) choice.selectedIndex = -1;
    show(); if (!c) address.hidden = true;
    choice.required = !c;
    choice.onchange = () => {
      const p = pcs.find(x => x.address === choice.value), form = choice.form.elements; show();
      if (p) { const [host, port] = p.address.split(":"); form.rdpHost.value = host; form.rdpPort.value = port || 3389; form.user.value = p.user; } else form.rdpHost.focus();
    };
  }
  const fields = [
    part("Thin client", field("label", w("f_label"), c ? c.label : "", { required: true }), field("mac", w("mac"), v.mac, { required: true, placeholder: "02:00:00:00:00:21", help: c ? null : w("f_mac_h") }),
      c ? null : field("createItems", w("f_createItems"), true)),
    part(w("g_windows"), which, address, field("user", w("f_user"), v.user),
      field("password", w("f_password"), "", { type: "password", help: v.passwordSaved ? w("f_password_saved") : null }), field("autoLogin", w("f_autoLogin"), v.autoLogin, { help: w("f_autoLogin_h") }), field("chooseWindows", w("f_chooseWindows"), v.chooseWindows, { help: w("f_chooseWindows_h") })),
    part(w("g_screen"), field("screens", w("f_screens"), v.screens, { options: [["all", w("o_all")], ["first", w("o_first")]] }),
      field("keyboard", w("f_keyboard"), v.keyboard, { options: ["be", "be-fr", "nl", "fr", "de", "gb-intl", "us-intl", "us"].map(k => [k, w("k_" + k)]) }),
      field("language", w("f_language"), v.language, { options: ["nl", "fr", "en"].map(k => [k, w("l_" + k)]) })),
    part(w("g_rest"), field("screenOffMinutes", w("f_screenOffMinutes"), v.screenOffMinutes), field("loginAfterScreenOff", w("f_loginAfterScreenOff"), v.loginAfterScreenOff, { help: w("f_loginAfterScreenOff_h") }),
      field("sleepMinutes", w("f_sleepMinutes"), v.sleepMinutes, { help: w("f_sleepMinutes_h") })),
    part(w("g_devices"), ["sound", "microphone", "camera", "usbDrives", "cardReader", "clipboard"].map(k => field(k, w("f_" + k), v[k]))),
    el("details", null, el("summary", null, w("g_more")), field("rdpPort", w("f_rdpPort"), v.rdpPort), field("domain", w("f_domain"), v.domain),
      field("resolution", w("f_resolution"), v.resolution, { help: w("f_resolution_h") }), field("extraOptions", w("f_extraOptions"), v.extraOptions))];
  const remove = c ? el("button.danger", { type: "button", disabled: !c.editable, onclick: () => sure(w("q_delete", c.label), w("deleteText"), w("del"), async () => {
    try { await api("DELETE", "/clients/" + c.id); ui.dirty = false; ui.pick = null; ui.tab = "status"; toast(w("deleted", c.label)); refresh(); } catch (e) { toast(reason(e)); } }) }, w("del")) : null;
  const ignore = u ? el("button", { type: "button", onclick: () => api("DELETE", "/unknown/" + encodeURIComponent(u.mac)).then(() => { ui.dirty = false; ui.pick = null; refresh(); }, e => toast(reason(e))) }, w("ignore")) : null;
  return sheet("clientForm", fields, [remove, ignore], w(c ? "save" : "addThis"), !c, !c || c.editable, async all => {
    const label = all.label, createItems = all.createItems; delete all.label; delete all.createItems; delete all.windowsPc;
    if (!all.password) delete all.password; // empty = keep what is saved
    if (c) { await api("PUT", "/clients/" + c.id, { label, config: all }); toast(w("saved")); return; }
    const made = await api("POST", "/clients", { label, config: all, createItems });
    ui.pick = made.id; ui.tab = "status"; toast(w("added", label));
  });
}
/** The list of Windows PCs people may choose from on the login screen. */
function windowsView() {
  const s = data.server, key = JSON.stringify([s.exists, s.config, data.clients.map(c => [c.label, addressOf(c), nowOn(c)])]);
  if (ui.dirty || key === windowsDrawn) return;
  windowsDrawn = key;
  if (!s.exists) { $("#windows-view").replaceChildren(el("section.part", null, el("p.empty", null, w("setupText")))); return; }
  const rows = el("tbody"), input = (value, label, o) => el("input", { type: "text", value, "aria-label": label, spellcheck: false, autocomplete: "off", oninput: ev => ev.target.setCustomValidity(/[;=]/.test(ev.target.value) ? w("e_bad-windows") : ""), ...o });
  const add = (p, focus) => {
    const by = p.address ? data.clients.filter(c => addressOf(c).toLowerCase() === p.address.toLowerCase()).map(c => c.label) : [], on = p.name ? data.clients.filter(c => nowOn(c) === p.name).map(c => c.label) : [];
    const row = el("tr", null, el("td", null, input(p.name, w("f_label"), { required: true, maxLength: 60 })), el("td", null, input(p.address, w("address"), { required: true, placeholder: "192.168.50.135", pattern: "[A-Za-z0-9._\\-]+(:[0-9]{1,5})?" })), el("td", null, input(p.user, w("f_user"), { maxLength: 100 })),
      el("td.by", null, by.join(", ")), el("td.by", null, on.length ? [el("span.dot.on"), on.join(", ")] : ""), el("td", null, el("button.small", { type: "button", title: w("del"), "aria-label": w("del") + " " + p.name, onclick: () => { const f = row.closest("form"); row.remove(); f.dispatchEvent(new Event("input")); } }, icon("close"))));
    rows.append(row); if (focus) row.querySelector("input").focus();
  };
  windowsPcs().forEach(p => add(p));
  const more = el("button", { type: "button", onclick: () => add({ name: "", address: "", user: "" }, true) }, icon("add"), w("addWindows"));
  $("#windows-view").replaceChildren(el("section.part.wide", null, el("h2", null, w("v_windows")), el("p.quiet", null, w("windowsText")), ...sheet("windowsForm", [
    el("table.edit", null, el("thead", null, el("tr", null, ["f_label", "address", "f_user", "ownOf", "inUse"].map(k => el("th", { scope: "col" }, w(k))), el("th"))), rows)], more, w("save"), false, true,
  async () => { await api("PUT", "/server", { config: { windowsPcs: [...rows.children].map(x => { const [name, address, user] = [...x.querySelectorAll("input")].map(i => i.value.trim()); return name + " = " + address + (user ? " " + user : ""); }).join("; ") } }); windowsDrawn = ""; toast(w("savedServer")); })));
}
function serverView() {
  const s = data.server, key = JSON.stringify(s);
  if (ui.dirty || key === serverDrawn) return;
  serverDrawn = key;
  const v = { officeAddress: "", answerUnknown: true, unknownWait: 60, leaveAlone: "", ...(s.config || {}) };
  const cards = s.addresses.map(a => { const [ip, card] = a.split(" "); return [ip, ip + "  (" + card + ")"]; });
  if (v.officeAddress && !cards.some(([ip]) => ip === v.officeAddress)) cards.unshift([v.officeAddress, v.officeAddress]);
  if (!v.officeAddress && cards.length) v.officeAddress = cards[0][0];
  $("#server-view").replaceChildren(el("section.part", null, el("h2", null, w("s_title")), ...sheet("serverForm", [
    field("officeAddress", w("s_officeAddress"), v.officeAddress, { options: cards }), field("answerUnknown", w("s_answerUnknown"), v.answerUnknown, { help: w("s_answerUnknown_h") }),
    field("unknownWait", w("s_unknownWait"), v.unknownWait, { help: w("s_unknownWait_h") }), field("leaveAlone", w("s_leaveAlone"), v.leaveAlone, { help: w("s_leaveAlone_h") })], null, w("save"), !s.exists, true,
  async all => { await api("PUT", "/server", { config: all }); toast(w("savedServer")); })),
    el("section.part", null, el("h2", null, w("s_image")), el("dl.props", null, el("dt", null, w("version")), el("dd", null, s.image || w("s_none")))));
}

// ---------------------------------------------------------------- SSH: a panel under the list
let closeShell = () => {};
async function shell(c) {
  closeShell();
  const panel = $("#shell"), box = el("div", { id: "term" }), gone = el("span.gone", { hidden: true });
  const cmd = el("input", { type: "text", spellcheck: false, autocomplete: "off", "aria-label": w("oneCommand"), placeholder: w("oneCommand") }), out = el("pre.out", { hidden: true });
  const again = el("button", { hidden: true, onclick: () => shell(c) }, w("again"));
  let ws = null, beat = 0, watch = null;
  closeShell = () => {
    clearInterval(beat); if (watch) watch.disconnect(); if (ws) { ws.onclose = null; ws.close(); ws = null; } term.dispose();
    panel.hidden = $("#shell-split").hidden = true; panel.replaceChildren(); closeShell = () => {};
  };
  const run = el("form", { onsubmit: async ev => {
    ev.preventDefault(); if (!cmd.value.trim()) return;
    const b = run.querySelector("button"); b.disabled = true;
    try { const r = await api("POST", "/clients/" + c.id + "/command", { command: cmd.value }); out.textContent = r.output + (r.output && !r.output.endsWith("\n") ? "\n" : "") + "— " + w("exit", r.exit); } catch (e) { out.textContent = reason(e); }
    out.hidden = false; b.disabled = false;
  } }, cmd, el("button", null, w("run")));
  panel.replaceChildren(el("div.tool-row", null, icon("shell"), el("strong", null, w("shellTitle", c.label)), gone, again, el("span.grow"), run, el("button.tool", { onclick: () => closeShell(), title: w("close"), "aria-label": w("close") }, icon("close"))), box, out);
  panel.hidden = $("#shell-split").hidden = false;
  const term = new Terminal({ fontSize: 13, cursorBlink: true, scrollback: 5000, theme: { background: "#0f1215" } }), fit = new FitAddon.FitAddon();
  term.loadAddon(fit);
  term.open(box); fit.fit();
  const t = await token().catch(() => null);
  if (!t || !box.isConnected) return;
  ws = new WebSocket(location.origin.replace(/^http/, "ws") + "/ws/thinclient-terminal?client=" + encodeURIComponent(c.id),
    ["org.openhab.ws.protocol.default", "org.openhab.ws.accessToken.base64." + btoa(t).replace(/=+$/, "")]);
  ws.binaryType = "arraybuffer";
  const say = o => { if (ws && ws.readyState === 1) ws.send(JSON.stringify(o)); };
  const size = () => { fit.fit(); say({ cols: term.cols, rows: term.rows }); };
  ws.onopen = () => { size(); term.focus(); beat = setInterval(() => say({}), 4000); };
  ws.onmessage = m => term.write(new Uint8Array(m.data));
  ws.onclose = e => { clearInterval(beat); gone.textContent = w("shellClosed") + (e.code === 4000 && e.reason ? " " + e.reason : ""); gone.hidden = again.hidden = false; };
  term.onData(x => say({ type: x }));
  watch = new ResizeObserver(size); watch.observe(box);
}

// ---------------------------------------------------------------- the screen of a PC, over the whole page (noVNC)
let closeScreen = () => {};
async function look(c) {
  closeScreen();
  const panel = $("#screen"), box = el("div", { id: "view" }), gone = el("span.gone", null, w("screenOpening"));
  let ws = null, rfb = null, beat = 0, open = true, old = false;
  const again = el("button", { hidden: true, onclick: () => look(c) }, w("again"));
  const hold = on => { rfb.viewOnly = !on; control.setAttribute("aria-pressed", String(on)); keys.disabled = !on; if (on) rfb.focus(); };
  const control = el("button", { disabled: true, "aria-pressed": "false", onclick: () => hold(rfb.viewOnly) }, w("takeOver"));
  const keys = el("button", { disabled: true, onclick: () => { rfb.sendCtrlAltDel(); rfb.focus(); } }, "Ctrl+Alt+Del");
  const full = el("button", { hidden: !panel.requestFullscreen, onclick: async () => { await (document.fullscreenElement ? document.exitFullscreen() : panel.requestFullscreen()); if (rfb) rfb.focus(); } }, w("fullScreen"));
  closeScreen = () => {
    open = false; clearInterval(beat); if (ws) ws.close(); if (document.fullscreenElement) document.exitFullscreen();
    panel.hidden = true; panel.replaceChildren(); $("main").inert = false; closeScreen = () => {};
  };
  const ended = text => { if (!open) return; clearInterval(beat); gone.textContent = text; gone.hidden = again.hidden = false; control.disabled = keys.disabled = true; };
  panel.replaceChildren(el("div.tool-row", null, icon("screen"), el("strong", null, w("screenTitle", c.label)), gone, again, el("span.grow"), control, keys, full, el("button.tool", { onclick: () => closeScreen(), title: w("close"), "aria-label": w("close") }, icon("close"))), box);
  panel.hidden = false; $("main").inert = true;
  const [t, RFB] = await Promise.all([token().catch(() => null), import("./novnc.js").then(m => m.default, () => null)]);
  if (!open) return;
  if (!t || !RFB) return ended(w("noOpenhab"));
  ws = new WebSocket(location.origin.replace(/^http/, "ws") + "/ws/thinclient-screen?client=" + encodeURIComponent(c.id),
    ["org.openhab.ws.protocol.default", "org.openhab.ws.accessToken.base64." + btoa(t).replace(/=+$/, "")]);
  ws.binaryType = "arraybuffer";
  // an image from before the screen answers with a line of help instead of a picture
  ws.addEventListener("message", m => { old = new TextDecoder().decode(new Uint8Array(m.data, 0, Math.min(4, m.data.byteLength))) !== "RFB "; }, { once: true });
  ws.addEventListener("open", () => { beat = setInterval(() => { if (ws.readyState === 1) ws.send("{}"); }, 4000); });
  ws.addEventListener("close", e => ended(old || e.code === 4001 ? w("screenOld") : e.code === 4002 ? w("screenNone") : w("shellClosed") + (e.code === 4000 && e.reason ? " " + e.reason : "")));
  rfb = new RFB(box, ws, { shared: true });
  rfb.viewOnly = rfb.scaleViewport = true; rfb.background = "#0f1215";
  rfb.addEventListener("connect", () => { gone.hidden = true; control.disabled = false; });
}

// ---------------------------------------------------------------- start
$("#gate").replaceChildren(el("p.empty", null, w("loading")));
build();
let shown = location.hash;
addEventListener("hashchange", () => {
  if (location.hash === shown) return;
  const to = location.hash;
  if (ui.dirty) { history.replaceState(null, "", shown || "#pcs"); leave(() => { location.hash = to; }); return; }
  shown = to; drawn = ""; draw();
});
addEventListener("beforeunload", e => { if (ui.dirty) e.preventDefault(); });
(async () => {
  await finishLogin().catch(() => {});
  for (;;) {
    const goOn = document.hidden || await refresh();
    if (!goOn && !store.get("openhab.ui:refreshToken")) break; // the login button takes over
    await new Promise(r => setTimeout(r, goOn ? 3000 : 5000));
  }
})();
