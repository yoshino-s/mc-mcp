# Tech Mods Inspection & Telemetry Reference

MC MCP Bridge uses a **two-layer design** for tech mods with zero hard dependencies:

1. **Universal Capability & Telemetry Prober (`mcmcp machine inspect`)** — Always available regardless of which tech mods are installed. Automatically reflects:
   - NeoForge 1.21 `Capabilities.EnergyStorage`, `FluidHandler`, `ItemHandler`
   - Forge 1.20 `ForgeCapabilities.ENERGY`, `FLUID_HANDLER`, `ITEM_HANDLER`
   - Fabric `TeamReborn EnergyStorage`, `FluidStorage`, `ItemStorage`
   - Direct mod energy/fluid/chemical methods & common telemetry getters (progress, active, speed, temperature, redstone, multiblock).
   - Also automatically embedded inside `mcmcp block info` (`block_entity.capabilities`) and `mcmcp ui info` (`machine`).
2. **Deep Mod-Specific Integrations** — Conditionally registered only when the target mod is loaded (`mcmcp status` -> `integrations`).

## Target Resolution Order

When `-x -y -z` are omitted on `machine inspect` (and mod-specific commands):
1. Backing `BlockEntity` of the **currently open GUI** (unless `--no-open-ui` is passed)
2. Block under the player's **crosshair** (up to 8 blocks)

## Universal Inspection

```bash
mcmcp machine inspect
mcmcp machine inspect -x 100 -y 64 -z -20
mcmcp machine inspect -x 100 -y 64 -z -20 --side north   # Sided capability check
```

Output sections:
- `energy`: `{ stored, capacity, unit ("FE"/"EU"/"J"/"E"), percent, can_receive, can_extract }`
- `fluids`: Array of tanks `{ tank, fluid_id, display_name, amount_mb, capacity_mb, percent }`
- `chemicals`: Array of gas/infusion/pigment/slurry tanks `{ index, kind, chemical_id, amount_mb, capacity_mb }`
- `items`: Summary of item handler slots (non-empty items, capacity)
- `telemetry`: Common machine fields (progress, max_progress, working/active, temperature, etc.)

## Mod-Specific Commands

### Mekanism (`mekanism`)
```bash
mcmcp machine mek [-x X -y Y -z Z]
```
Reads: Joules & converted FE energy, fluid tanks, chemical tanks (Gas / Infusion / Pigment / Slurry), installed upgrades (Speed, Energy, Muffler, Filter, Gas, Anchor), side IO configuration (`ConfigComponent`), redstone mode, factory/machine progress, and multiblock structure stats (Fission/Fusion Reactor, Industrial Turbine, Thermoelectric Boiler, SPS, Induction Matrix).

### Thermal Series / CoFH (`thermal` / `thermal_expansion` / `cofh_core`)
```bash
mcmcp machine thermal [-x X -y Y -z Z]
```
Reads: RF energy storage, RF/t transfer & base speed, fluid tanks, installed augments, side IO config (`ReconfigControl`), redstone control, and active recipe/fuel progress.

### Powah! (`powah`)
```bash
mcmcp machine powah [-x X -y Y -z Z]
```
Reads: FE stored/capacity/generation, Reactor metrics (uraninite fuel, carbon, redstone, solid/liquid coolant, temperature, auto-mode), Ender Cell/Gate channel & energy, fluid tank, and Energizing Orb item buffer.

### GregTech CEu Modern (`gtceu`)
```bash
mcmcp machine gtceu [-x X -y Y -z Z]
```
Reads: `MetaMachine` definition & tier (ULV..MAX), EU energy container (stored, capacity, input/output voltage & amperage), import/export fluid tanks, `RecipeLogic` status/progress/active recipe, and multiblock structure formation state (auto-detects from open LDLib `ModularUI` too).

### Ender IO (`enderio`)
```bash
mcmcp machine enderio [-x X -y Y -z Z]
```
Reads: Machine FE energy & max usage, capacitor installation & base level, per-face IO config (`PUSH`/`PULL`/`BOTH`/`DISABLED`), redstone control & `can_act`, fluid tanks, crafting task progress, and Conduit Bundle conduit types + per-side connection states.

