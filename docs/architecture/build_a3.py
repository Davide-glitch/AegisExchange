"""
Builds the AegisExchange architecture pack from the Mermaid sources in ./mermaid:

  * architecture-a3.html                 printable A3-landscape pages (Mermaid rendered in the browser)
  * AegisExchange_Architecture_A3.pdf    printed with headless Chrome or Edge
  * ARCHITECTURE.md                      every ```mermaid block between its markers is refreshed

Usage (from the repository root or this folder):
  python docs/architecture/build_a3.py            build HTML + PDF + refresh ARCHITECTURE.md
  python docs/architecture/build_a3.py --check    only render and report Mermaid syntax errors
  python docs/architecture/build_a3.py --preview  also write page-N.png screenshots for review
  python docs/architecture/build_a3.py --preview --page=2   screenshot only sheet 2

Needs internet access once per build: Mermaid is loaded from the jsDelivr CDN.
"""
import html
import pathlib
import re
import shutil
import subprocess
import sys

HERE = pathlib.Path(__file__).resolve().parent
SRC = HERE / "mermaid"
HTML_OUT = HERE / "architecture-a3.html"
PDF_OUT = HERE / "AegisExchange_Architecture_A3.pdf"
MD = HERE / "ARCHITECTURE.md"
README = HERE.parent.parent / "README.md"
MERMAID_CDN = "https://cdn.jsdelivr.net/npm/mermaid@11/dist/mermaid.esm.min.mjs"
# ELK layout engine: a diagram opts in with front matter (config: layout: elk)
ELK_CDN = "https://cdn.jsdelivr.net/npm/@mermaid-js/layout-elk@0/dist/mermaid-layout-elk.esm.min.mjs"
# A3 landscape at 96 dpi, used for preview screenshots
PAGE_PX = (1587, 1123)

