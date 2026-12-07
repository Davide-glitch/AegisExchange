"""
Builds the AegisExchange overview pack: hand-laid A3 sheets in the style of a classic architecture
poster (zones, boxes, IN/OUT arrows) plus the fault-isolation results.

  * AegisExchange_Overview_A3.html   the sheets (boxes are HTML, arrows are drawn as SVG at load time)
  * AegisExchange_Overview_A3.pdf    printed with headless Chrome or Edge (see build_a3.py)

Usage (from the repository root or this folder):
  python docs/architecture/build_overview.py            build HTML + PDF
  python docs/architecture/build_overview.py --preview  also write overview-N.png screenshots

The Mermaid diagrams are in build_a3.py; this pack needs no internet access.
"""
import html
import pathlib
import re
import sys

HERE = pathlib.Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import build_a3  # noqa: E402  (find_browser, headless)

HTML_OUT = HERE / "AegisExchange_Overview_A3.html"
PDF_OUT = HERE / "AegisExchange_Overview_A3.pdf"
PAGE_PX = (1587, 1123)

# Colour per kind of component: (border, fill, title colour)
KIND = {
    "client":  ("#1971c2", "#e7f1fc", "#1864ab"),
    "gateway": ("#495057", "#f1f3f5", "#212529"),
    "ingest":  ("#1c7ed6", "#e7f5ff", "#1864ab"),
    "ledger":  ("#e67700", "#fff9db", "#a35200"),
    "match":   ("#2f9e44", "#ebfbee", "#1b6b2c"),
    "replica": ("#4263eb", "#edf2ff", "#2c43a8"),
    "surv":    ("#0c8599", "#e3fafc", "#0b6b7a"),
    "gov":     ("#e03131", "#fff5f5", "#b02525"),
    "mcp":     ("#c2255c", "#fff0f6", "#a61e4d"),
    "agent":   ("#6741d9", "#f3f0ff", "#5235b0"),
    "llm":     ("#e8590c", "#fff4e6", "#c2410c"),
    "bus":     ("#0ca678", "#e6fcf5", "#087f5b"),
    "note":    ("#868e96", "#ffffff", "#343a40"),
}

CSS = r"""
@page { size: A3 landscape; margin: 0; }
* { box-sizing: border-box; }
html, body { margin: 0; padding: 0; background: #fff; color: #212529;
             font-family: "Segoe UI", Arial, Helvetica, sans-serif; -webkit-print-color-adjust: exact; print-color-adjust: exact; }
.page { width: 420mm; height: 297mm; padding: 7mm 8mm; position: relative; overflow: hidden;
        page-break-after: always; break-after: page; }
.page:last-child { page-break-after: auto; break-after: auto; }
.head { display: flex; justify-content: space-between; align-items: flex-start; height: 17mm; }
.head h1 { margin: 0; font-size: 22pt; letter-spacing: -.01em; }
.head .sub { font-size: 8.6pt; color: #495057; margin-top: .8mm; }
.head .team { font-size: 10pt; color: #343a40; white-space: nowrap; padding-top: 2mm; }
.canvas { position: relative; width: 404mm; }
.zone { position: absolute; border: 1.6px solid var(--b); border-radius: 3mm; background: color-mix(in srgb, var(--f) 45%, white); }
.zone > .zt { position: absolute; left: 3mm; top: 1.4mm; font-size: 9pt; font-weight: 800; color: var(--t); letter-spacing: .02em; }
.zone.dash { border-style: dashed; }
.box { position: absolute; border: 1.3px solid var(--b); background: var(--f); border-radius: 2mm; padding: 1.4mm 1.8mm;
       font-size: 7.5pt; line-height: 1.3; overflow: hidden; display: flex; flex-direction: column; }
.box .t { font-weight: 800; color: var(--t); font-size: 8.5pt; margin-bottom: .5mm; }
.box .l { color: #343a40; }
.box .l b { color: #212529; }
.box .io { font-family: "Cascadia Mono", Consolas, monospace; font-size: 6.8pt; color: #495057; }
.box .io .in { color: #087f5b; font-weight: 700; } .box .io .out { color: #c92a2a; font-weight: 700; }
.box .down { margin-top: auto; border-top: 1px dashed #ffa8a8; padding-top: .7mm; color: #c92a2a; font-size: 7pt; }
.box .down::before { content: "if it stops: "; font-weight: 800; }
.box.chip { justify-content: center; text-align: center; font-weight: 700; color: var(--t); font-size: 7pt; padding: .6mm 1.2mm; }
.box.center { text-align: center; align-items: center; }
.drum { position: absolute; }
.drum svg { width: 100%; height: 100%; overflow: visible; }
.topic { position: absolute; background: #fff; border: 1.2px solid #0ca678; border-radius: 1.6mm; padding: .9mm 1.4mm;
         font-size: 6.6pt; line-height: 1.25; text-align: center; }
.topic b { font-family: "Cascadia Mono", Consolas, monospace; font-size: 7pt; color: #087f5b; display: block; }
svg.links { position: absolute; left: 0; top: 0; overflow: visible; pointer-events: none; }
svg.links .lbl { font: 600 6.3pt "Segoe UI", Arial, sans-serif; }
.sect { position: absolute; border: 1.6px solid var(--b); border-radius: 3mm; background: #fff; padding: 2mm 3mm; }
.sect h3 { margin: 0 0 1.4mm; font-size: 9.5pt; color: var(--t); letter-spacing: .02em; }
table.m { border-collapse: collapse; width: 100%; font-size: 6.9pt; }
table.m th { background: #343a40; color: #fff; font-weight: 700; text-align: left; padding: .8mm 1.2mm; }
table.m td { border-bottom: 1px solid #e9ecef; padding: .7mm 1.2mm; vertical-align: top; line-height: 1.25; }
table.m td:first-child { font-weight: 700; white-space: nowrap; }
.ok, .wait, .no { display: inline-block; border-radius: 1mm; padding: 0 1.2mm; font-weight: 700; font-size: 6.5pt; }
.ok { background: #d3f9d8; color: #1b6b2c; } .wait { background: #fff3bf; color: #8a5a00; } .no { background: #ffe3e3; color: #b02525; }
.legend { font-size: 6.8pt; line-height: 1.5; }
.legend .row { display: flex; align-items: center; gap: 1.6mm; }
.legend svg { width: 13mm; height: 3mm; flex: none; }
.sw { display: inline-block; width: 4mm; height: 2.8mm; border: 1.2px solid var(--b); background: var(--f); border-radius: .6mm; vertical-align: middle; margin-right: 1mm; }
.foot { position: absolute; left: 8mm; right: 8mm; bottom: 3mm; display: flex; justify-content: space-between; font-size: 6.5pt; color: #868e96; }
.big table.m { font-size: 9.6pt; } .big table.m th { padding: 1.6mm 1.8mm; } .big table.m td { padding: 1.45mm 1.8mm; }
.big .ok, .big .wait, .big .no { font-size: 9pt; }
.cards { display: grid; gap: 3mm; }
.card { border: 1.3px solid var(--b); background: var(--f); border-radius: 2mm; padding: 2.4mm 3mm; font-size: 9pt; line-height: 1.4; }
.card h4 { margin: 0 0 1.2mm; font-size: 10.4pt; color: var(--t); }
.card ul { margin: 0; padding-left: 4mm; } .card li { margin-bottom: .6mm; }
"""

