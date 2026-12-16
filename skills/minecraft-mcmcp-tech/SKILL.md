---
name: minecraft-mcmcp-tech
description: Diagnose, monitor, and inspect modded Minecraft tech & magic machines and factories (Mekanism, Thermal Series/CoFH, Powah!, GregTech CEu Modern, Ender IO, Pipez, Create/机械动力, Oritech/奥瑞科技, Botania/植物魔法, Modular Machinery/模块化机械/Custom Machinery, Draconic Evolution/龙研, Immersive Engineering, Industrial Foregoing, RFTools, Fabric Tech) using `mcmcp machine` and `mcmcp block`. Use when checking power (FE/RF/EU/J/OP/SU/Mana), fluid/chemical tanks, conduits/pipes/filters, machine progress, upgrades/augments, side IO configuration, multiblock formation, Draconic Reactor safety, or why a machine is stalled.
---

# Modded Tech & Magic Machine Diagnostics (`minecraft-mcmcp-tech`)

Sub-skill of `minecraft-mcmcp`. Works on both client and dedicated server instances.

## Step 1: Check Active Mod Integrations
```bash
mcmcp status
```
Check which deep integrations are `enabled: true` (29 ATM10/AE2-ecosystem/tech/magic/storage/quest integrations): `mekanism`, `thermal`, `powah`, `gtceu`, `modern_industrialization`, `industrialforegoing`, `justdirethings` (JDT / Just Dyna Things / JDTE), `enderio`, `pipez`, `create`, `oritech`, `pneumaticcraft`, `extremereactors`, `fluxnetworks`, `ars_nouveau`, `botania`, `productivebees`, `modularmachinery`, `draconicevolution`, `ae2`, `extendedae` (EAE/EAEP), `ae2cs` (水晶科技), `ae2lt` (闪电科技/Thunderbolt), `omnisequence` (万象构序), `neoecoae` (NeoECO), `refinedstorage`, `ftbquests`, `curios`, `jei`.
For **ANY unlisted mod** (Mystical Agriculture, Occultism, LaserIO, XNet, Modular Routers, SFM, Hostile Neural Networks, Sophisticated/Functional Storage, Iron Furnaces, Actually Additions, EvilCraft, Immersive Engineering, RFTools, etc.), `mcmcp machine inspect` automatically provides a **5-layer universal fallback**: 6-face capability sweep, standard Energy/Fluid/Chemical/Item buffers, safe zero-arg reflection telemetry, structured live NBT summary (`nbt_telemetry`), and `suggested_tool` routing!

## Step 2: Locate & Inspect the Machine

If coordinates are unknown, scan around the player first:
```bash
mcmcp block scan -r 16 --filter mekanism
mcmcp block scan -r 16 --filter gtceu
mcmcp block scan -r 16 --filter furnace
```

Then run universal telemetry (auto-resolves from open GUI -> crosshair -> explicit `-x -y -z`):
```bash
mcmcp machine inspect
mcmcp machine inspect -x 120 -y 65 -z -40
# Check a specific face for sided pipe/cable connectivity:
mcmcp machine inspect -x 120 -y 65 -z -40 --side east
```

## Step 3: Run Mod-Specific Deep Diagnostics

- **Mekanism** (machines, factories, generators, Fission/Fusion Reactor, Turbine, Boiler, SPS, Induction Matrix):
  ```bash
  mcmcp machine mek -x 120 -y 65 -z -40
  ```
  Inspect: Joules/FE energy, chemical/gas/infusion/pigment/slurry tanks, Speed/Energy/Gas upgrades, `side_config`, redstone control, multiblock formed state.
- **Thermal Series / CoFH** (machines, dynamos, cells, devices):
  ```bash
  mcmcp machine thermal -x 120 -y 65 -z -40
  ```
  Inspect: RF storage & RF/t rate, fluid tanks, installed augments, side IO config, redstone mode, recipe progress.
- **Powah!** (Reactors, Furnator/Magmator/Thermo/Solar, Energy/Ender Cells, Energizing Orb):
  ```bash
  mcmcp machine powah -x 120 -y 65 -z -40
  ```
  Inspect: FE buffer/generation, reactor uraninite/carbon/redstone/coolant/temperature, ender channel, orb items.
- **GregTech CEu Modern** (singleblocks & multiblocks):
  ```bash
  mcmcp machine gtceu -x 120 -y 65 -z -40
  ```
  Inspect: tier (ULV..MAX), EU stored/voltage/amperage, import/export fluid tanks, `recipe_logic` (idle/working/waiting/suspend, progress, max_progress), multiblock structure formed state.
- **Ender IO** (machines & conduit bundles):
  ```bash
  mcmcp machine enderio -x 120 -y 65 -z -40
  ```
  Inspect: FE energy, capacitor level, per-side IO config, redstone mode, fluid tanks, crafting task progress, and conduit bundle faces/connections.
- **Pipez** (item/fluid/energy/gas/universal pipes):
  ```bash
  mcmcp machine pipez -x 120 -y 65 -z -40
  ```
  Inspect: extracting/disconnected faces, upgrade tier, distribution/redstone/filter mode, filters, cached connections.
