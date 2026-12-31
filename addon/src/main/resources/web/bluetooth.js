"use strict";
/* The tab "Bluetooth": search for mice, keyboards and headsets near the PC, pair them, take them off again. The PC does the work
   (image: usr/lib/thinclient/bluetooth) and tells with its reports what it sees; this page only asks. */
function bluetoothOf(c) {
  const b = c.report && c.report.bluetooth, up = live(c), text = (word, cls = "p.quiet") => el(cls, null, w(word));
  const box = (...kids) => [el("div.side-body.bluetooth", null, kids)];
  if (!up && !b) return box(text("b_off"));
  if (!b) return box(text("b_old"));
  if (up && !b.adapter) return box(text("b_none"), text("b_usb"));
  const ask = async (what, address) => {
    try { await api("POST", "/clients/" + c.id + "/action", { action: "bluetooth", text: what + (address ? " " + address : "") }); setTimeout(refresh, 1500); } catch (e) { toast(reason(e)); }
  };
  const note = b.note, busy = Boolean(note && ["pairing", "code", "connecting"].includes(note.what));
  const button = (word, key, f, cls = "") => { const x = el("button" + cls, { type: "button", disabled: !up || busy, onclick: f }, w(word)); x.dataset.key = "bt:" + key; return x; };
  const row = (d, more, ...buttons) => el("li", null, el("span.what", null, el("b", null, d.name || d.address), el("small", { title: d.address }, [w("b_" + (d.kind || "other")), ...more].filter(Boolean).join(" · "))), buttons);
  const mine = b.devices || [], found = b.found || [];
  return box(
    !up ? text("b_off") : note ? el("p." + (["away", "refused"].includes(note.what) ? "warn" : "note"), { role: "status" }, w("b_n_" + note.what, note.name, note.code)) : null,
    el("h3", null, w("b_mine")),
    mine.length ? el("ul.devices", null, mine.map(d => row(d, [up ? w(d.connected ? "b_on" : "b_away") : "", up && d.connected && Number.isFinite(d.battery) ? w("b_battery", d.battery) : ""],
      d.connected || !up ? null : button("b_connect", "connect" + d.address, () => ask("connect", d.address)),
      button("del", "forget" + d.address, () => sure(w("b_q_forget", d.name), w("b_forgetText"), w("del"), () => ask("forget", d.address)), ".small")))) : text("b_nothing"),
    el("h3", null, w("b_add")), text("b_how"),
    el("div.foot", null, b.searching ? button("b_stop", "scan", () => ask("stop")) : button("b_search", "scan", () => ask("scan"), ".primary"), b.searching ? el("span.searching", { role: "status" }, w("b_searching")) : null),
    found.length ? el("ul.devices", null, found.map(d => row(d, [], button("b_pair", "pair" + d.address, () => ask("pair", d.address))))) : null,
    text("b_usb"));
}
