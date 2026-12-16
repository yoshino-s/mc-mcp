---
name: minecraft-mcmcp-rs
description: Inspect and operate Refined Storage (RS1 on MC 1.20.x & RS2 on MC 1.21.x) networks via `mcmcp rs`: network summary (energy, nodes, storage usage), item/fluid storage search, auto-craftable outputs/patterns, active crafting tasks, and submitting or canceling crafting tasks. Use when the user asks about Refined Storage / RS contents, craftable items, active crafting jobs, or auto-crafting via RS.
---

# Refined Storage (RS1 & RS2) Operations (`minecraft-mcmcp-rs`)

Sub-skill of `minecraft-mcmcp`. Requires the `refinedstorage` integration to be `enabled: true` in `mcmcp status`.

## Network Auto-Location

All `mcmcp rs` commands auto-locate the Refined Storage network in order:
1. Explicit `-x X -y Y -z Z` (any RS Controller, Grid, Disk Drive, Cable, Crafter, etc.)
2. Currently open RS Grid / Crafting Grid / Pattern Grid GUI
3. Crosshair block
4. Nearby scan around the player (`--scan-radius 16` by default)

## 1. Check Network Health & Generation (RS1 vs RS2)
```bash
mcmcp rs summary
mcmcp rs summary -x 10 -y 64 -z -12
```
Verify:
- `rs_generation` (`RS1 (1.20)` or `RS2 (1.21+)`)
- `energy.stored` / `energy.capacity` (and `usage_per_tick` on RS1)
- `node_count`, `storage`, `active_crafting_tasks`, `craftable_count` / `pattern_count`

## 2. Search Storage & Craftables
```bash
mcmcp rs storage --search "iron" --limit 50
mcmcp rs craftables --search "processor" --limit 50
```

## 3. Monitor Active Crafting Tasks
```bash
mcmcp rs tasks
```
Returns each active task's `task_id` (UUID), target `resource`/`requested`, `amount`, and `percent_completed`.

## 4. Submit or Cancel Auto-Crafting Tasks
Always check `mcmcp rs craftables --search "<item>"` first so you know the pattern exists:
```bash
# Submit crafting task
mcmcp rs submit --target "minecraft:iron_ingot" --amount 64

# Cancel an active task by UUID from `mcmcp rs tasks`
mcmcp rs submit --action cancel --task-id "<uuid>"
```
After submitting, verify progress with `mcmcp rs tasks`.