# Draws the arrows once the layout is known: connectors between element ids, orthogonal routes.
SCRIPT = r"""
const STYLE = {
  sync:  {c: '#1c7ed6', w: 1.3, d: ''},        // REST / HTTP
  out:   {c: '#e8590c', w: 1.3, d: '5 3'},     // produces to the bus
  in:    {c: '#0ca678', w: 1.3, d: '5 3'},     // consumes from the bus
  jdbc:  {c: '#212529', w: 1.5, d: ''},
  mcp:   {c: '#c2255c', w: 1.5, d: ''},
  llm:   {c: '#e8590c', w: 1.3, d: ''},
  user:  {c: '#495057', w: 1.1, d: ''},
};
const PX = 96 / 25.4;  // CSS pixels per millimetre
function box(id) {
  const el = document.getElementById(id);
  if (!el) throw new Error('no element ' + id);
  return el;
}
function point(el, side, f, origin) {
  const r = el.getBoundingClientRect();
  const x = side === 'left' ? r.left : side === 'right' ? r.right : r.left + f * r.width;
  const y = side === 'top' ? r.top : side === 'bottom' ? r.bottom : r.top + f * r.height;
  return [x - origin.left, y - origin.top];
}
function draw(canvas, links) {
  const origin = canvas.getBoundingClientRect();
  const ns = 'http://www.w3.org/2000/svg';
  const svg = document.createElementNS(ns, 'svg');
  svg.setAttribute('class', 'links');
  svg.setAttribute('width', origin.width); svg.setAttribute('height', origin.height);
  const defs = document.createElementNS(ns, 'defs');
  for (const [k, s] of Object.entries(STYLE)) {
    defs.insertAdjacentHTML('beforeend', `<marker id="a-${k}" viewBox="0 0 10 10" refX="9" refY="5" markerWidth="6.5" markerHeight="6.5" orient="auto-start-reverse"><path d="M0,0 L10,5 L0,10 z" fill="${s.c}"/></marker>`);
  }
  svg.appendChild(defs);
  for (const L of links) {
    const s = STYLE[L.k];
    const a = point(box(L.a), L.as, L.af ?? .5, origin);
    const b = point(box(L.b), L.bs, L.bf ?? .5, origin);
    const vert = s2 => s2 === 'top' || s2 === 'bottom';
    let d, mid;
    if (vert(L.as) && vert(L.bs)) {
      if (L.straight) b[0] = a[0];
      const my = L.via != null ? L.via * PX : (a[1] + b[1]) / 2;
      d = Math.abs(a[0] - b[0]) < .5 ? `M${a[0]},${a[1]} V${b[1]}` : `M${a[0]},${a[1]} V${my} H${b[0]} V${b[1]}`;
      mid = [b[0], (a[1] + b[1]) / 2];
    } else if (!vert(L.as) && !vert(L.bs)) {
      if (L.straight) b[1] = a[1];
      const mx = L.via != null ? L.via * PX : (a[0] + b[0]) / 2;
      d = Math.abs(a[1] - b[1]) < .5 ? `M${a[0]},${a[1]} H${b[0]}` : `M${a[0]},${a[1]} H${mx} V${b[1]} H${b[0]}`;
      mid = [(a[0] + b[0]) / 2, b[1]];
    } else if (vert(L.as)) {
      d = `M${a[0]},${a[1]} V${b[1]} H${b[0]}`; mid = [a[0], (a[1] + b[1]) / 2];
    } else {
      d = `M${a[0]},${a[1]} H${b[0]} V${b[1]}`; mid = [(a[0] + b[0]) / 2, a[1]];
    }
    const p = document.createElementNS(ns, 'path');
    p.setAttribute('d', d); p.setAttribute('fill', 'none'); p.setAttribute('stroke', s.c);
    p.setAttribute('stroke-width', s.w); if (s.d) p.setAttribute('stroke-dasharray', s.d);
    p.setAttribute('marker-end', `url(#a-${L.k})`);
    if (L.both) p.setAttribute('marker-start', `url(#a-${L.k})`);
    svg.appendChild(p);
    if (L.t) {
      const lines = L.t.split('|');
      const x = L.lx != null ? L.lx * PX : mid[0] + (L.dx ?? 2);
      const y = L.ly != null ? L.ly * PX : mid[1] + (L.dy ?? 0);
      const g = document.createElementNS(ns, 'g');
      const t = document.createElementNS(ns, 'text');
      t.setAttribute('class', 'lbl'); t.setAttribute('fill', s.c);
      t.setAttribute('text-anchor', L.anchor ?? 'start');
      lines.forEach((ln, i) => {
        const span = document.createElementNS(ns, 'tspan');
        span.setAttribute('x', x); span.setAttribute('y', y + i * 8.2 - (lines.length - 1) * 4.1 + 2.6);
        span.textContent = ln; t.appendChild(span);
      });
      g.appendChild(t); svg.appendChild(g);
      const bb = t.getBBox();
      const r = document.createElementNS(ns, 'rect');
      r.setAttribute('x', bb.x - 1.5); r.setAttribute('y', bb.y - .8); r.setAttribute('width', bb.width + 3);
      r.setAttribute('height', bb.height + 1.6); r.setAttribute('rx', 2); r.setAttribute('fill', 'white');
      r.setAttribute('opacity', '.92');
      g.insertBefore(r, t);
    }
  }
  canvas.appendChild(svg);
}
const errors = [];
for (const c of document.querySelectorAll('.canvas[data-links]')) {
  try { draw(c, JSON.parse(document.getElementById(c.dataset.links).textContent)); }
  catch (e) { errors.push(String(e.message || e)); }
}
const only = new URLSearchParams(location.search).get('page');
document.querySelectorAll('.page').forEach((p, i) => { if (only !== null && String(i + 1) !== only) p.remove(); });
document.title = errors.length ? 'ERRORS ' + errors.join(' || ') : 'READY';
document.body.dataset.state = document.title;
"""


