---
name: minecraft-mcmcp-ui
description: Visually inspect and human-like operate any open Minecraft GUI (Vanilla, LDLib/GTCEu ModularUI 1/2, Titanium/Industrial Foregoing/Functional Storage, SophisticatedCore, owo-lib/Oritech, Modern Industrialization, Immersive Engineering, Mekanism, Thermal/CoFH, AE2, FTB Library, Brandon's Core/Draconic Evolution, ZeroCore2/Extreme Reactors, McJtyLib, LibGui, Flux Networks, chests, crafting tables, machines) via `mcmcp ui` and `mcmcp screenshot`. Use when the user asks to read an open Minecraft screen/inventory/fluid tank/progress bar, take a GUI screenshot, click buttons or tabs (including Shift/Ctrl/Alt modifiers), move/split/craft items in slots, hover tooltips, drag sliders, type into search boxes, or configure machine UIs.
---

# Minecraft GUI Inspection & Human-Aligned Control (`minecraft-mcmcp-ui`)

Sub-skill of `minecraft-mcmcp`. Requires a live Minecraft **client** instance (`mcmcp status` -> `side == "client"`).

## Step 0: Open the Target GUI (If Not Already Open)

```bash
mcmcp ui open --type inventory                         # player inventory
mcmcp ui open --type block -x 100 -y 64 -z -20         # right-click machine/container GUI
mcmcp ui open --type entity --entity-id 42             # villager / chest-boat / entity UI
mcmcp ui open --type item --hand main                  # held backpack / wireless terminal / wand UI
mcmcp ui open --type pause                             # pause / game menu
```

## Standard Visual + Structural UI Loop

Follow this Observe -> Act -> Verify loop whenever interacting with any Minecraft GUI:

### Step 1: Observe (Structured State + Cropped GUI Screenshot)
```bash
mcmcp ui info --include-empty --screenshot /tmp/mc-gui.png
```
Inspect both:
1. **The JSON output**:
   - `slot_summary` & `slots`: exact `slot_index`, `slot_group` (`machine_input`, `machine_output`, `machine_fuel`, `machine_upgrade`, `crafting_grid`, `crafting_result`, `player_hotbar`, `player_inventory`), `screen_x`/`screen_y`, and current `item`.
   - `widgets`: interactive buttons, toggles, tabs, text boxes, tooltips, gauges across Vanilla / LDLib ModularUI 1&2 / Titanium (Industrial Foregoing & Functional Storage) / SophisticatedCore (Storage & Backpacks) / owo-lib (Oritech) / Mekanism / Thermal CoFH / AE2 / FTB Library / Modern Industrialization / Immersive Engineering / Brandon's Core (Draconic Evolution) / ZeroCore2 (Extreme Reactors) / McJtyLib / LibGui / Flux Networks / generic `GuiEventListener`.
   - `ui_fluid_tanks` & `ui_progress_bars`: live fluid/chemical levels (including MI `ConfigurableFluidSlot`, Titanium `TankScreenAddon`, Mekanism `GuiGauge`, LDLib `TankWidget`, CoFH fluid elements, IE `FluidInfoArea`, owo-lib) and crafting/smelting progress.
   - `data_slots`: synced container data values.
   - `machine`: backing BlockEntity energy/fluid/chemical telemetry.
   - `carried_item`: check whether the cursor is already holding an item before clicking slots!
2. **The cropped screenshot** (`/tmp/mc-gui.png`): read the image with the `read` tool when custom modded icons, tabs, or unlabeled buttons need visual confirmation.

### Step 2: Inspect Hover Tooltips When Uncertain
Modded side-config buttons, energy gauges, and fluid tanks often only reveal their mode or exact amount on hover:
```bash
mcmcp ui hover --widget 4
mcmcp ui hover --slot 0
mcmcp ui hover -x 145 -y 72
```

### Step 3: Act Like a Human Player

- **Transfer items quickly** (Shift+Click):
  ```bash
  mcmcp ui click-slot 36 --type QUICK_MOVE
  ```
- **Precise stack manipulation** (pickup, right-click half/place-1, double-click gather):
  ```bash
  mcmcp ui click --slot 36 --button 0        # pick up stack onto cursor
  mcmcp ui click --slot 1 --button 1         # place 1 item into slot 1
  mcmcp ui click --slot 36 --button 0        # return remainder
  ```
- **Drag-distribute across multiple slots** (e.g., crafting grid or evenly splitting across furnace inputs):
  ```bash
  mcmcp ui click --slot 36 --button 0
  mcmcp ui drag --from-slot 1 --to-slot 9 --button 0 --steps 12
  ```
- **Click buttons, tabs, switches, or fluid gauges (supports `--shift`, `--ctrl`, `--alt` modifiers)**:
  ```bash
  mcmcp ui click --text "Auto-Eject"
  mcmcp ui click --widget 7 --button 1 --shift
  mcmcp ui click -x 160 -y 84 --button 0
  ```
- **Search / filter boxes** (AE2 terminals, JEI, crafting terminals, renamed anvils):
  ```bash
  mcmcp ui type "copper ingot" --widget 1 --clear --submit
  # Or for JEI filter directly:
  mcmcp jei state --set-filter "copper"
  ```
- **Scroll lists or adjust scrollbars**:
  ```bash
  mcmcp ui scroll -x 180 -y 110 --dy -3
  mcmcp ui drag --from-x 235 --from-y 55 --to-x 235 --to-y 135 --steps 12
  ```
- **Close GUI cleanly**:
  ```bash
  mcmcp ui close
  ```

### Step 4: Verify
Re-run `mcmcp ui info` (and `--screenshot /tmp/mc-gui-after.png` if visual confirmation is needed) to confirm `carried_item` is empty, items moved to expected `slot_group`s, and toggles/recipes activated.

## Pitfalls to Avoid
- **Leftover `carried_item`**: Always check `carried_item` after slot clicks; leaving items on the cursor causes them to drop when closing the GUI.
- **Wrong coordinate space**: `ui click -x -y` uses **GUI-scaled coordinates** (`0..width`, `0..height` from `ui info`), NOT raw window framebuffer pixel coordinates.
- **Widget indices can shift**: Re-run `mcmcp ui info` after switching tabs or opening sub-panels before reusing `--widget <index>`.