### Pipez (`pipez`)
```bash
mcmcp machine pipez [-x X -y Y -z Z]
mcmcp machine pipez-network [-x X -y Y -z Z --limit 64]
```
Reads: Pipe types (`Item`/`Fluid`/`Energy`/`Gas`/`Universal`), redstone power state, per-side extracting & disconnected flags, installed upgrade tier & stack, effective transfer rates & tick interval, redstone/distribution/filter modes, whitelist/blacklist filter entries (items, tags, NBT, exact/mod/tag), cached network connections, and full BFS contiguous pipe network scan (extracting faces + connected endpoint blocks).

### Extended Crafting (`extendedcrafting`)
```bash
mcmcp machine extcraft [-x X -y Y -z Z]
```
Reads: 3x3 / 5x5 / 7x7 / 9x9 Crafting Tables & Auto Tables (tier, grid items, FE energy, progress, `recipe_storage` saved recipes & selected slot, `is_running`), Crafting Core + nearby Pedestals (combination crafting progress, FE cost/rate, pedestal items), Quantum Compressor (material input count/target, catalyst, FE, ejecting/input-limit), and Ender Crafter / Flux Crafter (progress, nearby alternators/power, active recipe).

### Create / 机械动力 (`create`)
```bash
mcmcp machine create [-x X -y Y -z Z]
```
Reads: Kinetic telemetry (`speed_rpm`, `theoretical_speed_rpm`, `overstressed`, `is_source`, `network_capacity_su`, `network_stress_su`, `network_size`, block stress/capacity per RPM), Fluid Tank dimensions & fluid contents, Steam Boiler state (`boiler_level`, `active_heat`, `water_supply_mb_per_t`, `attached_engines`), Blaze Burner heat level & burn time, Depot held item, and Create 6.0 Logistics network ID.

### Oritech / 奥瑞科技 (`oritech`)
```bash
mcmcp machine oritech [-x X -y Y -z Z]
```
Reads: RF `energyStorage` (stored, capacity, maxInsert/maxExtract), recipe progress & `energy_per_tick`, redstone disabled flag, connected addons (`speed_multiplier`, `efficiency_multiplier`, `extra_chambers`), multiblock core assembly, fluid storages (`fluidStorage`, `inputStorage`, `outputStorage`, `boilerStorage`), and Particle Accelerator velocity.

### Botania / 植物魔法 (`botania`)
```bash
mcmcp machine botania [-x X -y Y -z Z]
```
Reads: Mana Pools / Spreaders / Generating & Functional Flowers (`current`, `max`, `percent`, `is_full`), attached Spark augment & color network, bound pool/spreader coordinates, flower `burn_time` & redstone signal, Runic Altar / Terrestrial Plate required mana, Petal Apothecary fluid, and inventory items.

### Modular Machinery / 模块化机械 & Custom Machinery (`modular_machinery_reborn` / `modularmachinery` / `custommachinery`)
```bash
mcmcp machine mm [-x X -y Y -z Z]
```
Reads: Machine blueprint ID & localized name, multiblock `structure_formed` state, crafting status & error message, active recipe & tick progress, and attached hatches/buses (`components` with IO type & component type).

### Draconic Evolution / 龙研 (`draconicevolution`)
```bash
mcmcp machine de [-x X -y Y -z Z]
```
Reads: Energy Core (tier 1..8, OP/FE stored/capacity, transfer rate, `structure_valid`), **Draconic Reactor** critical safety telemetry (`state`, `temperature_c`, `shield_charge`, `max_shield_charge`, `energy_saturation`, `reactable_fuel`, `converted_chaos`, `generation_rate_op_t`, `field_input_rate_op_t`, `fail_safe_mode`), Fusion Crafting Core (state, stage, active recipe, injector count), Energy Pylon output mode & linked core offset, and Energy Crystal links.

### Modern Industrialization (`modern_industrialization`)
```bash
mcmcp machine mi [-x X -y Y -z Z]
mcmcp machine mi-scan [-x X -y Y -z Z -r 16 --limit 50]
```
Reads: EU tier & energy buffer, active state, multiblock `multiblock_formed` shape validity, `crafter` progress/EU-per-tick/overclock efficiency ticks, installed upgrades, orientation & auto-extract, redstone control, nuclear reactor telemetry, barrel/tank/pipe buffers, and area scan of nearby MI machines.