def esc(s):
    return html.escape(s, quote=False)


def kind(k):
    b, f, t = KIND[k]
    return f"--b:{b};--f:{f};--t:{t};"


def zone(x, y, w, h, k, title, dash=False, title_left=3):
    return (f'<div class="zone{" dash" if dash else ""}" style="{kind(k)}left:{x}mm;top:{y}mm;width:{w}mm;height:{h}mm">'
            f'<div class="zt" style="left:{title_left}mm">{title}</div></div>')


def box(id_, x, y, w, h, k, title, lines=(), io=(), down=None, cls=""):
    body = "".join(f'<div class="l">{ln}</div>' for ln in lines)
    body += "".join(f'<div class="io">{ln}</div>' for ln in io)
    if down:
        body += f'<div class="down">{down}</div>'
    return (f'<div id="{id_}" class="box {cls}" style="{kind(k)}left:{x}mm;top:{y}mm;width:{w}mm;height:{h}mm">'
            f'<div class="t">{title}</div>{body}</div>')


def chip(id_, x, y, w, h, k, text):
    return (f'<div id="{id_}" class="box chip" style="{kind(k)}left:{x}mm;top:{y}mm;width:{w}mm;height:{h}mm">'
            f'{text}</div>')


def drum(id_, x, y, w, h, title, sub):
    b, f, t = KIND["ledger"]
    return (f'<div id="{id_}" class="drum" style="left:{x}mm;top:{y}mm;width:{w}mm;height:{h}mm">'
            f'<svg viewBox="0 0 100 120" preserveAspectRatio="none">'
            f'<path d="M2,14 v92 a48,12 0 0 0 96,0 v-92" fill="{f}" stroke="{b}" stroke-width="2.4"/>'
            f'<ellipse cx="50" cy="14" rx="48" ry="12" fill="#fff3bf" stroke="{b}" stroke-width="2.4"/>'
            f'<text x="50" y="58" text-anchor="middle" font-size="13" font-weight="800" fill="{t}">{title}</text>'
            f'<text x="50" y="76" text-anchor="middle" font-size="10.5" fill="#495057">{sub[0]}</text>'
            f'<text x="50" y="90" text-anchor="middle" font-size="10.5" fill="#495057">{sub[1]}</text>'
            f'</svg></div>')


def topic(x, y, w, h, name, sub):
    return f'<div class="topic" style="left:{x}mm;top:{y}mm;width:{w}mm;height:{h}mm"><b>{name}</b>{sub}</div>'


def IN(t):
    return f'<span class="in">IN</span> {t}'


def OUT(t):
    return f'<span class="out">OUT</span> {t}'


# ================================================================================================
# Sheet 1: full architecture (TradeTrack-style poster) + fault-isolation summary + legend
# ================================================================================================
CANVAS_W = 404
BOXES = {}  # id -> (x, y, w, h) in mm, to aim the arrows


def reg(id_, x, y, w, h):
    BOXES[id_] = (x, y, w, h)


def cbox(id_, x, y, w, h, *a, **k):
    reg(id_, x, y, w, h)
    return box(id_, x, y, w, h, *a, **k)


def czone(id_, x, y, w, h, k, title, dash=False, title_left=3):
    reg(id_, x, y, w, h)
    return zone(x, y, w, h, k, title, dash, title_left).replace('<div class="zone', f'<div id="{id_}" class="zone', 1)


def to_bus(svc, f, k, label, **extra):
    """IN/OUT arrow between a service above or below the bus and the bus (straight, vertical)."""
    x, y, w, h = BOXES[svc]
    bx, by, bw, bh = BOXES["bus"]
    px = x + f * w
    above = y < by
    side_svc, side_bus = ("bottom", "top") if above else ("top", "bottom")
    bus_f = (px - bx) / bw
    if k == "out":
        return dict(k="out", a=svc, **{"as": side_svc}, af=f, b="bus", bs=side_bus, bf=bus_f, straight=True, t=label, **extra)
    return dict(k="in", a="bus", **{"as": side_bus}, af=bus_f, b=svc, bs=side_svc, bf=f, straight=True, t=label, **extra)


def drop(src, dst, k, label, **extra):
    """Straight vertical arrow from a wide box down to the centre of a box below it."""
    sx, sy, sw, sh = BOXES[src]
    dx_, dy_, dw, dh = BOXES[dst]
    return dict(k=k, a=src, **{"as": "bottom"}, af=(dx_ + dw / 2 - sx) / sw, b=dst, bs="top", bf=.5, straight=True, t=label, **extra)


