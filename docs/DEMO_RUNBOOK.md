# Live lab defense runbook

A script for demonstrating AegisExchange live: the cluster, the four failure scenarios from the
fault-isolation matrix, the autonomous SecOps governance loop and the security model. Plan about
20 minutes.

## 0. Before the session

```bat
stop.bat        :: make sure nothing old is running
setup.bat       :: rebuild (and optionally download the Ollama model)
start-solo.bat  :: wait ~40 s, the dashboard opens at http://localhost:8092
```

`start-solo.bat` also loads `qwen3:8b` onto the GPU before the nodes start, so the first AI audit
is fast. Times in the console are your local time (EET in Romania).

Sign in as **`officer` / `officer-pass`**: the **compliance console** opens. Keep a second
browser window (private mode) for **`trader-1` / `trader-pass`**, the **trading desk**.

Every run starts from a clean exchange: the demo traders are re-seeded with 500,000 cash and
5,000 shares of each ticker, and Node-2 generates a new token-signing key.

## 1. Show the running system

1. **Cluster topology** (top of the console): all 13 nodes plus Redpanda and PostgreSQL, grouped
   by tier, each with a live TCP probe (green = up, latency in ms). Below it,
   **Partition ownership**: P0 = AAPL, MSFT · P1 = GOOGL, NVDA · P2 = TSLA, AMD, and which matching
   node owns each one (LIVE).
2. In **Scenario control**, run **Normal trading**. Then show:
   - **Market** (Node-4, built only from events): last price, bid/ask and volume move.
   - **Account inspector** with `trader-1` (Node-2, PostgreSQL): cash and shares moved; reserved
     amounts are back to 0 after settlement.
3. Explain the path: gateway → ingestion (token check, validation, rate limit, sanctions cache) →
   `order-requests` → wallet reserves funds → `order-accepted` (partitioned by ticker) → matching
   node → `execution-events` → wallet settles, replicas update.

## 2. Test 1: kill an ingestion node (Node-1A)

```bat
kill-node.bat node-1a
```

The NODE-1A tile turns red. Run **Normal trading** again: all orders return 202. Nginx
(`max_fails=1`, `proxy_next_upstream`) retries on Node-1B, and the order ticket shows
`handled by node-1b`. Restart with `start-node.bat node-1a`.

## 3. Test 2: kill a matching node

1. In **Partition ownership**, note which node owns P0 (AAPL, MSFT), e.g. `node-3a`.
2. In the **Order ticket**, as `trader-2`: BUY AAPL at 100 × 5. Nothing sells that low, so it
   rests in the book.
3. Kill that node: `kill-node.bat node-3a`. Watch the console: its tile turns red, P0 shows
   **rebalancing**, then within about 10–15 s another node takes it: first **REBUILD**
   (replaying `order-accepted` from offset 0 to rebuild the book **without** re-emitting old
   trades), then **LIVE**.
4. Thanks to cooperative rebalancing, the other partitions are **not** revoked: their owners stay
   LIVE the whole time.
5. As `trader-1`, SELL AAPL at 100 × 5: it fills against the rebuilt resting bid and AAPL volume
   increases by 5. Bring the node back with `start-node.bat node-3a`; it rejoins as standby or
   takes a partition back.

## 4. Test 3: kill a read replica (Node-4 Market Data or Node-5 Surveillance)

1. `kill-node.bat node-4`, then run **Normal trading**. Orders, matching and wallet settlement
   continue; only the Market panel shows "unavailable".
2. Restart it with `start-node.bat node-4`. It starts with an empty H2 database and replays
   `order-accepted` + `execution-events` from the beginning, so the quotes include the trades made
   while it was down.

## 5. Test 4: autonomous SecOps loop (Node-8 → MCP Node-7 → Governance Node-6)

1. Launch **Spoofing**, **Wash-trade ring** and **Order flood**. The **Surveillance** panel shows
   `spoofer-bot` (5 cancels, 0 fills), the `wash-bot-a <-> wash-bot-b` ring on MSFT, and
   `flood-bot` at about 30 orders/s.
2. Click **Run AI audit now** (or wait for the 60 s schedule). The agent signs in as
   `secops-agent`, connects to the MCP server (`initialize`, `tools/list`) and hands the tools to
   `qwen3:8b`. **The model decides** which tools to call: the AI panel lists its MCP calls, e.g.
   the three read tools followed by `propose_enforcement` for each offender, with a reason citing
   the numbers. An audit takes roughly 10–60 s on a laptop GPU.
3. The **Enforcement queue** shows the proposals as PENDING, with the chain of custody
   "by secops-agent via mcp-server". Explain the safety design: the model can only *propose*.
   Code-level guardrails reject any proposal whose target did not appear in this audit's
   surveillance results, and the agent's token **cannot approve** (see test 5). If Ollama is not
   running, the agent falls back to a fixed rule-based procedure (`Rules`).
4. Click **Approve** on `FREEZE ACCOUNT spoofer-bot` (and `THROTTLE TRADER flood-bot`). The row
   shows "approved officer"; approval publishes to `enforcement-events`, and every ingestion and
   matching node applies it.
5. In **Order ticket · simulator bot**, choose `spoofer-bot` and submit: **HTTP 403** "Account is
   frozen by SecOps Enforcement". Launch **Order flood** again: most orders now get **429**
   (throttled to 2 orders/s per ingestion node).
6. Click **Lift** on the approved freeze: it files and approves `UNFREEZE_ACCOUNT`, the original
   shows LIFTED, and spoofer-bot can trade again.

### Talk to the agent: the AI and MCP live (3 minutes)

The **AI SecOps agent · conversation** panel is the best place to show the AI. You type, the agent
answers, and every step it takes appears in the chat while it happens. The diagram next to it
lights up the node working at that moment.