### Immersive Engineering / 沉浸工艺 (`immersiveengineering`)
```bash
mcmcp machine ie [-x X -y Y -z Z]
mcmcp machine ie-wires [-x X -y Y -z Z]
```
Reads: IE multiblocks from master OR any dummy block (Crusher, Arc Furnace, Metal Press, Diesel Generator, Refinery, Squeezer, Fermenter, Mixer, Assembler, Coke Oven, Blast Furnace, Tank, Silo, Excavator), Capacitors (energy & 6-face IO config), Wire Connectors/Relays, Core Samples, and `GlobalWireNetwork` live topology/connections.

### Functional Storage (`functionalstorage`)
```bash
mcmcp machine fs [-x X -y Y -z Z]
mcmcp machine fs-controller [-x X -y Y -z Z --query STR --limit 100]
```
Reads: Drawers (1x1/1x2/2x2, Compacting, Fluid, Ender, Armory, Framed), Storage Controllers & Extensions — stored items/fluids with exact counts & capacities, lock/void/creative flags, storage multiplier, priority, ender frequency, installed storage/utility upgrades, and searchable Controller-wide aggregated inventory.

### Astral Sorcery / 星辉魔法 (`astralsorcery`)
```bash
mcmcp machine astral [-x X -y Y -z Z]
mcmcp machine astral-progress
```
Reads: Altars, Lightwells, Attunement Altars, Infusers, Chalices, Collector/Focus Crystals, Lenses, Prisms, Celestial Gateways, Tree Beacons, Cave Illuminators (tier, starlight/lumen, active recipe, constellation, liquid starlight, crystal attributes) AND player research tier, attuned/known constellations, perk level/exp, and Astral Tome knowledge.

### Industrial Foregoing / 工业先锋 (`industrialforegoing`)
```bash
mcmcp machine if [-x X -y Y -z Z]
mcmcp machine if-mycelial [--owner-uuid UUID]
```
Reads: FE energy, Titanium multi-fluid tanks, work/progress bars, installed speed/efficiency/processing/range addons, redstone mode & `shouldWork`, working area, laser depth/lenses, AND Mycelial Generator network status for Mycelial Reactor.

### Useless Mod / 无用之物 (`useless_mod`) & Useless Stretcher / 无用担架 (`useless_stretcher`)
```bash
mcmcp useless machine [-x X -y Y -z Z]
mcmcp useless wand-inspect [--slot auto|mainhand|offhand|0..35]
mcmcp useless wand-config [--mode NAME --enabled|--disabled] [--modes JSON] [--enchant silk_touch|fortune] [--tool-type MODE] [--wand-core default|angel|destruction]
mcmcp useless wand-action <teleport|summon_lightning|kill_aura_pulse|refresh_enchantments|use_on_block|use_on_entity> [-x X -y Y -z Z --entity-id ID --sneak]
mcmcp stretcher machine [-x X -y Y -z Z]
mcmcp stretcher staff-inspect [--slot auto] [--no-range-fields]
mcmcp stretcher staff-config [--speed N] [--mode normal|permanent|permanent_no_throttle] [--time-acceleration] [--phase] [--radiation-protection] [--fluid-collect --fluid-radius R --fluid-rate N] [k=v ...]
mcmcp stretcher staff-action <accelerate_block|accelerate_entity|accelerate_time|fluid_collect_tick|mark_apotheosis_table|set_apotheosis_tier|list_range_fields|toggle_range_field|rename_range_field> [...]
```
Reads & operates: Useless Mod machines (Advanced Alloy Furnace, Ore Generator, Thermostat, Creator Doll), carried **造化杖 (`EndlessBeafItem`)** with all 33 modes, enchantment/tool-type/wand-core settings & direct actions, PLUS Useless Stretcher machines (Omniversal Myriad, TwoI Doll Display) and carried extended **WondrousStaffItem** (speed gear, acceleration mode, phase, radiation protection, fluid collection, Apotheosis table marking/tiers, and `RangeAccelerationSavedData` range fields).

### PneumaticCraft: Repressurized (`pneumaticcraft`)
```bash
mcmcp machine pnc [-x X -y Y -z Z]
```
Reads: Air pressure (bar), danger & critical thresholds, air/volume (mL), heat exchanger temperature (°C/K), redstone controller, and upgrades.