def sheet1(fault_rows):
    BOXES.clear()
    p = []
    # ---- clients
    p.append(czone("zcli", 0, 0, 62, 116, "client", "CLIENTS"))
    p.append(chip("cmcp", 4, 8, 54, 11, "mcp", "MCP clients (Claude Code, Inspector)<br/>→ Node-7 /mcp with an officer token"))
    reg("cmcp", 4, 8, 54, 11)
    p.append(chip("cusr", 4, 24, 54, 11, "client", "Traders · compliance officers<br/>in the browser"))
    reg("cusr", 4, 24, 54, 11)
    p.append(cbox("n9", 4, 46, 54, 66, "client", "Node-9 · Web console :8092",
                  ["backend-for-frontend: signs users in,", "keeps the token in an <b>HttpOnly cookie</b>",
                   "compliance console · trading desk", "bot simulator (normal, spoof, wash, flood)",
                   "cluster monitor (TCP probes)", "<b>own data:</b> none (stateless)"],
                  down="the APIs still work (curl, Swagger UI, MCP clients)"))
    # ---- gateway
    p.append(cbox("n0", 70, 4, 214, 28, "gateway", "Node-0 · Nginx API gateway :8080 · the single entry point for clients",
                  ["round-robin over the ingestion peers · skips a peer that can't be reached (max_fails=1, ~2 s) · <b>stateless</b>",
                   "routes: <b>/api/orders</b> → 1A·1B &nbsp; <b>/api/accounts, /api/auth</b> → 2 &nbsp; <b>/api/market/quotes</b> → 4 &nbsp; "
                   "<b>/api/surveillance</b> → 5 &nbsp; <b>/proposals</b> → 6"],
                  down="clients can't reach the APIs; everything behind it keeps running (restarts in seconds)"))
    # ---- trading plane
    p.append(czone("ztrade", 66, 37, 222, 79, "ingest", "TRADING PLANE", title_left=59))
    p.append(czone("ing", 70, 44, 70, 69, "ingest", "PEERS", dash=True))
    for id_, x, name in (("n1a", 73, "Node-1A :8081"), ("n1b", 106, "Node-1B :8082")):
        p.append(cbox(id_, x, 51, 31, 59, "ingest", name,
                      ["validate orders,", "rate limit, sanctions", "userId from the token", "<b>own data:</b> memory", "&nbsp;",
                       "<b>REST</b> /api/orders", "POST, DELETE", "role TRADER"], down="the peer takes all orders"))
    p.append(cbox("n2", 146, 44, 58, 69, "ledger", "Node-2 · Wallet + identity :8083",
                  ["the <b>ONLY writer</b> of the ledger", "reserve · settle · deposit", "transactional outbox · idempotent",
                   "sign-in, <b>RS256 tokens</b>, JWKS", "row locks (SELECT … FOR UPDATE)", "&nbsp;",
                   "<b>REST</b> /api/accounts/me, /me/orders, deposit", "/api/auth/login, register, jwks, whoami", "&nbsp;"],
                  io=[IN("order-requests, execution-events"), OUT("order-accepted, -rejected")],
                  down="orders wait in Kafka; nothing is lost"))
    reg("pg", 208, 52, 22, 42)
    p.append(drum("pg", 208, 52, 22, 42, "PostgreSQL", ("ledger :5432", "only Node-2")))
    p.append(cbox("n4", 235, 44, 49, 69, "replica", "Node-4 · Market data :8087",
                  ["last price, best bid/ask,", "spread, volume", "<b>own data:</b> H2 replica,", "built only from events",
                   "replays from offset 0 on start", "&nbsp;", "<b>REST</b> GET /api/market/quotes", "public, no token", "&nbsp;"],
                  io=[IN("order-accepted,"), "&nbsp;&nbsp;&nbsp;execution-events"], down="no quotes; trading goes on"))
    # ---- SecOps and AI plane
    p.append(czone("zsec", 292, 0, 112, 116, "agent", "SECOPS &amp; AI PLANE"))
    p.append(cbox("oll", 296, 8, 34, 28, "llm", "Ollama :11434", ["<b>qwen3:8b</b> on the GPU", "local, no API key"],
                  down="rules fallback"))
    p.append(cbox("n8", 334, 8, 66, 28, "agent", "Node-8 · AI agent :8091",
                  ["audits every 60 s · the officer <b>chats</b> with it", "the model <b>chooses the MCP tools</b> · only proposes"],
                  down="no new proposals; trading goes on"))
    p.append(cbox("n7", 296, 44, 104, 18, "mcp", "Node-7 · MCP server :8090 · JSON-RPC 2.0, Streamable HTTP",
                  ["4 read tools + propose_enforcement · calls Node-5/6 with its <b>own</b> identity"]))
    p.append(cbox("n5", 296, 70, 50, 43, "surv", "Node-5 · Surveillance :8088",
                  ["spoofing · wash rings · floods", "<b>own data:</b> H2 replica", "replays all topics on start",
                   "<b>REST</b> GET /api/surveillance/*", "roles OFFICER, AGENT"],
                  io=[IN("all 5 topics")], down="no alerts; trading goes on"))
    p.append(cbox("n6", 350, 70, 50, 43, "gov", "Node-6 · Governance :8089",
                  ["PENDING → APPROVED → LIFTED", "only an <b>OFFICER</b> approves", "<b>own data:</b> H2 + audit trail",
                   "<b>REST</b> /proposals, /{id}/approve"],
                  io=[OUT("enforcement-events")], down="no new sanctions; active ones stay"))
    # ---- event bus
    p.append(cbox("bus", 0, 126, 404, 27, "bus",
                  "REDPANDA EVENT BUS · Kafka API :19092 · services never call each other here: producers and consumers only know the topics · at-least-once, every consumer is idempotent"))
    for i, (name, sub) in enumerate((("order-requests", "key userId · new orders, cancels"),
                                     ("order-accepted", "key ticker · 3 partitions by stock"),
                                     ("order-rejected", "key userId · failed pre-trade check"),
                                     ("execution-events", "key ticker · trades, cancels"),
                                     ("enforcement-events", "key target · sanctions, lifts"))):
        p.append(topic(6 + i * 79.6, 135.5, 74, 14, name, sub))
    # ---- matching peers, identity, why not a monolith
    p.append(czone("zm", 66, 162, 172, 36, "match", "MATCHING PEERS · one Kafka consumer group, no leader node", dash=True))
    for i, n in enumerate(("3A :8084", "3B :8085", "3C :8086")):
        p.append(cbox(f"n3{n[1].lower()}", 70 + i * 55.5, 169, 52, 26, "match", f"Node-{n}",
                      [["owns e.g. P0: AAPL, MSFT", "owns e.g. P1: GOOGL, NVDA", "owns e.g. P2: TSLA, AMD"][i],
                       "listener → BlockingQueue → 1 worker/stock", "<b>own data:</b> order books in RAM"],
                      down="peers take its stocks in ~10 s"))
    p.append(cbox("idn", 0, 162, 62, 36, "note", "Identity &amp; security",
                  ["Node-2 signs <b>RS256</b> tokens; every node", "verifies them <b>alone</b> with the cached public",
                   "key · roles TRADER · OFFICER · AGENT", "the AI proposes, only a human approves", "every API documented (OpenAPI)"]))
    p.append(f'<div class="sect" style="{kind("gov")}left:242mm;top:162mm;width:162mm;height:36mm">'
             '<h3>WHY THIS IS NOT A MONOLITH</h3>'
             '<div style="columns:2;column-gap:5mm;font-size:7.5pt;line-height:1.36">'
             '<div>■ <b>12 separate processes</b> + Redpanda, PostgreSQL, Nginx: each starts, stops and scales alone.</div>'
             '<div>■ <b>A database per service:</b> only Node-2 touches PostgreSQL; the replicas build their own H2 copies from events.</div>'
             '<div>■ <b>Events, not call chains:</b> a consumer that was down catches up from the log; the producer never waits for it.</div>'
             '<div>■ <b>Peers, not masters:</b> 1A/1B and 3A/3B/3C replace each other; there is no leader node.</div>'
             '<div>■ <b>A failure stays local</b>: tested one component at a time, see the table below.</div>'
             '</div></div>')
    # ---- fault-isolation summary and legend
    p.append(f'<div class="sect" style="{kind("gateway")}left:0;top:202mm;width:298mm;height:62mm">'
             '<h3>FAULT ISOLATION · what keeps working when one part stops (tested on the running cluster)</h3>'
             + fault_table(fault_rows) + '</div>')
    p.append(legend(302, 202, 102, 62))

    links = [
        dict(k="user", a="cusr", **{"as": "bottom"}, b="n9", bs="top", straight=True, t="browser", dx=-2, anchor="end"),
        dict(k="sync", a="n9", **{"as": "right"}, af=.12, b="n0", bs="left", bf=.5, via=64.5, t="REST + the user's token", lx=63.5, ly=41, anchor="end"),
        drop("n0", "n1a", "sync", "/api/orders", lx=86.5, ly=35.4, anchor="end"),
        drop("n0", "n1b", "sync", "round-robin + failover", lx=123.5, ly=35.4),
        drop("n0", "n2", "sync", "/api/accounts · /api/auth", lx=177, ly=35.4),
        drop("n0", "n4", "sync", "/api/market/quotes", lx=262, ly=35.4),
        dict(k="sync", a="n0", **{"as": "right"}, af=.5, b="zsec", bs="left", bf=.13, straight=True, t="5 · 6", lx=288, ly=15.2, anchor="middle"),
        dict(k="jdbc", a="n2", **{"as": "right"}, af=.48, b="pg", bs="left", bf=.5, straight=True),
        dict(k="llm", a="n8", **{"as": "left"}, af=.5, b="oll", bs="right", bf=.5, straight=True),
        drop("n8", "n7", "mcp", "MCP"),
        dict(k="sync", a="n7", **{"as": "bottom"}, af=(321 - 296) / 104, b="n5", bs="top", straight=True, t="read alerts"),
        dict(k="sync", a="n7", **{"as": "bottom"}, af=(375 - 296) / 104, b="n6", bs="top", straight=True, t="file proposal"),
        to_bus("ing", .3, "out", "OUT order-|requests", dx=-1.5, anchor="end"),
        to_bus("ing", .72, "in", "IN enforce-|ment-events", dx=1.5),
        to_bus("n2", .2, "in", "IN order-requests,|execution-events", dx=-1.5, anchor="end"),
        to_bus("n2", .8, "out", "OUT order-accepted,|order-rejected (outbox)", dx=1.5),
        to_bus("n4", .5, "in", "IN accepted,|executions", dx=1.5),
        to_bus("n5", .5, "in", "IN all topics", dx=1.5),
        to_bus("n6", .5, "out", "OUT enforcement-|events", dx=1.5),
        to_bus("zm", .22, "in", "IN order-accepted, enforcement-events", dx=1.5),
        to_bus("zm", .7, "out", "OUT execution-events", dx=1.5),
    ]
    return page("AegisExchange: Full Architecture &amp; Fault Isolation",
                "Java 21 · Spring Boot 3.4 · Redpanda (Kafka API) · PostgreSQL 16 · H2 · Nginx · Spring Security (RS256 JWT) · "
                "springdoc OpenAPI · MCP (JSON-RPC 2.0) · Ollama qwen3:8b · Docker",
                "".join(p), links, 1)


