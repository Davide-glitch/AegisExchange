# AegisExchange architecture

The complete architecture of AegisExchange: every node, topic, table and flow, the AI agent, and how
to split the system across **2 and then 3 laptops**.

- **A3 PDF for printing and presenting:** [`AegisExchange_Architecture_A3.pdf`](AegisExchange_Architecture_A3.pdf) (11 sheets)
- **Fault isolation on two A3 sheets:** [`AegisExchange_Overview_A3.pdf`](AegisExchange_Overview_A3.pdf): every service, what
  stops when it stops, and the tested results (see [section 12](#12-independence-and-fault-isolation))
- **Mermaid sources:** [`mermaid/`](mermaid/), one file per diagram. GitHub renders the diagrams below directly.
- **Rebuild after editing a `.mmd` file:** `python docs/architecture/build_a3.py`. It regenerates the
  PDF and the diagram blocks in this file. `--check` only validates the syntax, and `--preview` also
  writes PNG screenshots of each sheet.

| Sheet | Content |
|---|---|
| 1 | System overview: the 13 nodes, infrastructure and how they connect |
| 2 | Inside the nodes: client suite, gateway, ingestion, wallet + the matching pipeline |
| 3 | Inside the nodes: read replicas + SecOps / MCP / AI agent |
| 4 | Deployment on 2 devices |
| 5 | Deployment on 3 devices |
| 6 | Order lifecycle + AI governance loop |
| 7 | Event topology + matching failover states + data model |
| 8 | Full detail: everything in one diagram (zoom in on screen) |
| 9 | Security: sign-in, token verification on every node, who may do what |
| 10 | Runtime dependencies: who needs whom to be up, and what was tested |
| 11 | The officer's chat with the AI agent over MCP |

---

## 1. System overview

Thirteen nodes in four planes:

- **Edge** (Node-0 gateway, Node-1A/1B ingestion) receives orders.
- **Core** (Node-2 wallet with PostgreSQL, Node-3A/3B/3C matching) owns money and matching.
- **Read side** (Node-4 market data, Node-5 surveillance) is rebuilt from the event log.
- **SecOps** (Node-6 governance, Node-7 MCP server, Node-8 AI agent) detects abuse and proposes
  sanctions that a human approves.

Node-9 is the dashboard and bot simulator. All asynchronous communication goes through Redpanda
(Kafka API) as `MessageEnvelope` messages.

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

### Inside the nodes

<!-- mermaid:09-components-edge-ledger -->
```mermaid
flowchart TB
  subgraph N9["Node-9 · aegis-client-suite · :8092"]
    direction TB
    UI["static/index.html<br/>simulator · order form · wallet<br/>quotes · alerts · proposals"]
    DASH["DashboardController<br/>/dashboard/* same-origin proxy<br/>sanctions/lift"]
    SIM["BotSimulatorController<br/>/simulator/* normal · spoofing<br/>wash ring · flood · order"]
    GWC["GatewayClient<br/>4xx/5xx returned as data"]
  end

  NGX["Node-0 · Nginx · :8080<br/>/api/orders → 1A, 1B round-robin<br/>max_fails=1 · proxy_next_upstream"]

  subgraph N1["Node-1A / 1B · order-ingestion-service · :8081 / :8082"]
    direction TB
    ING["OrderIngestionController<br/>POST /api/orders · DELETE /api/orders/{id}<br/>400 · 403 frozen · 503 halted · 429 rate"]
    ENF["EnforcementCacheService<br/>frozen · throttled · halted sets<br/>50 orders/s (2 if throttled)"]
    REPLAY["EnforcementReplayTracker<br/>replay from offset 0<br/>503 until loaded"]
  end

  subgraph N2["Node-2 · account-wallet-service · :8083"]
    direction TB
    ACC["AccountController<br/>POST /api/accounts · GET /api/accounts/me<br/>POST /api/accounts/{id}/deposit"]
    WLS["WalletLedgerService<br/>SELECT … FOR UPDATE · reserve<br/>settle · refund price improvement<br/>release on cancel · dedupe ids<br/>writes events to the outbox (same tx)"]
    RELAY["OutboxRelay<br/>every 100 ms · in order<br/>at-least-once"]
    PG[("PostgreSQL 16<br/>trader_accounts · share_holdings<br/>wallet_orders · settled_trades<br/>outbox_events")]
  end

  T1[["order-requests"]]
  T2[["order-accepted"]]
  T3[["order-rejected"]]
  T4[["execution-events"]]
  T5[["enforcement-events"]]

  UI --> DASH
  UI --> SIM
  DASH --> GWC
  SIM --> GWC
  GWC -->|"HTTP"| NGX
  NGX -->|"/api/orders"| ING
  NGX -->|"/api/accounts"| ACC
  ING --> ENF
  T5 -->|"replay"| REPLAY
  REPLAY --> ENF
  ING -->|"produce · key userId"| T1
  T1 -->|"consume"| WLS
  ACC --> PG
  WLS -->|"JDBC"| PG
  RELAY -->|"read outbox"| PG
  RELAY -->|"produce · TickerPartitioner"| T2
  RELAY -->|"produce"| T3
  T4 -->|"settle"| WLS

  classDef gateway fill:#1f6feb,stroke:#0b3d91,color:#fff
  classDef edge fill:#2b8a3e,stroke:#1b5e20,color:#fff
  classDef ledger fill:#b02a37,stroke:#6d1a22,color:#fff
  classDef bus fill:#343a40,stroke:#111,color:#fff
  classDef store fill:#c92a2a,stroke:#7a1919,color:#fff
  class UI,DASH,SIM,GWC,NGX gateway
  class ING,ENF,REPLAY edge
  class ACC,WLS,RELAY ledger
  class PG store
  class T1,T2,T3,T4,T5 bus
```
<!-- /mermaid -->

<!-- mermaid:10-components-matching -->
```mermaid
flowchart TB
  T2[["order-accepted<br/>P0 AAPL MSFT · P1 GOOGL NVDA · P2 TSLA AMD"]]
  T5[["enforcement-events"]]
  T4[["execution-events"]]

  subgraph N3["Node-3A / 3B / 3C · matching-engine-service · same code on each node"]
    direction TB
    LIS["@KafkaListener onOrderAccepted<br/>producer thread · put()"]
    Q["BlockingQueue per ticker<br/>bounded 2000 · put() blocks<br/>= back-pressure"]
    W["Worker thread per ticker<br/>take() · drop stale tasks<br/>clear book on new generation"]
    OB["OrderBook<br/>PriorityQueue bids / asks<br/>price-time priority · ReentrantLock<br/>trade at maker price"]
    PUB["publishUntilDelivered<br/>retry with backoff"]
    ACK["Acknowledgment<br/>async acks · commit = processed"]
    PRT["PartitionRebuildTracker<br/>assigned → REBUILD from offset 0<br/>revoked → generation++"]
    THR["TickerHaltRegistry<br/>HALT_TICKER → OrderCancelled"]
  end

  T2 -->|"owned partitions"| LIS
  LIS --> Q
  Q --> W
  W --> OB
  OB -->|"executions"| PUB
  PUB -->|"tradeId partition-offset-seq"| T4
  W --> ACK
  PRT -.->|"rebuild / live"| LIS
  PRT -.->|"generation"| W
  T5 -->|"replay"| THR
  THR -.-> W

  classDef matching fill:#e8590c,stroke:#8a3305,color:#fff
  classDef bus fill:#343a40,stroke:#111,color:#fff
  class LIS,Q,W,OB,PUB,ACK,PRT,THR matching
  class T2,T4,T5 bus
```
<!-- /mermaid -->

<!-- mermaid:11-components-replicas -->
```mermaid
flowchart LR
  T1[["order-requests"]]
  T2[["order-accepted"]]
  T3[["order-rejected"]]
  T4[["execution-events"]]
  T5[["enforcement-events"]]
  NGX["Node-0 gateway"]
  MCP["Node-7 MCP server"]

  subgraph N4["Node-4 · market-data-service · :8087 · group market-data-h2-replica-#lt;uuid#gt;"]
    direction TB
    MDS["MarketDataReplicaService<br/>one consumer thread for both topics<br/>tracks resting orders → exact best bid / ask<br/>last price · volume · active orders"]
    MDC["MarketDataController<br/>GET /api/market/quotes"]
    H4[("H2 in-memory<br/>market_quotes · resting_orders")]
  end

  subgraph N5["Node-5 · surveillance-risk-service · :8088 · group surveillance-h2-replica-#lt;uuid#gt;"]
    direction TB
    SDS["SurveillanceDetectorService<br/>one consumer thread for all topics<br/>spoofing: cancels ÷ fills ≥ 2, ≥ 3 cancels (halt cancels ignored)<br/>wash rings: ≥ 3 trades between a pair<br/>flooding: ≥ 10 orders/s by event time"]
    SCTL["SurveillanceController<br/>/api/surveillance/alerts · spoofing<br/>wash-rings · velocity"]
    H5[("H2 in-memory<br/>trader_risk_metrics · wash_trade_rings")]
  end

  T2 --> MDS
  T4 --> MDS
  MDS --> H4
  MDC --> H4
  T1 --> SDS
  T3 --> SDS
  T4 --> SDS
  T5 -.-> SDS
  SDS --> H5
  SCTL --> H5
  NGX -->|"/api/market/quotes"| MDC
  NGX -->|"/api/surveillance"| SCTL
  MCP -->|"tool calls"| SCTL

  classDef replica fill:#6741d9,stroke:#3b2585,color:#fff
  classDef bus fill:#343a40,stroke:#111,color:#fff
  classDef store fill:#c92a2a,stroke:#7a1919,color:#fff
  classDef ext fill:#f1f3f5,stroke:#868e96,color:#111
  class MDS,MDC,SDS,SCTL replica
  class T1,T2,T3,T4,T5 bus
  class H4,H5 store
  class NGX,MCP ext
```
<!-- /mermaid -->

<!-- mermaid:12-components-secops-ai -->
```mermaid
flowchart TB
  DASHB["Node-9 dashboard<br/>Chat with the agent · Run audit · Approve · Lift"]
  EXT["External MCP clients"]

  subgraph N8["Node-8 · autonomous-secops-agent · :8091"]
    direction TB
    CHAT["AgentChatService<br/>POST /api/agent/chat · officer's conversation<br/>every step recorded as an event, polled by the console<br/>max 6 steps per answer"]
    AUD["SecOpsAuditService<br/>@Scheduled 60 s · POST /api/agent/audit<br/>mode llm (default) · rules fallback"]
    LTA["LlmToolAgent<br/>scheduled audit · model chooses the tools<br/>max 8 steps"]
    TBX["AgentToolbox · guardrails for audit and chat<br/>target must be in evidence · action must fit<br/>no duplicates · thresholds are policy (hidden)"]
    OCC["OllamaChatClient<br/>/api/chat + tool definitions"]
    LJ["LlmJustifier<br/>/api/generate (rules mode)"]
    MCC["McpClient<br/>JSON-RPC 2.0"]
  end

  OLL["Ollama · :11434<br/>qwen3:8b · tools + thinking<br/>RTX 4070 · no API key"]

  subgraph N7["Node-7 · aegis-mcp-server · :8090"]
    direction TB
    MSC["McpServerController · POST /mcp<br/>initialize · tools/list · tools/call · ping<br/>Streamable HTTP · Origin check"]
    MTR["McpToolRegistry<br/>get_spoofing_suspects<br/>get_wash_trade_rings<br/>get_order_velocity_anomalies<br/>list_proposals<br/>propose_enforcement"]
  end

  subgraph N6["Node-6 · enforcement-governance-service · :8089"]
    direction TB
    EC["EnforcementController<br/>POST /proposals (dedupe) · GET /proposals<br/>POST /proposals/{id}/approve<br/>PENDING → APPROVED → LIFTED"]
    H6[("H2 · enforcement_proposals")]
  end

  SCTL["Node-5 surveillance<br/>/api/surveillance/*"]
  T5[["enforcement-events"]]

  DASHB -->|"chat · polled"| CHAT
  DASHB -->|"audit"| AUD
  AUD --> LTA
  AUD --> LJ
  CHAT --> OCC
  CHAT --> TBX
  LTA --> OCC
  LTA --> TBX
  TBX --> MCC
  OCC -->|"localhost"| OLL
  LJ --> OLL
  MCC -->|"POST /mcp"| MSC
  EXT -->|"POST /mcp"| MSC
  MSC --> MTR
  MTR -->|"read tools"| SCTL
  MTR -->|"propose · PENDING"| EC
  EC --> H6
  DASHB -->|"approve · lift (human)"| EC
  EC -->|"APPROVED after broker ack"| T5

  classDef secops fill:#0c8599,stroke:#06505c,color:#fff
  classDef ai fill:#f59f00,stroke:#8a5a00,color:#111
  classDef store fill:#c92a2a,stroke:#7a1919,color:#fff
  classDef bus fill:#343a40,stroke:#111,color:#fff
  classDef ext fill:#f1f3f5,stroke:#868e96,color:#111
  class CHAT,AUD,LTA,TBX,OCC,LJ,MCC,MSC,MTR,EC secops
  class OLL ai
  class H6 store
  class T5 bus
  class DASHB,EXT,SCTL ext
```
<!-- /mermaid -->

### Full detail (everything in one diagram)

The overview and the four component diagrams above, merged into one picture. Large, so zoom in.

<!-- mermaid:01-system-architecture -->
```mermaid
flowchart TB
  %% ======================= CLIENTS =======================
  subgraph CLIENTS["Clients"]
    direction TB
    BROWSER["Web browser<br/>Trader & SecOps dashboard"]
    CURL["curl · Swagger UI<br/>OpenAPI on every node :8081 to :8092"]
    EXTMCP["External MCP clients<br/>Claude Code · MCP Inspector"]
    HUMAN(["Human SecOps operator<br/>approves every sanction"])
  end

  %% ======================= NODE-9 =======================
  subgraph N9["Node-9 · aegis-client-suite · :8092"]
    direction TB
    UI["static/index.html<br/>simulator · order form · wallet<br/>quotes · alerts · proposals · Approve · Lift"]
    DASH["DashboardController<br/>/dashboard/* same-origin proxy<br/>/dashboard/sanctions/lift"]
    SIM["BotSimulatorController<br/>/simulator/* normal · spoofing<br/>wash ring · flood · manual order"]
    GWC["GatewayClient<br/>RestClient · returns 4xx/5xx as data"]
  end

  %% ======================= NODE-0 =======================
  subgraph N0["Node-0 · Nginx API gateway · :8080 · Docker"]
    NGX["nginx.conf<br/>/api/orders → round-robin 1A / 1B<br/>max_fails=1 · proxy_next_upstream (≈2 s failover)<br/>/api/accounts → Node-2<br/>/api/market/quotes → Node-4<br/>/api/surveillance → Node-5 · /proposals → Node-6"]
  end

  %% ======================= EDGE =======================
  subgraph EDGE["Edge ingestion · stateless ×2"]
    direction TB
    subgraph N1A["Node-1A · order-ingestion-service · :8081"]
      ING["OrderIngestionController<br/>POST /api/orders · DELETE /api/orders/{id}<br/>validate · 403 frozen · 503 halted · 429 rate"]
      ENF["EnforcementCacheService<br/>frozen / throttled / halted sets (+ lifts)<br/>50 orders/s per user (2 if throttled)"]
      REPLAY["EnforcementReplayTracker<br/>replays enforcement-events from offset 0<br/>503 until sanctions are loaded"]
    end
    N1B["Node-1B · :8082<br/>same service · NODE_ID=node-1b"]
  end

  %% ======================= NODE-2 =======================
  subgraph N2["Node-2 · account-wallet-service · :8083 · SINGLE SOURCE OF TRUTH"]
    direction TB
    ACC["AccountController<br/>POST /api/accounts · GET /api/accounts/me (404 if unknown)<br/>POST /api/accounts/{id}/deposit (row lock)"]
    WLS["WalletLedgerService<br/>reserve cash / shares · SELECT … FOR UPDATE<br/>settle trades · release on cancel<br/>idempotent by eventId / tradeId<br/>events written to the outbox in the same transaction"]
    RELAY["OutboxRelay<br/>@Scheduled every 100 ms · publishes in id order<br/>at-least-once · consumers deduplicate"]
    PG[("PostgreSQL 16 · :5432<br/>trader_accounts · share_holdings<br/>wallet_orders · settled_trades · outbox_events")]
  end

  %% ======================= BUS =======================
  subgraph BUS["Redpanda event bus · Kafka API · :9092 internal / :19092 external"]
    direction TB
    T1[["order-requests<br/>3 partitions · key userId"]]
    T2[["order-accepted · 3 partitions<br/>TickerPartitioner: P0 AAPL MSFT<br/>P1 GOOGL NVDA · P2 TSLA AMD"]]
    T3[["order-rejected<br/>3 partitions · key userId"]]
    T4[["execution-events · 3 partitions<br/>TradeExecuted · OrderCancelled<br/>tradeId = partition-offset-seq"]]
    T5[["enforcement-events<br/>1 partition · key targetId"]]
  end

  %% ======================= MATCHING =======================
  subgraph MATCH["Matching cluster · group matching-engine-cluster · cooperative rebalancing · 10 s failure detection"]
    direction TB
    subgraph N3A["Node-3A · matching-engine-service · :8084"]
      MNP["MatchingNodePipeline<br/>@KafkaListener → put() → bounded BlockingQueue per ticker<br/>worker thread take() → OrderBook<br/>ack offset only after executions are delivered"]
      OB["OrderBook per ticker<br/>PriorityQueue bids / asks · price-time priority<br/>ReentrantLock · maker price · ignores duplicate orderIds"]
      PRT["PartitionRebuildTracker<br/>REBUILD: replay from offset 0 without emitting<br/>LIVE: from committed offset"]
      THR["TickerHaltRegistry<br/>HALT_TICKER → cancel new orders · RESUME_TICKER"]
    end
    N3B["Node-3B · :8085<br/>same service"]
    N3C["Node-3C · :8086<br/>same service"]
  end

  %% ======================= READ REPLICAS =======================
  subgraph REPLICAS["Event-sourced read replicas · rebuilt from the bus on every start"]
    direction TB
    subgraph N4["Node-4 · market-data-service · :8087"]
      MDS["MarketDataReplicaService<br/>one consumer thread for all topics<br/>tracks resting orders → exact best bid / ask<br/>last price · volume · active orders"]
      H4[("H2 in-memory<br/>market_quotes · resting_orders")]
    end
    subgraph N5["Node-5 · surveillance-risk-service · :8088"]
      SDS["SurveillanceDetectorService<br/>spoofing: cancel / fill ratio (halt cancels ignored)<br/>wash rings: repeated pair trades<br/>flooding: orders/s by event time"]
      SCTL["SurveillanceController<br/>/api/surveillance/alerts · spoofing<br/>wash-rings · velocity"]
      H5[("H2 in-memory<br/>trader_risk_metrics · wash_trade_rings")]
    end
  end

  %% ======================= SECOPS / AI =======================
  subgraph SECOPS["SecOps & AI governance plane"]
    direction TB
    subgraph N8["Node-8 · autonomous-secops-agent · :8091"]
      AUD["SecOpsAuditService<br/>@Scheduled every 60 s · POST /api/agent/audit<br/>AGENT_MODE = llm (default) | rules"]
      LTA["LlmToolAgent<br/>the model chooses which MCP tools to call<br/>guardrails: evidence-only targets · action fits target<br/>policy thresholds · no duplicates · max 8 steps"]
      OCC["OllamaChatClient<br/>/api/chat with tool definitions"]
      LJ["LlmJustifier<br/>/api/generate (rules mode)"]
      MCC["McpClient<br/>JSON-RPC 2.0 · Streamable HTTP"]
    end
    OLL["Ollama · :11434<br/>qwen3:8b · 5.2 GB · tools + thinking<br/>100 % on RTX 4070 GPU · no API key"]
    subgraph N7["Node-7 · aegis-mcp-server · :8090"]
      MSC["McpServerController · POST /mcp<br/>initialize · tools/list · tools/call · ping<br/>protocol 2025-06-18 · Origin check"]
      MTR["McpToolRegistry<br/>get_spoofing_suspects · get_wash_trade_rings<br/>get_order_velocity_anomalies · list_proposals (read-only)<br/>propose_enforcement (PENDING only)"]
    end
    subgraph N6["Node-6 · enforcement-governance-service · :8089"]
      EC["EnforcementController<br/>GET · POST /proposals · POST /proposals/{id}/approve<br/>dedupe · APPROVED only after the broker confirmed<br/>UNFREEZE / UNTHROTTLE / RESUME mark the sanction LIFTED"]
      H6[("H2 in-memory<br/>enforcement_proposals")]
    end
  end

  %% ======================= SHARED / OPS =======================
  LIB["common-events · shared jar used by every service<br/>MessageEnvelope#lt;T#gt; = header · properties · body<br/>OrderPayload · ExecutionPayload · EnforcementPayload<br/>Topics · TickerPartitioner"]
  OPS["Build & run<br/>setup.bat · start-solo.bat · start-device-A/B/C.bat · start-node.bat · kill-node.bat · stop.bat<br/>docker-compose.yml (infra) · docker-compose.full.yml (13 nodes + 3 brokers)<br/>Dockerfile.service · nginx.docker.conf"]

  %% ======================= FLOWS =======================
  BROWSER --> UI
  HUMAN --> UI
  UI -->|"same-origin fetch"| DASH
  UI -->|"same-origin fetch"| SIM
  DASH --> GWC
  SIM --> GWC
  GWC -->|"HTTP via gateway"| NGX
  GWC -->|"POST /api/agent/audit"| AUD
  CURL -->|"HTTP"| NGX
  EXTMCP -->|"MCP JSON-RPC"| MSC

  NGX -->|"/api/orders"| ING
  NGX -->|"/api/orders"| N1B
  NGX -->|"/api/accounts"| ACC
  NGX -->|"/api/market/quotes"| MDS
  NGX -->|"/api/surveillance"| SCTL
  NGX -->|"/proposals"| EC

  ING --> ENF
  REPLAY --> ENF
  ING -->|"produce OrderRequested"| T1
  N1B -->|"produce"| T1
  T5 -->|"consume · replay"| REPLAY
  T5 -.->|"consume"| N1B

  T1 -->|"consume · wallet-ssot-group"| WLS
  ACC --> PG
  WLS -->|"JDBC"| PG
  WLS -->|"outbox row"| PG
  RELAY -->|"read outbox"| PG
  RELAY -->|"produce OrderAccepted"| T2
  RELAY -->|"produce OrderRejected"| T3

  T2 -->|"consume · owned partitions"| MNP
  T2 -.-> N3B
  T2 -.-> N3C
  MNP --> OB
  PRT -.-> MNP
  THR -.-> MNP
  T5 -->|"consume"| THR
  MNP -->|"produce executions"| T4
  N3B -.-> T4
  N3C -.-> T4
  T4 -->|"settle · dedupe tradeId"| WLS

  T2 -->|"consume"| MDS
  T4 -->|"consume"| MDS
  MDS --> H4
  T1 -->|"consume"| SDS
  T3 -->|"consume"| SDS
  T4 -->|"consume"| SDS
  T5 -.->|"consume"| SDS
  SDS --> H5
  SCTL --> H5

  AUD --> LTA
  AUD --> LJ
  LTA --> OCC
  LTA --> MCC
  OCC -->|"HTTP /api/chat"| OLL
  LJ -->|"HTTP /api/generate"| OLL
  MCC -->|"MCP · POST /mcp"| MSC
  MSC --> MTR
  MTR -->|"HTTP GET"| SCTL
  MTR -->|"POST /proposals"| EC
  EC --> H6
  EC -->|"produce on approval"| T5

  %% ======================= STYLES =======================
  classDef client fill:#e8eefc,stroke:#5b7bd5,color:#111
  classDef gateway fill:#1f6feb,stroke:#0b3d91,color:#fff
  classDef edge fill:#2b8a3e,stroke:#1b5e20,color:#fff
  classDef ledger fill:#b02a37,stroke:#6d1a22,color:#fff
  classDef bus fill:#343a40,stroke:#111,color:#fff
  classDef matching fill:#e8590c,stroke:#8a3305,color:#fff
  classDef replica fill:#6741d9,stroke:#3b2585,color:#fff
  classDef secops fill:#0c8599,stroke:#06505c,color:#fff
  classDef ai fill:#f59f00,stroke:#8a5a00,color:#111
  classDef store fill:#c92a2a,stroke:#7a1919,color:#fff
  classDef shared fill:#f1f3f5,stroke:#868e96,color:#111

  class BROWSER,CURL,EXTMCP,HUMAN client
  class UI,DASH,SIM,GWC,NGX gateway
  class ING,ENF,REPLAY,N1B edge
  class ACC,WLS,RELAY ledger
  class T1,T2,T3,T4,T5 bus
  class MNP,OB,PRT,THR,N3B,N3C matching
  class MDS,SDS,SCTL replica
  class AUD,LTA,OCC,LJ,MCC,MSC,MTR,EC secops
  class OLL ai
  class PG,H4,H5,H6 store
  class LIB,OPS shared
```
<!-- /mermaid -->

## 2. Order lifecycle

<!-- mermaid:02-order-lifecycle -->
```mermaid
sequenceDiagram
  autonumber
  actor T as Trader / Dashboard
  participant G as Node-0 Gateway
  participant I as Node-1A/1B Ingestion
  participant B as Redpanda
  participant W as Node-2 Wallet
  participant P as PostgreSQL
  participant M as Node-3x Matching
  participant R as Node-4 / Node-5 Replicas

  T->>G: POST /api/orders {userId, ticker, side, price, qty}
  G->>I: round-robin (fails over to the other node)
  I->>I: validate · frozen? halted? rate limit?
  alt sanction or bad input
    I-->>T: 403 frozen · 503 halted · 429 throttled · 400 invalid
  else accepted at the edge
    I->>B: order-requests (key userId) · MessageEnvelope
    I-->>T: 202 ACCEPTED_FOR_VALIDATION + orderId
  end

  B->>W: consume order-requests (dedupe eventId)
  W->>P: SELECT … FOR UPDATE · reserve cash or shares · insert wallet_orders
  alt insufficient funds / shares
    W->>B: order-rejected (outbox → OutboxRelay)
  else reserved
    W->>B: order-accepted (outbox row in the same transaction → OutboxRelay · TickerPartitioner)
  end

  B->>M: node that owns the ticker's partition
  M->>M: listener put() → BlockingQueue → worker take() → OrderBook (duplicates ignored)
  M->>B: execution-events TradeExecuted (tradeId partition-offset-seq)
  M->>M: acknowledge offset only after delivery

  B->>W: consume execution-events
  W->>P: settle: move cash and shares · refund price improvement · dedupe tradeId
  par read models
    B->>R: order-accepted / execution-events → quotes, volume
  and
    B->>R: order-requests / executions → spoofing · wash rings · velocity
  end

  Note over T,R: Cancel = DELETE /api/orders/{id} → wallet checks owner + OPEN → order-accepted(CANCEL) → matching removes it → OrderCancelled → wallet releases the reservation
```
<!-- /mermaid -->

## 3. AI governance loop (MCP)

The language model decides **which MCP tools to call** and **what to propose**. Code-level guardrails
in `AgentToolbox` (shared by the scheduled audits and the officer's chat) decide what is allowed, and
a human approves every sanction.

<!-- mermaid:03-secops-ai-loop -->
```mermaid
sequenceDiagram
  autonumber
  participant A as Node-8 SecOps agent
  participant L as Ollama qwen3:8b (GPU)
  participant M as Node-7 MCP server
  participant S as Node-5 Surveillance
  participant G as Node-6 Governance
  actor H as Human operator (dashboard)
  participant B as Redpanda
  participant E as Ingestion + Matching nodes

  Note over A: every 60 s, or "Run AI SecOps audit now"
  A->>M: initialize · notifications/initialized · tools/list
  M-->>A: 5 tools with JSON Schemas (4 read · 1 propose)
  A->>L: /api/chat (system prompt + tools, thresholds hidden)
  L-->>A: tool_calls: get_spoofing_suspects, get_wash_trade_rings, get_order_velocity_anomalies
  loop each read tool chosen by the model
    A->>M: tools/call with POLICY thresholds (2.0 · 3 · 10)
    M->>S: GET /api/surveillance/...
    S-->>M: suspects / rings / anomalies
    M-->>A: result → recorded as evidence
  end
  A->>L: tool results
  L-->>A: tool_calls: propose_enforcement(target, action, reason citing numbers)
  alt guardrail passes (target in evidence · action fits · not a duplicate)
    A->>M: tools/call propose_enforcement
    M->>G: POST /proposals
    G-->>M: PENDING proposal (or the existing one)
  else guardrail rejects
    A->>L: "Rejected by the agent's guardrail: …"
  end
  L-->>A: final summary (shown in the audit report)

  Note over H,G: Nothing is enforced until a human approves
  H->>G: POST /proposals/{id}/approve
  G->>B: enforcement-events (APPROVED only after broker ack)
  B->>E: FREEZE_ACCOUNT · THROTTLE_TRADER · HALT_TICKER
  E-->>H: frozen trader → 403 · throttled → 429 · halted ticker → orders cancelled
  H->>G: Lift (dashboard) → UNFREEZE / UNTHROTTLE / RESUME approved at once
  G->>B: enforcement-events (reversal) · original sanction marked LIFTED
  B->>E: trader / ticker allowed again
  Note over A,L: Ollama down or model missing → automatic fallback to fixed rules (AGENT_MODE=rules)
```
<!-- /mermaid -->

### The officer's chat with the agent

The compliance console also lets the officer **talk to the agent** in plain language. Each message
starts a turn on Node-8 (`AgentChatService`): the model reads the conversation, picks MCP tools on
Node-7 and answers. Every step is recorded as an event that the console polls and draws while it
happens: the MCP handshake, each decision of the model, each JSON-RPC `tools/call` with the
arguments really sent and its result, a proposal a guardrail blocked, and an answer the grounding
check held back. A live diagram lights up the node working at that moment, and a proposal the agent
files appears as a card with an **Approve** button for the officer.

<!-- mermaid:15-officer-chat -->
```mermaid
sequenceDiagram
  autonumber
  actor O as Officer (browser)
  participant C as Node-9 console
  participant A as Node-8 agent
  participant L as Ollama qwen3:8b (GPU)
  participant M as Node-7 MCP server
  participant S as Node-5 Surveillance
  participant G as Node-6 Governance

  O->>C: "Who is spoofing?" (HttpOnly session cookie)
  C->>A: POST /api/agent/chat with the officer's token
  A-->>C: 202 · conversation id · the turn runs in the background
  Note over C,A: The console polls GET /api/agent/chat/{id}?after=n every 0.6 s<br/>and draws each step the moment it is recorded
  A->>M: initialize · tools/list
  M-->>A: 5 tools (4 read · 1 propose)
  A->>L: /api/chat · system prompt + conversation + tools
  L-->>A: tool_calls: get_spoofing_suspects
  A->>M: tools/call get_spoofing_suspects (policy threshold 2.0)
  M->>S: GET /api/surveillance/spoofing (MCP server's own token)
  S-->>M: spoofer-bot · cancel/fill ratio 5.0
  M-->>A: result → evidence for this conversation
  A->>L: tool result
  L-->>A: answer: "spoofer-bot is spoofing … propose a freeze?"
  O->>C: "Yes, propose it"
  C->>A: POST /api/agent/chat (same conversation)
  A->>L: conversation so far + tools
  L-->>A: tool_calls: propose_enforcement(spoofer-bot, FREEZE_ACCOUNT)
  alt target is in this conversation's evidence
    A->>M: tools/call propose_enforcement
    M->>G: POST /proposals
    G-->>M: PENDING proposal
    M-->>A: proposal → shown as a card with an Approve button
  else no evidence (e.g. "Freeze trader-1")
    A->>L: "Rejected by the agent's guardrail" (never reaches MCP)
  end
  L-->>A: answer for the officer
  Note over O,G: Nothing is enforced until the officer clicks Approve<br/>(Node-9 → Node-0 → Node-6 with the officer's own token)
```
<!-- /mermaid -->

- **Same guardrails as the audits** (`AgentToolbox`): thresholds are policy, a proposal needs a
  target that the surveillance tools reported in this conversation (evidence older than 15 minutes
  is dropped), no duplicates, and the agent's token can only file `PENDING` proposals.
- **Only what the officer asked for**: in the chat the agent may propose a target the officer
  named, a target it pointed out itself before the officer agreed, or every anomaly when the officer
  asks for all. Asked to freeze trader-1, it can't freeze the spoofer instead.
- **Grounding check**: when a message names a trader or asks about abuse, sanctions or proposals
  and the model answers without calling any tool, Node-8 holds that answer back once and tells the
  model to check the tools first. The console shows this step.
- **Limits**: 6 tool-calling steps per answer, one answer at a time per conversation and two in
  total (one GPU), messages of at most 1,000 characters, conversations kept in memory for 30 minutes
  and readable only by the officer who started them.
- **Failures stay visible and local**: Node-7 down: the chat says the MCP server is unreachable.
  Ollama down: the chat says the model is unavailable, and the scheduled audits fall back to rules.
  Node-8 down: only the chat and the audits stop. An Ollama 5xx error is retried once.

## 4. Event topology

<!-- mermaid:04-event-topology -->
```mermaid
flowchart LR
  subgraph PRODUCERS["Producers"]
    direction TB
    P1["Node-1A / 1B ingestion"]
    P2["Node-2 wallet<br/>(transactional outbox → OutboxRelay)"]
    P3["Node-3A/3B/3C matching<br/>(retry until delivered)"]
    P6["Node-6 governance<br/>(on human approval or lift)"]
  end

  subgraph TOPICS["Redpanda topics · every message is a MessageEnvelope"]
    direction TB
    T1[["order-requests · 3p · key userId<br/>OrderRequested (NEW / CANCEL)"]]
    T2[["order-accepted · 3p · TickerPartitioner<br/>OrderAccepted"]]
    T3[["order-rejected · 3p · key userId<br/>OrderRejected"]]
    T4[["execution-events · 3p · TickerPartitioner<br/>TradeExecuted · OrderCancelled"]]
    T5[["enforcement-events · 1p · key targetId<br/>EnforcementActivated"]]
  end

  subgraph CONSUMERS["Consumers (consumer group)"]
    direction TB
    C2["Node-2 wallet<br/>wallet-ssot-group"]
    C3["Node-3x matching<br/>matching-engine-cluster (partitions shared)"]
    C3E["Node-3x halt registry<br/>matching-enforcement-#lt;node#gt; (replay)"]
    C1E["Node-1x sanctions cache<br/>ingestion-enforcement-cache-#lt;node#gt; (replay)"]
    C4["Node-4 market data<br/>market-data-h2-replica-#lt;uuid#gt; (earliest)"]
    C5["Node-5 surveillance<br/>surveillance-h2-replica-#lt;uuid#gt; (earliest)"]
  end

  P1 --> T1
  P2 --> T2
  P2 --> T3
  P3 --> T4
  P6 --> T5

  T1 --> C2
  T1 --> C5
  T2 --> C3
  T2 --> C4
  T3 --> C5
  T4 --> C2
  T4 --> C4
  T4 --> C5
  T5 --> C1E
  T5 --> C3E
  T5 --> C5

  classDef topic fill:#343a40,stroke:#111,color:#fff
  classDef prod fill:#2b8a3e,stroke:#1b5e20,color:#fff
  classDef cons fill:#6741d9,stroke:#3b2585,color:#fff
  class T1,T2,T3,T4,T5 topic
  class P1,P2,P3,P6 prod
  class C2,C3,C3E,C1E,C4,C5 cons
```
<!-- /mermaid -->

## 5. Matching failover (REBUILD → LIVE)

<!-- mermaid:05-matching-failover -->
```mermaid
stateDiagram-v2
  direction LR
  [*] --> Unassigned
  Unassigned --> Rebuild: partition assigned<br/>record committed offset · bump generation<br/>seek to offset 0
  Rebuild --> Rebuild: record below committed offset<br/>clear book once · replay into OrderBook<br/>no executions emitted
  Rebuild --> Live: reached committed offset
  Live --> Live: match · publish executions · ack after delivery
  Live --> Revoked: node joins or a peer dies<br/>(cooperative: only moved partitions)
  Rebuild --> Revoked: rebalance
  Revoked --> Unassigned: bump generation<br/>queued tasks become stale and are dropped
  note right of Live
    A crashed node is detected in about 10 s
    (session timeout); a survivor takes the partition,
    rebuilds the book and continues where the dead node stopped.
  end note
```
<!-- /mermaid -->

## 6. Data model

PostgreSQL (Node-2) is the only source of truth for money and shares. The H2 databases of
Nodes 4, 5 and 6 are in-memory. Nodes 4 and 5 rebuild theirs from the topics on every start.

<!-- mermaid:06-data-model -->
```mermaid
erDiagram
  direction LR
  TRADER_ACCOUNTS ||--o{ SHARE_HOLDINGS : "owns (user_id)"
  TRADER_ACCOUNTS ||--o{ WALLET_ORDERS : "places (user_id)"

  TRADER_ACCOUNTS {
    string user_id PK "Node-2 PostgreSQL"
    decimal available_cash
    decimal reserved_cash "held for open BUY orders"
  }
  SHARE_HOLDINGS {
    long id PK
    string user_id "unique with ticker"
    string ticker
    int available_shares
    int reserved_shares "held for open SELL orders"
  }
  WALLET_ORDERS {
    string order_id PK
    string user_id
    string ticker
    string side "BUY or SELL"
    decimal limit_price
    int original_qty
    int remaining_qty
    string status "OPEN FILLED CANCELLED"
  }
  OUTBOX_EVENTS {
    long id PK "Node-2 PostgreSQL"
    string topic
    int kafka_partition
    string message_key
    text payload "MessageEnvelope JSON"
    timestamp created_at
    timestamp published_at "null until relayed"
  }
  SETTLED_TRADES {
    string deduplication_key PK "eventId or tradeId"
    timestamp processed_at
  }
  MARKET_QUOTES {
    string ticker PK "Node-4 H2"
    decimal last_price
    decimal best_bid
    decimal best_ask
    decimal spread
    long cumulative_volume
    int active_orders_count
  }
  RESTING_ORDERS {
    string order_id PK "Node-4 H2"
    string ticker
    string side "null until order-accepted"
    decimal price
    int remaining_qty "negative while fills arrive first"
    boolean cancelled
  }
  TRADER_RISK_METRICS {
    string user_id PK "Node-5 H2"
    int total_submitted
    int total_cancelled
    int total_filled
    int total_rejected
    double cancel_to_fill_ratio
    int peak_velocity_per_second
  }
  WASH_TRADE_RINGS {
    long id PK "Node-5 H2"
    string trader_a
    string trader_b
    string ticker
    int cross_trades_count
  }
  ENFORCEMENT_PROPOSALS {
    string proposal_id PK "Node-6 H2"
    string target_id "userId or ticker"
    string action_type "FREEZE THROTTLE HALT and their lifts"
    string reason "AI justification"
    string status "PENDING APPROVED LIFTED"
    timestamp created_at
    timestamp approved_at
  }
```
<!-- /mermaid -->

---

## 7. Which AI, and where it runs

**Recommendation: Ollama with `qwen3:8b`, on Device A (your laptop with the RTX 4070).**

| Option | Size | Tool calling | Verdict |
|---|---|---|---|
| **`qwen3:8b`** (current default) | 5.2 GB | ✅ + thinking | **Use this.** Runs 100 % on the 8 GB GPU; a full audit takes about 12–20 s and found all 4 attackers in testing |
| `qwen3:4b` | 2.5 GB | ✅ + thinking | Fallback when memory is tight (set `LLM_MODEL=qwen3:4b`) |
| `llama3.1:8b` / `qwen2.5:7b` | 4.9 / 4.7 GB | ✅ | Work, but older and no thinking mode |
| `gpt-oss:20b` | 14 GB | ✅ + thinking | Too big for 8 GB VRAM; would spill into RAM and be slow |
| Ollama cloud models (`…-cloud`) | none locally | ✅ | Needs an Ollama account; data leaves the LAN. Not recommended for the demo |

Why it runs on Device A:

- **No API keys and no internet dependency.** Everything stays on your machine, and nothing breaks if
  the hotspot has no internet.
- **The GPU is on A.** Ollama, the agent (Node-8) and the MCP server (Node-7) sit together, so all
  LLM and MCP calls are `localhost`. Ollama does **not** need to be exposed to the network.
- **Trading doesn't depend on the AI.** If Device A or Ollama goes down, the exchange keeps trading.
  If only Ollama is unavailable, the agent automatically falls back to fixed rules (`AGENT_MODE=rules`).
- **Your friend's laptop needs no AI.** Their coding assistant (Antigravity) is a development tool,
  not part of the running system.

**Memory.** Loaded, `qwen3:8b` takes about 6 GB of GPU memory but only about 0.6 GB of RAM
(measured). The start scripts load it onto the GPU before the Java nodes start, while RAM is still
free, and the agent keeps it loaded for 5 minutes after each audit (`LLM_KEEP_ALIVE`), longer than
the 60 s audit interval. Without this, every audit reloaded the 5 GB model, and a reload while the
nodes were starting could fail and send the first audit to the rules fallback.

If the AI ever has to run on another device, start Ollama there with `OLLAMA_HOST=0.0.0.0:11434` and
point the agent at it with `LLM_BASE_URL=http://<ip>:11434`. Only do this on a trusted network:
Ollama has no authentication.

---

## 8. Deployment on 2 devices

<!-- mermaid:07-deployment-2-devices -->
```mermaid
---
config:
  layout: elk
---
flowchart LR
  subgraph DA["DEVICE A · your laptop · RTX 4070 8 GB · e.g. 192.168.43.10 · role: AI & SecOps + redundancy"]
    direction TB
    OLL["Ollama · :11434 · qwen3:8b on the GPU<br/>localhost only, no API key"]
    A8["Node-8 · SecOps agent · :8091<br/>→ Ollama and MCP via localhost"]
    A7["Node-7 · MCP server · :8090<br/>→ Node-5 / Node-6 via localhost"]
    A6["Node-6 · Governance · :8089"]
    A5["Node-5 · Surveillance · :8088"]
    A1B["Node-1B · Ingestion · :8082<br/>gateway fails over across laptops"]
    A3C["Node-3C · Matching · :8086<br/>matching cluster spans both laptops"]
  end

  subgraph DB["DEVICE B · friend's laptop · e.g. 192.168.43.20 · role: core exchange hub"]
    direction TB
    NG["Node-0 · Nginx gateway · :8080 · Docker"]
    RP["Redpanda event bus · :19092 · Docker<br/>KAFKA_ADVERTISED_HOST=192.168.43.20"]
    PG[("PostgreSQL · :5432 · Docker")]
    B2["Node-2 · Wallet SSOT + identity provider · :8083 → PostgreSQL<br/>signs RS256 tokens · public keys at /api/auth/jwks"]
    B1A["Node-1A · Ingestion · :8081"]
    B3A["Node-3A · Matching · :8084"]
    B3B["Node-3B · Matching · :8085"]
    B4["Node-4 · Market data · :8087"]
    B9["Node-9 · Dashboard · :8092<br/>open http://192.168.43.20:8092"]
  end

  A8 -->|"localhost"| OLL
  A8 -->|"MCP localhost"| A7
  B2 -->|"JDBC"| PG

  A5 ==>|"Kafka :19092"| RP
  A6 ==>|"Kafka :19092 · enforcement-events"| RP
  A1B ==>|"Kafka :19092"| RP
  A3C ==>|"Kafka :19092"| RP
  NG ==>|"/api/orders → A:8082"| A1B
  NG ==>|"/api/surveillance → A:8088"| A5
  NG ==>|"/proposals → A:8089"| A6
  B9 ==>|"audit button → A:8091"| A8
  A8 -.->|"sign-in + public keys :8083"| B2

  classDef devA fill:#fff4e6,stroke:#e8590c,color:#111
  classDef devB fill:#e7f5ff,stroke:#1c7ed6,color:#111
  classDef ai fill:#f59f00,stroke:#8a5a00,color:#111
  classDef infra fill:#343a40,stroke:#111,color:#fff
  class A8,A7,A6,A5,A1B,A3C devA
  class B2,B1A,B3A,B3B,B4,B9 devB
  class OLL ai
  class NG,RP,PG infra
```
<!-- /mermaid -->

| Device | Role | Runs |
|---|---|---|
| **A** · your laptop · RTX 4070 | AI & SecOps + redundancy | Ollama `qwen3:8b`, Node-8, Node-7, Node-6, Node-5, **Node-1B**, **Node-3C** |
| **B** · friend's laptop | Core exchange hub | Docker (Redpanda, PostgreSQL, Node-0 Nginx), Node-1A, Node-2, Node-3A, Node-3B, Node-4, Node-9 |

Why Node-1B and Node-3C go on A: killing or unplugging a laptop then shows **gateway failover and
matching-partition failover between two physical machines**, not just between two processes.

### How to start it

One script per laptop, after the same `setup.bat` on each. Full step-by-step guide:
[`../DEVICES.md`](../DEVICES.md).

1. Both laptops: `git pull`, then `setup.bat` (Device A: say yes to `qwen3:8b`).
2. Same phone hotspot; note both IPs with `ipconfig`.
3. **Device B first:** `start-device-B.bat`. Starts Docker (Redpanda advertised on B's IP,
   PostgreSQL, the gateway with a config generated from
   [`nginx.2devices.template.conf`](../../nginx/nginx.2devices.template.conf) that routes to A's IP),
   then Node-2, 1A, 3A, 3B, 4 and 9.
4. **Then Device A:** `start-device-A.bat`. Checks Ollama and `qwen3:8b`, waits for B's event bus,
   then starts Node-5, 6, 7, 8, 1B and 3C with `KAFKA_SERVERS=<B>:19092`.
5. Dashboard at `http://<Device B IP>:8092`, sign in as `officer` / `officer-pass`.
   `check-cluster.bat` shows all 13 nodes from either laptop.

Both scripts ask for the two IPs on the first run and keep them in `devices.env` (not committed).
They also open the needed inbound ports once, local network only (one admin prompt):
A → 8082, 8086, 8088–8091 · B → 8080, 8081, 8083–8085, 8087, 8092, 19092. Port 8083 on B
serves the sign-in and Node-2's public keys, which the nodes on A use to verify tokens. Each
script also saves the laptop's settings in `node-env.cmd`, so `start-node.bat` restarts a single
node with the right Kafka and sign-in addresses.

---

## 9. Deployment on 3 devices

<!-- mermaid:08-deployment-3-devices -->
```mermaid
---
config:
  layout: elk
---
flowchart LR
  subgraph DA["DEVICE A · your laptop · RTX 4070 · 192.168.43.10 · role: AI & SecOps plane"]
    direction TB
    OLL["Ollama · :11434 · qwen3:8b on the GPU<br/>localhost only, no API key"]
    A8["Node-8 · SecOps agent · :8091<br/>→ Ollama and MCP via localhost"]
    A7["Node-7 · MCP server · :8090<br/>→ Node-5 / Node-6 via localhost"]
    A6["Node-6 · Governance · :8089"]
    A5["Node-5 · Surveillance · :8088"]
    A3C["Node-3C · Matching · :8086"]
  end

  subgraph DB["DEVICE B · friend's laptop · 192.168.43.20 · role: core hub (bus + ledger)"]
    direction TB
    NG["Node-0 · Nginx gateway · :8080 · Docker"]
    RP["Redpanda event bus · :19092 · Docker<br/>KAFKA_ADVERTISED_HOST=192.168.43.20"]
    PG[("PostgreSQL · :5432 · Docker")]
    B2["Node-2 · Wallet SSOT + identity provider · :8083 → PostgreSQL<br/>signs RS256 tokens · public keys at /api/auth/jwks"]
    B1A["Node-1A · Ingestion · :8081"]
    B3A["Node-3A · Matching · :8084"]
    B4["Node-4 · Market data · :8087"]
  end

  subgraph DC["DEVICE C · spare laptop · 192.168.43.30 · role: edge, matching, presentation"]
    direction TB
    C1B["Node-1B · Ingestion · :8082"]
    C3B["Node-3B · Matching · :8085"]
    C9["Node-9 · Dashboard · :8092 · start-device-C.bat<br/>GATEWAY_URL=http://192.168.43.20:8080<br/>AGENT_URL=http://192.168.43.10:8091"]
    RP2["phase 2 (optional): second Redpanda broker<br/>replication factor 2 · survives losing B's broker"]
  end

  A8 -->|"localhost"| OLL
  A8 -->|"MCP localhost"| A7
  B2 -->|"JDBC"| PG

  A5 ==>|"Kafka :19092"| RP
  A6 ==>|"Kafka :19092"| RP
  A3C ==>|"Kafka :19092"| RP
  C1B ==>|"Kafka :19092"| RP
  C3B ==>|"Kafka :19092"| RP
  NG ==>|"/api/orders → C:8082"| C1B
  NG ==>|"/api/surveillance → A:8088"| A5
  NG ==>|"/proposals → A:8089"| A6
  C9 ==>|"HTTP → B:8080"| NG
  C9 ==>|"audit → A:8091"| A8
  RP2 -.->|"cluster RPC :33145"| RP
  A8 -.->|"sign-in + public keys :8083"| B2
  C9 -.->|"public keys :8083"| B2

  classDef devA fill:#fff4e6,stroke:#e8590c,color:#111
  classDef devB fill:#e7f5ff,stroke:#1c7ed6,color:#111
  classDef devC fill:#ebfbee,stroke:#2f9e44,color:#111
  classDef ai fill:#f59f00,stroke:#8a5a00,color:#111
  classDef infra fill:#343a40,stroke:#111,color:#fff
  classDef optional fill:#f8f9fa,stroke:#adb5bd,color:#495057,stroke-dasharray: 5 5
  class A8,A7,A6,A5,A3C devA
  class B2,B1A,B3A,B4 devB
  class C1B,C3B,C9 devC
  class OLL ai
  class NG,RP,PG infra
  class RP2 optional
```
<!-- /mermaid -->

| Device | Role | Runs |
|---|---|---|
| **A** · your laptop · RTX 4070 | AI & SecOps plane | Ollama `qwen3:8b`, Node-8, Node-7, Node-6, Node-5, Node-3C |
| **B** · friend's laptop | Bus + ledger hub | Docker (Redpanda, PostgreSQL, Node-0 Nginx), Node-1A, Node-2, Node-3A, Node-4 |
| **C** · spare laptop | Edge, matching, presentation | Node-1B, Node-3B, Node-9 dashboard (later: a second Redpanda broker) |

- **One matching node per device:** unplug any laptop and its order-book partitions move to the
  other two within about 10 s (cooperative rebalancing, 10 s session timeout).
- **Ingestion on B and C:** the gateway fails over between machines.
- **Remaining single point of failure:** Device B's Redpanda, PostgreSQL and gateway. Phase 2
  adds a second Redpanda broker on Device C with replication factor 2.
- **Starting it:** `start-device-B.bat` on B, then `start-device-A.bat` on A and
  `start-device-C.bat` on C. On the first run each script asks for the number of laptops (3) and
  the IPs. B's gateway then sends the second ingestion upstream to C, and Node-9 on C gets the
  gateway, agent and sign-in addresses.

### Cross-device traffic

| From → To | Protocol / port | Why |
|---|---|---|
| A, C → B | Kafka `19092` | every node on A and C produces/consumes through Redpanda on B |
| B (Nginx) → A | HTTP `8088`, `8089` | `/api/surveillance` and `/proposals` routes |
| B (Nginx) → A or C | HTTP `8082` | second ingestion node |
| Node-9 → B | HTTP `8080` | all dashboard traffic goes through the gateway |
| Node-9 → A | HTTP `8091` | "Run AI audit now" button |
| A, C → B | HTTP `8083` | sign-in of the agent and MCP server, Node-2's public keys (JWKS, fetched once) |
| A ↔ A | `11434`, `8090` | Ollama and MCP stay on localhost |

Keep the laptops' clocks synced (Windows time sync on). Surveillance buckets orders by the
timestamp set by the ingestion node.

---

## 10. Multi-device tooling

| Done | |
|---|---|
| ✅ | `start-device-A.bat` / `start-device-B.bat` (logic in [`scripts/aegis-device.ps1`](../../scripts/aegis-device.ps1)): right nodes and environment per laptop, IPs in `devices.env` |
| ✅ | Gateway config generated from a template with Device A's IP |
| ✅ | Inbound firewall rule per device (local subnet only), created on first run |
| ✅ | `check-cluster.bat`: green/red table of all 13 nodes on all laptops |
| ✅ | 3 devices: `start-device-C.bat` (Node-1B, 3B, 9); the scripts ask for 2 or 3 laptops |
| ✅ | `node-env.cmd`: a node restarted with `start-node.bat` rejoins the same multi-laptop cluster |
| ✅ | Dashboard cluster view: live TCP probes of every node, partition ownership (REBUILD/LIVE) |
| Optional | A second Redpanda broker on Device C with replication factor 2 (the full Docker mode already runs 3 brokers with RF 3) |

---

## 11. Security: identity, tokens and separation of duties

<!-- mermaid:13-security -->
```mermaid
sequenceDiagram
  autonumber
  actor U as Officer or trader (browser)
  participant C as Node-9 console (BFF)
  participant N as Node-0 gateway
  participant W as Node-2 wallet + identity provider
  participant X as Any protected node (1A/1B, 3x, 5, 6, 7, 8)
  participant M as Machine identities (Node-8 agent, Node-7 MCP)

  Note over W: RSA-2048 signing key kept in PostgreSQL · passwords stored as BCrypt hashes
  U->>C: POST /dashboard/login (username, password)
  C->>N: POST /api/auth/login
  N->>W: forward
  W->>W: BCrypt check · 5 wrong passwords lock the name for 30 s
  W-->>C: RS256 JWT · sub, roles, iss aegis-node-2, exp 8 h
  C-->>U: Set-Cookie AEGIS_SESSION · HttpOnly · SameSite=Strict (scripts never see the token)

  U->>C: GET /dashboard/alerts with the cookie
  C->>C: verify the token · role OFFICER required
  C->>N: GET /api/surveillance/alerts · Authorization: Bearer token
  N->>X: forward
  opt first token only
    X->>W: GET /api/auth/jwks
    W-->>X: public key (kid), cached for good
  end
  X->>X: check signature, expiry, issuer and role locally (no call to Node-2)
  X-->>U: 200 · or 401 missing/invalid token · or 403 wrong role

  M->>W: POST /api/auth/login with its own secret
  W-->>M: 15-minute AGENT token, renewed automatically
  M->>X: MCP tools · POST /proposals (AGENT) → PENDING
  M-xX: POST /proposals/{id}/approve → 403, only an OFFICER token can approve
```
<!-- /mermaid -->

**Node-2 is the identity provider.** It owns the accounts, so it also holds the credentials
(BCrypt hashes in PostgreSQL) and the RSA-2048 signing key. A sign-in returns an **RS256 JWT**
(`sub` = user, `roles`, `iss = aegis-node-2`, 8 h for people, 15 min for machines).

**Every other node verifies tokens on its own.** `common-security` downloads Node-2's public key
once from `GET /api/auth/jwks`, caches it, and checks signature, expiry and issuer locally. There is
no session store and no call to Node-2 per request, so:

- the system stays **stateless and horizontally scalable** (any ingestion node accepts any token);
- a **Node-2 crash does not stop** surveillance, governance or the console from verifying tokens;
- only Node-2 can **mint** tokens: a compromised node cannot forge an officer token (asymmetric
  keys instead of a shared secret).

**Roles and separation of duties**

| | TRADER | OFFICER | AGENT (Node-8 agent, Node-7 MCP server) |
|---|---|---|---|
| Place / cancel orders | own account only (userId from the token) | no | no |
| Wallet | own | any (read) | no |
| Surveillance alerts, matching status | no | yes | yes |
| File a proposal | no | yes (lifts) | sanctions only, never lifts |
| Approve or lift a sanction | no | **yes** | **no** (403) |
| MCP tools | no | yes | yes |
| Trigger an AI audit | no | yes | no |
| Market data | public | public | public |

- **Human-in-the-loop is enforced cryptographically**: the AI's token cannot approve, whatever
  the model outputs.
- **No token passthrough** (an anti-pattern in the MCP security guidelines): the MCP server
  calls Node-5 and Node-6 with its own `mcp-server` identity, and governance records
  `proposedBy = "secops-agent via mcp-server"` and `approvedBy = officer`.
- **Browser**: Node-9 keeps the token in an `HttpOnly`, `SameSite=Strict` cookie (the page's
  scripts never see it), checks the role itself, and forwards it as `Authorization: Bearer`.
- **Passwords**: BCrypt, five wrong attempts lock a name for 30 s, at most 72 bytes (BCrypt's
  limit). Demo credentials come from environment variables (`AEGIS_*`), see
  [DEPLOYMENT.md](../DEPLOYMENT.md#configuration-reference).
- **Documented**: every node's OpenAPI document (Swagger UI at `/swagger-ui.html`) declares the
  login as a security scheme (Bearer JWT, or the session cookie for Node-9), states the role on
  every operation, and lists the 401 and 403 answers. The documents themselves are public.
- **Sanctions still apply to valid tokens**: a frozen trader keeps a valid token but gets 403 at
  ingestion, because enforcement is checked on every order.

## 12. Independence and fault isolation

The services are separate processes that share no memory and no database. Each owns its data, and
they meet on the event log (Redpanda). In the diagram, thick arrows are synchronous calls (the
caller needs the other side up right now) and dotted arrows are events through the log (the
producer never waits, and the consumer catches up from its offset). The two-sheet A3 overview,
[`AegisExchange_Overview_A3.pdf`](AegisExchange_Overview_A3.pdf), shows every service with what
stops when it stops.

<!-- mermaid:14-runtime-dependencies -->
```mermaid
flowchart LR
  subgraph EDGE["Edge · synchronous on purpose"]
    direction TB
    N9["Node-9 · Web console"]
    N0["Node-0 · Nginx gateway"]
  end

  subgraph TRADE["Trading plane · linked only through the event log"]
    direction TB
    N1["Node-1A / 1B · Ingestion peers"]
    N2["Node-2 · Wallet ledger + identity"]
    N3["Node-3A / 3B / 3C · Matching peers"]
    N4["Node-4 · Market data replica"]
  end

  subgraph SEC["SecOps &amp; AI plane"]
    direction TB
    N5["Node-5 · Surveillance replica"]
    N6["Node-6 · Governance"]
    N7["Node-7 · MCP server"]
    N8["Node-8 · AI agent"]
    OLL["Ollama qwen3:8b"]
  end

  BUS[["Redpanda event log · the shared backbone"]]
  PG[("PostgreSQL · only Node-2")]

  N9 ==>|"REST"| N0
  N0 ==>|"REST"| N1
  N0 ==>|"REST"| N2
  N0 ==>|"REST"| N4
  N0 ==>|"REST"| N5
  N0 ==>|"REST"| N6
  N2 ==>|"JDBC"| PG
  N8 ==>|"MCP"| N7
  N7 ==>|"REST"| N5
  N7 ==>|"REST"| N6
  N8 -.->|"optional: rules without it"| OLL

  N1 -.->|"order-requests"| N2
  N2 -.->|"order-accepted"| N3
  N3 -.->|"execution-events"| N2
  N3 -.->|"execution-events"| N4
  N3 -.->|"execution-events"| N5
  N6 -.->|"enforcement-events"| N1
  N6 -.->|"enforcement-events"| N3

  N1 --- BUS
  N2 --- BUS
  N3 --- BUS
  N4 --- BUS
  N5 --- BUS
  N6 --- BUS

  classDef edge fill:#e7f1fc,stroke:#1971c2,color:#111
  classDef trade fill:#ebfbee,stroke:#2f9e44,color:#111
  classDef sec fill:#f3f0ff,stroke:#6741d9,color:#111
  classDef infra fill:#343a40,stroke:#111,color:#fff
  classDef store fill:#fff9db,stroke:#e67700,color:#111
  class N9,N0 edge
  class N1,N2,N3,N4 trade
  class N5,N6,N7,N8,OLL sec
  class BUS infra
  class PG store
```
<!-- /mermaid -->

**Tested on 6–7 Dec 2026** on the running cluster, all 13 nodes on one laptop. Each component was
stopped with `kill-node.bat` or `docker stop`, every capability was probed, the component was
restarted, and the order placed during the outage was checked afterwards.

| Stopped | What stops | What keeps working | After the restart |
|---|---|---|---|
| Node-1A (ingestion peer) | nothing | Node-1B takes the orders | the outage order was filled |
| Node-3C (owner of partition 2) | its stocks for ~11 s | the partition moves to a peer (REBUILD → LIVE) | the outage order was filled |
| Node-2 (wallet + identity) | sign-in; settlement waits | orders accepted (202), kept in Kafka; quotes, alerts, AI | the outage order was filled |
| PostgreSQL, 90 s and 6 min | the same as Node-2 | the same as Node-2 | the outage order was filled 30 s after it came back |
| Node-4 (market data) | quotes | everything else | quotes rebuilt from the events |
| Node-5 (surveillance) | alerts; the AI reports its tools as unavailable | everything else | alerts rebuilt from the events |
| Node-6 (governance) | proposals | everything else | proposals back |
| Node-7 (MCP server) | the AI's tools: audits report `MCP_UNAVAILABLE`, the chat says so | everything else | audits and chat resume |
| Node-8 (AI agent) | AI audits and the chat | everything else | audits resume |
| Node-9 (console) | the web page | all APIs | stateless restart |
| Node-0 (gateway) | clients can't reach the APIs | everything behind it; the AI keeps auditing | all back at once |
| Redpanda (one broker, solo) | new orders: a clear 503 within 4 s, nothing recorded | sign-in, quotes, alerts, AI | new orders accepted again |

The tests found two real bugs, both fixed:

- **The wallet would have skipped events.** Spring Kafka's default error handler retries a record
  10 times and then skips it. With PostgreSQL down that took about 5 minutes (each try waits 30 s
  for a connection), after which orders and trades would have been dropped silently.
  `WalletKafkaConfig` now retries a database error every 2 s until the database is back, so the
  consumer stays on the same record and keeps the order of events.
- **Ingestion could lose an accepted order.** It answered 202 before the broker confirmed the
  record, so during a Redpanda outage of more than ~2 minutes an accepted order could be lost.
  It now waits for the acknowledgement (at most 5 s) and answers 503 otherwise. The producer's
  delivery timeout (4 s) is shorter than that wait, so a 503 is final and a retry can't create a
  duplicate.

One cross-dependency remains by design: a node that **restarts** while Node-2 or PostgreSQL is down
can't get its machine token, because signing in needs the database. A restarted MCP server can't
call Node-5 and Node-6 until they are back; nodes already running keep their token for up to 15
minutes, and users who are signed in stay signed in.