### Extreme Reactors / Bigger Reactors (`bigreactors` / `biggerreactors`)
```bash
mcmcp machine reactor [-x X -y Y -z Z]
```
Reads: Reactor & Turbine multiblock `assembled`/`active` state, fuel/waste mB, fuel & casing temperatures (°C), FE/steam generation per tick, and Turbine rotor RPM, coils engaged, and blade efficiency.

### Flux Networks (`fluxnetworks`)
```bash
mcmcp machine flux [-x X -y Y -z Z]
```
Reads: Device type (Plug/Point/Controller/Storage), connected network ID & name, priority, transfer limit, surge/bypass flags, buffer, transfer rate, and network-wide total energy & plug/point/storage counts.

### Ars Nouveau / 新生魔艺 (`ars_nouveau`)
```bash
mcmcp machine ars [-x X -y Y -z Z]
mcmcp machine ars-magic [--known-glyphs]
```
Reads: Source stored/capacity/transfer rate, relay/splitter `linked_to`/`linked_from` coordinates, Enchanting Apparatus / Imbuement Chamber crafting progress & nearby Pedestal items, Ritual Brazier active ritual & consumed items, Spell Turret / Rune spell glyphs, AND player mana/max_mana/regen/book_tier, Spellbook spell slots/names/glyph recipes, and unlocked glyphs.

### Iron's Spells 'n Spellbooks / 铁魔法 (`irons_spellbooks`)
```bash
mcmcp machine irons [-x X -y Y -z Z]
mcmcp machine irons-magic [--no-scrolls]
```
Reads: Player mana & max mana, magic attributes (`spell_power`, `cooldown_reduction`, `cast_time_reduction`, `mana_regen`, `spell_resist`, `summon_damage`, school spell powers), active spell cooldowns & recasts, equipped Spellbook slots/spells/levels, carried scrolls/staves, AND Alchemist Cauldron fluid/heat/contents, Scroll Forge, Inscription Table, Arcane Anvil, and Pedestal blocks.

### Sophisticated Storage / 精妙存储 (`sophisticatedstorage`)
```bash
mcmcp machine sophstorage [-x X -y Y -z Z --search QUERY --limit 100]
```
Reads: Sophisticated Chests, Barrels, Limited Barrels, Shulker Boxes, and Storage Controllers — stack multiplier, total/used/empty slot counts, aggregated stored items (searchable), memorized/locked slots, installed upgrades (Stack, Magnet, Pickup, Filter, Void, Smelting, Compacting, Tank, Battery, Feeding, Compression, etc.) with enabled/disabled state, tank fluids, battery FE, and Storage Controller linked-block count & bounds.

### Sophisticated Backpacks / [SBP] 精妙背包 (`sophisticatedbackpacks`)
```bash
mcmcp machine sbp [-x X -y Y -z Z --search QUERY --limit 100 --placed-only]
```
Reads: Equipped and carried backpacks across Curios/Trinkets back slots, armor chest slot, mainhand/offhand, and player inventory, PLUS placed backpack blocks in-world — backpack tier/UUID, stack multiplier, slot utilization, searchable stored items, installed upgrades (enabled/disabled), tank fluids, battery FE, and memorized slots.

### Productive Bees (`productivebees`)
```bash
mcmcp machine bees [-x X -y Y -z Z]
```
Reads: Beehive occupant count & max bees, bee list, simulator upgrade state, installed upgrades, and Centrifuge progress, FE energy & fluid tank.

### Just Dire Things / Just Dyna Things / JDTE (`justdirethings` / `justdynathings` / `jdte`)
```bash
mcmcp machine jdt [-x X -y Y -z Z]
```
Reads: `BaseMachineBE` tick speed, operation ticks, direction, running state, FE energy & FE/t, fluid tanks, `AreaAffectingData` radius/offset, `RedstoneControlData`, `FilterData`, `GooBlockBE_Base` / `BaseFEGooBE` tier, alive flag & per-side conversion timers, Solar/Paradox/Burn telemetry, and machine inventory.

