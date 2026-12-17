<p align="center">
  <img src="assets/logo.png" alt="MC MCP Bridge Logo" width="144" />
</p>

# MC MCP Bridge (`mc-mcp`)

[![CI](https://github.com/yoshino-s/mc-mcp/actions/workflows/ci.yml/badge.svg)](https://github.com/yoshino-s/mc-mcp/actions/workflows/ci.yml)
[![Release](https://img.shields.io/github/v/release/yoshino-s/mc-mcp?include_prereleases)](https://github.com/yoshino-s/mc-mcp/releases)
[![Modrinth](https://img.shields.io/badge/Modrinth-mc--mcp-1BD96A?logo=modrinth&logoColor=white)](https://modrinth.com/mod/mc-mcp)
[![PyPI](https://img.shields.io/badge/PyPI-mcmcp--cli-3775A9?logo=pypi&logoColor=white)](https://pypi.org/project/mcmcp-cli/)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

A cross-loader, cross-version Minecraft mod + stateless auto-discovering CLI (`mcmcp`) + Agent Skills suite that embeds a lightweight **Model Context Protocol (MCP) Streamable HTTP server** directly inside Minecraft (**Client & Dedicated Server**).

Designed for AI coding agents (Claude Code, Codex, OpenCode, Cursor, etc.) and players/modpack developers to inspect, diagnose, screenshot, and operate live modded Minecraft instances without brittle persistent connections.

---

## Highlights

- **Cross-Version & Cross-Loader**: Single codebase shipping 4 release JARs covering **MC 1.21.x** (Fabric / Quilt / NeoForge) and **MC 1.20.x** (Fabric / Quilt / Forge).
- **Client & Dedicated Server Safe**: Client-only classes (`Minecraft`, `Screen`, `NativeImage`) are strictly isolated so the exact same JAR runs on both clients and dedicated servers.
- **Zero Hard Mod Dependencies**: **38 optional reflection-based deep mod integrations (72 tools)** dynamically activate only when each target mod is present; **any unlisted mod** automatically falls back to a **5-layer universal telemetry engine** (6-face capabilities, Energy/Fluid/Chemical/Item handlers, safe reflected getters, structured NBT summary, and deep-tool hints).
- **Universal Mod Config Management**: List, inspect, view as structured form schemas (sections, types, defaults, min/max ranges, enums, comments, restart hints), validate, edit, and save live NeoForge/Forge `ModConfig`s and disk config files (`TOML`, `JSON/JSON5`, `properties/cfg/ini`) while preserving comments (`mc_config_list`, `mc_config_get`, `mc_config_form`, `mc_config_set`).
- **Full Player & World Interaction Control**: Smooth movement, absolute/relative/entity/coordinate camera aiming, opening/closing UIs (`inventory`, `pause`, `block`, `entity`, `item`), left/right clicking machines/blocks (with or without Shift/sneak, crosshair or coords, single-click or hold), and left/right using items against air, blocks, or entities (`mc_player_move`, `mc_player_look`, `mc_click_block`, `mc_interact_block`, `mc_interact_entity`, `mc_use_item`, `mc_attack`, `mc_ui_open`, `mc_ui_close`).
- **World Exploration & Server Command Execution**: List all loaded/registered dimensions (`mc_list_dimensions`), locate biomes and structures by ID, `#tag`, or fuzzy substring across any dimension (`mc_locate_biome`, `mc_locate_structure`), and execute slash commands with server output capture, return status, and dimension/coordinate/console context (`mc_execute_command`).
- **Deep AE2 Ecosystem & Multi-Planner Support**: Full AE2 network inspection, **multi-planner crafting simulation** (`auto`, Vanilla `ae2`, **Thunderbolt / 闪电科技**, **OmniSequence / 万象构序**, **NeoECO / "neo eco"**), cached `plan_id` execution, **root-cause stall analysis (卡壳分析)**, and **pattern/DAG/cycle analysis (样板分析)**.
- **Human-Aligned GUI Inspection & Control**: Full GUI snapshots across Vanilla, LDLib/GTCEu ModularUI, Mekanism, Thermal/CoFH, AE2, and FTB Library (widget bounds, tooltips, fluid tanks, progress bars, classified slots, cropped GUI PNG screenshots) plus real cursor hover/click/drag/type/key actions.
- **Stateless Auto-Discovering CLI (`mcmcp`)**: Resilient to dynamic Minecraft starts, stops, and restarts via `~/.mcmcp/instances/*.json` discovery beacons, `config/mcmcp.json` lookup, and localhost port probing.
- **Ready-to-Use Agent Skills**: 6 modular Agent Skills (`minecraft-mcmcp` + 5 specialized sub-skills) installable in one command.

---

## Compatibility Matrix

| Release JAR | Minecraft | Mod Loaders | Java | Hard Dependencies |
|---|---|---|---|---|
| `mc-mcp-bridge-<ver>-1.21.1-neoforge.jar` | `1.21.x` (`>=1.21 <1.22`) | NeoForge | Java 21+ | NeoForge `>=21.0` |
| `mc-mcp-bridge-<ver>-1.21.1-fabric.jar` | `1.21.x` (`>=1.21 <1.22`) | Fabric / Quilt | Java 21+ | `fabricloader` only (no Fabric API required) |
| `mc-mcp-bridge-<ver>-1.20.1-forge.jar` | `1.20.x` (`>=1.20 <1.21`) | Forge | Java 17+ | Forge `>=46` |
| `mc-mcp-bridge-<ver>-1.20.1-fabric.jar` | `1.20.x` (`>=1.20 <1.21`) | Fabric / Quilt | Java 17+ | `fabricloader` only (no Fabric API required) |

---

## Installation

### 1. Install the Minecraft Mod

Download the matching JAR for your Minecraft version and loader from **[GitHub Releases](https://github.com/yoshino-s/mc-mcp/releases)** (or Modrinth / CurseForge once published), then place it into your instance's `mods/` directory:

- **Client**: `<minecraft-instance>/mods/mc-mcp-bridge-*.jar`
- **Dedicated Server**: `<server-root>/mods/mc-mcp-bridge-*.jar`

Launch Minecraft. The embedded MCP HTTP server starts automatically on `http://127.0.0.1:25580/mcp` (or the next free port) and writes a discovery beacon to `~/.mcmcp/instances/<pid>-<port>.json`.

Verify it is live:

```bash
curl http://127.0.0.1:25580/health
```

### 2. Install the `mcmcp` CLI (Python 3.10+)

Install from PyPI (recommended):

```bash
# Using uv (recommended)
uv tool install mcmcp-cli

# Or using pipx
pipx install mcmcp-cli

# Or using pip
pip install mcmcp-cli
```

Or install from source:

```bash
git clone https://github.com/yoshino-s/mc-mcp.git
cd mc-mcp
uv tool install --editable ./cli
# or: pip install -e ./cli
```

Verify the CLI:

```bash
mcmcp --help
mcmcp discover
mcmcp status
```

### 3. Install Agent Skills (OpenCode / Claude Code / Codex / Cursor)

The `skills/` directory contains 6 companion Agent Skills (`minecraft-mcmcp`, `minecraft-mcmcp-ae2`, `minecraft-mcmcp-tech`, `minecraft-mcmcp-ui`, `minecraft-mcmcp-rs`, `minecraft-mcmcp-quests`).

#### Option A: From a cloned repository (recommended — stays synced via symlinks)

```bash
git clone https://github.com/yoshino-s/mc-mcp.git
cd mc-mcp
./install-skills.sh                       # Default: ~/.agents/skills/
# Or specify a custom skills directory:
./install-skills.sh ~/.claude/skills      # Claude Code
./install-skills.sh ~/.codex/skills       # Codex
```

#### Option B: From a GitHub Release archive

Download `mc-mcp-skills-<version>.tar.gz` from [GitHub Releases](https://github.com/yoshino-s/mc-mcp/releases), extract it, and run `./install-skills.sh`:

```bash
tar -xzf mc-mcp-skills-*.tar.gz
./install-skills.sh
```

### 4. Direct MCP Client Connection (Optional)

If your MCP host supports **Streamable HTTP** directly (without going through the `mcmcp` CLI), point it to `http://127.0.0.1:25580/mcp`:

```json
{
  "mcpServers": {
    "minecraft": {
      "url": "http://127.0.0.1:25580/mcp"
    }
  }
}
```

If `authToken` is configured in `config/mcmcp.json`, pass `Authorization: Bearer <token>`.

> **Tip**: Because Minecraft clients and servers open/close dynamically and may switch ports when multiple instances run, using the **`mcmcp` CLI + Agent Skills** is generally more resilient than a static MCP URL.

---

## Configuration

On first startup, the mod generates `config/mcmcp.json`:

```json
{
  "enabled": true,
  "host": "127.0.0.1",
  "port": 25580,
  "authToken": "",
  "allowActions": true,
  "allowCommands": true,
  "commandPermissionLevel": 4,
  "maxScanRadius": 32,
  "maxScreenshotWidth": 1920,
  "maxScreenshotHeight": 1080
}
```

- **Environment overrides**: `MCMCP_HOST`, `MCMCP_PORT`, `MCMCP_TOKEN`, `MCMCP_ENABLED`, `MCMCP_ALLOW_ACTIONS`, `MCMCP_ALLOW_COMMANDS`.
- **Auto-port fallback**: If port `25580` is already in use by another Minecraft instance, the server automatically binds to the next free port (`25581..25595`) and advertises it in `~/.mcmcp/instances/<pid>-<port>.json`.
- **Security**: Defaults to loopback (`127.0.0.1`). If you bind to `0.0.0.0` on a dedicated server, always set a strong `authToken` and restrict firewall access.

---

## CLI Quick Reference (`mcmcp`)

Global flags go **before** the subcommand:

```bash
mcmcp [--url URL] [--host HOST] [--port PORT] [--token TOKEN] [--timeout SEC] [--wait SEC] [--compact] <command> ...
```

### Discovery & Lifecycle

```bash
mcmcp discover                                  # List all live MC instances
mcmcp wait --in-world --timeout 120             # Block until MC launches & enters a world
mcmcp status                                    # Version, loader, side, world, active integrations
mcmcp tools --names-only                        # List all active MCP tools on this instance
mcmcp call mc_get_world_info                    # Raw JSON-RPC tool invocation
```

### World, Dimensions, Biome/Structure Location, Player, Blocks, Entities & Commands

```bash
mcmcp world info
mcmcp world dimensions                          # List all loaded vanilla + modded dimensions
mcmcp world locate-biome cherry_grove           # Locate biome by ID, #tag, or substring
mcmcp world locate-biome --list                 # List all registered biome IDs
mcmcp world locate-structure "#minecraft:village" --radius-chunks 100
mcmcp world locate-structure ancient_city -d minecraft:overworld
mcmcp block info -x 10 -y 64 -z -20
mcmcp block scan --filter chest --radius 16
mcmcp player info
mcmcp item inventory
mcmcp player entities --radius 24
mcmcp cmd run "time set day"
mcmcp cmd run "gamerule keepInventory true" --dimension minecraft:the_nether --as-console
```

### Player Controls, UI Opening & Universal Mod Configs

```bash
# Movement, aiming (absolute / relative / coords / entity), left/right click (with/without Shift)
mcmcp player move --forward --sprint --ticks 20
mcmcp player look --delta-yaw 90 --delta-pitch -15
mcmcp player look --entity-id 42
mcmcp player click-block -x 10 -y 64 -z -20 --button right --sneak
mcmcp player click-block --button left --hold-ticks 20
mcmcp player use --button right --sneak --target block -x 10 -y 64 -z -20
mcmcp player use --button right --target air --hand off --hold-ticks 30
mcmcp player interact-entity 42 --sneak
mcmcp player attack -x 10 -y 64 -z -20 --sneak

# Open & close UIs + Human-Aligned GUI Control
mcmcp ui open --type inventory
mcmcp ui open --type block -x 10 -y 64 -z -20
mcmcp ui open --type item --hand main
mcmcp ui close
mcmcp screenshot -o screen.png --crop-to-gui
mcmcp ui info --include-empty --screenshot gui.png
mcmcp ui hover --slot 0
mcmcp ui click --text "Confirm"
mcmcp ui click --slot 5 --button right
mcmcp ui drag --from-slot 0 --to-slot 8
mcmcp ui type "iron ingot"
mcmcp ui key ESCAPE

# Universal Mod Configs (list / get / form schema / edit & save)
mcmcp config list --scope common --format toml
mcmcp config get --mod useless_mod --type common
mcmcp config form useless_mod-common.toml --section general
mcmcp config set useless_mod-common.toml --path general.maxSpeed --value 64 --dry-run
mcmcp config set mcmcp.json --updates '{"allowActions": true, "maxScanRadius": 48}' --backup
```

### Universal & Mod-Specific Machine, Magic, Storage & Wand Diagnostics

```bash
mcmcp machine inspect                           # Universal 5-layer probe (open GUI, crosshair, or -x -y -z)
mcmcp machine mek                               # Mekanism
mcmcp machine thermal                           # Thermal Series / CoFH
mcmcp machine powah                             # Powah!
mcmcp machine gtceu                             # GregTech CEu Modern
mcmcp machine mi                                # Modern Industrialization (singleblock/multiblock/nuclear)
mcmcp machine mi-scan --radius 16               # Modern Industrialization (nearby machine status scan)
mcmcp machine ie                                # Immersive Engineering (沉浸工艺: multiblocks, capacitors, relays)
mcmcp machine ie-wires                          # Immersive Engineering (GlobalWireNetwork inspection)
mcmcp machine fs                                # Functional Storage (Drawers, Compacting, Fluid, Ender, Controller)
mcmcp machine fs-controller --query iron        # Functional Storage (Controller network aggregated inventory)
mcmcp machine astral                            # Astral Sorcery (星辉魔法: Altar, Lightwell, Crystal, Gateway)
mcmcp machine astral-progress                   # Astral Sorcery (Player research, constellations & perks)
mcmcp machine if                                # Industrial Foregoing (工业先锋: machines, addons, lasers, fluids)
mcmcp machine if-mycelial                       # Industrial Foregoing (Mycelial Generator network status)
mcmcp machine jdt                               # Just Dire Things / Just Dyna Things / JDTE
mcmcp machine create                            # Create (机械动力)
mcmcp machine enderio                           # Ender IO
mcmcp machine pipez                             # Pipez (single pipe, rates, filters & endpoints)
mcmcp machine pipez-network                     # Pipez (scan contiguous pipe network)
mcmcp machine extcraft                          # Extended Crafting (3x3-9x9, Auto, Combination, Compressor, Ender/Flux)
mcmcp machine oritech                           # Oritech (奥瑞科技)
mcmcp machine pnc                               # PneumaticCraft
mcmcp machine reactor                           # Extreme / Bigger Reactors
mcmcp machine flux                              # Flux Networks
mcmcp machine ars                               # Ars Nouveau (新生魔艺: Source, Relays, Apparatus, Rituals, Turrets)
mcmcp machine ars-magic                         # Ars Nouveau (新生魔艺: Player Mana, Spellbook & Glyphs)
mcmcp machine irons                             # Iron's Spells 'n Spellbooks (铁魔法: Cauldron, Scroll Forge, Inscription, Anvil)
mcmcp machine irons-magic                       # Iron's Spells 'n Spellbooks (铁魔法: Player Mana, Cooldowns, Spellbook & Scrolls)
mcmcp machine botania                           # Botania (植物魔法)
mcmcp machine sophstorage                       # Sophisticated Storage (精妙存储: Chests, Barrels, Shulkers, Controllers, Upgrades)
mcmcp machine sbp                               # Sophisticated Backpacks ([SBP] 精妙背包: Equipped/Carried/Placed Backpacks & Upgrades)
mcmcp machine bees                              # Productive Bees
mcmcp machine mm                                # Modular Machinery / Custom Machinery
mcmcp machine de                                # Draconic Evolution (龙研)

# Useless Mod (无用之物) & Useless Stretcher (无用担架) Machines + Carried Wand/Staff
mcmcp useless machine
mcmcp useless wand-inspect
mcmcp useless wand-config --mode time_acceleration --enabled --enchant fortune
mcmcp useless wand-action use_on_block -x 10 -y 64 -z -20 --sneak
mcmcp stretcher machine
mcmcp stretcher staff-inspect
mcmcp stretcher staff-config --speed 64 --mode permanent --fluid-collect
mcmcp stretcher staff-action accelerate_block -x 10 -y 64 -z -20 --speed 128
```

### Applied Energistics 2 (AE2) & Ecosystem Addons

```bash
# Network summary, storage, craftables, CPUs & available planners
mcmcp ae2 summary
mcmcp ae2 storage --search "processor" --limit 50
mcmcp ae2 craftables --search "circuit"
mcmcp ae2 cpus
mcmcp ae2 planners

# Multi-planner simulation (returns cached plan_id) & direct execution
mcmcp ae2 plan --target ae2:calculation_processor --amount 64 --planner auto
mcmcp ae2 plan --target gtceu:iv_circuit --amount 16 --planner thunderbolt:cp_sat
mcmcp ae2 plan --target ae2:cell_component_64k --amount 4 --planner omnisequence
mcmcp ae2 plan --target minecraft:diamond --amount 32 --planner neoeco --cycle-planning
mcmcp ae2 execute --plan-id plan_1 --cpu-name "CPU-64k"

# Submit, confirm open CraftConfirmMenu, or cancel jobs
mcmcp ae2 submit --action submit --target ae2:logic_processor --amount 16 --planner ae2
mcmcp ae2 submit --action start_open_plan
mcmcp ae2 submit --action cancel_cpu --cpu-index 0
mcmcp ae2 submit --action cancel_all

# Stall root-cause analysis (卡壳分析) & pattern/DAG/cycle analysis (样板分析)
mcmcp ae2 stall
mcmcp ae2 stall --cpu-name "Main"
mcmcp ae2 patterns
mcmcp ae2 patterns --target ae2:cell_component_64k --max-depth 12

# AE2 Ecosystem Addons
mcmcp ae2 eae-scan          && mcmcp machine eae      # ExtendedAE / ExtendedAE Plus (EAE/EAEP)
mcmcp machine ae2cs                                   # AE2 Crystal Science (水晶科技)
mcmcp ae2 ae2lt-overview    && mcmcp machine ae2lt    # AE2 Lightning Tech / Thunderbolt (闪电科技)
mcmcp ae2 omni-overview     && mcmcp machine omni     # OmniSequence: Transfinite (万象构序)
mcmcp ae2 neoeco-overview   && mcmcp machine neoeco   # NeoECO AE Extension ("neo eco")
```

### Refined Storage & FTB Quests

```bash
mcmcp rs summary
mcmcp rs storage --search "quartz"
mcmcp rs submit --target minecraft:iron_ingot --amount 32

mcmcp ftbquests chapters
mcmcp ftbquests quests --status available
mcmcp ftbquests claim
```

---

## MCP Tool Architecture (112 Tools Total)

### 40 Core Tools (Always Available)

| Category | Tools |
|---|---|
| **Introspection & Discovery** | `mc_get_capabilities`, `mc_list_mods`, `mc_get_world_info`, `mc_list_dimensions` |
| **World Location** | `mc_locate_biome`, `mc_locate_structure` |
| **Blocks & Machines** | `mc_get_block_info`, `mc_scan_blocks`, `mc_inspect_machine` |
| **Items & Inventory** | `mc_get_inventory`, `mc_get_item_info`, `mc_search_items` |
| **Player & Entities** | `mc_get_player_info`, `mc_get_nearby_entities` |
| **Gameplay Actions** | `mc_player_look`, `mc_player_move`, `mc_select_hotbar`, `mc_interact_block`, `mc_click_block`, `mc_interact_entity`, `mc_use_item`, `mc_attack`, `mc_drop_item` |
| **Commands & Chat** | `mc_execute_command`, `mc_send_chat` |
| **Screenshots & GUI Control** | `mc_take_screenshot`, `mc_get_ui_info`, `mc_ui_open`, `mc_ui_click`, `mc_ui_hover`, `mc_ui_drag`, `mc_ui_click_slot`, `mc_ui_type_text`, `mc_ui_key_press`, `mc_ui_scroll`, `mc_ui_close` |
| **Universal Mod Configs** | `mc_config_list`, `mc_config_get`, `mc_config_form`, `mc_config_set` |

### 72 Conditional Mod Integration Tools (38 Integrations, Zero Hard Dependencies)

| Mod / Ecosystem | Mod ID(s) | MCP Tools |
|---|---|---|
| **Applied Energistics 2** | `ae2` | `ae2_get_network_summary`, `ae2_list_storage`, `ae2_list_craftables`, `ae2_get_crafting_cpus`, `ae2_list_planners`, `ae2_plan_crafting`, `ae2_submit_crafting`, `ae2_analyze_stall`, `ae2_analyze_patterns` |
| **ExtendedAE / EAEP** | `extendedae`, `extendedae_plus` | `eae_inspect_machine`, `eae_scan_network` |
| **AE2 Crystal Science (水晶科技)** | `ae2cs` | `ae2cs_inspect` |
| **AE2 Lightning Tech / Thunderbolt (闪电科技)** | `ae2lt`, `thunderbolt` | `ae2lt_inspect`, `ae2lt_network_overview` |
| **OmniSequence (万象构序)** | `molecularmanipulator` | `omni_inspect`, `omni_network_overview` |
| **NeoECO ("neo eco")** | `neoecoae`, `neoecoprototype` | `neoeco_inspect`, `neoeco_network_overview` |
| **Useless Mod (无用之物)** | `useless_mod` | `useless_inspect_machine`, `useless_wand_inspect`, `useless_wand_configure`, `useless_wand_action` |
| **Useless Stretcher (无用担架)** | `useless_stretcher` | `stretcher_inspect_machine`, `stretcher_staff_inspect`, `stretcher_staff_configure`, `stretcher_staff_action` |
| **Just Dire Things / JDTE** | `justdirethings`, `justdynathings`, `jdte` | `jdt_inspect` |
| **Refined Storage (RS1 & RS2)** | `refinedstorage` | `rs_get_network_summary`, `rs_list_storage`, `rs_list_craftables`, `rs_get_crafting_tasks`, `rs_submit_crafting` |
| **FTB Quests** | `ftbquests` | `ftbquests_list_chapters`, `ftbquests_list_quests`, `ftbquests_get_quest`, `ftbquests_open_quest`, `ftbquests_claim_rewards` |
| **Mekanism** | `mekanism` | `mek_get_machine_info` |
| **Thermal Series / CoFH** | `thermal`, `cofh_core` | `thermal_get_machine_info` |
| **Powah!** | `powah` | `powah_get_block_info` |
| **GregTech CEu Modern** | `gtceu` | `gtceu_get_machine_info` |
| **Modern Industrialization** | `modern_industrialization` | `mi_get_machine_info`, `mi_scan_machines` |
| **Immersive Engineering (沉浸工艺)** | `immersiveengineering` | `ie_get_block_info`, `ie_get_wire_network` |
| **Functional Storage** | `functionalstorage` | `fs_inspect_drawer`, `fs_controller_inventory` |
| **Astral Sorcery (星辉魔法)** | `astralsorcery` | `astral_get_block_info`, `astral_get_player_progress` |
| **Industrial Foregoing (工业先锋)** | `industrialforegoing` | `if_get_machine_info`, `if_get_mycelial_network` |
| **Ender IO** | `enderio` | `enderio_get_block_info` |
| **Pipez** | `pipez` | `pipez_get_pipe_info`, `pipez_scan_network` |
| **Extended Crafting** | `extendedcrafting` | `extcraft_get_block_info` |
| **Create (机械动力)** | `create` | `create_get_block_info` |
| **Oritech (奥瑞科技)** | `oritech` | `oritech_get_machine_info` |
| **PneumaticCraft** | `pneumaticcraft` | `pnc_get_block_info` |
| **Extreme / Bigger Reactors** | `bigreactors`, `extremereactors`, `biggerreactors` | `reactor_get_info` |
| **Flux Networks** | `fluxnetworks` | `flux_get_info` |
| **Ars Nouveau (新生魔艺)** | `ars_nouveau` | `ars_get_block_info`, `ars_get_player_magic` |
| **Iron's Spells 'n Spellbooks (铁魔法)** | `irons_spellbooks` | `irons_get_player_magic`, `irons_get_block_info` |
| **Botania (植物魔法)** | `botania` | `botania_get_block_info` |
| **Sophisticated Storage (精妙存储)** | `sophisticatedstorage` | `sophstorage_inspect` |
| **Sophisticated Backpacks (精妙背包)** | `sophisticatedbackpacks` | `sbp_inspect_backpacks` |
| **Productive Bees** | `productivebees` | `bees_get_hive_info` |
| **Modular / Custom Machinery** | `modular_machinery_reborn`, `modularmachinery`, `custommachinery` | `mm_get_machine_info` |
| **Draconic Evolution (龙研)** | `draconicevolution` | `de_get_block_info` |
| **Curios / Trinkets** | `curios`, `trinkets` | `curios_get_equipped` |
| **JEI / EMI / REI** | `jei`, `emi`, `roughlyenoughitems` | `jei_get_state` |

---

## Agent Skills Suite

| Skill | Focus |
|---|---|
| `minecraft-mcmcp` | Main entry point: auto-discovery, lifecycle, world/player/block/command ops, references (`cli-reference.md`, `tech-mods.md`, `ui-control.md`, `discovery-lifecycle.md`) |
| `minecraft-mcmcp-ae2` | AE2 ME networks, multi-planner crafting simulation & cached execution, stall analysis (卡壳分析), pattern/DAG analysis (样板分析), EAE/EAEP/AE2CS/AE2LT/OmniSequence/NeoECO |
| `minecraft-mcmcp-tech` | Universal 5-layer & mod-specific machine diagnostics across Mekanism, GTCEu, Create, Thermal, Powah, JDT/JDTE, Draconic Evolution, Modular Machinery, etc. |
| `minecraft-mcmcp-ui` | Visual GUI snapshots, slot classification, cropped screenshots, and human-aligned mouse/keyboard automation |
| `minecraft-mcmcp-rs` | Refined Storage (RS1 on 1.20.x & RS2 on 1.21.x) network & auto-crafting |
| `minecraft-mcmcp-quests` | FTB Quests chapter/quest discovery, GUI navigation, and reward claiming |

---

## Building & Testing from Source

Requirements: **JDK 21** (compiles both MC 1.21.1 with Java 21 and MC 1.20.1 with `--release 17`) and **Python 3.10+**.

```bash
# Build all 4 release JARs and run Java core tests
./build-all.sh
# Or specify a custom release version:
./build-all.sh 1.0.1

# Run Java core tests only
./gradlew -p core test --no-daemon

# Run Python CLI tests
cd cli
uv run --with pytest pytest -q
```

Built JARs are collected into `dist/`.

---

## Releases & Automated Publishing (GitHub Actions)

### Workflows & Release Channels

- **`.github/workflows/ci.yml`**: Runs on every push/PR to `main` — executes Java core JUnit 5 tests, Python CLI pytest (3.10 & 3.12), `python -m build` + `twine check`, and builds all 4 MC 1.21.1 / 1.20.1 JARs in parallel.
- **`.github/workflows/release.yml`**: Triggered automatically when pushing a version tag matching `v*` or manually via **Actions -> Release -> Run workflow**.
- **`.github/workflows/nightly.yml`**: Daily at `02:00 UTC` (or manual dispatch) — builds a rolling `nightly` GitHub Pre-release from `main` (never pollutes PyPI / Modrinth / CurseForge).

| Channel | Tag Example | GitHub Releases | PyPI (`mcmcp-cli`) | Modrinth / CurseForge |
|---|---|---|---|---|
| **Stable** | `v1.0.0` | Latest Release (`prerelease: false`) | `1.0.0` (default `pip install`) | `release` |
| **RC** | `v1.1.0-rc.1` | Pre-release | `1.1.0rc1` (`pip install --pre`) | `beta` |
| **Beta** | `v1.1.0-beta.1` | Pre-release | `1.1.0b1` (`pip install --pre`) | `beta` |
| **Alpha** | `v1.1.0-alpha.1` | Pre-release | `1.1.0a1` (`pip install --pre`) | `alpha` |
| **Nightly** | `nightly` (rolling) | Rolling Pre-release | *(not published)* | *(not published)* |

### Triggering a Release

```bash
git tag v1.0.0
git push origin v1.0.0
```

### Configuring Optional Publish Targets (Repository Settings -> Secrets and variables -> Actions)

| Target | Repository Variables (`vars.*`) | Repository Secrets (`secrets.*`) | Notes |
|---|---|---|---|
| **PyPI** | `ENABLE_PYPI_PUBLISH = true` | *(Optional)* `PYPI_API_TOKEN` | Recommended: configure **PyPI Trusted Publishing (OIDC)** for `yoshino-s/mc-mcp`, workflow `release.yml`, environment `pypi` (requires zero secrets). Alternatively set `PYPI_API_TOKEN`. |
| **Modrinth** | `MODRINTH_PROJECT_ID = <project-id>` | `MODRINTH_TOKEN` | Create project on Modrinth -> create PAT with `CREATE_VERSION` scope. |
| **CurseForge** | `CURSEFORGE_PROJECT_ID = <numeric-id>` | `CURSEFORGE_TOKEN` | Create project on CurseForge -> generate API token at `authors.curseforge.com/account/api-tokens`. |

---

## Project Structure

```text
mc-mcp/
├── .github/workflows/ # CI (ci.yml) & tag-triggered Release/PyPI/Modrinth/CurseForge (release.yml)
├── core/              # Pure Java 17 MCP HTTP server, JSON-RPC 2.0, tool registry, discovery beacons, 29 integrations, JUnit 5 tests
├── mc-shared/         # Shared MC 1.20/1.21 GameBridge, isolated ClientOps, TechCapabilityProbe, Mixins
├── mc121/             # Architectury Loom build for MC 1.21.1 (Fabric + NeoForge)
├── mc120/             # Architectury Loom build for MC 1.20.1 (Fabric + Forge)
├── cli/               # Python Click auto-discovering CLI (`mcmcp-cli` -> `mcmcp`) + pytest suite
├── skills/            # Main skill (`minecraft-mcmcp` + `references/`) & 5 companion sub-skills
├── install-skills.sh  # Symlinks skills into ~/.agents/skills/ (or custom target dir)
├── build-all.sh       # Runs core tests and builds all 4 release JARs into dist/
└── LICENSE            # MIT License
```

---

## License

Released under the [MIT License](LICENSE).