PAGES = [
    {
        "title": "AegisExchange · system overview",
        "subtitle": "13 nodes · event-driven microservices · Java 21 / Spring Boot 3.4 · Redpanda (Kafka API) · PostgreSQL · H2 replicas · Nginx · Ollama MCP agent",
        "layout": "single",
        "diagrams": ["00-system-overview"],
        "panel": """
<h3>Legend</h3>
<p><span class="sw" style="background:#1f6feb"></span>Gateway &amp; client suite
<span class="sw" style="background:#2b8a3e"></span>Edge ingestion
<span class="sw" style="background:#b02a37"></span>Wallet SSOT
<span class="sw" style="background:#343a40"></span>Redpanda topics
<span class="sw" style="background:#e8590c"></span>Matching cluster
<span class="sw" style="background:#6741d9"></span>Read replicas
<span class="sw" style="background:#0c8599"></span>SecOps / MCP / governance
<span class="sw" style="background:#f59f00"></span>Local LLM
<span class="sw" style="background:#c92a2a"></span>Databases</p>
<p>Sheets 2–3 open every box · sheet 8 shows everything in one diagram for zooming in on screen.</p>
""",
    },
    {
        "title": "Inside the nodes · edge, ledger and matching",
        "subtitle": "Left: client suite, gateway, ingestion and the wallet SSOT · Right: the producer-consumer matching pipeline. Class names match the Java sources.",
        "layout": "two",
        "diagrams": ["09-components-edge-ledger", "10-components-matching"],
    },
    {
        "title": "Inside the nodes · read replicas and SecOps / AI",
        "subtitle": "Left: event-sourced market data and surveillance replicas · Right: the LLM agent, the MCP server and human-approved governance",
        "layout": "two",
        "diagrams": ["11-components-replicas", "12-components-secops-ai"],
    },
    {
        "title": "Deployment on 2 devices",
        "subtitle": "Device A = your laptop (GPU, runs the AI) · Device B = your friend's laptop (core exchange hub)",
        "layout": "with-panel",
        "diagrams": ["07-deployment-2-devices"],
        "panel": """
<h3>Why this split</h3>
<ul>
<li><b>The LLM stays local on the GPU</b> (Device A): no API key, no data leaves the LAN, ~14 s per audit.</li>
<li><b>Trading survives losing the AI plane</b>: if A goes down, B keeps ingesting, matching and settling.</li>
<li><b>Stateful infra in one place</b> (B): Redpanda, PostgreSQL and the wallet sit together; lowest latency for the SSOT.</li>
<li><b>Redundancy crosses devices</b>: Node-1B and Node-3C run on A, so gateway failover and partition failover happen between laptops.</li>
<li><b>Memory</b> (measured): ~120 MB per JVM. A runs 6 JVMs (~0.7 GB) + Ollama (~0.6 GB RAM, the model sits in 6 GB of VRAM); B runs 6 JVMs (~0.7 GB) + Docker (~0.5 GB).</li>
</ul>
<h3>Open inbound ports</h3>
<table>
<tr><th>Device</th><th>Ports (opened by the start script, local subnet only)</th></tr>
<tr><td>A</td><td>8082 · 8086 · 8088–8091</td></tr>
<tr><td>B</td><td>19092 (Kafka) · 8080 (gateway) · 8083 (sign-in, public keys) · 8092 (dashboard) · 8081 · 8084 · 8085 · 8087 (cluster view)</td></tr>
</table>
<p>Start: <b>start-device-B.bat</b> on B, then <b>start-device-A.bat</b> on A.</p>
""",
    },
    {
        "title": "Deployment on 3 devices",
        "subtitle": "Device A = AI & SecOps · Device B = bus + ledger hub · Device C = edge, matching and the presentation dashboard",
        "layout": "with-panel",
        "diagrams": ["08-deployment-3-devices"],
        "panel": """
<h3>Why this split</h3>
<ul>
<li><b>One matching node per device</b>: unplug any laptop and its partitions move to the other two within ~10 s.</li>
<li><b>Two ingestion nodes on different devices</b> (B and C): the gateway fails over between machines.</li>
<li><b>AI plane isolated on A</b>: surveillance, MCP, governance and the agent sit next to the GPU.</li>
<li><b>Single points of failure left</b>: Device B's Redpanda, PostgreSQL and gateway. Phase 2 adds a second broker on C (replication factor 2).</li>
</ul>
<h3>Open inbound ports</h3>
<table>
<tr><th>Device</th><th>Ports</th></tr>
<tr><td>A</td><td>8086 · 8088–8091</td></tr>
<tr><td>B</td><td>19092 · 8080 · 8083 (sign-in) · 8081 · 8084 · 8087</td></tr>
<tr><td>C</td><td>8082 · 8085 · 8092 (phase 2: 19092 · 33145)</td></tr>
</table>
<p>Start: <b>start-device-B.bat</b>, then <b>start-device-A.bat</b> and <b>start-device-C.bat</b>.</p>
""",
    },
    {
        "title": "Order lifecycle and AI governance loop",
        "subtitle": "Left: an order from the browser to settlement · Right: the agent's MCP tool loop and human approval",
        "layout": "two",
        "diagrams": ["02-order-lifecycle", "03-secops-ai-loop"],
    },
    {
        "title": "Events, failover and data",
        "subtitle": "Who produces and consumes each topic · REBUILD / LIVE partition states · tables of the PostgreSQL SSOT and the H2 replicas",
        "layout": "three",
        "diagrams": ["04-event-topology", "05-matching-failover", "06-data-model"],
    },
    {
        "title": "Full detail · every component and flow in one diagram",
        "subtitle": "The same content as sheets 1–3 merged into one picture: zoom in on screen (vector PDF) or read the sources in docs/architecture/mermaid",
        "layout": "single",
        "diagrams": ["01-system-architecture"],
        "panel": """
<h3>Legend</h3>
<p><span class="sw" style="background:#1f6feb"></span>Gateway &amp; client suite
<span class="sw" style="background:#2b8a3e"></span>Edge ingestion
<span class="sw" style="background:#b02a37"></span>Wallet SSOT
<span class="sw" style="background:#343a40"></span>Redpanda topics
<span class="sw" style="background:#e8590c"></span>Matching cluster
<span class="sw" style="background:#6741d9"></span>Read replicas
<span class="sw" style="background:#0c8599"></span>SecOps / MCP / governance
<span class="sw" style="background:#f59f00"></span>Local LLM
<span class="sw" style="background:#c92a2a"></span>Databases</p>
<p>Sheets 2–3 open every box · sheet 8 shows everything in one diagram for zooming in on screen.</p>
""",
    },
    {
        "title": "Security · identity, tokens and separation of duties",
        "subtitle": "Node-2 signs RS256 access tokens · every node verifies them on its own · the AI can propose, only a human officer can approve",
        "layout": "with-panel",
        "diagrams": ["13-security"],
        "panel": """
<h3>Who may do what</h3>
<table>
<tr><th></th><th>TRADER</th><th>OFFICER</th><th>AGENT</th></tr>
<tr><td>Place / cancel orders</td><td>own only</td><td>no</td><td>no</td></tr>
<tr><td>Wallet</td><td>own only</td><td>any (read)</td><td>no</td></tr>
<tr><td>Surveillance alerts</td><td>no</td><td>yes</td><td>yes</td></tr>
<tr><td>File a proposal</td><td>no</td><td>yes (lifts)</td><td>sanctions only</td></tr>
<tr><td>Approve / lift</td><td>no</td><td>yes</td><td>no</td></tr>
<tr><td>MCP tools</td><td>no</td><td>yes</td><td>yes</td></tr>
<tr><td>Run an AI audit</td><td>no</td><td>yes</td><td>no</td></tr>
<tr><td>Market data</td><td colspan="3">public</td></tr>
</table>
<h3>Design</h3>
<ul>
<li><b>Stateless</b>: no session store; any node verifies any token with Node-2's public key.</li>
<li><b>Fault tolerant</b>: keys are cached, so a Node-2 crash does not stop verification elsewhere.</li>
<li><b>Unforgeable</b>: only Node-2 holds the private key (RS256, not a shared secret).</li>
<li><b>No token passthrough</b>: the MCP server calls Node-5/6 with its own identity; the audit trail records "secops-agent via mcp-server".</li>
<li><b>Browser</b>: token in an HttpOnly, SameSite=Strict cookie held by Node-9.</li>
</ul>
""",
    },
    {
        "title": "Runtime dependencies · who needs whom to be up",
        "subtitle": "Thick arrows: the caller needs the other side up right now · dotted arrows: an event through the log, so the producer never waits and the consumer catches up · plain lines: attached to the shared log",
        "layout": "with-panel",
        "diagrams": ["14-runtime-dependencies"],
        "panel": """
<h3>Read it like this</h3>
<ul>
<li><b>Dotted = independent.</b> Ingestion, the wallet, the matching peers and the replicas only meet on the event log. If one of them stops, the others keep working and it catches up from its offset later.</li>
<li><b>Thick = needed now.</b> Only the edge (console → gateway → service), the AI's tool calls, and Node-2's own database are synchronous.</li>
<li><b>Peers</b>: 1A/1B and 3A/3B/3C replace each other; there is no leader.</li>
</ul>
<h3>Tested: one component stopped</h3>
<table>
<tr><th>Stopped</th><th>What stops (all else works)</th></tr>
<tr><td>Node-1A</td><td>nothing: 1B takes the orders</td></tr>
<tr><td>a matching peer</td><td>its stocks pause ~10 s, then move</td></tr>
<tr><td>Node-2</td><td>sign-in; settlement waits, nothing lost</td></tr>
<tr><td>Node-4 / Node-5</td><td>quotes / alerts</td></tr>
<tr><td>Node-6 / 7 / 8</td><td>proposals / AI audits</td></tr>
<tr><td>Node-9</td><td>the web console only</td></tr>
<tr><td>gateway</td><td>client access; the AI keeps auditing</td></tr>
</table>
<p>Full results and the 3-laptop cases: <b>AegisExchange_Overview_A3.pdf</b>, sheet 2.</p>
""",
    },
    {
        "title": "Talking to the AI agent · the officer's chat over MCP",
        "subtitle": "The officer writes in the console · Node-8 lets qwen3:8b choose MCP tools on Node-7 · every step appears live · proposals stay PENDING until the officer approves",
        "layout": "with-panel",
        "diagrams": ["15-officer-chat"],
        "panel": """
<h3>What the console shows, step by step</h3>
<ul>
<li><b>MCP</b>: the handshake (initialize, tools/list: 5 tools).</li>
<li><b>LLM</b>: which tools the model chose, and how long it thought.</li>
<li><b>tools/call</b>: each JSON-RPC request with the arguments really sent, and its result.</li>
<li><b>Guardrail</b>: a proposal blocked before it reached MCP, with the reason.</li>
<li>A <b>proposal card</b> with an Approve button: the human decides.</li>
<li>A live flow diagram lights up the node working right now; a node that is down turns red.</li>
</ul>
<h3>Same guardrails as the audits</h3>
<ul>
<li>Thresholds are exchange policy: the model can't change them.</li>
<li>A proposal needs evidence from this conversation (at most 15 min old).</li>
<li>The agent's token can file PENDING proposals, never approve them.</li>
<li>Node-8 down: only the chat and the audits stop. Ollama down: the chat says so; the audits fall back to rules.</li>
</ul>
<h3>Two more in the chat</h3>
<ul>
<li><b>Only what the officer asked for</b>: a target the officer named or agreed to, or every anomaly when asked for all. Asked to freeze trader-1, it can't freeze someone else instead.</li>
<li><b>Grounding check</b>: an answer about traders or sanctions that no tool result backs is held back once, and the model must check the tools first.</li>
</ul>
""",
    },
]

