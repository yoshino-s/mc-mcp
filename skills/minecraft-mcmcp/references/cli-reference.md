# `mcmcp` CLI <-> MCP Tool 1:1 Reference

Every CLI subcommand maps directly to an MC MCP Bridge Streamable HTTP JSON-RPC (`POST /mcp`) tool or REST endpoint. Global flags go **before** the subcommand:

```bash
mcmcp [--url URL] [--host HOST] [--port PORT] [--token TOKEN] [--timeout SEC] [--wait SEC] [--compact] [--json-errors] <command> ...
```

## Exit Codes

| Code | Meaning | Typical Recovery |
|---|---|---|
| `0` | Success | Parse stdout JSON |
| `1` | Tool error / invalid parameters / action disabled | Read stderr message; verify args or `mcmcp status` |
| `2` | No live instance found / connection dropped / wait timeout | Minecraft is closed or restarting -> `mcmcp wait --in-world` |
| `3` | HTTP 401 Unauthorized | Set `--token` or `MCMCP_TOKEN` matching `config/mcmcp.json` |

## Discovery & Introspection

| CLI Command | Underlying Endpoint / MCP Tool | Purpose |
|---|---|---|
| `mcmcp discover [--port-start N --port-end N]` | Local beacons + `GET /health` | List all live Minecraft instances |
| `mcmcp wait [--timeout N --in-world]` | Discovery loop + `GET /health` | Block until game starts (and enters a world) |
| `mcmcp status` | `mc_get_capabilities` | Loader, MC version, side, in-world, config flags, active integrations |
| `mcmcp mods [--filter STR]` | `mc_list_mods` | List loaded mods |
| `mcmcp tools [--filter STR --names-only]` | `GET /tools` | List all live MCP tools (including enabled mod integrations) |
| `mcmcp call <tool> [k=v ...] [--args JSON] [--save-image PATH]` | Any MCP tool | Direct dynamic invocation |

## Core Tools (47 MCP Tools)

