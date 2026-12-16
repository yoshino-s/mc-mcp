# Discovery, Dynamic Lifecycle & Multi-Instance Handling

Because Minecraft clients and dedicated servers start, stop, crash, and restart independently of the AI agent session, `mcmcp` does **not** hold a persistent socket or MCP session.

## How Auto-Discovery Works

When you run any `mcmcp` command without `--url`/`--port`, the CLI collects candidate endpoints from 5 layers and probes `/health` concurrently:

1. **CLI flags**: `--url http://host:port` or `--host` + `--port` (if given, skips scanning).
2. **Environment variables**: `MCMCP_URL`, `MCMCP_HOST`, `MCMCP_PORT`, `MCMCP_TOKEN`.
3. **Runtime Beacons**: `~/.mcmcp/instances/<pid>-<port>.json`.
   - Written automatically by MC MCP Bridge on server start (`McpBridgeRuntime.start()`).
   - Deleted on graceful shutdown and `deleteOnExit`.
   - Stale beacons (where `<pid>` is no longer alive) are pruned automatically by `mcmcp`.
4. **Local `config/mcmcp.json` files**: Checked in `./config/mcmcp.json`, `./run/config/mcmcp.json`, `./.minecraft/config/mcmcp.json`, parent dir, and immediate child game directories. Also auto-reads `authToken` when present.
5. **Localhost Port Scan**: Fast TCP check + `/health` probe on `127.0.0.1:25580..25595`.

### Ranking When Multiple Instances Exist

When multiple Minecraft instances are running (e.g., a dedicated server + a client, or two modpack clients), `mcmcp` sorts live instances by:
1. Explicit flag / env var > beacon > config / port-scan
2. `in_world == true` preferred over title screen
3. `side == "client"` preferred over `dedicated_server`
4. Lowest port number

To target a specific instance when multiple are running:
```bash
mcmcp discover
# Pick the desired URL or port:
mcmcp --port 25581 status
# Or export for the shell session:
export MCMCP_PORT=25581
```

## Handling Game Restarts & World Loading

- **Launching Minecraft from scratch**:
  ```bash
  mcmcp wait --timeout 180              # waits until HTTP server comes up (title screen)
  mcmcp wait --in-world --timeout 180   # waits until a world/save is loaded
  ```
- **Single-command auto-wait**:
  ```bash
  mcmcp --wait 30 player info
  ```
- **Connection dropped mid-task**: If a command exits with code `2` (`CONNECTION_FAILED` / `NO_INSTANCE`), re-run `mcmcp discover` or `mcmcp wait --in-world`. `McMcpClient` also performs one automatic re-discovery attempt on transient connection errors when not pinned to `--url`/`--port`.

## Server Configuration (`config/mcmcp.json`)

```json
{
  "enabled": true,
  "host": "127.0.0.1",
  "port": 25580,
  "authToken": "",
  "allowActions": true,
  "allowCommands": true,
  "maxScanRadius": 32,
  "defaultScreenshotMaxWidth": 1280,
  "defaultScreenshotMaxHeight": 720
}
```

JVM property overrides (useful when launching multiple instances):
`-Dmcmcp.port=25581 -Dmcmcp.host=127.0.0.1 -Dmcmcp.authToken=secret -Dmcmcp.allowCommands=true`
