# AegisExchange Distributed Microservices Platform

AegisExchange is a distributed stock exchange with an autonomous, AI-assisted security operations
loop, built with Java 21 and Spring Boot 3.4.3. It covers distributed order ingestion, a
single-source-of-truth ledger, parallel price-time-priority matching with failover, event-driven
read replicas, statistical abuse detection, and human-approved enforcement proposed by an AI agent
over the Model Context Protocol (MCP).

## Quick start (Windows)

```bat
setup.bat      :: once, and after code changes: checks Java/Maven/Docker, builds, pulls images
start.bat      :: starts the 13-node cluster and opens the dashboard at http://localhost:8092
stop.bat       :: stops everything
```

**Two laptops** (your GPU laptop runs the AI, the other runs Docker and the core exchange): run
`start-device-B.bat` on the Docker laptop, then `start-device-A.bat` on the GPU laptop. See
[docs/TWO_LAPTOPS.md](docs/TWO_LAPTOPS.md).

`kill-node.bat <id>` and `start-node.bat <id>` kill or restart a single node (for example
`node-3a`) for fault-isolation demos. See [docs/DEPLOYMENT.md](docs/DEPLOYMENT.md) for running
fully in Docker or across several laptops, and [docs/DEMO_RUNBOOK.md](docs/DEMO_RUNBOOK.md) for
the live defense script. Presentations and architecture PDFs go in [docs/](docs/).

---

## 🏛️ System Topology & Node Allocation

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

| Node | Service | Port | Persistence / Storage | Responsibility |
|---|---|---|---|---|
| **Node-0** | Nginx Reverse Proxy Gateway | `:8080` | Stateless (Docker) | Routing, round-robin load balancing and failover across ingestion nodes |
| **Node-1A / 1B** | `order-ingestion-service` | `:8081` / `:8082` | In-memory sanctions cache | Edge validation, rate limiting, frozen/throttled/halted checks, publishing to Redpanda |
| **Node-2** | `account-wallet-service` | `:8083` | PostgreSQL 16 (`:5432`) | Single Source of Truth ledger: balance holds, settlement, deposits, idempotency by `tradeId`, transactional outbox |
| **Node-3A / 3B / 3C** | `matching-engine-service` | `:8084` / `:8085` / `:8086` | In-memory order books | Per-ticker producer-consumer pipelines, price-time priority, REBUILD/LIVE failover |
| **Node-4** | `market-data-service` | `:8087` | Embedded H2 | Quote replica (last price, best bid/ask, volume) built from events |
| **Node-5** | `surveillance-risk-service` | `:8088` | Embedded H2 | Spoofing, wash-trading-ring and order-flooding detection |
| **Node-6** | `enforcement-governance-service` | `:8089` | Embedded H2 | AI proposals (`PENDING`/`APPROVED`/`LIFTED`), human approval and lifting, publishes `enforcement-events` |
| **Node-7** | `aegis-mcp-server` | `:8090` | Stateless | MCP server (JSON-RPC 2.0, Streamable HTTP) exposing 4 SecOps tools |
| **Node-8** | `autonomous-secops-agent` | `:8091` | Stateless | 60 s audit loop: an Ollama model (`qwen3:8b`) chooses the MCP tools and files `PENDING` proposals, within code guardrails |
| **Node-9** | `aegis-client-suite` | `:8092` | Stateless | Web dashboard and bot simulator (normal, spoofing, wash trading, flooding) |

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

## 🌐 HTTP API Catalogue

| Path | Method | Service | Description |
|---|---|---|---|
| `/api/orders` | `POST` | ingestion (via gateway) | Submit a limit order |
| `/api/orders/{orderId}?userId=&ticker=` | `DELETE` | ingestion (via gateway) | Cancel an order |
| `/api/accounts?userId=` | `POST` | wallet (via gateway) | Create an account |
| `/api/accounts/me?userId=` | `GET` | wallet (via gateway) | Balances and share holdings (404 if unknown) |
| `/api/accounts/{userId}/deposit?amount=` | `POST` | wallet (via gateway) | Add cash to an account |
| `/api/market/quotes` | `GET` | market data (via gateway) | Live quotes and volume |
| `/api/surveillance/alerts` | `GET` | surveillance (via gateway) | All alerts in one view |
| `/api/surveillance/spoofing` · `/wash-rings` · `/velocity` | `GET` | surveillance (via gateway) | Individual detectors |
| `/proposals` | `GET` / `POST` | governance (via gateway) | List or file enforcement proposals |
| `/proposals/{id}/approve` | `POST` | governance (via gateway) | Approve and publish an enforcement event; approving an `UNFREEZE_ACCOUNT` / `UNTHROTTLE_TRADER` / `RESUME_TICKER` lifts the sanction |
| `/mcp` | `POST` | MCP server `:8090` | MCP JSON-RPC endpoint (`initialize`, `tools/list`, `tools/call`) |
| `/api/agent/audit` · `/api/agent/status` | `POST` / `GET` | agent `:8091` | Run an audit now / last audit result |

Swagger UI is available on the ingestion, wallet, market-data, surveillance and governance nodes
at `/swagger-ui.html`.

### MCP tools (Node-7)

| Tool | Kind | Description |
|---|---|---|
| `get_spoofing_suspects` | read-only | Traders with a high cancel-to-fill ratio |
| `get_wash_trade_rings` | read-only | Trader pairs repeatedly trading with each other |
| `get_order_velocity_anomalies` | read-only | Traders exceeding an orders-per-second threshold |
| `propose_enforcement` | write | Files a `PENDING` proposal; a human must approve it |

Any MCP client can connect, e.g. `claude mcp add --transport http aegis http://localhost:8090/mcp`.

### AI agent (Node-8)

By default (`AGENT_MODE=llm`) the agent gives the MCP tool list to a local Ollama model
(`qwen3:8b`, 5.2 GB, fits an 8 GB GPU), and the model decides which tools to call and what to
propose. Guardrails in code reject proposals for targets that are not in this audit's surveillance
results, prevent duplicates and limit the number of steps; every proposal still needs human
approval. If Ollama is unavailable the agent falls back to a fixed rule-based procedure.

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
