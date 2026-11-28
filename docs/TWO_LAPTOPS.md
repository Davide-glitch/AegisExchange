# Running AegisExchange on two laptops

| | Device A · **your laptop** (RTX 4070) | Device B · **your friend's laptop** |
|---|---|---|
| Role | AI & SecOps + redundancy | Core exchange hub |
| Runs | Ollama `qwen3:8b`, Node-5 surveillance, Node-6 governance, Node-7 MCP server, Node-8 AI agent, Node-1B ingestion, Node-3C matching | **Docker**: Redpanda event bus, PostgreSQL database, Nginx gateway (Node-0) · Node-2 wallet, Node-1A ingestion, Node-3A + 3B matching, Node-4 market data, Node-9 dashboard |
| Needs | JDK 21, Maven or IntelliJ, Ollama with `qwen3:8b` | JDK 21, Maven or IntelliJ, **Docker Desktop** |
| Script | `start-device-A.bat` | `start-device-B.bat` |

The database and the event bus live on Device B, inside Docker. Device A does not need Docker.
The diagram is sheet 4 of [`architecture/AegisExchange_Architecture_A3.pdf`](architecture/AegisExchange_Architecture_A3.pdf).

## Once, on each laptop

1. `git pull` on `main`.
2. Run `setup.bat`. It builds the executable jars.
   - Device A: answer **Y** to the `qwen3:8b` question (or run `ollama pull qwen3:8b`).
   - Device B: Docker Desktop must be running. Answer **N** to the model question.
3. If your IDE (Antigravity, VS Code, IntelliJ) builds the project, run `stop.bat` and then
   `setup.bat` again before starting. IDE builds overwrite the executable jars; the start scripts
   detect it and tell you.

## Every time

1. Connect **both laptops to the same phone hotspot**. University Wi-Fi usually blocks
   laptop-to-laptop traffic.
2. Run `ipconfig` on both laptops and note each **Wireless LAN adapter Wi-Fi → IPv4 Address**.
3. **Device B first:** double-click `start-device-B.bat`.
4. **Then Device A:** double-click `start-device-A.bat`. It waits until Device B's event bus is
   reachable.
5. Both scripts end with a status table of all 13 nodes. Open the dashboard from either laptop at
   `http://<Device B IP>:8092`.

On the first run each script asks for both IP addresses (it suggests this laptop's own) and saves
them in `devices.env`. On a new network it notices the change and asks again, or run it with
`-Reconfigure` from a terminal: `start-device-A.bat -Reconfigure`.

The first run also asks once for **admin rights**: it opens the needed inbound ports in the Windows
firewall, for the local network only. Accept, or the other laptop can't connect.

## Useful during the demo

| Command | What it does |
|---|---|
| `check-cluster.bat` | Status of all 13 nodes on both laptops, from either laptop |
| `kill-node.bat node-3c` | Crash one node (e.g. matching on A); its partition moves to B within ~10 s |
| `start-node.bat node-3c` | Bring it back. On Device A, first `set KAFKA_SERVERS=<Device B IP>:19092` |
| `stop.bat` | Stop everything on this laptop |

Crash tests across laptops:

- Kill Node-1A on B: orders keep flowing through Node-1B on A.
- Kill Node-3C on A: B's matching nodes take over its partition.
- Close Device A entirely: trading continues on B. Only surveillance, governance and the AI stop.

## Restarting

Stop **both** laptops (`stop.bat`), then start **B, then A** again. Device B starts a fresh
exchange each time (new topics and database), so Device A's nodes must restart with it.

## Troubleshooting

| Symptom | Fix |
|---|---|
| A waits forever for "Redpanda on Device B" | B not started yet, different networks, or B's firewall prompt was declined: rerun `start-device-B.bat` and accept |
| Status table shows the other laptop DOWN | Firewall on that laptop, or its IP changed: run its script with `-Reconfigure` |
| "port 8081 is used by node" | Another dev server (e.g. Expo) uses the port: stop it |
| "not an executable Spring Boot jar" | An IDE rebuilt the jars: `stop.bat`, then `setup.bat` |
| AI audit says `mode: RULES` | Ollama not running or `qwen3:8b` missing on Device A |
