// One room per person: the charts they have open on one side, their assistant on the other. Only the site's own server can reach it.
import { DurableObject } from "cloudflare:workers";
export class Room extends DurableObject {
  constructor(ctx, env) { super(ctx, env); this.wait = new Map(); ctx.setWebSocketAutoResponse(new WebSocketRequestResponsePair("ping", "pong")); }
  // A chart someone can see comes first, then the one touched last.
  open() { return this.ctx.getWebSockets("chart").filter((w) => w.readyState === 1).sort((a, z) => { const p = a.deserializeAttachment() || {}, q = z.deserializeAttachment() || {}; return (q.seen ? 1 : 0) - (p.seen ? 1 : 0) || (q.at || 0) - (p.at || 0); }); }
  async fetch(q) {
    const p = new URL(q.url).pathname;
    if (p === "/socket") { if (q.headers.get("upgrade") !== "websocket") return new Response("socket", { status: 426 }); const [mine, theirs] = Object.values(new WebSocketPair()); for (const w of this.open().slice(7)) w.close(1000, "many"); this.ctx.acceptWebSocket(theirs, ["chart"]); theirs.serializeAttachment({ at: Date.now(), seen: true }); return new Response(null, { status: 101, webSocket: mine }); }
    if (p === "/tell") { const t = await q.text(), l = this.open(), first = l[0]; for (const w of l) try { const m = JSON.parse(t); if (w !== first) delete m.show; w.send(JSON.stringify(m)); } catch { /* it just closed */ } return Response.json({ open: this.open().length }); }
    if (p === "/shut") { for (const w of this.open()) w.close(1000, "gone"); return Response.json({}); }
    if (p === "/do") { const { steps, look, by, most } = await q.json(), w = this.open()[0]; if (!w) return Response.json({ open: false }); const id = crypto.randomUUID(), r = await new Promise((ok) => { const t = setTimeout(() => { this.wait.delete(id); ok({ late: true }); }, Math.min(most || 50000, 55000)); this.wait.set(id, (x) => { clearTimeout(t); this.wait.delete(id); ok(x); }); try { w.send(JSON.stringify({ id, steps, look, by })); } catch { clearTimeout(t); this.wait.delete(id); ok({ gone: true }); } }); return Response.json(r.gone ? { open: false } : { open: true, seen: !!w.deserializeAttachment()?.seen, ...r }); }
    return new Response("none", { status: 404 });
  }
  webSocketMessage(w, m) { if (typeof m !== "string" || m.length > 20000) return; let x; try { x = JSON.parse(m); } catch { return; } if (x.touched) return w.serializeAttachment({ at: Date.now(), seen: !!x.seen }); if (x.id && this.wait.has(x.id)) this.wait.get(x.id)({ text: String(x.text || "").slice(0, 8000), busy: !!x.busy, ok: x.ok !== false }); }
  webSocketClose(w, code) { try { w.close(code === 1005 || code === 1006 ? 1000 : code); } catch { /* already */ } }
}
export default { fetch: () => new Response("Hyperpoint room", { status: 404 }) };
