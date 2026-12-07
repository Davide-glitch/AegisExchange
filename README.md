# AegisExchange Distributed Microservices Platform

AegisExchange is a distributed stock exchange with an autonomous, AI-assisted security operations
loop, built with Java 21 and Spring Boot 3.4.3. It covers distributed order ingestion, a
single-source-of-truth ledger, parallel price-time-priority matching with failover, event-driven
read replicas, statistical abuse detection, and human-approved enforcement proposed by an AI agent
over the Model Context Protocol (MCP). Every API is protected by RS256 access tokens that Node-2
issues and every node verifies on its own, with roles that keep the AI from approving its own
proposals.

## Quick start (Windows)

**Every laptop runs the same `setup.bat`** (once, and after every `git pull`): it checks Java and
Maven, builds the jars, pulls the Docker images if Docker runs, and offers to download `qwen3:8b`.
**Then start the laptop with the script for your setup:**

| Setup | Start | Notes |
|---|---|---|
| **Solo**, 1 laptop | `start-solo.bat` | Docker + all 12 Java nodes + the AI on this laptop |
| **2 laptops** | `start-device-B.bat` on the Docker laptop first, then `start-device-A.bat` on the GPU laptop | A runs the AI and SecOps plane, B the database, event bus and gateway |
| **3 laptops** | the same, plus `start-device-C.bat` on the third laptop | C runs Node-1B, Node-3B and the dashboard |

`stop.bat` stops a laptop; `check-cluster.bat` shows every node's status. Step-by-step guide for
all three setups: [docs/DEVICES.md](docs/DEVICES.md).

Sign in at <http://localhost:8092>:

| Account | Password | Opens |
|---|---|---|
| `officer` | `officer-pass` | **Compliance console**: live cluster topology and partition ownership, attack simulator, surveillance, AI audit, approve / lift sanctions |
| `trader-1` (or `trader-2`) | `trader-pass` | **Trading desk**: order ticket, own wallet and positions, own orders with cancel |
| *new* | *your choice* | "Open a trader account" on the sign-in page creates a trader with 100,000 in cash |