def cell(spec):
    """'ok:text' / 'wait:text' / 'no:text' → a coloured badge followed by a short note."""
    kind_, _, note = spec.partition(":")
    label = {"ok": "✓ works", "wait": "⏸ waits", "no": "✗ down"}[kind_]
    return f'<span class="{kind_}">{label}</span> {note}'


def fault_table(rows):
    head = ("If this stops", "Orders accepted", "Matching + settlement", "Quotes", "Alerts + AI", "Console + sign-in", "Comes back by")
    out = ['<table class="m"><tr>' + "".join(f"<th>{h}</th>" for h in head) + "</tr>"]
    for r in rows:
        out.append("<tr><td>" + r[0] + "</td>" + "".join(f"<td>{cell(c)}</td>" for c in r[1:6]) + f"<td>{r[6]}</td></tr>")
    return "".join(out) + "</table>"


def legend(x, y, w, h):
    def arrow(k, color, dash, label):
        d = ' stroke-dasharray="5 3"' if dash else ""
        return (f'<div class="row"><svg viewBox="0 0 50 10"><line x1="1" y1="5" x2="44" y2="5" stroke="{color}" stroke-width="1.6"{d}/>'
                f'<path d="M43,1 L50,5 L43,9 z" fill="{color}"/></svg>{label}</div>')
    sw = lambda k, t: f'<span style="white-space:nowrap;margin-right:2.4mm"><span class="sw" style="{kind(k)}"></span>{t}</span>'
    return (f'<div class="sect legend" style="{kind("gateway")}left:{x}mm;top:{y}mm;width:{w}mm;height:{h}mm">'
            '<h3>LEGEND &amp; REQUEST FLOW</h3>'
            '<div style="display:grid;grid-template-columns:1fr 1fr;column-gap:3mm">'
            + arrow("sync", "#1c7ed6", False, "REST / HTTP (with a token)")
            + arrow("out", "#e8590c", True, "OUT: produces to the bus")
            + arrow("mcp", "#c2255c", False, "MCP (JSON-RPC 2.0)")
            + arrow("in", "#0ca678", True, "IN: consumes from the bus")
            + arrow("llm", "#e8590c", False, "LLM call (Ollama API)")
            + arrow("jdbc", "#212529", False, "JDBC (only Node-2)")
            + '</div><div style="margin:1.2mm 0 1mm;line-height:1.75">'
            + sw("client", "clients") + sw("gateway", "gateway") + sw("ingest", "ingestion") + sw("ledger", "ledger")
            + sw("match", "matching") + sw("replica", "replica") + sw("surv", "surveillance") + sw("gov", "governance")
            + sw("mcp", "MCP") + sw("agent", "AI agent") + sw("llm", "LLM") + sw("bus", "event bus")
            + '</div><div style="font-size:6.6pt;line-height:1.38">'
            '<b>1</b> Console → gateway → ingestion: <b>202</b>, published to order-requests<br/>'
            '<b>2</b> Node-2 reserves cash/shares → order-accepted (outbox)<br/>'
            '<b>3</b> The matching peer that owns the stock → execution-events<br/>'
            '<b>4</b> Node-2 settles once (tradeId); Node-4/5 update their replicas<br/>'
            '<b>5</b> Agent → MCP → PENDING proposal → officer approves → enforcement-events'
            '</div></div>')