| CLI Command | MCP Tool | Key Options |
|---|---|---|
| `mcmcp screenshot` | `mc_take_screenshot` | `-o PATH`, `--max-width`, `--max-height`, `--crop-to-gui` |
| `mcmcp world info` | `mc_get_world_info` | — |
| `mcmcp world dimensions` | `mc_list_dimensions` | `--filter` |
| `mcmcp world locate-biome [BIOME]` | `mc_locate_biome` | `-d/--dimension`, `-x -y -z`, `--radius`, `--h-step`, `--v-step`, `--list` |
| `mcmcp world locate-structure [STRUCTURE]` | `mc_locate_structure` | `-d/--dimension`, `-x -y -z`, `--radius-chunks`, `--skip-explored`, `--list` |
| `mcmcp block info` | `mc_get_block_info` | `-x -y -z`, `--no-nbt` |
| `mcmcp block scan` | `mc_scan_blocks` | `-x -y -z`, `-r/--radius`, `--filter`, `--limit` |
| `mcmcp machine inspect` | `mc_inspect_machine` | `-x -y -z`, `--side`, `--no-open-ui` |
| `mcmcp item inventory` | `mc_get_inventory` | `--tooltips`, `--no-container` |
| `mcmcp item info` | `mc_get_item_info` | `--slot`, `--id`, `--no-tooltips`, `--no-nbt` |
| `mcmcp item search [QUERY]` | `mc_search_items` | `--mod`, `--tag`, `--limit`, `--offset` |
| `mcmcp recipe types` | `mc_list_recipe_types` | `--source manager\|jei`, `--mod`, `--query` |
| `mcmcp recipe search [QUERY]` | `mc_search_recipes` | `--source manager\|jei`, `--input`, `--output`, `--type`, `--mod`, `--limit` (1–100), `--offset`, `--details` |
| `mcmcp recipe get RECIPE_ID` | `mc_get_recipe` | `--source manager\|jei` |
| `mcmcp java runtime` | `mc_java_runtime` | — |
| `mcmcp java search [QUERY]` | `mc_java_search_classes` | `--mod`, `--limit`, `--offset` |
| `mcmcp java class [CLASS_NAME]` | `mc_java_class_info` | Supply a name or `--target` (`client_player`, `server_player`, `client_level`, `server_level`, `screen`, `menu`, `server`, `item` with `--item-id`, `block_entity` with optional `-x X -y Y -z Z`), `--query`, `--inherited`, `--limit`, `--offset` |
| `mcmcp java threads [QUERY]` | `mc_java_threads` | `--stacks`, `--max-frames` (1–64), `--limit`, `--offset` |
| `mcmcp player info` | `mc_get_player_info` | `--raycast` |
| `mcmcp player entities` | `mc_get_nearby_entities` | `-r/--radius`, `--filter`, `--limit` |
| `mcmcp player look` | `mc_player_look` | `--yaw`, `--pitch`, `--delta-yaw`, `--delta-pitch`, `-x/-y/-z`, `--entity-id` |
| `mcmcp player move` | `mc_player_move` | `-w/-s/-a/-d`, `--jump`, `--sneak`, `--sprint`, `--ticks` |
| `mcmcp player hotbar <0..8>` | `mc_select_hotbar` | `slot` |
| `mcmcp player interact-block X Y Z` | `mc_interact_block` | `--button right\|left`, `--face`, `--hand`, `--sneak`, `--no-look`, `--hold-ticks` |
| `mcmcp player click-block` | `mc_click_block` | `-x -y -z`, `--button right\|left`, `--face`, `--hand`, `--sneak`, `--no-look`, `--hold-ticks` |
| `mcmcp player interact-entity ID` | `mc_interact_entity` | `--hand`, `--sneak`, `--no-look` |
| `mcmcp player use` | `mc_use_item` | `--hand`, `--button right\|left`, `--sneak`, `--target air\|block\|entity`, `-x/-y/-z`, `--face`, `--entity-id`, `--no-look`, `--hold-ticks` |
| `mcmcp player attack` | `mc_attack` | `--entity-id`, `-x/-y/-z`, `--face`, `--sneak`, `--no-look` |
| `mcmcp player drop` | `mc_drop_item` | `--all` |
| `mcmcp cmd run <COMMAND>` | `mc_execute_command` | `command`, `-d/--dimension`, `-x -y -z`, `--as-console`, `--as-client` |
| `mcmcp cmd chat <MESSAGE>` | `mc_send_chat` | `message` |
| `mcmcp ui open` | `mc_ui_open` | `--type inventory\|pause\|block\|entity\|item`, `-x/-y/-z`, `--entity-id`, `--face`, `--hand`, `--sneak` |
| `mcmcp ui info` | `mc_get_ui_info` | `--include-empty`, `--screenshot PATH`, `--no-crop` |
| `mcmcp ui click` | `mc_ui_click` | `-x -y`, `--slot`, `--widget`, `--text`, `--button`, `--double` |
| `mcmcp ui hover` | `mc_ui_hover` | `-x -y`, `--slot`, `--widget`, `--text` |
| `mcmcp ui drag` | `mc_ui_drag` | `--from-x/y`, `--to-x/y`, `--from-slot`, `--to-slot`, `--button`, `--steps` |
| `mcmcp ui click-slot <INDEX>` | `mc_ui_click_slot` | `--type PICKUP\|QUICK_MOVE\|SWAP\|CLONE\|THROW\|QUICK_CRAFT\|PICKUP_ALL`, `--button` |
| `mcmcp ui type <TEXT>` | `mc_ui_type_text` | `--widget`, `--clear`, `--submit` |
| `mcmcp ui key [KEY]` | `mc_ui_key_press` | `--code`, `--shift`, `--ctrl`, `--alt` |
| `mcmcp ui scroll` | `mc_ui_scroll` | `-x -y`, `--dx`, `--dy` |
| `mcmcp ui close` | `mc_ui_close` | — |
| `mcmcp config list` | `mc_config_list` | `--mod`, `--query`, `--scope`, `--format` |
| `mcmcp config get [FILE]` | `mc_config_get` | `--mod`, `--type`, `--raw` |
| `mcmcp config form [FILE]` | `mc_config_form` | `--mod`, `--type`, `--section`, `--query` |
| `mcmcp config set [FILE]` | `mc_config_set` | `--mod`, `--type`, `--path`, `--value`, `--updates`, `--backup`, `--dry-run` |

