# Running AegisExchange on 1, 2 or 3 laptops

**Every laptop runs the same `setup.bat`. Only the start script differs:**

| Setup | Docker laptop | GPU laptop (runs the AI) | Third laptop | Dashboard |
|---|---|---|---|---|
| **Solo** (1 laptop) | `start-solo.bat` (everything) | – | – | `http://localhost:8092` |
| **2 laptops** | `start-device-B.bat` (first) | `start-device-A.bat` | – | `http://<B IP>:8092` |
| **3 laptops** | `start-device-B.bat` (first) | `start-device-A.bat` | `start-device-C.bat` | `http://<C IP>:8092` |

`stop.bat` stops whatever runs on that laptop. `check-cluster.bat` shows the status of every node.
Sign in as **`officer` / `officer-pass`** (compliance console) or **`trader-1` / `trader-pass`**
(trading desk).

The letters name each laptop's **job**, not a count: **A** is always the GPU laptop with the AI,
**B** always the Docker hub with the database and event bus, and **C** is the optional third
laptop. That is why A and B keep the same script and job when a third laptop joins: on the first
run, the A and B scripts ask whether there are 2 or 3 laptops.

## Solo

`start-solo.bat` starts Docker (Redpanda, PostgreSQL, Nginx gateway), all 12 Java nodes (each in
its own window) and checks Ollama for the AI agent. It ends with a status table and opens the
dashboard. Needs Docker Desktop running and, for the AI, Ollama with `qwen3:8b`.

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

## Memory: which laptop gets which role

Measured on the 16 GB laptop: each Java node uses about **120 MB** of RAM, the Docker
infrastructure about **0.3–0.5 GB**, and Ollama about **0.6 GB** with `qwen3:8b` loaded (the model
itself sits in GPU memory). Add about 3 GB for Windows.

| Setup | Laptop | Role | Runs | AegisExchange needs about |
|---|---|---|---|---|
| Solo | 16 GB with the GPU | everything | 12 nodes + Docker + Ollama | 2.5 GB |
| 2 laptops | 16 GB with the GPU | **A** | 6 nodes + Ollama | 1.3 GB |
| 2 laptops | 8 GB | **B** | 6 nodes + Docker | 1.2 GB |
| 3 laptops | 16 GB with the GPU | **A** | 5 nodes + Ollama | 1.2 GB |
| 3 laptops | 8 GB | **B** | 4 nodes + Docker | 1 GB |
| 3 laptops | 4 GB | **C** | 3 nodes | 0.4 GB |

- **A** must be the laptop with the GPU (the AI). **B** needs Docker Desktop, which is heavy on a
  4 GB laptop, so never make the 4 GB laptop B.
- On the 4 GB laptop, close the browser and open the dashboard from another laptop.
- Close Steam, chat apps and extra browser tabs before a demo: when Windows runs out of memory, a
  node dies silently at startup (`check-cluster.bat` shows it).

## Once, on each laptop

1. `git pull` on `main`.
2. Run `setup.bat`. It builds the executable jars, the same on every laptop.
   - Solo or Device A (runs the AI): answer **Y** to the `qwen3:8b` question (or run `ollama pull qwen3:8b`).
   - Solo or Device B (runs Docker): have Docker Desktop running, so `setup.bat` downloads the images.
   - Device A and C don't need Docker, and B and C don't need Ollama: `setup.bat` just notes it.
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

### Fault-isolation test with 3 laptops

Keep the console open (Node-9 runs on C: `http://<C's IP>:8092`) and watch **Cluster topology** and
the diagram in the AI panel while you stop things. Sheet 2 of
[`architecture/AegisExchange_Overview_A3.pdf`](architecture/AegisExchange_Overview_A3.pdf) shows the
same expectations, and the results measured on one laptop.

| Do this | What stops | What keeps working |
|---|---|---|
| `kill-node.bat node-1a` on B | nothing | orders flow through Node-1B on C |
| `kill-node.bat node-3c` on A | 3C's stocks for ~10 s | its partition moves to 3A or 3B, then trading goes on |
| `kill-node.bat node-7` on A | the AI's tools: the chat says so, the diagram shows Node-7 OFFLINE | trading, surveillance, approvals |
| Close laptop A | alerts, AI audits and chat, new approvals | trading, matching, settlement, quotes; approved sanctions stay active |
| Close laptop C | the web console; its stocks move from 3B in ~10 s | orders through Node-1A; the APIs, Swagger UI and MCP |
| Close laptop B | trading: the event bus, ledger and gateway live there | A and C wait and reconnect; nothing is lost |

Bring a node back with `start-node.bat <id>` on its laptop, a laptop with its start script (B first
if B was down).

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