### ExtendedAE & ExtendedAE Plus (`extendedae` / `extendedae_plus`)
```bash
mcmcp machine eae [-x X -y Y -z Z]
mcmcp ae2 eae-scan [--limit 100]
```
Reads: AE2 grid node health, ExPatternProvider logic (`busy`, `blocking_mode`, `locked_reason`, `send_list_size`, `return_inv_empty`), Assembler Matrix cluster cores & encoded patterns, Wireless Connector/Hub/Transceiver frequency/link/master mode, Crystal Assembler/Circuit Cutter/ExInscriber progress & tanks, and EAEP Entity Ticker tick multiplier & power cost.

### AE2 Crystal Science / 水晶科技 (`ae2cs`)
```bash
mcmcp machine ae2cs [-x X -y Y -z Z]
```
Reads: AE2 grid node health, self-powered AE buffer, AE2CS Pattern Provider logic, modular `MachineComponentContainer` components (progress, energy, fluids), power generation rate, wireless frequency, and upgrades.

### AE2 Lightning Tech & Thunderbolt / 闪电科技 (`ae2lt` / `thunderbolt`)
```bash
mcmcp machine ae2lt [-x X -y Y -z Z]
mcmcp ae2 ae2lt-overview [--limit 100]
```
Reads: Overloaded Pattern Providers, Tianshu Supercomputer / Matrix Controller formation, selected planning algorithm, parallelism, storage bytes, Lightning Chamber progress/charge, and registered Thunderbolt planning engines + grid-resolved policy chain.

### OmniSequence: Transfinite / 万象构序 (`molecularmanipulator`)
```bash
mcmcp machine omni [-x X -y Y -z Z]
mcmcp ae2 omni-overview [--limit 100]
```
Reads: `OmniComputationCoreBlockEntity` multiblock formation, single-block/layout mode, active/completed material calculations, calculation latency, virtual CPU count & busy count, suspended states, quantum wireless frequency/link, and active grid planning controller.

### NeoECO AE Extension / "neo eco" (`neoecoae` / `neoecoprototype`)
```bash
mcmcp machine neoeco [-x X -y Y -z Z]
mcmcp ae2 neoeco-overview [--limit 100]
```
Reads: ECO Computation/Storage/Crafting multiblocks, Integrated & Large Integrated Working Stations (heat/max heat, active cooling, overclock, coolant fluid tanks, FE energy, progress), Pattern Push Diagnostics (`ECOPatternPushDiagnostics`), and network-wide ECO crafting planner settings (cycle planning, lite crafting / ignore substitutions, fuzzy IDs).

### Universal 5-Layer Fallback for ANY Unlisted Mod (All 400+ ATM10 Mods & Beyond)
Even when a mod is NOT in the 33 dedicated integrations (e.g., Mystical Agriculture, Occultism, LaserIO, XNet, Modular Routers, Super Factory Manager, Hostile Neural Networks, Functional Storage, Iron Furnaces, Actually Additions, EvilCraft, Forbidden & Arcanus, Mahou Tsukai, Immersive Engineering, RFTools, Tech Reborn):
`mcmcp machine inspect` automatically runs **5 universal fallback layers**:
1. **Auto 6-Face Capability Sweep**: Probes null-side first, then automatically sweeps `UP/DOWN/NORTH/SOUTH/EAST/WEST` for Energy, Fluids, Items, and Chemicals (reporting `detected_on_side`).
2. **Standard Resource Buffers**: NeoForge 1.21 Capabilities, Forge 1.20 Capabilities, Fabric Transfer API / TeamReborn Energy, Mekanism Chemical tanks, and vanilla `Container`.
3. **Safe Zero-Arg Reflection Introspector (`telemetry`)**: Safely scans non-vanilla getters returning immutable scalars/enums/positions (`pressure`, `heat`, `source`, `mana`, `progress`, `fuel`, `speed`, `tier`, `mode`, `channel`, `network`, `formed`, `active`, etc.) with zero side effects.
4. **Cross-Version Structured Live NBT Telemetry (`nbt_telemetry`)**: Summarizes live `CompoundTag` state into compact, depth-bounded JSON — surfacing private-field / NBT-only mod data (e.g. data models, filter cards, router modules, drawer quantities, bee genetics, SFM programs).
5. **Routing & Interface Hints (`mod_id`, `mod_interfaces`, `suggested_tool`)**: Identifies the owning mod and tells the agent whether a deeper mod-specific tool is available.