- **Create / 机械动力** (kinetics, tanks, steam boilers, blaze burners, depots):
  ```bash
  mcmcp machine create -x 120 -y 65 -z -40
  ```
  Inspect: RPM, stress capacity/impact (SU), `overstressed` state, boiler level/heat/water, burner heat.
- **Oritech / 奥瑞科技** (machines, generators, addons, multiblocks, accelerators):
  ```bash
  mcmcp machine oritech -x 120 -y 65 -z -40
  ```
  Inspect: RF energy, connected addons (`speed_multiplier`, `efficiency_multiplier`), multiblock cores, fluid buffers, particle velocity.
- **Botania / 植物魔法** (mana pools, spreaders, flowers, runic altar, terrestrial plate, apothecary):
  ```bash
  mcmcp machine botania -x 120 -y 65 -z -40
  ```
  Inspect: current/max mana, Spark augment & color, bound pool coords, flower burn time, recipe mana required.
- **Modular Machinery / 模块化机械 & Custom Machinery**:
  ```bash
  mcmcp machine mm -x 120 -y 65 -z -40
  ```
  Inspect: machine blueprint ID, `structure_formed`, crafting status/error message, recipe tick progress, attached hatches/buses.
- **Draconic Evolution / 龙研** (Energy Core, Draconic Reactor, Fusion Core, Pylons/Crystals):
  ```bash
  mcmcp machine de -x 120 -y 65 -z -40
  ```
  Inspect: Energy Core tier & OP/FE, **Draconic Reactor** temperature / shield charge / saturation / fuel / chaos / fail-safe mode, Fusion Crafting stage & injectors.
- **Modern Industrialization** (`mcmcp machine mi`), **Industrial Foregoing** (`mcmcp machine if`), **PneumaticCraft** (`mcmcp machine pnc`), **Extreme/Bigger Reactors** (`mcmcp machine reactor`), **Flux Networks** (`mcmcp machine flux`), **Ars Nouveau** (`mcmcp machine ars`), **Productive Bees** (`mcmcp machine bees`): ATM10 flagship integrations covering EU/overclock, Titanium addons, bar pressure/heat, reactor/turbine multiblocks, wireless Flux Networks, Ars source/relays, and bee hives/centrifuges.
- **Just Dire Things / Just Dyna Things / JDTE** (`mcmcp machine jdt`): Inspects `BaseMachineBE` machines, FE energy, fluid tanks, tick speed, area bounds, redstone/filter settings, Goo tier & per-side conversion timers, Solar panels, Anvils, Black Holes, and Paradox machines.
- **AE2 Ecosystem Addons**:
  - **ExtendedAE / ExtendedAE Plus (EAE/EAEP)** (`mcmcp machine eae`, `mcmcp ae2 eae-scan`): ExPatternProviders, Assembler Matrix clusters, Wireless Connectors/Hubs/Transceivers, Crystal Assemblers, Entity Tickers.
  - **AE2 Crystal Science (水晶科技)** (`mcmcp machine ae2cs`): Resonating Factories, Crystal machines, Generators, AE2CS Pattern Providers, modular `MachineComponentContainer` telemetry.
  - **AE2 Lightning Tech / Thunderbolt (闪电科技)** (`mcmcp machine ae2lt`, `mcmcp ae2 ae2lt-overview`): Tianshu Supercomputers, Matrix Controllers, Overloaded Pattern Providers, Lightning Chambers, Thunderbolt planner engines.
  - **OmniSequence (万象构序)** (`mcmcp machine omni`, `mcmcp ae2 omni-overview`): `OmniComputationCore` formation/virtual CPUs/calculation throughput/quantum links, Folding Assemblers.
  - **NeoECO ("neo eco")** (`mcmcp machine neoeco`, `mcmcp ae2 neoeco-overview`): ECO Computation/Storage/Crafting multiblocks, Integrated & Large Integrated Working Stations (heat/coolant/overclock), Pattern Push Diagnostics.
- **Any Unlisted Mod** (`mcmcp machine inspect`): Automatically extracts 6-face capabilities + safe reflected scalar telemetry + compact structured `nbt_telemetry` + `suggested_tool`.

## Step 4: Troubleshooting Checklist for Stalled Machines

When a user asks "why isn't this machine running?":
1. **Power**: Check `energy.stored` vs required voltage/RF/t (for GTCEu also check amperage/tier mismatch; for Mekanism check energy upgrades/Joules).
2. **Inputs (Items / Fluids / Chemicals)**: Check `items`, `fluids`, and `chemicals` buffers.
3. **Output Full / Blocked**: Check output item slots, output fluid/gas tanks, or auto-eject side configuration (`--side`).
4. **Redstone Control**: Check redstone mode (`IGNORED`, `HIGH`, `LOW`, `PULSE`) via mod-specific telemetry or `mcmcp ui info` + `mcmcp ui hover`.
5. **Multiblock Structure**: For GTCEu / Mekanism / Powah reactors, verify `formed` / structure validity; scan surrounding blocks with `mcmcp block scan` if unformed.
6. **Open the GUI for visual verification** (client only): `mcmcp player interact-block X Y Z` followed by `mcmcp ui info --screenshot /tmp/machine.png` (hand off to `minecraft-mcmcp-ui` if GUI configuration changes are needed).
