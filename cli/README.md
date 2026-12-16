# mcmcp-cli

Auto-discovering Python Click CLI for **[MC MCP Bridge](https://github.com/yoshino-s/mc-mcp)** — control and inspect live Minecraft (`1.20.x` / `1.21.x`, Fabric / Quilt / Forge / NeoForge, Client & Dedicated Server) instances from the terminal or AI coding agents.

Because Minecraft clients and servers open, close, and restart dynamically, `mcmcp` is stateless per command and automatically discovers the active MC MCP Bridge HTTP server via:

1. Explicit flags (`--url`, `--host`, `--port`)
2. Environment variables (`MCMCP_URL`, `MCMCP_HOST`, `MCMCP_PORT`, `MCMCP_TOKEN`)
3. Runtime discovery beacons (`~/.mcmcp/instances/<pid>-<port>.json`, auto-pruning dead PIDs)
4. Nearby `config/mcmcp.json` files (including configured `authToken`)
5. Localhost port scan (`25580..25595`)

## Installation

Install globally with `uv`, `pipx`, or `pip`:

```bash
# Recommended (uv)
uv tool install mcmcp-cli

# Or with pipx
pipx install mcmcp-cli

# Or with pip
pip install mcmcp-cli
```

From source:

```bash
git clone https://github.com/yoshino-s/mc-mcp.git
cd mc-mcp
uv tool install --editable ./cli
# or: pip install -e ./cli
```

## Quick Usage

```bash
# Auto-discovery & lifecycle
mcmcp discover
mcmcp wait --in-world --timeout 120
mcmcp status
mcmcp tools --names-only

# Screenshots & GUI automation
mcmcp screenshot -o mc.png --crop-to-gui
mcmcp ui info --include-empty --screenshot gui.png
mcmcp ui hover --slot 0
mcmcp ui click --text "Confirm"
mcmcp ui drag --from-slot 0 --to-slot 8

# Universal & mod-specific tech machine diagnostics
mcmcp machine inspect
mcmcp machine mek
mcmcp machine gtceu
mcmcp machine jdt

# Applied Energistics 2 (multi-planner, plan execution, stall & pattern analysis)
mcmcp ae2 summary
mcmcp ae2 planners
mcmcp ae2 plan --target ae2:calculation_processor --amount 16 --planner auto
mcmcp ae2 execute --plan-id plan_1
mcmcp ae2 stall
mcmcp ae2 patterns --target ae2:cell_component_64k

# Refined Storage & FTB Quests
mcmcp rs summary
mcmcp ftbquests quests --status available

# Raw MCP tool call
mcmcp call mc_get_world_info
```

See the full documentation and mod JAR downloads at [github.com/yoshino-s/mc-mcp](https://github.com/yoshino-s/mc-mcp).