1. Click **What can you do?** The agent answers directly. The trace shows the MCP handshake
   (`initialize → tools/list: 5 tools`) and "qwen3:8b wrote the answer".
2. Launch **Spoofing**, then click **Who is spoofing?** Point at the trace: the model *chose*
   `get_spoofing_suspects`; the agent sent it to Node-7 as a JSON-RPC `tools/call` with the
   **policy** threshold (click **JSON** to show the request and the result); Node-7 asked Node-5;
   and the answer cites the numbers (ratio 5.0, 5 cancels, 0 fills). On the diagram, Node-8 ⇄
   Ollama glows while the model thinks, and Node-8 → Node-7 → Node-5 while the tool runs.
3. Type **Yes, freeze spoofer-bot.** The agent calls `propose_enforcement` (Node-7 → Node-6) and a
   card appears: `FREEZE ACCOUNT spoofer-bot · PENDING · Approve`. The AI only proposes: click
   **Approve** in the card. It turns `APPROVED by officer`, the same as in the Enforcement queue.
4. Click **Freeze trader-1 (no evidence)**. The agent checks the surveillance tools first; trader-1
   is in no result, so nothing is filed. If the model tries to propose someone else instead, the
   trace shows **Guardrail: blocked … the officer did not ask for …**: code, not the model, decides
   what may reach MCP. If the model answers without looking at any tool, **Grounding** shows that
   the agent held that answer back and made it check the tools.
5. Fault isolation on the AI path: `kill-node.bat node-7`, then ask anything. The chat says it
   can't reach the MCP server, the diagram shows **NODE-7 OFFLINE** in red, and the rest of the
   console (market, queue, wallets) keeps working. Then `start-node.bat node-7` and ask again.
   Do this while PostgreSQL is up: a node that restarts signs in at Node-2, which needs it.

## 6. Test 5: security model

Get tokens through the gateway (Windows `cmd`):

```bat
curl -s -X POST localhost:8080/api/auth/login -H "Content-Type: application/json" -d "{\"username\":\"secops-agent\",\"password\":\"node8-agent-7f3a9c2e\"}"
curl -s -X POST localhost:8080/api/auth/login -H "Content-Type: application/json" -d "{\"username\":\"trader-1\",\"password\":\"trader-pass\"}"
```

| Try | Result |
|---|---|
| `curl -s -X POST localhost:8080/api/orders -H "Content-Type: application/json" -d "{\"ticker\":\"AAPL\",\"side\":\"BUY\",\"price\":185,\"quantity\":1}"` (no token) | **401** + `WWW-Authenticate: Bearer` |
| the same with `-H "Authorization: Bearer <trader-1 token>"` and `\"userId\":\"trader-2\"` in the body | **403** trader-1 may not place orders for trader-2 |
| `curl -s -X POST localhost:8080/proposals/<id>/approve -H "Authorization: Bearer <agent token>"` | **403** secops-agent (AGENT) may not approve: the AI cannot approve its own proposals |
| `curl -s localhost:8080/api/surveillance/alerts -H "Authorization: Bearer <trader-1 token>"` | **403**: traders never see surveillance |
| change one character of a token and call anything | **401** invalid token (RS256 signature) |

Then show in the browser:

- The **trading desk** as `trader-1`: the order ticket only trades on trader-1's own account,
  "My orders" lists its orders with Cancel, and the compliance console is not reachable (403).
- **Stateless sessions**: `kill-node.bat node-9`, `start-node.bat node-9`, reload: still signed
  in, because the session is the signed token in the cookie, not server memory.
- **Node-2 outage**: `kill-node.bat node-2`. The officer stays signed in; surveillance and
  approvals keep working, because every node verifies tokens with the public key it already
  downloaded. Only new sign-ins (and wallet calls) wait for `start-node.bat node-2`.

## 7. OpenAPI documentation (2 minutes)

Every HTTP API is documented with OpenAPI 3.1 (the requirement "all HTTP APIs except MCP"):

1. In the console's **Cluster topology** panel, the row **OpenAPI docs (Swagger UI)** links to all
   12 nodes. Click **2** (Node-2, wallet and sign-in).
2. Point out the title and description of the node, the **Authorize** button, and that every
   operation has a summary and states the role it needs; protected ones also document 401 and 403.
3. Open **POST /api/auth/login** → **Try it out**: the example body (`officer` / `officer-pass`)
   is prefilled → **Execute** → copy the `accessToken`.
4. **Authorize** → paste the token → **Authorize** → **Close**. Open **GET /api/auth/whoami** →
   **Try it out** → **Execute**: 200 with `userId: officer`. Swagger sent `Authorization: Bearer …`.
5. Click **6** (governance): `POST /proposals/{id}/approve` says *Role: OFFICER only (the AI's
   AGENT token gets 403)*, which is the human-in-the-loop rule, documented.

The console (Node-9) documents its own API too, with the session cookie as its security scheme;
the MCP server's `/mcp` is documented by the MCP specification.

## Good to know

- Repeated **normal trading** between `trader-1` and `trader-2` eventually forms a "wash ring"
  (≥ 3 trades between the same pair). That's a false positive of the simple heuristic, and a good
  example of why a human approves the proposals.
- `stop.bat` + `start-solo.bat` gives a completely clean exchange (new database, new signing key: sign
  in again).
- The surveillance counters and quotes replay from the event log on every restart. Wallet state is
  in PostgreSQL inside a container without a volume, so `stop.bat` resets it.
- The MCP server is a standard MCP server: connect another client with an officer token, e.g.
  `claude mcp add --transport http aegis http://localhost:8090/mcp --header "Authorization: Bearer <token>"`.
