# Deployment guide

Three ways to run AegisExchange, from simplest to most distributed.

**Prerequisites:** JDK 21, Docker Desktop (on the solo laptop or Device B), and Maven (on `PATH`, or the copy bundled with
IntelliJ IDEA, which `setup.bat` finds automatically). Optional: [Ollama](https://ollama.com)
with `qwen3:8b` (`ollama pull qwen3:8b`, 5.2 GB, fits an 8 GB GPU) so the SecOps agent's LLM
chooses the MCP tools; without it the agent falls back to a fixed rule-based procedure.

---

## 1. One laptop: solo (recommended for development and the demo)

```bat
setup.bat      :: once, and after every code change: checks tools, builds jars, pulls images
start-solo.bat :: infrastructure in Docker + 12 Java nodes, each in its own window
stop.bat       :: stops all nodes and removes the containers
```

- Dashboard: <http://localhost:8092>, sign in as `officer` / `officer-pass` (compliance console)
  or `trader-1` / `trader-pass` (trading desk). Gateway: <http://localhost:8080>.
- Each node runs in a window/tab titled `AEGIS Node-…` and logs to `logs\<node>.log`.
- Kill a single node for fault-isolation tests with `kill-node.bat node-3a` (or close its window),
  and bring it back with `start-node.bat node-3a`.
- `setup.bat` refuses to build while nodes are running, because Windows locks their jars.
- Memory (measured on the 16 GB laptop): the 12 JVMs use about 1.4 GB together (~120 MB each),
  the Docker containers about 0.3 GB, and Ollama about 0.6 GB of RAM with `qwen3:8b` loaded
  (the model itself sits in 6 GB of GPU memory). About 2.5 GB in total.
- API documentation: `http://localhost:<port>/swagger-ui.html` on every node (8081 to 8092).

## 2. Everything in Docker (13 containers + 3-broker Redpanda)

```bat
setup.bat
docker compose -f docker-compose.full.yml up -d --build
docker compose -f docker-compose.full.yml down
```

- All topics use replication factor 3. You can stop one broker
  (`docker stop aegis-redpanda-2`) and trading continues. Partitions that were led by that
  broker pause for a few seconds while a new leader is elected; nothing is lost.
- Simulate a crash with `docker kill matching-node-3a`. `docker stop` is a graceful shutdown,
  which hands its partitions over immediately.
- The agent reaches Ollama on the host through `host.docker.internal:11434`.
- Memory (measured): the 17 containers use about 2.5 GB together. The first start builds the 9
  node images (about a minute); `--build` again after `setup.bat` so they contain the new jars.
- Don't run it at the same time as `start-solo.bat`: both use the same host ports.

## 3. Several laptops on one network (physical distribution)

> **Two or three laptops:** use the scripts instead of the manual steps below. See
> [`DEVICES.md`](DEVICES.md) (`start-device-B.bat` on the Docker laptop, then
> `start-device-A.bat` on the GPU laptop and `start-device-C.bat` on a third one). The manual
> commands below remain the reference for other placements. Every node outside Device B also needs
> `--AUTH_URL=http://<Laptop 1 IP>:8083` (Node-2 signs the tokens the nodes verify).

Use a phone hotspot. University Wi-Fi usually blocks traffic between clients. When Windows
asks, allow Java and Docker through the firewall for **private** networks.

Find each laptop's IP with `ipconfig`. The examples use Laptop 1 = `192.168.43.100` and
Laptop 3 = `192.168.43.103`.

### Laptop 1: event bus, ledger, gateway, edge, market data, dashboard

1. Advertise the broker on the LAN, then start the infrastructure:
   ```bat
   set KAFKA_ADVERTISED_HOST=192.168.43.100
   docker compose up -d
   ```
2. In `nginx\nginx.conf`, point `/api/surveillance` and `/proposals` at Laptop 3
   (`http://192.168.43.103:8088` and `http://192.168.43.103:8089`), then run
   `docker compose restart nginx-api-gateway`.
3. Start the local nodes (each in its own window):
   ```bat
   java -Daegis.node=node-2-wallet      -jar account-wallet-service\target\account-wallet-service-1.0.0.jar   --SERVER_PORT=8083
   java -Daegis.node=node-1a-ingestion  -jar order-ingestion-service\target\order-ingestion-service-1.0.0.jar --SERVER_PORT=8081 --NODE_ID=node-1a
   java -Daegis.node=node-1b-ingestion  -jar order-ingestion-service\target\order-ingestion-service-1.0.0.jar --SERVER_PORT=8082 --NODE_ID=node-1b
   java -Daegis.node=node-4-market-data -jar market-data-service\target\market-data-service-1.0.0.jar         --SERVER_PORT=8087
   java -Daegis.node=node-9-client-suite -jar aegis-client-suite\target\aegis-client-suite-1.0.0.jar          --SERVER_PORT=8092 --AGENT_URL=http://192.168.43.103:8091
   ```

### Laptop 2: parallel matching cluster

```bat
java -Daegis.node=node-3a -jar matching-engine-service-1.0.0.jar --SERVER_PORT=8084 --NODE_ID=node-3a --KAFKA_SERVERS=192.168.43.100:19092 --AUTH_URL=http://192.168.43.100:8083
java -Daegis.node=node-3b -jar matching-engine-service-1.0.0.jar --SERVER_PORT=8085 --NODE_ID=node-3b --KAFKA_SERVERS=192.168.43.100:19092 --AUTH_URL=http://192.168.43.100:8083
java -Daegis.node=node-3c -jar matching-engine-service-1.0.0.jar --SERVER_PORT=8086 --NODE_ID=node-3c --KAFKA_SERVERS=192.168.43.100:19092 --AUTH_URL=http://192.168.43.100:8083
```

### Laptop 3: surveillance, governance, MCP server, AI agent (GPU laptop for Ollama)

```bat
java -Daegis.node=node-5 -jar surveillance-risk-service-1.0.0.jar      --SERVER_PORT=8088 --KAFKA_SERVERS=192.168.43.100:19092 --AUTH_URL=http://192.168.43.100:8083
java -Daegis.node=node-6 -jar enforcement-governance-service-1.0.0.jar --SERVER_PORT=8089 --KAFKA_SERVERS=192.168.43.100:19092 --AUTH_URL=http://192.168.43.100:8083
java -Daegis.node=node-7 -jar aegis-mcp-server-1.0.0.jar               --SERVER_PORT=8090 --AUTH_URL=http://192.168.43.100:8083
java -Daegis.node=node-8 -jar autonomous-secops-agent-1.0.0.jar        --SERVER_PORT=8091 --AUTH_URL=http://192.168.43.100:8083
```

The MCP server and the agent find Node-5, Node-6 and Ollama on `localhost` by default.
Override them with `--SURVEILLANCE_URL=…`, `--ENFORCEMENT_URL=…`, `--MCP_SERVER_URL=…` or
`--LLM_BASE_URL=…` if you place them differently.

Copy the jars to Laptops 2 and 3 after running `setup.bat` on Laptop 1. Each laptop only needs
a JDK 21.

---

## Configuration reference

| Variable / argument | Default | Used by |
|---|---|---|
| `SERVER_PORT` | per service (8081 to 8092) | all nodes |
| `NODE_ID` | `node-1a` / `node-3a` | ingestion, matching (consumer-group identity) |
| `KAFKA_SERVERS` | `localhost:19092` | every Kafka client |
| `KAFKA_ADVERTISED_HOST` | `localhost` | `docker-compose.yml` (Redpanda's address for other machines) |
| `SPRING_DATASOURCE_URL` | `jdbc:postgresql://localhost:5432/aegis_ledger` | wallet |
| `AUTH_URL` | `http://localhost:8083` | every node except Node-2 and Node-4: where Node-2 (sign-in, public keys) is |
| `AEGIS_TRADER_PASSWORD` | `trader-pass` | wallet (seeds the demo traders) and client suite (the bots sign in with it) |
| `AEGIS_OFFICER_PASSWORD` | `officer-pass` | wallet: the compliance officer's password |
| `AEGIS_AGENT_SECRET` | demo value | wallet and agent: the `secops-agent` identity (must match) |
| `AEGIS_MCP_SECRET` | demo value | wallet and MCP server: the `mcp-server` identity (must match) |
| `AEGIS_HUMAN_TOKEN_TTL`, `AEGIS_AGENT_TOKEN_TTL` | `PT8H`, `PT15M` | wallet: token lifetimes for people and machines |
| `SURVEILLANCE_URL`, `ENFORCEMENT_URL` | `http://localhost:8088`, `:8089` | MCP server |
| `MCP_ALLOWED_ORIGINS` | `http://localhost,http://127.0.0.1` | MCP server (browser origin check) |
| `MCP_SERVER_URL` | `http://localhost:8090` | agent |
| `LLM_KEEP_ALIVE` | `5m` | agent: how long Ollama keeps the model loaded after a request (longer than the 60 s audit interval, so audits don't reload it) |
| `LLM_BASE_URL`, `LLM_MODEL`, `LLM_ENABLED`, `LLM_THINK` | `http://localhost:11434`, `qwen3:8b`, `true`, `false` | agent (Ollama) |
| `AGENT_MODE`, `AGENT_MAX_STEPS` | `llm`, `8` | agent: `llm` lets the model choose the MCP tools, `rules` uses a fixed procedure |
| `AGENT_INTERVAL_MS` | `60000` | agent audit period |
| `GATEWAY_URL`, `AGENT_URL` | `http://localhost:8080`, `http://localhost:8091` | client suite |
| `CLUSTER_NODES` | every node on `localhost` | client suite: `id=host:port,...` probed by the cluster view (the device scripts fill in the IPs) |

Spring Boot accepts each of these as an environment variable or as a `--NAME=value` argument.
