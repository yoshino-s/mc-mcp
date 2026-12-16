---
name: minecraft-mcmcp-quests
description: Inspect and progress through FTB Quests in Minecraft via `mcmcp ftbquests`: list chapters and completion rates, search/filter quests (available, completed, locked, unclaimed), inspect task requirements and rewards, open a quest in the FTB Quests GUI, and claim completed rewards. Use when the user asks what quest to do next, how to complete a modpack quest, what rewards are unclaimed, or to claim FTB Quest rewards.
---

# FTB Quests Progression (`minecraft-mcmcp-quests`)

Sub-skill of `minecraft-mcmcp`. Verify FTB Quests integration is active first: `mcmcp status` should show `ftbquests` with `enabled: true`.

## Standard Workflows

### 1. Survey Chapters & Overall Progress
```bash
mcmcp ftbquests chapters
```
Use the returned `chapter_id` (hex code or decimal ID) and completion counts to identify active progression chapters.

### 2. Find Available, Unclaimed, or Specific Quests
```bash
# What can the player work on right now?
mcmcp ftbquests quests --status available --limit 50

# Which completed quests have unclaimed rewards?
mcmcp ftbquests quests --status unclaimed

# Filter by chapter or search title/subtitle:
mcmcp ftbquests quests --chapter 1A2B3C4D --status available
mcmcp ftbquests quests --search "steam"
```

### 3. Inspect Full Quest Details (Dependencies, Tasks, Rewards)
```bash
mcmcp ftbquests quest --id 7F0A1B2C
# Or by title search:
mcmcp ftbquests quest --search "Blast Furnace"
```
Review:
- `dependencies` (whether prerequisite quests are completed)
- `tasks` (item/checkmark/fluid/dimension/advancement/stat requirements + current progress vs target)
- `rewards` (items, XP, loot tables, choice rewards, claim status)
- `description` (modpack author hints and progression notes)

Cross-reference required items with:
- Player inventory: `mcmcp item inventory`
- AE2 storage/craftables (if AE2 is loaded): `mcmcp ae2 storage --search "<item>"` / `mcmcp ae2 plan ...`

### 4. Navigate Quest GUI or Claim Rewards
```bash
# Jump the client FTB Quests screen straight to a specific quest:
mcmcp ftbquests open --id 7F0A1B2C

# Claim rewards for a specific quest:
mcmcp ftbquests claim --id 7F0A1B2C

# Claim all ready non-choice rewards across all completed quests:
mcmcp ftbquests claim
```
Note: If a quest has a **choice reward** or requires visual selection in the FTB Quests UI, open the quest with `mcmcp ftbquests open --id <ID>` and use `minecraft-mcmcp-ui` (`mcmcp ui info --screenshot /tmp/quest.png` + `mcmcp ui click`).
