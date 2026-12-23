# mcmcp-cli

Auto-discovering Python Click CLI for **[MC MCP Bridge](https://github.com/yoshino-s/mc-mcp)** — control and inspect live Minecraft (`1.18.2` / `1.19.2` / `1.20.x` / `1.21.x`, Fabric / Quilt / Forge / NeoForge, Client & Dedicated Server) instances from the terminal or AI coding agents.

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

# Loaded vanilla, data pack and mod recipes
mcmcp recipe types
mcmcp recipe search iron --mod minecraft --limit 10 --offset 10
mcmcp recipe search --output minecraft:iron_ingot --type minecraft:smelting
mcmcp recipe search --input '#minecraft:planks' --output minecraft:stick --details
mcmcp recipe get minecraft:stick

# Viewer-only categories on a client running JEI 19
mcmcp recipe types --source jei --query brewing
mcmcp recipe search --source jei --input minecraft:coal
mcmcp recipe get --source jei "$RECIPE_ID"  # Use the ID from the JEI search

# Read-only Java diagnostics
mcmcp java runtime
mcmcp java search Grid --mod ae2 --limit 10
mcmcp java class java.lang.String --query substring
mcmcp java class --target screen --inherited
mcmcp java class --target item --item-id minecraft:diamond_sword
mcmcp java class --target block_entity                   # Aim at a machine or chest
mcmcp java class --target block_entity -x 10 -y 64 -z -5
mcmcp java threads "Server thread" --stacks --max-frames 12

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

### Performance profiling

Run `mcmcp status` to check which of `spark`, `observable` and `carpet` are enabled. If several instances are running, use the same `--port` on every command. Starting, stopping or canceling a capture and taking a heap summary require `allowActions` and `allowCommands`. The bridge keeps results local and does not upload them.

#### spark

Use `spark health` to check ticks per second (TPS), milliseconds per tick (MSPT), CPU load, heap usage and GC totals where available. Inspect the running sampler before starting a new one. Execution and allocation captures pause automatic background sampling and reset its history when it resumes. An existing manual capture is left alone.

```bash
mcmcp spark health
mcmcp spark status
mcmcp spark analyze active --limit 5   # When a sampler is running

mcmcp spark start --duration 30        # Reproduce the slowdown during these 30 seconds
mcmcp spark status
mcmcp spark analyze                    # Run after completion
mcmcp spark analyze --thread Server --query tick --limit 20
mcmcp spark reports
mcmcp spark analyze "$REPORT_NAME"    # File name from reports, without a path
```

`start` returns immediately. Use `spark stop` to finish early or `spark cancel` to discard the current bridge capture. If a request times out, check `spark status` before retrying. An active sampler may only expose completed windows. To reopen a saved `.sparkprofile` or `.sparkheap`, pass its name from `spark reports`. The file must be in spark's local directory and at most 32 MiB.

Choose one capture at a time. Duration is in seconds. The execution interval is in milliseconds and the allocation interval is in bytes.

```bash
# Profile the client render thread
mcmcp spark start --thread 'Render thread' --interval 4

# Include all threads, grouped by pool
mcmcp spark start --thread '*' --grouping pool

# Sample execution during slow server ticks
mcmcp spark start --only-ticks-over 75

# Track tick durations and read the latest in-memory tick report once complete
mcmcp spark start --mode ticks --only-ticks-over 50
mcmcp spark analyze ticks

# Sample allocations on platforms supporting the native sampler
mcmcp spark start --mode allocation --interval 524287

# Capture a heap summary. Garbage collection may briefly pause the game.
mcmcp spark heap --query ItemStack --limit 10
```

Start with `hot_self` to see where execution or allocation samples landed. Use `hot_inclusive` to find methods with costly callees, `hot_paths` to identify call chains and `sources` to check spark's attribution. Percentages refer to the selected threads before the keyword filter. Execution is measured in milliseconds, allocation in bytes. Heap results rank classes by bytes.

In ticks mode, `spark analyze active` returns an interim summary. Compare the offsets of the longest ticks with `gc_events` when `gc_monitor` is available. These are GC durations and can include concurrent work. Overlap alone does not establish the cause of a slow tick.

#### Observable and Carpet

Use Observable to find expensive entities and block entities. Carpet can measure server tick phases or entity costs. For either mod, use `status` to check progress, `stop` to finish early or `cancel` to discard a capture. Run `analyze` after completion.

```bash
mcmcp observable start --duration 20
mcmcp observable status
mcmcp observable analyze --query hopper --limit 5

mcmcp carpet start --mode ticks --duration 15
mcmcp carpet status
mcmcp carpet analyze

mcmcp carpet start --mode entities --duration 15
mcmcp carpet analyze --limit 10
```

### Trusted KubeJS snippets

For a local KubeJS instance, set a nonempty `authToken` in `config/mcmcp.json`, bind to `127.0.0.1`, enable `allowActions` and `allowCommands`, and start the game with the JVM argument `-Dmcmcp.allowKubeJsEval=true`. Supply the matching `MCMCP_TOKEN` to the CLI.

```bash
mcmcp --port 25580 kubejs eval '({ item: typeof Item, server: typeof server, level: typeof level, player: typeof player })'
mcmcp --port 25580 kubejs eval --side client --file ./inspect.js
printf '6 * 7' | mcmcp --port 25580 kubejs eval --file -
```

Snippets can use `server` on the server side, plus `level` and `player` when available. On a dedicated server, check `player` before making changes because it can refer to the first online player.

Check `mcmcp status` for `allow_kubejs_eval` and the `kubejs` integration. Supply one script inline or via a UTF-8 file or stdin. The default side is `server`. The last expression supplies `result`. Console output goes to KubeJS logs. Run only trusted, short snippets. Scripts may change game state and keep running after a timeout. The CLI does not retry an evaluation.

See the full documentation and mod JAR downloads at [github.com/yoshino-s/mc-mcp](https://github.com/yoshino-s/mc-mcp).