## Conditional Mod Integration Tools (80 MCP Tools across 42 Integrations)

| Integration (`modid`) | CLI Command | MCP Tool |
|---|---|---|
| `ftbquests` | `mcmcp ftbquests chapters` | `ftbquests_list_chapters` |
| `ftbquests` | `mcmcp ftbquests quests` | `ftbquests_list_quests` |
| `ftbquests` | `mcmcp ftbquests quest` | `ftbquests_get_quest` |
| `ftbquests` | `mcmcp ftbquests open` | `ftbquests_open_quest` |
| `ftbquests` | `mcmcp ftbquests claim` | `ftbquests_claim_rewards` |
| `ae2` | `mcmcp ae2 summary` | `ae2_get_network_summary` |
| `ae2` | `mcmcp ae2 storage` | `ae2_list_storage` |
| `ae2` | `mcmcp ae2 craftables` | `ae2_list_craftables` |
| `ae2` | `mcmcp ae2 cpus` | `ae2_get_crafting_cpus` |
| `ae2` | `mcmcp ae2 planners` | `ae2_list_planners` |
| `ae2` | `mcmcp ae2 plan` | `ae2_plan_crafting` |
| `ae2` | `mcmcp ae2 submit` / `mcmcp ae2 execute` | `ae2_submit_crafting` |
| `ae2` | `mcmcp ae2 stall` | `ae2_analyze_stall` |
| `ae2` | `mcmcp ae2 patterns` | `ae2_analyze_patterns` |
| `extendedae` / `extendedae_plus` | `mcmcp machine eae` | `eae_inspect_machine` |
| `extendedae` / `extendedae_plus` | `mcmcp ae2 eae-scan` | `eae_scan_network` |
| `ae2cs` | `mcmcp machine ae2cs` | `ae2cs_inspect` |
| `ae2lt` / `thunderbolt` | `mcmcp machine ae2lt` | `ae2lt_inspect` |
| `ae2lt` / `thunderbolt` | `mcmcp ae2 ae2lt-overview` | `ae2lt_network_overview` |
| `molecularmanipulator` | `mcmcp machine omni` | `omni_inspect` |
| `molecularmanipulator` | `mcmcp ae2 omni-overview` | `omni_network_overview` |
| `neoecoae` / `neoecoprototype` | `mcmcp machine neoeco` | `neoeco_inspect` |
| `neoecoae` / `neoecoprototype` | `mcmcp ae2 neoeco-overview` | `neoeco_network_overview` |
| `justdirethings` / `justdynathings` / `jdte` | `mcmcp machine jdt` | `jdt_inspect` |
| `refinedstorage` | `mcmcp rs summary` | `rs_get_network_summary` |
| `refinedstorage` | `mcmcp rs storage` | `rs_list_storage` |
| `refinedstorage` | `mcmcp rs craftables` | `rs_list_craftables` |
| `refinedstorage` | `mcmcp rs tasks` | `rs_get_crafting_tasks` |
| `refinedstorage` | `mcmcp rs submit` | `rs_submit_crafting` |
| `mekanism` | `mcmcp machine mek` | `mek_get_machine_info` |
| `thermal` / `thermal_expansion` / `cofh_core` | `mcmcp machine thermal` | `thermal_get_machine_info` |
| `powah` | `mcmcp machine powah` | `powah_get_block_info` |
| `gtceu` | `mcmcp machine gtceu` | `gtceu_get_machine_info` |
| `modern_industrialization` | `mcmcp machine mi` | `mi_get_machine_info` |
| `modern_industrialization` | `mcmcp machine mi-scan` | `mi_scan_machines` |
| `immersiveengineering` | `mcmcp machine ie` | `ie_get_block_info` |
| `immersiveengineering` | `mcmcp machine ie-wires` | `ie_get_wire_network` |
| `functionalstorage` | `mcmcp machine fs` | `fs_inspect_drawer` |
| `functionalstorage` | `mcmcp machine fs-controller` | `fs_controller_inventory` |
| `astralsorcery` | `mcmcp machine astral` | `astral_get_block_info` |
| `astralsorcery` | `mcmcp machine astral-progress` | `astral_get_player_progress` |
| `industrialforegoing` | `mcmcp machine if` | `if_get_machine_info` |
| `industrialforegoing` | `mcmcp machine if-mycelial` | `if_get_mycelial_network` |
| `useless_mod` | `mcmcp useless machine` / `mcmcp machine useless` | `useless_inspect_machine` |
| `useless_mod` | `mcmcp useless wand-inspect` | `useless_wand_inspect` |
| `useless_mod` | `mcmcp useless wand-config` | `useless_wand_configure` |
| `useless_mod` | `mcmcp useless wand-action` | `useless_wand_action` |
| `useless_stretcher` | `mcmcp stretcher machine` / `mcmcp machine stretcher` | `stretcher_inspect_machine` |
| `useless_stretcher` | `mcmcp stretcher staff-inspect` | `stretcher_staff_inspect` |
| `useless_stretcher` | `mcmcp stretcher staff-config` | `stretcher_staff_configure` |
| `useless_stretcher` | `mcmcp stretcher staff-action` | `stretcher_staff_action` |
| `enderio` | `mcmcp machine enderio` | `enderio_get_block_info` |
| `pipez` | `mcmcp machine pipez` | `pipez_get_pipe_info` |
| `pipez` | `mcmcp machine pipez-network` | `pipez_scan_network` |
| `extendedcrafting` | `mcmcp machine extcraft` | `extcraft_get_block_info` |
| `create` | `mcmcp machine create` | `create_get_block_info` |
| `oritech` | `mcmcp machine oritech` | `oritech_get_machine_info` |
| `pneumaticcraft` | `mcmcp machine pnc` | `pnc_get_block_info` |
| `bigreactors` / `biggerreactors` | `mcmcp machine reactor` | `reactor_get_info` |
| `fluxnetworks` | `mcmcp machine flux` | `flux_get_info` |
| `ars_nouveau` | `mcmcp machine ars` | `ars_get_block_info` |
| `ars_nouveau` | `mcmcp machine ars-magic` | `ars_get_player_magic` |
| `irons_spellbooks` | `mcmcp machine irons` | `irons_get_block_info` |
| `irons_spellbooks` | `mcmcp machine irons-magic` | `irons_get_player_magic` |
| `botania` | `mcmcp machine botania` | `botania_get_block_info` |
| `sophisticatedstorage` | `mcmcp machine sophstorage` | `sophstorage_inspect` |
| `sophisticatedbackpacks` | `mcmcp machine sbp` | `sbp_inspect_backpacks` |
| `productivebees` | `mcmcp machine bees` | `bees_get_hive_info` |
| `modular_machinery_reborn` / `modularmachinery` / `custommachinery` | `mcmcp machine mm` | `mm_get_machine_info` |
| `draconicevolution` | `mcmcp machine de` | `de_get_block_info` |
| `curios` / `trinkets` | `mcmcp curios equipped` | `curios_get_equipped` |
| `jei` | `mcmcp jei state` | `jei_get_state` |
| `spark` | `mcmcp spark start [--mode execution\|allocation\|ticks] [--duration N]`, `status`, `stop`, `cancel` | `spark_profiler` |
| `spark` | `mcmcp spark health`, `reports`, `analyze [REPORT] [--thread TEXT] [--query TEXT]`, `heap` | `spark_health`, `spark_reports`, `spark_analyze`, `spark_heap_summary` |
| `observable` | `mcmcp observable start [--duration N]`, `status`, `stop`, `cancel`, `analyze` | `observable_profile` |
| `carpet` | `mcmcp carpet start [--mode ticks\|entities] [--duration N]`, `status`, `stop`, `cancel`, `analyze` | `carpet_profile` |
| `kubejs` | `mcmcp kubejs eval [SCRIPT] [--file PATH] [--side server\|client]` | `kubejs_eval` |

For KubeJS, supply either inline source or `--file` (`-` reads stdin). The CLI sends source text in `script` and defaults `side` to `server`. This requires a local authenticated bridge with script execution enabled.
