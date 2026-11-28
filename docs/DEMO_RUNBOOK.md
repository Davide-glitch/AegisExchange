# Live lab defense runbook

A script for demonstrating AegisExchange live: normal trading, the four failure scenarios from
the fault-isolation matrix, and the autonomous SecOps governance loop. Plan about 15 minutes.

## 0. Before the session

```bat
stop.bat        :: make sure nothing old is running
setup.bat       :: rebuild (and optionally download the Ollama model)
start.bat       :: wait ~40 s, the dashboard opens at http://localhost:8092
```

Have these open: the dashboard, the `AEGIS Node-3*` matching windows, and
<http://localhost:8081/swagger-ui.html> (OpenAPI spec of the ingestion API).

Every run starts from a clean exchange: the demo traders are re-seeded with 500,000 cash and
5,000 shares of each ticker.

## 1. Show the running system

1. Point out the 12 node windows plus the gateway (Node-0) in Docker: 13 nodes.
2. Click **Run normal trades**. Then show:
   - **Live quotes** (Node-4, built only from events): volumes for AAPL, NVDA and TSLA.
   - **Submit an order** panel, wallet of `trader-1` (Node-2, PostgreSQL): cash and shares
     moved; reserved amounts are back to 0 after settlement.
3. Explain the path: gateway → ingestion (validation, rate limit, sanctions cache) →
   `order-requests` → wallet reserves funds → `order-accepted` (partitioned by ticker) →
   matching node → `execution-events` → wallet settles, replicas update.

## 2. Test 1: kill an ingestion node (Node-1A)

```bat
kill-node.bat node-1a
```

Click **Run normal trades** again: all orders return 202. Nginx (`max_fails=1`,
`proxy_next_upstream`) retries on Node-1B, and responses now say `handledByNode: node-1b`.
Restart with `start-node.bat node-1a`.

## 3. Test 2: kill a matching node (Node-3A)

1. Check in the matching windows which node owns which partition (`Assigned partition N`).
   Partitions: **0** = AAPL, MSFT; **1** = GOOGL, NVDA; **2** = TSLA, AMD. Which node owns which
   partition is decided by the consumer-group coordinator, so check the logs rather than
   assuming 3A = partition 0.
2. Place a resting order on a ticker of the node you are about to kill. For example, as
   `trader-2`: BUY AAPL at 100 × 5. Nothing sells that low, so it stays in the book.
3. Kill it: `kill-node.bat node-3a` (use the node that owns that partition). Bring it back
   later with `start-node.bat node-3a`; it rejoins and partitions rebalance again.
4. Within about 10–15 s a surviving node logs:
   ```
   Assigned partition 0 -> entering REBUILD mode up to committed offset N
   Cleared order book for AAPL before rebuilding partition 0
   ```
   It replays `order-accepted` from offset 0 to rebuild the books in memory **without**
   re-emitting old trades, then continues live.
5. Thanks to cooperative rebalancing, the other partitions are **not** revoked. NVDA and TSLA keep
   matching during the failover (their nodes log `Revoked partitions: []`).
6. As `trader-1`, SELL AAPL at 100 × 5: it fills against the rebuilt resting bid and AAPL
   volume increases by 5.

## 4. Test 3: kill a read replica (Node-4 Market Data or Node-5 Surveillance)

1. `kill-node.bat node-4`, then click **Run normal trades**. Orders, matching and wallet
   settlement continue; only the quotes panel shows "unavailable".
2. Restart it with `start-node.bat node-4`. It starts with an empty H2 database and replays `order-accepted` + `execution-events` from the beginning, so
   the quotes include the trades made while it was down.

## 5. Test 4: autonomous SecOps loop (Node-8 → MCP Node-7 → Governance Node-6)

1. Click **Spoofing attack**, **Wash-trade ring** and **Order flood**. The surveillance panel
   shows `spoofer-bot` (5 cancels, 0 fills), the `wash-bot-a ↔ wash-bot-b` ring on MSFT, and
   `flood-bot` at about 30 orders/s.
2. Click **Run AI SecOps audit now** (or wait for the 60 s schedule). The agent connects to the
   MCP server (`initialize`, `tools/list`) and hands the tools to `qwen3:8b`. **The model decides**
   which tools to call: the result's `toolCalls` shows its choices, e.g. the three read tools
   followed by `propose_enforcement` for each offender, with a reason citing the numbers.
   Proposals appear as **PENDING**; `summary` is the model's own report. An audit takes roughly
   10–60 s on a laptop GPU.
3. Explain the safety design: the model can only *propose*. Code-level guardrails reject any
   proposal whose target did not appear in this audit's surveillance results (listed under
   `proposalsRejected`), and nothing is enforced until a human approves. If Ollama is not
   running, the agent falls back to a fixed rule-based procedure (`mode: RULES`).
4. Click **Approve & enforce** on `FREEZE_ACCOUNT spoofer-bot` (and `THROTTLE_TRADER flood-bot`).
   Approval publishes to `enforcement-events`; every ingestion and matching node applies it.
5. In **Submit an order**, choose `spoofer-bot` and submit: **HTTP 403** "Account is frozen by
   SecOps Enforcement". Run **Order flood** again: most orders now get **429** (throttled to 2
   orders/s per ingestion node).

Optional: show that the MCP server is a standard MCP server by connecting another client to
`http://localhost:8090/mcp`, e.g. `claude mcp add --transport http aegis http://localhost:8090/mcp`
or the MCP Inspector.

## Good to know

- Repeated **normal trades** between `trader-1` and `trader-2` eventually form a "wash ring"
  (≥ 3 trades between the same pair). That's a false positive of the simple heuristic, and a good
  example of why a human approves the proposals.
- Lift a sanction with the **Lift** button next to an APPROVED proposal: it files and approves
  `UNFREEZE_ACCOUNT` / `UNTHROTTLE_TRADER` / `RESUME_TICKER` and the original shows as LIFTED.
  `stop.bat` + `start.bat` gives a completely clean exchange.
- The surveillance counters and quotes replay from the event log on every restart. Wallet state
  is in PostgreSQL inside a container without a volume, so `stop.bat` resets it.