def page(title, sub, body, links, number, total=None):
    lid = f"links{number}"
    data = f'<script type="application/json" id="{lid}">{json_dumps(links)}</script>' if links else ""
    canvas_attr = f' data-links="{lid}"' if links else ""
    return (f'<section class="page"><div class="head"><div><h1>{title}</h1><div class="sub">{sub}</div></div>'
            f'<div class="team">Team: ______________________ &nbsp; CEBP lab · stage 2</div></div>'
            f'<div class="canvas" style="height:265mm"{canvas_attr}>{body}</div>{data}'
            f'<div class="foot"><span>docs/architecture/build_overview.py</span><span>sheet {number} / {{TOTAL}}</span></div></section>')


def json_dumps(obj):
    import json
    return json.dumps(obj).replace("</", "<\/")


# ================================================================================================
# Sheet 2: independence and fault isolation in detail
# ================================================================================================
def matrix(rows):
    head = ("Stopped", "Sign-in", "Orders", "Settle", "Quotes", "Alerts", "Proposals", "AI audit", "Console", "After restart")
    out = ['<table class="m"><tr>' + "".join(f"<th>{h}</th>" for h in head) + "</tr>"]
    for name, cells, after in rows:
        tds = "".join(f'<td style="white-space:nowrap">{badge(c)}</td>' for c in cells)
        out.append(f"<tr><td>{name}</td>{tds}<td>{after}</td></tr>")
    return "".join(out) + "</table>"


def badge(c):
    """'ok' / 'wait' / 'no', optionally 'ok:note'."""
    k, _, note = c.partition(":")
    sym = {"ok": "✓", "wait": "⏸", "no": "✗"}[k]
    return f'<span class="{k}">{sym}</span>' + (f' <span style="font-size:6.6pt;color:#495057">{note}</span>' if note else "")


def card(k, title, items):
    lis = "".join(f"<li>{i}</li>" for i in items)
    return f'<div class="card" style="{kind(k)}"><h4>{title}</h4><ul>{lis}</ul></div>'