CSS = """
@page { size: A3 landscape; margin: 0; }
* { box-sizing: border-box; }
html, body { margin: 0; padding: 0; background: #fff; font-family: "Segoe UI", Arial, sans-serif; color: #1d2433; }
.page { width: 420mm; height: 297mm; padding: 10mm 12mm 8mm; display: flex; flex-direction: column;
        page-break-after: always; break-after: page; overflow: hidden; position: relative; }
.page:last-child { page-break-after: auto; break-after: auto; }
header { display: flex; justify-content: space-between; align-items: baseline; border-bottom: 2px solid #1d2433;
         padding-bottom: 2.5mm; margin-bottom: 4mm; }
header h1 { font-size: 22pt; margin: 0; }
header h2 { font-size: 10.5pt; margin: 1.5mm 0 0; font-weight: normal; color: #5d6779; }
header .meta { font-size: 9pt; color: #5d6779; text-align: right; white-space: nowrap; }
.body { flex: 1; min-height: 0; display: grid; gap: 5mm; }
.single { grid-template-rows: 1fr auto; }
.with-panel { grid-template-columns: 1fr 88mm; }
.two { grid-template-columns: 1fr 1fr; }
.four { grid-template-columns: 1fr 1fr; grid-template-rows: 1fr 1fr; }
.three { grid-template-columns: 1fr 1fr; grid-template-rows: 1fr 1fr; }
.three .d0 { grid-row: 1; grid-column: 1; } .three .d1 { grid-row: 2; grid-column: 1; }
.three .d2 { grid-row: 1 / span 2; grid-column: 2; }
.diagram { min-height: 0; min-width: 0; display: flex; flex-direction: column; border: 1px solid #dee2e6;
           border-radius: 3mm; padding: 2mm; }
.diagram .label { font-size: 9pt; font-weight: 600; color: #5d6779; margin-bottom: 1mm; }
.diagram .svg { flex: 1; min-height: 0; display: flex; align-items: center; justify-content: center; }
.diagram svg { width: 100% !important; height: 100% !important; max-width: none !important; }
.panel { font-size: 9.5pt; line-height: 1.35; border-left: 3px solid #1d2433; padding-left: 4mm; overflow: hidden; }
.panel h3 { font-size: 11pt; margin: 0 0 2mm; } .panel ul { margin: 0 0 4mm; padding-left: 4mm; }
.panel li { margin-bottom: 1.5mm; } .panel table { border-collapse: collapse; width: 100%; }
.panel th, .panel td { border: 1px solid #ced4da; padding: 1mm 1.5mm; text-align: left; vertical-align: top; }
.single .panel { border-left: none; border-top: 1px solid #dee2e6; padding: 2mm 0 0; display: flex; gap: 6mm; align-items: baseline; }
.single .panel h3 { margin: 0; } .single .panel p { margin: 0; }
.sw { display: inline-block; width: 3.2mm; height: 3.2mm; border-radius: 0.6mm; margin: 0 1mm 0 3mm; vertical-align: middle; }
.error { color: #c92a2a; font: 10pt monospace; white-space: pre-wrap; }
footer { position: absolute; bottom: 3mm; right: 12mm; font-size: 8pt; color: #868e96; }
"""

