# UI Inspection & Human-Aligned Control Reference

MC MCP Bridge captures the complete state of any open Minecraft Screen/Container and exposes mouse/keyboard interactions that behave like a real player.

## 1. What `mcmcp ui info` Returns

```bash
mcmcp ui info --include-empty --screenshot /tmp/gui.png
```

Key fields in the JSON payload:
- **Screen metadata**: `open`, `screen_class`, `title`, `width`, `height`, `gui_scale`, `mouse_x`, `mouse_y`, `focused_widget`.
- **Container bounds** (for `AbstractContainerScreen`): `gui_left`, `gui_top`, `gui_width`, `gui_height`, `menu_class`, `container_id`.
- **`carried_item`**: Item currently held on the mouse cursor (if any).
- **`slot_summary`**: Total slots, occupied count, and per-group distribution (`machine_input`, `machine_output`, `machine_fuel`, `machine_upgrade`, `filter_or_ghost`, `crafting_grid`, `crafting_result`, `player_hotbar`, `player_inventory`, `player_armor`, `container_other`).
- **`slots`**: Array of slots with `slot_index`, `slot_group`, `x`/`y` (relative to GUI), `screen_x`/`screen_y` (absolute GUI coordinates of slot center), `active`, `may_pickup`, `item` (or `empty: true`).
- **`data_slots`**: Synced vanilla/modded `ContainerData` integers (burn time, cook progress, energy/progress bars, redstone mode, etc.).
- **`widgets`**: Indexed list (`index`, `framework`, `class`, `type`, `id`, `text`, `x`, `y`, `width`, `height`, `active`, `visible`, `focused`, `value`, `tooltip`) extracted across:
  - **Vanilla** (`AbstractWidget`, `EditBox`, `ContainerEventHandler`)
  - **LDLib / GTCEu ModularUI** (`WidgetGroup`, `TankWidget`, `ProgressWidget`, `TextFieldWidget`, `ButtonWidget`, `SwitchWidget`, `SlotWidget`)
  - **Mekanism** (`GuiElement`, `GuiGauge`, `GuiEnergyGauge`, `GuiFluidGauge`, `GuiChemicalGauge`, `GuiProgress`)
  - **Thermal / CoFH** (`ElementBase`, `ElementFluid`, `ElementEnergy`, `ElementScaled`)
  - **AE2** (`AEBaseScreen` widgets, `SettingToggleButton`, `NumberEntryWidget`)
  - **FTB Library** (`BaseScreen` / `Panel` / `Widget`)
- **`ui_fluid_tanks`**: Dedicated summary of fluid/chemical gauges extracted directly from UI widgets (fluid ID, amount, capacity, bounds).
- **`ui_progress_bars`**: Dedicated summary of progress gauges (`progress`, `percent`, bounds).
- **`machine`**: Auto-probed backing `BlockEntity` telemetry (Energy, Fluid tanks, Chemical tanks, Item handlers, machine state) when the open container belongs to a block entity.

## 2. Human-Aligned Control Operations

All mouse-based UI operations synchronize Minecraft's real `MouseHandler` coordinates (`xpos`/`ypos`) before firing events so hover states, tooltips, and custom mod widgets respond identically to a human player.

### Clicking
- **By widget text** (preferred for buttons/tabs):
  ```bash
  mcmcp ui click --text "Confirm"
  mcmcp ui click --text "Redstone" --button 1   # right-click toggle
  ```
- **By widget index** (from `ui info`):
  ```bash
  mcmcp ui click --widget 3
  ```
- **By container slot index** (human mouse click on slot center):
  ```bash
  mcmcp ui click --slot 0 --button 0            # left-click pickup/place
  mcmcp ui click --slot 0 --button 1            # right-click split half / place 1
  mcmcp ui click --slot 0 --double              # double-click gather stack
  ```
- **By exact GUI coordinates** (e.g., clicking a fluid tank gauge to fill/empty with a bucket, or clicking a custom painted icon):
  ```bash
  mcmcp ui click -x 142.5 -y 88.0 --button 0
  ```

### Container Slot Protocol Clicks (`click-slot`)
Use `ui click-slot` when you specifically want Shift+Click transfer, hotbar swap, or throw:
```bash
mcmcp ui click-slot 36 --type QUICK_MOVE        # Shift+Click item into machine/chest
mcmcp ui click-slot 0 --type SWAP --button 2    # Swap slot 0 with hotbar slot 2
mcmcp ui click-slot 0 --type THROW --button 1   # Drop full stack from slot 0
```

### Hovering & Reading Tooltips
```bash
mcmcp ui hover --slot 2
mcmcp ui hover --widget 5
mcmcp ui hover -x 150 -y 60
```
Returns the hovered widget/slot details and live tooltip lines (including modded energy/fluid/chemical bar tooltips that only appear on hover).

### Dragging (Stack Split, Sliders, Scrollbars)
```bash
# Pick up stack first, then drag across crafting slots 1..9:
mcmcp ui click --slot 36 --button 0
mcmcp ui drag --from-slot 1 --to-slot 9 --button 0 --steps 12

# Drag a scrollbar or slider:
mcmcp ui drag --from-x 210 --from-y 60 --to-x 210 --to-y 140 --steps 15
```

### Typing, Keys & Scrolling
```bash
mcmcp ui type "redstone" --widget 2 --clear --submit
mcmcp ui key ESCAPE
mcmcp ui key TAB --shift
mcmcp ui scroll -x 180 -y 110 --dy -4
mcmcp ui close
```
