---
name: minecraft-mcmcp
description: Control and inspect a live Minecraft instance (1.18.2 / 1.19.2 / 1.20.x / 1.21.x, Fabric / Forge / NeoForge / Quilt) through the auto-discovering `mcmcp` CLI backed by MC MCP Bridge. Use whenever the user wants to inspect or operate a running Minecraft client/server, take screenshots, query world/dimensions/biomes/structures/blocks/items/player/entities, search recipes by ingredient or product, inspect Java classes and threads, profile lag and analyze local reports with spark, Observable or Carpet, evaluate trusted KubeJS snippets, locate biomes or structures, control player movement/aiming/left-right clicks (with or without Shift)/item usage/opening & closing GUIs, list/view/form-inspect/edit/save ANY mod config (TOML/JSON/properties/live ModConfig), execute slash commands, inspect/control any open GUI, operate Useless Mod (无用之物) & Useless Stretcher (无用担架) machines and carried wands/staves (造化杖 / WondrousStaffItem), diagnose modded tech/magic/storage blocks (Mekanism, Thermal, Powah, GTCEu, Modern Industrialization, Immersive Engineering/沉浸工艺, Functional Storage, Astral Sorcery/星辉魔法, Industrial Foregoing/工业先锋, EnderIO, Pipez, Extended Crafting, Create, Oritech, Botania, Ars Nouveau/新生魔艺, Iron's Spells/铁魔法, Sophisticated Storage/精妙存储, Sophisticated Backpacks/精妙背包, Modular Machinery, Draconic Evolution, etc.), manage AE2 or Refined Storage (RS1/RS2) networks/auto-crafting, or track/claim FTB Quests. Resilient to dynamic Minecraft starts, stops, and restarts without relying on a persistent MCP connection.
---

# Minecraft Control via `mcmcp` (MC MCP Bridge)

Use the stateless `mcmcp` CLI instead of assuming a permanently alive MCP connection. Minecraft clients and servers launch, close, and restart dynamically; every `mcmcp` invocation auto-discovers the active MC MCP Bridge HTTP server on demand.

## 1. Auto-Discovery & Lifecycle Workflow

Always verify instance availability before running stateful gameplay or UI actions:

1. **Discover or wait for a live instance**
   ```bash
   mcmcp discover
   # If Minecraft is still launching or loading a save:
   mcmcp wait --in-world --timeout 120
   ```
   Discovery order: `--url` / `--port` -> `MCMCP_URL` / `MCMCP_PORT` -> runtime beacons (`~/.mcmcp/instances/<pid>-<port>.json`) -> nearby `config/mcmcp.json` -> localhost port scan (`25580..25595`).
2. **Check runtime capabilities & active conditional integrations**
   ```bash
   mcmcp status
   ```
   Check `in_world`, `side` (`client` vs `dedicated_server`), `allow_actions`, `allow_commands`, and `integrations` (42 integrations: `ftbquests`, `ae2`, `extendedae`, `ae2cs`, `ae2lt`, `omnisequence`, `neoecoae`, `useless_mod`, `useless_stretcher`, `justdirethings`, `refinedstorage`, `mekanism`, `thermal`, `powah`, `gtceu`, `modern_industrialization`, `immersiveengineering`, `functionalstorage`, `astralsorcery`, `industrialforegoing`, `enderio`, `pipez`, `extendedcrafting`, `create`, `oritech`, `pneumaticcraft`, `extremereactors`, `fluxnetworks`, `ars_nouveau`, `irons_spellbooks`, `botania`, `sophisticatedstorage`, `sophisticatedbackpacks`, `productivebees`, `modularmachinery`, `draconicevolution`, `curios`, `jei`, `kubejs`, `spark`, `observable`, `carpet`). Any unlisted mod automatically falls back to the 5-layer universal inspector (`mcmcp machine inspect`).
   - Only call mod-specific commands when that integration shows `enabled: true` in `mcmcp status` (or verify with `mcmcp tools --names-only`).
   - On `dedicated_server`, screenshot and client UI commands are unavailable; world, block, machine, player, inventory, and server-side mod tools still work.
3. **Handle dynamic restarts gracefully**
   - Exit code `2` (`NO_INSTANCE` / `CONNECTION_FAILED` / `TIMEOUT`): Minecraft is closed or restarting. Wait with `mcmcp wait --in-world --timeout 90` or inform the user to launch/enter a world.
   - Exit code `3` (`UNAUTHORIZED`): Pass `--token <secret>` or set `MCMCP_TOKEN` matching `config/mcmcp.json` `authToken`.
   - Use `--wait <seconds>` on any command to transparently wait for a restarting instance.

## 2. Core Command Quick Reference

### World, Dimensions, Biome/Structure Location, Blocks & Player State
```bash
mcmcp world info
mcmcp world dimensions [--filter nether]
mcmcp world locate-biome cherry_grove [-d minecraft:overworld] [--radius 6400]
mcmcp world locate-biome --list
mcmcp world locate-structure "#minecraft:village" [-d minecraft:overworld] [--radius-chunks 100] [--skip-explored]
mcmcp world locate-structure --list
mcmcp player info --raycast 8
mcmcp player entities --radius 32 --filter zombie
mcmcp block info                      # crosshair block (state, tags, NBT, capabilities)
mcmcp block info -x 10 -y 64 -z -5
mcmcp block scan -r 12 --filter furnace
```

### Inventory & Items
```bash
mcmcp item inventory --tooltips
mcmcp item info --slot mainhand
mcmcp item info --id minecraft:diamond_pickaxe
mcmcp item search "processor" --mod ae2 --limit 20
```

### Recipes
Use `--output` to find how to make an item and `--input` to find its uses. Combine filters and quote tags starting with `#`. Use `recipe get` with the exact recipe ID from search.
```bash
mcmcp recipe types [--mod gtceu] [--query macerator]
mcmcp recipe search iron --limit 10 --offset 10
mcmcp recipe search --output minecraft:iron_ingot --type minecraft:smelting
mcmcp recipe search --input '#minecraft:planks' --output minecraft:stick --details
mcmcp recipe get minecraft:stick
mcmcp recipe types --source jei --query brewing
mcmcp recipe search --source jei --input minecraft:coal
mcmcp recipe get --source jei "$RECIPE_ID"
```
The default `--source manager` includes loaded vanilla, data pack and mod recipes. A remote client may lack synchronized recipes, so prefer the server's bridge. For dynamic recipes with missing inputs or outputs, search by ID or type.

For viewer-only machines, brewing and fuel, use `--source jei` with an active JEI 19 client. Use category IDs from `recipe types --source jei` as `--type`. Keep `--source jei` when fetching details and copy the exact ID from search, including generated IDs.

### Java Diagnostics

```bash
mcmcp java runtime
mcmcp java search Grid --mod ae2 --limit 10
mcmcp java class java.lang.String --query substring
mcmcp java class --target screen --inherited --query click
mcmcp java class --target item --item-id minecraft:diamond_sword
mcmcp java class --target block_entity                   # Aim at a machine or chest
mcmcp java class --target block_entity -x 10 -y 64 -z -5
mcmcp java threads "Server thread" --stacks --max-frames 12
```

Use `java runtime` to identify live target classes. Search game or mod files by class name, then pass the fully qualified runtime name to `java class`. These tools read type metadata and thread snapshots.

### Profiling

Check the target instance for `spark`, `observable` and `carpet`. Read `mcmcp spark health` and `mcmcp spark status` first. Try `mcmcp spark analyze active --limit 5` for existing samples before resetting background history. To record a reproduction, start one timed capture, reproduce the lag, check status, then analyze the result. Local reports stay on the instance.

```bash
mcmcp spark start --duration 30 --only-ticks-over 50
mcmcp spark status
mcmcp spark analyze --limit 10
mcmcp spark reports
mcmcp spark analyze "$REPORT" --thread "Server thread"
mcmcp observable start --duration 20
mcmcp observable analyze --query hopper
mcmcp carpet start --mode entities --duration 20
mcmcp carpet analyze
```

Use `spark start --mode allocation` for allocation pressure or `--mode ticks` for spikes. Use `hot_self` to rank methods and `hot_paths` to trace callers. Distinguish waiting from game work. Use Observable to locate costly objects and Carpet's `--mode ticks` for phase costs. Control requires `allowActions` and `allowCommands`. Check status after a timeout. `spark heap` may pause the JVM.

### One-off KubeJS Scripts

Check `mcmcp status` for the `kubejs` integration and `allow_kubejs_eval`. Select the intended instance. Eval requires the JVM option `-Dmcmcp.allowKubeJsEval=true`, a loopback bind, a nonempty `authToken`, `allowActions` and `allowCommands`. Supply the matching `MCMCP_TOKEN`. Only run trusted snippets. Scripts may change game state. After a timeout, inspect the game before considering another run.

```bash
mcmcp --port 25580 kubejs eval '({ item: typeof Item, server: typeof server, level: typeof level, player: typeof player })'
mcmcp --port 25580 kubejs eval --side client --file ./inspect.js
printf '6 * 7' | mcmcp --port 25580 kubejs eval --file -
```

Snippets can use `server` on the server side, plus `level` and `player` when available. On a dedicated server, check `player` before making changes because it can refer to the first online player.

End with a primitive, plain JavaScript object or array to receive a JSON `result`. The response includes `result_type`, `elapsed_ms` and `side`. Console output stays in the KubeJS logs.

### Gameplay Controls, UI Opening & Commands
```bash
mcmcp player look -x 10.5 -y 65 -z -4.5
mcmcp player look --delta-yaw 90 --delta-pitch -15     # relative camera rotation
mcmcp player look --entity-id 42                       # aim at an entity
mcmcp player move --forward --sprint --ticks 20
mcmcp player hotbar 0
mcmcp player interact-block 10 64 -5 --face north [--button right|left] [--sneak] [--hold-ticks 1]
mcmcp player click-block [-x 10 -y 64 -z -5] --button left --sneak   # crosshair or coords, with/without Shift
mcmcp player interact-entity 42 --hand main [--sneak]
mcmcp player use --hand main --button right [--sneak] [--target air|block|entity] [-x -y -z] [--entity-id ID] [--hold-ticks 20]
mcmcp player attack [--entity-id 42 | -x 10 -y 64 -z -5] [--sneak]
mcmcp player drop --all
mcmcp ui open --type inventory                         # open inventory / pause / block / entity / item UI
mcmcp ui open --type block -x 10 -y 64 -z -5 [--sneak]
mcmcp ui open --type item --hand main
mcmcp cmd run "time set day"
mcmcp cmd run "gamerule keepInventory true" --dimension minecraft:the_nether --as-console
mcmcp cmd chat "Hello from mcmcp"
```

### Universal Mod Configs (List / Read / Form Schema / Edit & Save)
```bash
mcmcp config list [--mod MOD_ID] [--query STR] [--scope all|common|client|server|startup|config|serverconfig|defaultconfigs] [--format toml|json|properties]
mcmcp config get [FILE] [--mod MOD_ID --type common] [--raw]
mcmcp config form [FILE] [--mod MOD_ID --type common] [--section STR] [--query STR]
mcmcp config set [FILE] --path general.maxSpeed --value 64 [--backup] [--dry-run]
mcmcp config set mcmcp.json --updates '{"allowActions": true}'
```

### Screenshots & Live GUI
```bash
mcmcp screenshot -o /tmp/mc.png
mcmcp screenshot -o /tmp/gui.png --crop-to-gui
mcmcp ui info --include-empty --screenshot /tmp/gui.png
mcmcp ui hover --slot 0
mcmcp ui click --text "Start"
mcmcp ui click-slot 36 --type QUICK_MOVE
mcmcp ui drag --from-slot 0 --to-slot 8
mcmcp ui type "iron ingot" --clear --submit
mcmcp ui key ESCAPE
mcmcp ui scroll --dy -3
mcmcp ui close
```

### Universal Tech Machines & Mod Integrations (ATM10 + Universal Fallback)
```bash
mcmcp machine inspect                 # Universal 5-layer fallback (ANY mod: 6-face capabilities, auto-telemetry, structured NBT, suggested_tool)
mcmcp machine mek                     # Mekanism
mcmcp machine thermal                 # Thermal Series / CoFH
mcmcp machine powah                   # Powah!
mcmcp machine gtceu                   # GregTech CEu Modern
mcmcp machine mi                      # Modern Industrialization singleblock/multiblock/nuclear
mcmcp machine mi-scan --radius 16     # Modern Industrialization nearby machine status scan
mcmcp machine ie                      # Immersive Engineering (沉浸工艺) multiblocks, capacitors, relays
mcmcp machine ie-wires                # Immersive Engineering GlobalWireNetwork
mcmcp machine fs                      # Functional Storage Drawers & Controllers
mcmcp machine fs-controller --query iron  # Functional Storage Controller network inventory
mcmcp machine astral                  # Astral Sorcery (星辉魔法) Altars, Lightwells, Crystals, Gateways
mcmcp machine astral-progress         # Astral Sorcery player research, constellations & perks
mcmcp machine if                      # Industrial Foregoing (工业先锋) machines, addons, lasers
mcmcp machine if-mycelial             # Industrial Foregoing Mycelial Generator network
mcmcp useless machine                 # Useless Mod (无用之物) machines
mcmcp useless wand-inspect            # Useless Mod 造化杖 (EndlessBeafItem) carried wand state & 33 modes
mcmcp useless wand-config --mode time_acceleration --enabled
mcmcp useless wand-action use_on_block -x 10 -y 64 -z -5 --sneak
mcmcp stretcher machine               # Useless Stretcher (无用担架) Omniversal Myriad / Doll Display
mcmcp stretcher staff-inspect         # Useless Stretcher extended WondrousStaffItem & range fields
mcmcp stretcher staff-config --speed 64 --mode permanent --fluid-collect
mcmcp stretcher staff-action accelerate_block -x 10 -y 64 -z -5 --speed 128
mcmcp machine enderio                 # Ender IO machines & conduit bundles
mcmcp machine pipez                   # Pipez pipes, upgrades, transfer rates, filters & endpoints
mcmcp machine pipez-network           # Pipez contiguous pipe network scan (extractors & endpoints)
mcmcp machine extcraft                # Extended Crafting (3x3-9x9, Auto, Combination, Compressor, Ender/Flux)
mcmcp machine create                  # Create / 机械动力 kinetics, tanks & boilers
mcmcp machine oritech                 # Oritech / 奥瑞科技 machines, addons & accelerators
mcmcp machine pnc                     # PneumaticCraft pressure, heat & upgrades
mcmcp machine reactor                 # Extreme Reactors / Bigger Reactors
mcmcp machine flux                    # Flux Networks wireless power & stats
mcmcp machine ars                     # Ars Nouveau / 新生魔艺 source jars, relays, apparatus, rituals & turrets
mcmcp machine ars-magic               # Ars Nouveau / 新生魔艺 player mana, spellbook & glyphs
mcmcp machine irons                   # Iron's Spells 'n Spellbooks / 铁魔法 cauldron, scroll forge, inscription, anvil
mcmcp machine irons-magic             # Iron's Spells 'n Spellbooks / 铁魔法 player mana, attributes, cooldowns & spellbook
mcmcp machine botania                 # Botania / 植物魔法 mana pools, spreaders, flowers & altars
mcmcp machine sophstorage             # Sophisticated Storage / 精妙存储 chests, barrels, shulkers, controllers & upgrades
mcmcp machine sbp                     # Sophisticated Backpacks / 精妙背包 equipped/carried/placed backpacks & upgrades
mcmcp machine bees                    # Productive Bees hives, occupants, upgrades & centrifuges
mcmcp machine mm                      # Modular Machinery / 模块化机械 & Custom Machinery
mcmcp machine de                      # Draconic Evolution / 龙研 Energy Core, Reactor & Fusion
mcmcp machine jdt                     # Just Dire Things / Just Dyna Things / JDTE
mcmcp machine eae                     # ExtendedAE / ExtendedAE Plus (EAE/EAEP)
mcmcp machine ae2cs                   # AE2 Crystal Science (水晶科技)
mcmcp machine ae2lt                   # AE2 Lightning Tech (闪电科技)
mcmcp machine omni                    # OmniSequence (万象构序)
mcmcp machine neoeco                  # NeoECO ("neo eco")
mcmcp ae2 summary                     # Applied Energistics 2 (+ planners, plan, execute, stall, patterns)
mcmcp rs summary                      # Refined Storage RS1/RS2
mcmcp ftbquests quests --status available
mcmcp curios equipped
mcmcp jei state --set-filter "copper"
```

### Dynamic Escape Hatch (Any MCP Tool)
```bash
mcmcp tools --names-only
mcmcp call <mcp_tool_name> key1=value1 --args '{"key2": 123}'
```

## 3. Routing to References & Sub-Skills

Load the specialized reference or sub-skill when working deeply in a domain:

| Task / Domain | Read Reference | Or Invoke Sub-Skill |
|---|---|---|
| Full CLI <-> MCP 1:1 tool table & flags | [references/cli-reference.md](references/cli-reference.md) | — |
| Multi-instance discovery, restarts, auth, server mode | [references/discovery-lifecycle.md](references/discovery-lifecycle.md) | — |
| GUI inspection, slot layout, fluid bars, screenshots, hover/click/drag | [references/ui-control.md](references/ui-control.md) | `minecraft-mcmcp-ui` |
| Modded tech & magic machines (Mekanism, Thermal, Powah, GTCEu, EnderIO, Pipez, Create, Oritech, Botania, Modular Machinery, Draconic Evolution) | [references/tech-mods.md](references/tech-mods.md) | `minecraft-mcmcp-tech` |
| AE2 ME network, storage search, crafting simulation & submission | — | `minecraft-mcmcp-ae2` |
| Refined Storage (RS1 1.20 / RS2 1.21) storage & auto-crafting | — | `minecraft-mcmcp-rs` |
| FTB Quests chapters, task progress, quest GUI & reward claiming | — | `minecraft-mcmcp-quests` |

## 4. Operating Rules

- **Observe before acting**: Before clicking a UI element, interacting with a machine, or moving items, capture current state (`ui info`, `player info`, `machine inspect`, or `ae2 plan`).
- **Verify after acting**: Re-query state (or re-capture a cropped GUI screenshot) after mutations to confirm the game accepted the action.
- **Respect permissions**: Never assume `allow_commands` or `allow_actions` is enabled; check `mcmcp status` and surface clear errors if disabled in `config/mcmcp.json`.
- **Keep screenshots readable**: When reading an open container or machine screen, prefer `mcmcp ui info --screenshot /tmp/gui.png` (cropped to GUI by default) so you get exact slot indices, widget coordinates, fluid amounts, AND visual confirmation in one call.