These are demo credentials; change them with the `AEGIS_*` environment variables
([configuration reference](docs/DEPLOYMENT.md#configuration-reference)).

`kill-node.bat <id>` and `start-node.bat <id>` kill or restart a single node (for example
`node-3a`) for fault-isolation demos. See [docs/DEPLOYMENT.md](docs/DEPLOYMENT.md) for running
fully in Docker or across several laptops, and [docs/DEMO_RUNBOOK.md](docs/DEMO_RUNBOOK.md) for
the live defense script. Presentations and architecture PDFs go in [docs/](docs/).

---

## 🏛️ System Topology & Node Allocation

Every box is a separate process; solid arrows are HTTP, the event bus carries the Kafka topics.
Source: [`docs/architecture/mermaid/00-system-overview.mmd`](docs/architecture/mermaid/00-system-overview.mmd).
Printable on A3: [`AegisExchange_Architecture_A3.pdf`](docs/architecture/AegisExchange_Architecture_A3.pdf)
(11 sheets, every diagram) and [`AegisExchange_Overview_A3.pdf`](docs/architecture/AegisExchange_Overview_A3.pdf)
(2 sheets: every service, what stops when it stops, and the tested results: why this is not a monolith).

<!-- mermaid:00-system-overview -->
```mermaid
flowchart TB
  subgraph USERS["Users"]
    direction LR
    TR(["Traders and trading bots"])
    OP(["Compliance officer · approves sanctions"])
    EXT(["External MCP clients · Claude Code · Inspector"])
  end

  N9["Node-9 · Web console · :8092<br/>sign-in · compliance console · trading desk · bot simulator"]
  N0["Node-0 · Nginx API gateway · :8080<br/>routing · round-robin · failover"]

  subgraph EDGE["Edge · stateless"]
    direction LR
    N1A["Node-1A · Order ingestion · :8081"]
    N1B["Node-1B · Order ingestion · :8082"]
  end

  subgraph LEDGER["Single source of truth"]
    direction LR
    N2["Node-2 · Account wallet · :8083<br/>reserve · settle · release · deposit<br/>transactional outbox · sign-in, RS256 tokens"]
    PG[("PostgreSQL 16 · :5432")]
  end

  BUS[["Redpanda event bus · Kafka API · :19092<br/>order-requests · order-accepted · order-rejected<br/>execution-events · enforcement-events"]]

  subgraph MATCH["Matching cluster · partitions shared · failover ~10 s"]
    direction LR
    N3A["Node-3A · :8084"]
    N3B["Node-3B · :8085"]
    N3C["Node-3C · :8086"]
  end

  subgraph READ["Read replicas · rebuilt from events"]
    direction LR
    N4["Node-4 · Market data · :8087<br/>quotes · volume"]
    N5["Node-5 · Surveillance · :8088<br/>spoofing · wash rings · flooding"]
  end

  subgraph SECOPS["SecOps & AI plane"]
    direction LR
    N8["Node-8 · SecOps agent · :8091<br/>the LLM picks the MCP tools"]
    OLL["Ollama · qwen3:8b · :11434<br/>local GPU · no API key"]
    N7["Node-7 · MCP server · :8090<br/>5 tools · JSON-RPC"]
    N6["Node-6 · Governance · :8089<br/>PENDING → APPROVED → LIFTED"]
  end

  TR --> N9
  OP --> N9
  N9 -->|"all HTTP via gateway"| N0
  N9 -.->|"run audit"| N8
  EXT -.->|"MCP"| N7

  N0 -->|"/api/orders"| N1A
  N0 -->|"/api/orders"| N1B
  N0 -->|"/api/accounts"| N2
  N0 -->|"/api/market/quotes"| N4
  N0 -->|"/api/surveillance"| N5
  N0 -->|"/proposals"| N6

  N1A -->|"order-requests"| BUS
  N1B -->|"order-requests"| BUS
  BUS -->|"enforcement-events · sanctions and lifts"| N1A
  N2 <-->|"requests in · accepted/rejected out · executions in"| BUS
  N2 -->|"JDBC"| PG
  BUS <-->|"order-accepted in · execution-events out"| MATCH
  BUS -->|"accepted · executions"| N4
  BUS -->|"requests · rejected · executions"| N5

  N8 -->|"chat + tools"| OLL
  N8 -->|"MCP"| N7
  N7 -->|"read alerts"| N5
  N7 -->|"propose"| N6
  N6 -->|"enforcement-events on approval / lift"| BUS

  classDef user fill:#e8eefc,stroke:#5b7bd5,color:#111
  classDef gateway fill:#1f6feb,stroke:#0b3d91,color:#fff
  classDef edge fill:#2b8a3e,stroke:#1b5e20,color:#fff
  classDef ledger fill:#b02a37,stroke:#6d1a22,color:#fff
  classDef bus fill:#343a40,stroke:#111,color:#fff
  classDef matching fill:#e8590c,stroke:#8a3305,color:#fff
  classDef replica fill:#6741d9,stroke:#3b2585,color:#fff
  classDef secops fill:#0c8599,stroke:#06505c,color:#fff
  classDef ai fill:#f59f00,stroke:#8a5a00,color:#111
  classDef store fill:#c92a2a,stroke:#7a1919,color:#fff
  class TR,OP,EXT user
  class N9,N0 gateway
  class N1A,N1B edge
  class N2 ledger
  class PG store
  class BUS bus
  class N3A,N3B,N3C matching
  class N4,N5 replica
  class N8,N7,N6 secops
  class OLL ai
```
<!-- /mermaid -->

<details>
<summary>Text version of the topology</summary>

```
                      +---------------------------------------+
                      |       Node-0: Nginx Gateway           |
                      |              (:8080)                  |
                      +-------------------+-------------------+
                                          |
                +-------------------------+-------------------------+
                |                         |                         |
      /api/orders (Round-Robin)     /api/accounts            /api/market/quotes
                |                         |                         |
        +-------v-------+         +-------v-------+         +-------v-------+
        | Node-1A / 1B  |         |    Node-2     |         |    Node-4     |
        | Ingestion     |         | Wallet SSOT   |         | Market Data   |
        | (:8081/:8082) |         | (:8083)       |         | (:8087)       |
        +-------+-------+         +-------+-------+         +-------+-------+
                |                         |                         ^
                | [order-requests]        | [order-accepted]        |
                v                         v                         |
        +-----------------------------------------------------------+-------+
        |                    Redpanda Event Bus (:9092)                     |
        +-------+-------------------------+-------------------------+-------+
                |                         |                         ^
                |                         v                         |
                |                 +---------------+                 |
                |                 | Nodes 3A/3B/3C|                 |
                |                 | Matching Clust|-----------------+
                |                 | (:8084-:8086) | [execution-events]
                |                 +---------------+
                v
        +---------------+    MCP     +---------------+   tools   +---------------+
        |    Node-5     |<-----------|    Node-7     |<----------|    Node-8     |
        | Surveillance  |            |  MCP Server   |           | SecOps Agent  |--> Ollama LLM
        | (:8088)       |            |  (:8090)      |           | (:8091)       |
        +---------------+            +-------+-------+           +---------------+
                                             | propose (PENDING)
                                     +-------v-------+   approve   +---------------+
                                     |    Node-6     |<------------|    Node-9     |
                                     |  Governance   |             | Dashboard &   |
                                     |  (:8089)      |             | Bot Simulator |
                                     +-------+-------+             | (:8092)       |
                                             |                     +---------------+
                                             v [enforcement-events] -> ingestion & matching nodes
```

</details>

| Node | Service | Port | Persistence / Storage | Responsibility |
|---|---|---|---|---|
| **Node-0** | Nginx Reverse Proxy Gateway | `:8080` | Stateless (Docker) | Routing, round-robin load balancing and failover across ingestion nodes |
| **Node-1A / 1B** | `order-ingestion-service` | `:8081` / `:8082` | In-memory sanctions cache | Edge validation, rate limiting, frozen/throttled/halted checks, publishing to Redpanda |
| **Node-2** | `account-wallet-service` | `:8083` | PostgreSQL 16 (`:5432`) | Single Source of Truth ledger: balance holds, settlement, deposits, idempotency by `tradeId`, transactional outbox · **identity provider**: sign-in, BCrypt credentials, RS256 token signing, public keys (JWKS) |
| **Node-3A / 3B / 3C** | `matching-engine-service` | `:8084` / `:8085` / `:8086` | In-memory order books | Per-ticker producer-consumer pipelines, price-time priority, REBUILD/LIVE failover, partition status endpoint |
| **Node-4** | `market-data-service` | `:8087` | Embedded H2 | Quote replica (last price, best bid/ask, volume) built from events |
| **Node-5** | `surveillance-risk-service` | `:8088` | Embedded H2 | Spoofing, wash-trading-ring and order-flooding detection |
| **Node-6** | `enforcement-governance-service` | `:8089` | Embedded H2 | AI proposals (`PENDING`/`APPROVED`/`LIFTED`), human approval and lifting, publishes `enforcement-events` |
| **Node-7** | `aegis-mcp-server` | `:8090` | Stateless | MCP server (JSON-RPC 2.0, Streamable HTTP) exposing 4 SecOps tools |
| **Node-8** | `autonomous-secops-agent` | `:8091` | Stateless | 60 s audit loop: an Ollama model (`qwen3:8b`) chooses the MCP tools and files `PENDING` proposals, within code guardrails |
| **Node-9** | `aegis-client-suite` | `:8092` | Stateless | Web console behind a sign-in (compliance console + trading desk), bot simulator (normal, spoofing, wash trading, flooding), live cluster monitor |

---

## 📡 Kafka / Redpanda Topics Specification

1. **`order-requests`** (Partitions: 3) — Key: `userId`. Raw order intents from ingestion.
2. **`order-accepted`** (Partitions: 3) — Key: `ticker`, routed by `TickerPartitioner`
   (P0 = AAPL, MSFT; P1 = GOOGL, NVDA; P2 = TSLA, AMD). Orders validated and reserved by Node-2.
3. **`order-rejected`** (Partitions: 3) — Key: `userId`. Orders failing ledger validation.
4. **`execution-events`** (Partitions: 3) — Key: `ticker`, same routing. Trades (`TradeExecuted`) and
   cancellations (`OrderCancelled`). Deterministic tradeId: `partition-offset-seq`.
5. **`enforcement-events`** (Partitions: 1) — Key: `targetId`. Approved sanctions
   (`FREEZE_ACCOUNT`, `THROTTLE_TRADER`, `HALT_TICKER`).

Every message is a `MessageEnvelope<T>` (header, properties, body) from `common-events`.
The wallet writes its events to an outbox table in the same database transaction, and `OutboxRelay`
publishes them, so a crash can never lose an accepted order. `enforcement-events` also carries the
lifts (`UNFREEZE_ACCOUNT`, `UNTHROTTLE_TRADER`, `RESUME_TICKER`).

---

## 🔐 Authentication & Authorization

- **Node-2 is the identity provider.** `POST /api/auth/login` checks the BCrypt password hash and
  returns an **RS256 JWT** (`sub`, `roles`, `iss = aegis-node-2`; 8 h for people, 15 min for
  machines). Only Node-2 holds the private key, kept in PostgreSQL.
- **Every node verifies tokens itself** (`common-security` module): it downloads Node-2's public
  key once from `GET /api/auth/jwks` and checks signature, expiry, issuer and role locally. No
  session store, no call to Node-2 per request, and a Node-2 crash does not stop the others from
  verifying tokens.
- **Roles and separation of duties:** `TRADER` trades on its own account only (the userId comes
  from the token, never from the request); `OFFICER` (a human) sees surveillance and is the only
  role that can **approve or lift** a sanction; `AGENT` (the AI agent and the MCP server, each
  with its own secret) can read surveillance and file PENDING proposals, but gets **403** on
  approve. Governance records `proposedBy` ("secops-agent via mcp-server") and `approvedBy`.
- **The MCP server never passes tokens through:** it calls Node-5 and Node-6 with its own
  identity, as the MCP security guidelines require.
- **Browser:** Node-9 keeps the token in an `HttpOnly`, `SameSite=Strict` cookie, so the page's
  scripts never see it. Five wrong passwords lock a username for 30 s.
- Missing or invalid token → **401** with `WWW-Authenticate: Bearer`; wrong role → **403** with
  the reason, e.g. `Forbidden: secops-agent (AGENT) may not POST /proposals/prop-1/approve`.

```bat
:: get an officer token through the gateway, then call any node with it
curl -s -X POST localhost:8080/api/auth/login -H "Content-Type: application/json" -d "{\"username\":\"officer\",\"password\":\"officer-pass\"}"
curl -s localhost:8080/api/surveillance/alerts -H "Authorization: Bearer <accessToken>"
```

---

## 🌐 HTTP API Catalogue

| Path | Method | Service | Who | Description |
|---|---|---|---|---|
| `/api/auth/login` | `POST` | wallet / identity (via gateway) | anyone | Sign in, returns an access token |
| `/api/auth/register` | `POST` | wallet / identity (via gateway) | anyone | Open a trader account (100,000 cash, 100 shares of each stock) and sign in |
| `/api/auth/jwks` | `GET` | wallet / identity (via gateway) | anyone | Public signing keys (JWK Set) |
| `/api/auth/whoami` | `GET` | wallet / identity (via gateway) | signed in | Who the token belongs to |
| `/api/orders` | `POST` | ingestion (via gateway) | TRADER | Submit a limit order for yourself |
| `/api/orders/{orderId}?ticker=` | `DELETE` | ingestion (via gateway) | TRADER | Cancel one of your orders |
| `/api/accounts?userId=` | `POST` | wallet (via gateway) | OFFICER | Create an account without a login |
| `/api/accounts/me` | `GET` | wallet (via gateway) | TRADER (own), OFFICER (`?userId=`) | Balances and share holdings (404 if unknown) |
| `/api/accounts/me/orders` | `GET` | wallet (via gateway) | TRADER (own), OFFICER (`?userId=`) | Last 50 orders: OPEN, FILLED, CANCELLED or REJECTED (with the reason) |
| `/api/accounts/{userId}/deposit?amount=` | `POST` | wallet (via gateway) | TRADER (own), OFFICER | Add cash to an account |
| `/api/market/quotes` | `GET` | market data (via gateway) | anyone | Live quotes and volume |
| `/api/surveillance/alerts` | `GET` | surveillance (via gateway) | OFFICER, AGENT | All alerts in one view |
| `/api/surveillance/spoofing` · `/wash-rings` · `/velocity` | `GET` | surveillance (via gateway) | OFFICER, AGENT | Individual detectors |
| `/proposals` | `GET` / `POST` | governance (via gateway) | OFFICER, AGENT | List or file enforcement proposals (lifts: OFFICER only) |
| `/proposals/{id}/approve` | `POST` | governance (via gateway) | OFFICER | Approve and publish an enforcement event; approving an `UNFREEZE_ACCOUNT` / `UNTHROTTLE_TRADER` / `RESUME_TICKER` lifts the sanction |
| `/api/matching/status` | `GET` | matching `:8084`–`:8086` | OFFICER, AGENT | Partitions owned, REBUILD/LIVE state, book depth |
| `/mcp` | `POST` | MCP server `:8090` | AGENT, OFFICER | MCP JSON-RPC endpoint (`initialize`, `tools/list`, `tools/call`) |
| `/api/agent/audit` · `/api/agent/status` | `POST` / `GET` | agent `:8091` | OFFICER | Run an audit now / last audit result |
| `/api/agent/chat` · `/api/agent/chat/{id}?after=` | `POST` / `GET` / `DELETE` | agent `:8091` | OFFICER | Talk to the agent: send a message (202), then read each step it takes (MCP handshake, the model's choices, every `tools/call` with its result, guardrail blocks) and its answer |

**OpenAPI:** every node except the gateway documents its HTTP API as an OpenAPI 3.1 document
(generated by springdoc) at `/v3/api-docs`, with Swagger UI at `/swagger-ui.html`, for example
<http://localhost:8083/swagger-ui.html>. Each document has a title and description of the node, a
summary and the required role on every operation, example request bodies, the 401/403 answers, and
the login as a security scheme: click **Authorize**, paste an `accessToken` from
`POST /api/auth/login`, then **Try it out**. The console's topology panel links to all 12. The
MCP protocol on `/mcp` is specified by MCP itself rather than OpenAPI.

### MCP tools (Node-7)

| Tool | Kind | Description |
|---|---|---|
| `get_spoofing_suspects` | read-only | Traders with a high cancel-to-fill ratio |
| `get_wash_trade_rings` | read-only | Trader pairs repeatedly trading with each other |
| `get_order_velocity_anomalies` | read-only | Traders exceeding an orders-per-second threshold |
| `list_proposals` | read-only | The enforcement proposals: status, who proposed and who approved them |
| `propose_enforcement` | write | Files a `PENDING` proposal; a human must approve it |

Any MCP client can connect with an officer token, e.g.
`claude mcp add --transport http aegis http://localhost:8090/mcp --header "Authorization: Bearer <token>"`.

### AI agent (Node-8)

By default (`AGENT_MODE=llm`) the agent gives the MCP tool list to a local Ollama model
(`qwen3:8b`, 5.2 GB, fits an 8 GB GPU), and the model decides which tools to call and what to
propose. Guardrails in code reject proposals for targets that are not in this audit's surveillance
results, prevent duplicates and limit the number of steps; every proposal still needs human
approval. If Ollama is unavailable the agent falls back to a fixed rule-based procedure.

**Talk to the agent.** In the compliance console the officer chats with the agent in plain language
("Who is spoofing?", "Which proposals are pending?", "Yes, propose it"). Each message starts a turn
on Node-8: the model reads the conversation, chooses MCP tools on Node-7 and answers. The console
draws every step while it happens: the MCP handshake, which tool the model chose, each JSON-RPC
`tools/call` with the arguments really sent and its result, and anything a guardrail blocked. A live
diagram lights up the node working at that moment (console → agent → Ollama / MCP server →
surveillance or governance) and turns a node red when it is down. A proposal the agent files appears
as a card with an **Approve** button: the chat uses the same guardrails as the audits, and only the
officer can enforce anything. Two more apply in the chat: the agent may only propose what the
officer asked for (asked to freeze trader-1, it can't freeze someone else instead), and an answer
about traders or sanctions that no tool result backs is held back until the model has checked
the tools.

The start scripts load the model onto the GPU before the Java nodes start (while RAM is still free),
and the agent keeps it loaded for 5 minutes after each audit (`LLM_KEEP_ALIVE`), so audits don't
reload the 5 GB model. Loaded, it uses about 6 GB of GPU memory but only about 0.6 GB of RAM.

---

## 🛠️ Build Roadmap

- **Concept 1:** Infrastructure, root multi-module Maven build, `common-events`
- **Concept 2:** Edge ingestion (`order-ingestion-service`) and wallet SSOT (`account-wallet-service`)
- **Concept 3:** Parallel matching engine cluster (`matching-engine-service`)
- **Concept 4:** Event-driven H2 read replicas (`market-data-service`, `surveillance-risk-service`)
- **Concept 5:** Governance (Node-6), MCP server (Node-7) and autonomous SecOps agent (Node-8)
- **Concept 6:** Client dashboard and multi-bot simulator (`aegis-client-suite`, Node-9)
- **Concept 7:** Deterministic ticker partitioning, `Dockerfile.service`, `docker-compose.full.yml`
  (13 containers + 3-broker Redpanda)
- **Concept 8:** Multi-laptop deployment ([docs/DEPLOYMENT.md](docs/DEPLOYMENT.md))
- **Concept 9:** Live fault-isolation runbook ([docs/DEMO_RUNBOOK.md](docs/DEMO_RUNBOOK.md))
- **Concept 10:** Security: Node-2 as RS256 identity provider, token verification on every node
  (`common-security`), roles with separation of duties, HttpOnly session cookie, audit trail
- **Concept 11:** Compliance console and trading desk (live cluster topology, partition
  ownership, attack scenarios, AI audit, approvals) and solo / 2- / 3-laptop start scripts
- **Concept 12:** OpenAPI documentation of every HTTP API (security scheme, roles, examples),
  local time in the console, AI model warm-up, verified full Docker deployment
- **Concept 13:** Fault isolation tested component by component (each one stopped, every
  capability probed, restarted); two fixes it found: the wallet keeps retrying while PostgreSQL is
  down instead of skipping events, and ingestion answers 503 instead of 202 when the event bus
  can't confirm an order. Summarised on the A3 overview.
- **Concept 14:** The officer's chat with the AI agent over MCP, with every step shown live in
  the console, and a fifth MCP tool (`list_proposals`)
- **Tests:** 68 automated tests (`mvn test`): order book, partitioner, LLM guardrails, the
  officer's chat (steps, policy thresholds, guardrails, grounding check, only the targets the
  officer asked for, ownership, one answer at a time), the
  Ollama retry, MCP protocol and tools, token issuing and verification (including with Node-2
  down), role checks on ingestion, governance, MCP and the agent, ingestion refusing orders while
  the event bus is down, the wallet's retry while PostgreSQL is down, and the login in the
  OpenAPI documents