SCRIPT = """
import mermaid from '%(cdn)s';
import elkLayouts from '%(elk)s';
mermaid.registerLayoutLoaders(elkLayouts);
mermaid.initialize({
  startOnLoad: false, theme: 'base', securityLevel: 'strict', maxTextSize: 200000, maxEdges: 2000,
  themeVariables: { fontFamily: 'Segoe UI, Arial, sans-serif', fontSize: '15px', primaryColor: '#f1f3f5',
                    lineColor: '#495057', clusterBkg: '#fbfbfc', clusterBorder: '#adb5bd' },
  flowchart: { htmlLabels: true, curve: 'basis', nodeSpacing: 28, rankSpacing: 55, padding: 10, useMaxWidth: false },
  sequence: { useMaxWidth: false, mirrorActors: false, messageAlign: 'left', wrap: true, width: 170 },
  er: { useMaxWidth: false }, state: { useMaxWidth: false }
});
const errors = [];
const only = new URLSearchParams(location.search).get('page');
document.querySelectorAll('.page').forEach((p, i) => { if (only !== null && String(i + 1) !== only) p.remove(); });
let n = 0;
for (const box of document.querySelectorAll('.svg[data-src]')) {
  const code = document.getElementById('src-' + box.dataset.src).textContent;
  try {
    const { svg } = await mermaid.render('m' + (n++), code);
    box.innerHTML = svg;
    const el = box.querySelector('svg');
    el.removeAttribute('style'); el.removeAttribute('width'); el.removeAttribute('height');
    el.setAttribute('preserveAspectRatio', 'xMidYMid meet');
  } catch (e) {
    errors.push(box.dataset.src + ': ' + (e.message || e));
    box.innerHTML = '<div class="error">' + box.dataset.src + '\\n' + String(e.message || e) + '</div>';
  }
}
document.title = errors.length ? 'ERRORS ' + errors.join(' || ') : 'READY';
document.body.dataset.state = document.title;
"""