def sheet2(matrix_rows, tested_on):
    p = []
    p.append(f'<div class="sect big" style="{kind("gateway")}left:0;top:0;width:252mm;height:176mm">'
             '<h3>TESTED: ONE COMPONENT STOPPED AT A TIME, EVERY CAPABILITY PROBED</h3>'
             + matrix(matrix_rows) +
             f'<div style="font-size:7pt;color:#495057;margin-top:1.6mm;line-height:1.4">'
             '<span class="ok">✓</span> works &nbsp; <span class="wait">⏸</span> paused: requests are kept and finish after the restart, nothing is lost &nbsp; '
             '<span class="no">✗</span> unavailable while it is down. <b>Orders</b> = the gateway answers 202; <b>Settle</b> = a crossing BUY and SELL '
             f'end FILLED in the wallet; <b>After restart</b> = what happened to the order placed during the outage. {tested_on}</div>'
             f'<div class="card" style="{kind("ingest")}position:absolute;left:3mm;right:3mm;bottom:3mm">'
             '<h4>Repeat it on the 2 or 3 laptops</h4><div style="columns:2;column-gap:6mm">'
             '<b>1.</b> Start everything (B first) and wait for "All 13 nodes are reachable".<br/>'
             '<b>2.</b> On the laptop that runs it: <code>kill-node.bat node-3c</code>, close a node window, '
             '<code>docker stop aegis-node-0-gateway</code>, or unplug a whole laptop.<br/>'
             '<b>3.</b> In the console: place an order as trader-1, read quotes and alerts, run an AI audit; '
             '<code>check-cluster.bat</code> shows what is down.<br/>'
             '<b>4.</b> Bring it back (<code>start-node.bat node-3c</code>, <code>docker start …</code>) and check that the order '
             'placed during the outage ends FILLED in <i>My orders</i>.</div></div></div>')
    p.append(f'<div class="sect" style="{kind("match")}left:257mm;top:0;width:147mm;height:176mm">'
             '<h3>WHY A FAILURE STAYS LOCAL</h3><div class="cards" style="grid-template-columns:1fr 1fr">'
             + card("bus", "The log keeps the work", ["producers never wait for consumers", "a stopped consumer resumes from its offset"])
             + card("ledger", "Transactional outbox", ["the ledger change and its event commit together", "the relay publishes once the bus is reachable"])
             + card("ledger", "Idempotent consumers", ["eventId and tradeId are remembered", "a replay or retry never pays twice"])
             + card("match", "Consumer-group failover", ["a dead matching peer's partitions move in ~10 s", "REBUILD from the log, then LIVE"])
             + card("gateway", "The gateway fails over", ["a peer that can't be reached is skipped", "1A and 1B are interchangeable"])
             + card("replica", "A database per service", ["only Node-2 touches PostgreSQL", "replicas rebuild their H2 from events"])
             + card("gov", "Tokens verified locally", ["each node caches Node-2's public key", "a Node-2 outage logs nobody out"])
             + card("agent", "The AI degrades, never blocks", ["no model: fixed rules, same proposals", "proposals wait as PENDING for a human"])
             + card("ingest", "Peers, not masters", ["no leader to elect or lose", "Kafka's group coordinator assigns the partitions"])
             + card("client", "Failures are visible", ["console topology + check-cluster.bat", "every API answers 401/403/503 clearly"])
             + '</div></div>')
    p.append(f'<div class="sect" style="{kind("ingest")}left:0;top:181mm;width:200mm;height:81mm">'
             '<h3>WHEN A WHOLE LAPTOP GOES DOWN (3-laptop setup)</h3><div class="cards" style="grid-template-columns:1fr 1fr 1fr">'
             + card("agent", "Device A down · GPU laptop",
                    ["<b>runs</b> Ollama, Node-5, 6, 7, 8, 3C",
                     "<span class='ok'>✓</span> trading, matching, settlement, quotes, console",
                     "<span class='ok'>✓</span> 3C's stocks move to 3A / 3B in ~10 s",
                     "<span class='ok'>✓</span> sanctions already approved stay active",
                     "<span class='no'>✗</span> alerts, AI audits, new approvals",
                     "<b>back:</b> start-device-A.bat; replicas rebuild"])
             + card("ledger", "Device B down · the hub",
                    ["<b>runs</b> Redpanda, PostgreSQL, gateway, Node-2, 1A, 3A, 4",
                     "<span class='no'>✗</span> trading stops: the event bus, the ledger and the gateway live here",
                     "<span class='ok'>✓</span> nothing is lost on A and C: they wait and reconnect",
                     "<b>fix:</b> a second broker on C (replication factor 2), as the full Docker mode already does with 3",
                     "<b>back:</b> B first, then A and C"])
             + card("client", "Device C down · edge laptop",
                    ["<b>runs</b> Node-1B, 3B, Node-9 console",
                     "<span class='ok'>✓</span> orders keep flowing through 1A",
                     "<span class='ok'>✓</span> 3B's stocks move to 3A / 3C in ~10 s",
                     "<span class='no'>✗</span> the web console; the APIs, Swagger UI and MCP still work",
                     "<b>back:</b> start-device-C.bat, or start Node-9 on another laptop"])
             + '</div><div style="font-size:7.2pt;color:#495057;margin-top:2mm;line-height:1.4">'
             '<b>Peers, not masters:</b> there is no leader node. Any ingestion peer and any matching peer can disappear; the gateway and the '
             'Kafka consumer group spread the work over whoever is left. The only shared pieces are the event bus, the ledger and the gateway '
             'on Device B, listed with their fix on the right.</div></div>')
    p.append(f'<div class="sect" style="{kind("gov")}left:205mm;top:181mm;width:199mm;height:81mm">'
             '<h3>MONOLITH VS AEGISEXCHANGE</h3>'
             '<table class="m" style="font-size:8pt"><tr><th></th><th>Monolith</th><th>AegisExchange (microservices)</th></tr>'
             '<tr><td>Deployment</td><td>one program, one process</td><td>12 processes + Redpanda, PostgreSQL, Nginx; each started, stopped, scaled alone</td></tr>'
             '<tr><td>Data</td><td>one shared database</td><td>a database per service: PostgreSQL only for Node-2, H2 replicas, RAM order books</td></tr>'
             '<tr><td>Communication</td><td>method calls</td><td>events on topics; REST only at the edge and for the AI tools</td></tr>'
             '<tr><td>One part crashes</td><td>everything stops</td><td>that part stops; the rest keeps working or waits without losing data</td></tr>'
             '<tr><td>Scaling</td><td>copy the whole program</td><td>add the busy part: more ingestion peers, matching peers, partitions</td></tr>'
             '<tr><td>Location</td><td>one machine</td><td>1, 2 or 3 laptops, or 17 Docker containers</td></tr></table>'
             '<h3 style="margin-top:2.6mm">STILL SHARED, AND THE FIX</h3>'
             '<table class="m" style="font-size:8pt"><tr><th>Piece</th><th>If it stops</th><th>Fix</th></tr>'
             '<tr><td>Nginx gateway</td><td>clients can\'t reach the APIs</td><td>stateless: restarts in seconds; two gateways behind one address in production</td></tr>'
             '<tr><td>Redpanda (one broker on the laptops)</td><td>new orders get a clear 503; the rest pauses</td><td>full Docker mode: 3 brokers, replication factor 3 (tested: one broker stopped, trading continued)</td></tr>'
             '<tr><td>Node-2 + PostgreSQL</td><td>orders wait in Kafka</td><td>nothing is lost; a PostgreSQL standby would remove the pause</td></tr></table>'
             '</div>')
    return page("AegisExchange: Independence &amp; Fault Isolation",
                "What the teacher asked: if one service goes down, do the others keep working? Every row below was measured on the running cluster.",
                "".join(p), [], 2)


