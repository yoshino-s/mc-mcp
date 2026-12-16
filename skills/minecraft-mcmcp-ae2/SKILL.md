---
name: minecraft-mcmcp-ae2
description: Inspect and operate Applied Energistics 2 (AE2) ME networks and major AE2 addons (ExtendedAE/EAEP, AE2 Crystal Science/水晶科技, AE2 Lightning Tech/Thunderbolt/闪电科技, OmniSequence/万象构序, NeoECO/"neo eco") via `mcmcp ae2`: network health, channels, power, storage inventory search, auto-craftable patterns, crafting CPUs, multi-planner crafting simulation & cached plan execution, stall/stuck-job root-cause analysis (卡壳分析), and pattern/DAG/cycle analysis (样板分析). Use when the user asks about ME storage, missing crafting ingredients, multi-planner AE2 crafting, executing a plan, diagnosing why a crafting job is stuck, analyzing duplicate/cyclic/missing patterns, or inspecting AE2 addon infrastructure.
---

# Applied Energistics 2 (AE2) & Ecosystem Operations (`minecraft-mcmcp-ae2`)

Sub-skill of `minecraft-mcmcp`. Verify AE2 (and any addon) integrations first: `mcmcp status` should show `ae2` (plus optional `extendedae`, `ae2cs`, `ae2lt`, `omnisequence`, `neoecoae`) with `enabled: true`.

## Network Auto-Discovery

All `mcmcp ae2` commands automatically locate the ME grid in this order (so `-x -y -z` is optional):
1. Explicit `-x -y -z` coordinates of any AE2 block/cable/controller/terminal
2. Currently open AE2 terminal / `CraftConfirmMenu` screen
3. AE2 block under the player's crosshair
4. Nearby scan (`--scan-radius 16` by default)

## Core Workflows

### 1. Check Network Health, CPUs & Available Planners
```bash
mcmcp ae2 summary
mcmcp ae2 cpus
mcmcp ae2 planners
```
`mcmcp ae2 planners` detects every installed crafting planner on the instance and grid:
- `auto`: Grid default planner (follows installed addon priority / Thunderbolt policy chain)
- `ae2` / `vanilla`: Vanilla AE2 `CraftingCalculation` (forces vanilla even when Thunderbolt is installed)
- `ae2lt` / `thunderbolt` / `thunderbolt:v2` / `thunderbolt:cp_sat` (or any engine `ResourceLocation`): 闪电科技 / Thunderbolt Core Reborn
- `omnisequence`: 万象构序 `OmniComputationCoreBlockEntity` active planning controller
- `neoeco` / `eco`: NeoECO `ECOPlanningService` (supports `--cycle-planning` & `--ignore-substitutions` / lite mode)

### 2. Search Stored Items & Auto-Craftable Patterns
```bash
mcmcp ae2 storage --search "iron" --limit 50
mcmcp ae2 storage --craftable-only --search "processor"
mcmcp ae2 craftables --search "circuit" --limit 25
```

### 3. Simulate with Selectable Planner & Execute Cached Plan (`plan` -> `execute`)
Always simulate first so you can inspect required bytes, missing items, and the crafting tree, then execute the cached `plan_id` directly without recalculating:
```bash
# 1) Simulate (returns cached `plan_id`, `planner_used`, `bytes`, `missing`, `to_craft`, `used`)
mcmcp ae2 plan --target "ae2:calculation_processor" --amount 64 --planner auto
mcmcp ae2 plan --target "gtceu:iv_circuit" --amount 16 --planner thunderbolt:cp_sat
mcmcp ae2 plan --target "ae2:cell_component_64k" --amount 4 --planner omnisequence
mcmcp ae2 plan --target "minecraft:diamond" --amount 32 --planner neoeco --cycle-planning

# Or read an already-open CraftConfirmMenu on screen:
mcmcp ae2 plan --from-open-screen

# 2) Execute the simulated plan directly by its cached `plan_id`
mcmcp ae2 execute --plan-id plan_1
mcmcp ae2 execute --plan-id plan_1 --cpu-name "CPU-64k"

# Or plan+submit in one step, confirm open menu, or cancel CPUs:
mcmcp ae2 submit --action submit --target "ae2:calculation_processor" --amount 64 --planner ae2
mcmcp ae2 submit --action start_open_plan
mcmcp ae2 submit --action cancel_cpu --cpu-index 0
mcmcp ae2 submit --action cancel_all
```

### 4. Stall / Stuck-Job Root-Cause Analysis (卡壳分析)
When a crafting job is stuck, slow, or waiting indefinitely, run `mcmcp ae2 stall`:
```bash
mcmcp ae2 stall
mcmcp ae2 stall --cpu-name "Main"
mcmcp ae2 stall --cpu-index 0 --max-tasks-per-cpu 50
```
Inspects busy Crafting CPUs, waiting items, pending pattern tasks, every matching Pattern Provider (`sendList` backlog, `returnInv` jam, blocking mode, crafting lock reason, offline/channel loss, NeoECO `ECOPatternPushDiagnostics`), and adjacent target machines (power, fluid tanks, progress) — returning prioritized `root_causes` (`CRITICAL` / `HIGH` / `MEDIUM`) with actionable fix recommendations.

### 5. Pattern & Recipe Tree Analysis (样板分析)
Audit ME network patterns or trace why an item cannot be crafted:
```bash
# Network-wide audit: duplicate/conflicting output patterns, cyclic recipe loops, offline/locked/busy providers
mcmcp ae2 patterns

# Target dependency DAG: full recipe tree, stock levels, and missing sub-patterns
mcmcp ae2 patterns --target "ae2:cell_component_64k" --max-depth 12
mcmcp ae2 patterns --search "circuit" --limit 100
```

### 6. AE2 Ecosystem Addon Overviews & Machine Inspection
When the corresponding addon is loaded (`mcmcp status`):
```bash
# ExtendedAE / ExtendedAE Plus (EAE / EAEP)
mcmcp ae2 eae-scan
mcmcp machine eae [-x X -y Y -z Z]

# AE2 Crystal Science (水晶科技 / ae2cs)
mcmcp machine ae2cs [-x X -y Y -z Z]

# AE2 Lightning Tech / Thunderbolt (闪电科技 / ae2lt)
mcmcp ae2 ae2lt-overview
mcmcp machine ae2lt [-x X -y Y -z Z]

# OmniSequence: Transfinite (万象构序 / molecularmanipulator)
mcmcp ae2 omni-overview
mcmcp machine omni [-x X -y Y -z Z]

# NeoECO AE Extension ("neo eco" / neoecoae)
mcmcp ae2 neoeco-overview
mcmcp machine neoeco [-x X -y Y -z Z]
```