def load_sources():
    sources = {p.stem: p.read_text(encoding="utf-8").strip() for p in sorted(SRC.glob("*.mmd"))}
    if not sources:
        sys.exit(f"No .mmd files in {SRC}")
    return sources


def build_html(sources):
    used = sorted({d for page in PAGES for d in page["diagrams"]})
    missing = [d for d in used if d not in sources]
    if missing:
        sys.exit(f"Missing Mermaid sources: {missing}")
    parts = []
    total = len(PAGES)
    for number, page in enumerate(PAGES, start=1):
        diagrams = "".join(
            f'<div class="diagram d{i}"><div class="label">{html.escape(d)}.mmd</div>'
            f'<div class="svg" data-src="{d}"></div></div>'
            for i, d in enumerate(page["diagrams"]))
        panel = f'<aside class="panel">{page["panel"]}</aside>' if page.get("panel") else ""
        parts.append(f"""
<section class="page">
  <header>
    <div><h1>{html.escape(page["title"])}</h1><h2>{html.escape(page["subtitle"])}</h2></div>
    <div class="meta">AegisExchange · CEBP distributed systems<br/>Sheet {number} / {total} · A3</div>
  </header>
  <div class="body {page["layout"]}">{diagrams}{panel}</div>
  <footer>generated by docs/architecture/build_a3.py from docs/architecture/mermaid/*.mmd</footer>
</section>""")
    # Script element content is raw text (entities are not decoded): embed as-is, guarding only "</script"
    guarded = {name: sources[name].replace("</script", "<" + chr(92) + "/script") for name in used}
    embedded = "".join(
        f'<script type="text/plain" id="src-{name}">{guarded[name]}</script>' for name in used)
    page_html = f"""<!DOCTYPE html>
<html lang="en"><head><meta charset="utf-8"><title>rendering</title>
<style>{CSS}</style></head>
<body>{''.join(parts)}
{embedded}
<script type="module">{SCRIPT % {"cdn": MERMAID_CDN, "elk": ELK_CDN}}</script>
</body></html>"""
    HTML_OUT.write_text(page_html, encoding="utf-8")
    print(f"wrote {HTML_OUT.relative_to(HERE.parent.parent)}")


