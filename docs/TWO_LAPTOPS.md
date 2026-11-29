# Running AegisExchange on two or three laptops

## Two laptops

| | Device A · **your laptop** (RTX 4070) | Device B · **your friend's laptop** |
|---|---|---|
| Role | AI & SecOps + redundancy | Core exchange hub |
| Runs | Ollama `qwen3:8b`, Node-5 surveillance, Node-6 governance, Node-7 MCP server, Node-8 AI agent, Node-1B ingestion, Node-3C matching | **Docker**: Redpanda event bus, PostgreSQL database, Nginx gateway (Node-0) · Node-2 wallet + sign-in, Node-1A ingestion, Node-3A + 3B matching, Node-4 market data, Node-9 dashboard |
| Needs | JDK 21, Maven or IntelliJ, Ollama with `qwen3:8b` | JDK 21, Maven or IntelliJ, **Docker Desktop** |
| Script | `start-device-A.bat` | `start-device-B.bat` |

The database, the event bus and the sign-in service (Node-2) live on Device B. Device A does not
need Docker. The diagram is sheet 4 of
[`architecture/AegisExchange_Architecture_A3.pdf`](architecture/AegisExchange_Architecture_A3.pdf).

## Three laptops

| | Device A · GPU laptop | Device B · Docker laptop | Device C · third laptop |
|---|---|---|---|
| Runs | Ollama, Node-5, 6, 7, 8, Node-3C | Docker (Redpanda, PostgreSQL, gateway), Node-2, 1A, 3A, 4 | Node-1B, Node-3B, Node-9 dashboard |
| Script | `start-device-A.bat` | `start-device-B.bat` | `start-device-C.bat` |

One matching node per laptop, and the two ingestion nodes on different laptops: unplug any laptop
and its partitions and traffic move to the others. Sheet 5 of the PDF shows it.

## Once, on each laptop

1. `git pull` on `main`.
2. Run `setup.bat`. It builds the executable jars.
   - Device A: answer **Y** to the `qwen3:8b` question (or run `ollama pull qwen3:8b`).
   - Device B: Docker Desktop must be running. Answer **N** to the model question.
   - Device C: answer **N**.
3. If your IDE (Antigravity, VS Code, IntelliJ) builds the project, run `stop.bat` and then
   `setup.bat` again before starting. IDE builds overwrite the executable jars; the start scripts
   detect it and tell you.

## Every time

1. Connect **all laptops to the same phone hotspot**. University Wi-Fi usually blocks
   laptop-to-laptop traffic.
2. Run `ipconfig` on each laptop and note its **Wireless LAN adapter Wi-Fi → IPv4 Address**.
3. **Device B first:** double-click `start-device-B.bat`.
4. **Then Device A** (`start-device-A.bat`) and, with three laptops, **Device C**
   (`start-device-C.bat`). They wait until Device B's event bus and sign-in service are reachable.
5. Each script ends with a status table of all 13 nodes. Open the dashboard from any laptop at
   `http://<Device B IP>:8092` (two laptops) or `http://<Device C IP>:8092` (three laptops), and
   sign in as **`officer` / `officer-pass`**.

On the first run each script asks **how many laptops** take part (2 or 3) and the IP addresses (it
suggests this laptop's own), and saves them in `devices.env`. Every laptop needs the same
`devices.env` lines. On a new network the script notices the change and asks again, or run it
with `-Reconfigure` from a terminal: `start-device-A.bat -Reconfigure`.

The first run also asks once for **admin rights**: it opens the needed inbound ports in the Windows
firewall, for the local network only. Accept, or the other laptops can't connect.

## Useful during the demo

| Command | What it does |
|---|---|
| `check-cluster.bat` | Status of all 13 nodes on all laptops, from any laptop |
| `kill-node.bat node-3c` | Crash one node (e.g. matching on A); its partition moves to another laptop within ~10 s, live on the dashboard |
| `start-node.bat node-3c` | Bring it back, on the laptop that runs it. It reuses that laptop's settings (`node-env.cmd`) |
| `stop.bat` | Stop everything on this laptop |

Crash tests across laptops:

- Kill Node-1A on B: orders keep flowing through Node-1B on the other laptop.
- Kill Node-3C on A: the other matching nodes take over its partition (watch **Partition
  ownership**: rebalancing → REBUILD → LIVE).
- Close Device A entirely: trading continues. Only surveillance, governance and the AI stop.
- Kill Node-2 on B: signed-in users stay signed in and the other nodes keep verifying their tokens
  (they cached Node-2's public key); only new sign-ins and the wallet wait for its restart.

## Restarting

Stop **all** laptops (`stop.bat`), then start **B first**, then the others. Device B starts a fresh
exchange each time (new topics, database and token-signing key), so the nodes on the other laptops
must restart with it, and everybody signs in again.

## Troubleshooting

| Symptom | Fix |
|---|---|
| A or C waits forever for "Redpanda on Device B" | B not started yet, different networks, or B's firewall prompt was declined: rerun `start-device-B.bat` and accept |
| Status table shows another laptop DOWN | Firewall on that laptop, or its IP changed: run its script with `-Reconfigure` |
| Dashboard says "Your session ended" | Device B was restarted (new signing key): sign in again |
| AI audit fails with "cannot authenticate" | Node-2 on Device B is not reachable from Device A (port 8083): check B's firewall rule |
| "port 8081 is used by node" | Another dev server (e.g. Expo) uses the port: stop it |
| "not an executable Spring Boot jar" | An IDE rebuilt the jars: `stop.bat`, then `setup.bat` |
| AI audit says `mode: RULES` | Ollama not running or `qwen3:8b` missing on Device A |