def build(fault_rows, matrix_rows, tested_on):
    pages = [sheet1(fault_rows), sheet2(matrix_rows, tested_on)]
    body = "".join(pages).replace("{TOTAL}", str(len(pages)))
    HTML_OUT.write_text(f"""<!DOCTYPE html>
<html lang="en"><head><meta charset="utf-8"><title>rendering</title><style>{CSS}</style></head>
<body>{body}<script>{SCRIPT}</script></body></html>""", encoding="utf-8")
    print(f"wrote {HTML_OUT.relative_to(HERE.parent.parent)}")


def main():
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    build(FAULT_ROWS, MATRIX_ROWS, TESTED_ON)
    browser = build_a3.find_browser()
    result = build_a3.headless(browser, "--dump-dom", url=HTML_OUT.as_uri())
    state = re.search(r'data-state="([^"]*)"', result.stdout)
    state = html.unescape(state.group(1)) if state else "NOT RENDERED"
    print("render check:", state)
    if state != "READY":
        sys.exit(1)
    build_a3.headless(browser, "--no-pdf-header-footer", f"--print-to-pdf={PDF_OUT}", url=HTML_OUT.as_uri())
    print(f"wrote {PDF_OUT.relative_to(HERE.parent.parent)}" if PDF_OUT.exists() else "PDF was not created")
    if "--preview" in sys.argv:
        for i in (1, 2):
            png = HERE / f"overview-{i}.png"
            build_a3.headless(browser, f"--window-size={PAGE_PX[0]},{PAGE_PX[1]}", f"--screenshot={png}",
                              url=HTML_OUT.as_uri() + f"?page={i}")
            print(f"preview {png.name}")


# ================================================================================================
# Measured results (fault test on the running cluster); see TESTED_ON
# ================================================================================================
TESTED_ON = ("Measured on 6–7 Dec 2026 on the running cluster (all 13 nodes on one laptop): each component stopped with "
             "kill-node.bat or docker stop, every capability probed, restarted, and the order placed during the outage "
             "checked. PostgreSQL also stayed down for 6 minutes (7 Dec): the outage order was filled 30 s after it came "
             "back. The Ollama row comes from a run where the model could not load.")

# Sheet 1: one row per kind of failure
FAULT_ROWS = [
    ("Node-1A or 1B (ingestion peer)", "ok:the peer takes them", "ok:", "ok:", "ok:", "ok:", "restart; nothing to recover"),
    ("A matching peer (3A / 3B / 3C)", "ok:", "wait:its stocks ~11 s, then a peer", "ok:", "ok:", "ok:", "the partition moves: REBUILD → LIVE"),
    ("Node-2 wallet or PostgreSQL", "ok:202, kept in Kafka", "wait:until it is back", "ok:", "ok:", "no:sign-in waits", "resumes from its offset: nothing lost"),
    ("Node-4 market data", "ok:", "ok:", "no:", "ok:", "ok:", "replays the events into H2"),
    ("Node-5 surveillance", "ok:", "ok:", "ok:", "no:alerts; the AI says so", "ok:", "replays the events into H2"),
    ("Node-6 / 7 / 8 or Ollama", "ok:", "ok:", "ok:", "wait:no new proposals", "ok:", "restart; Ollama down: rules mode"),
    ("Node-9 web console", "ok:through the APIs", "ok:", "ok:", "ok:", "no:the web page", "stateless restart"),
    ("Node-0 gateway", "no:clients can't reach it", "ok:nothing behind it stops", "no:", "ok:the AI keeps auditing", "no:", "stateless restart in seconds"),
    ("Redpanda (one broker)", "no:clear 503, nothing recorded", "wait:resumes after", "ok:last state", "ok:last state", "ok:", "full Docker mode: 3 brokers, RF 3"),
]

# Sheet 2: Sign-in, Orders, Settle, Quotes, Alerts, Proposals, AI audit, Console | after restart
MATRIX_ROWS = [
    ("Node-1A ingestion", ["ok", "ok:1B", "ok", "ok", "ok", "ok", "ok", "ok"], "outage order FILLED"),
    ("Node-3C matching (owner of P2)", ["ok", "ok", "wait:~11 s", "ok", "ok", "ok", "ok", "ok"], "partition moved, order FILLED"),
    ("Node-2 wallet + identity", ["no", "ok:202", "wait", "ok", "ok", "ok", "ok", "no:sign-in"], "outage order FILLED"),
    ("PostgreSQL (6-min outage)", ["no", "ok:202", "wait", "ok", "ok", "ok", "ok", "no:sign-in"], "outage order FILLED"),
    ("Node-4 market data", ["ok", "ok", "ok", "no", "ok", "ok", "ok", "ok"], "quotes rebuilt"),
    ("Node-5 surveillance", ["ok", "ok", "ok", "ok", "no", "ok", "wait:no data", "ok"], "alerts rebuilt"),
    ("Node-6 governance", ["ok", "ok", "ok", "ok", "ok", "no", "wait:can't file", "ok"], "proposals back"),
    ("Node-7 MCP server", ["ok", "ok", "ok", "ok", "ok", "ok", "no", "ok"], "audits resume"),
    ("Node-8 AI agent", ["ok", "ok", "ok", "ok", "ok", "ok", "no", "ok"], "audits resume"),
    ("Ollama (model missing)", ["ok", "ok", "ok", "ok", "ok", "ok", "ok:rules", "ok"], "LLM mode again"),
    ("Node-9 web console", ["ok", "ok", "ok", "ok", "ok", "ok", "ok", "no"], "console back"),
    ("Node-0 gateway", ["no", "no", "ok:in flight", "no", "no", "no", "ok:direct", "no:page only"], "all back at once"),
    ("Redpanda event bus", ["ok", "no:503", "wait", "ok:stale", "ok:stale", "ok", "ok", "ok"], "new orders accepted"),
]

if __name__ == "__main__":
    main()