def update_markdown(sources):
    for md in (MD, README):
        update_markdown_file(md, sources)


def update_markdown_file(MD, sources):
    if not MD.exists():
        print(f"{MD.name} not found, skipped")
        return
    text = MD.read_text(encoding="utf-8")
    pattern = re.compile(r"(<!-- mermaid:(?P<name>[\w-]+) -->\n)```mermaid\n.*?\n```(\n<!-- /mermaid -->)", re.S)

    def replace(m):
        name = m.group("name")
        if name not in sources:
            sys.exit(f"{MD.name} references unknown diagram {name}")
        return f"{m.group(1)}```mermaid\n{sources[name]}\n```{m.group(3)}"

    new_text, count = pattern.subn(replace, text)
    MD.write_text(new_text, encoding="utf-8", newline="\n")
    print(f"refreshed {count} diagram block(s) in {MD.name}")


def find_browser():
    candidates = [
        r"C:\Program Files\Google\Chrome\Application\chrome.exe",
        r"C:\Program Files (x86)\Google\Chrome\Application\chrome.exe",
        r"C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe",
        r"C:\Program Files\Microsoft\Edge\Application\msedge.exe",
    ]
    for c in candidates:
        if pathlib.Path(c).exists():
            return c
    for name in ("chrome", "google-chrome", "chromium", "msedge"):
        found = shutil.which(name)
        if found:
            return found
    sys.exit("Chrome or Edge not found: open architecture-a3.html and print it to PDF (A3, landscape, no margins).")


def headless(browser, *args, url):
    cmd = [browser, "--headless=new", "--disable-gpu", "--no-first-run", "--hide-scrollbars",
           "--virtual-time-budget=45000", *args, url]
    return subprocess.run(cmd, capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=180)


def check(browser):
    result = headless(browser, "--dump-dom", url=HTML_OUT.as_uri())
    state = re.search(r'data-state="([^"]*)"', result.stdout)
    state = html.unescape(state.group(1)) if state else "NOT RENDERED (is the Mermaid CDN reachable?)"
    print("render check:", state)
    return state == "READY"


def main():
    # Windows consoles default to cp1252; Mermaid error messages contain other characters
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    sources = load_sources()
    build_html(sources)
    browser = find_browser()
    ok = check(browser)
    if "--check" in sys.argv:
        sys.exit(0 if ok else 1)
    if not ok:
        sys.exit("Fix the Mermaid errors above before printing.")
    update_markdown(sources)
    headless(browser, "--no-pdf-header-footer", f"--print-to-pdf={PDF_OUT}", url=HTML_OUT.as_uri())
    print(f"wrote {PDF_OUT.relative_to(HERE.parent.parent)}" if PDF_OUT.exists() else "PDF was not created")
    if "--preview" in sys.argv:
        wanted = [int(a.split("=", 1)[1]) for a in sys.argv if a.startswith("--page=")]
        for i in wanted or range(1, len(PAGES) + 1):
            png = HERE / f"page-{i}.png"
            headless(browser, f"--window-size={PAGE_PX[0]},{PAGE_PX[1]}", f"--screenshot={png}",
                     url=HTML_OUT.as_uri() + f"?page={i}")
            print(f"preview {png.name}")


if __name__ == "__main__":
    main()
