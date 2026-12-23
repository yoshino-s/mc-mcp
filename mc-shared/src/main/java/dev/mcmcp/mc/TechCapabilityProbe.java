package dev.mcmcp.mc;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import dev.mcmcp.core.util.ReflectUtil;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.ByteArrayTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.LongArrayTag;
import net.minecraft.nbt.NumericTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.Container;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.material.Fluid;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Universal tech-mod BlockEntity inspector.
 * Works across Fabric, Forge, and NeoForge (MC 1.20.x & 1.21.x) via safe reflection
 * with zero hard dependencies on any loader capability API or tech mod.
 * Automatically extracts Energy (FE/RF/EU/J), Fluid Tanks, Chemical/Gas Tanks, Item Handlers,
 * and common machine progress/status fields for Mekanism, Thermal, Powah, GTCEu, AE2,
 * Create, EnderIO, Immersive Engineering, Industrial Foregoing, RFTools, and more.
 */
final class TechCapabilityProbe {
    private TechCapabilityProbe() {}

    static JsonObject probeBlockEntity(McCommonGameBridge bridge, Level level, BlockPos pos, BlockEntity be, Direction side, Player player) {
        JsonObject out = new JsonObject();
        if (be == null) return out;

        McVersionShim shim = bridge.getShim();

        // 0. Mod identification & suggested specialized tool (if any)
        String beId = shim.getBlockEntityTypeId(be.getType());
        if (beId != null) {
            String ns = McCommonGameBridge.namespaceOf(beId);
            out.addProperty("mod_id", ns);
            String suggested = suggestDeepTool(ns);
            if (suggested != null) {
                out.addProperty("suggested_tool", suggested);
            }
        }

        // 1. Energy (FE / RF / EU / J / E) — auto-sweep 6 faces if null-side returns empty
        JsonObject energy = probeEnergy(level, pos, be, side);
        if ((energy == null || energy.size() == 0) && side == null) {
            for (Direction d : Direction.values()) {
                energy = probeEnergy(level, pos, be, d);
                if (energy != null && energy.size() > 0) {
                    energy.addProperty("detected_on_side", d.getName());
                    break;
                }
            }
        }
        if (energy != null && energy.size() > 0) {
            out.add("energy", energy);
        }

        // 2. Fluid tanks — auto-sweep 6 faces if null-side returns empty
        JsonArray fluids = probeFluids(shim, level, pos, be, side);
        if (fluids.isEmpty() && side == null) {
            for (Direction d : Direction.values()) {
                fluids = probeFluids(shim, level, pos, be, d);
                if (!fluids.isEmpty()) {
                    out.addProperty("fluid_detected_on_side", d.getName());
                    break;
                }
            }
        }
        if (!fluids.isEmpty()) {
            out.add("fluid_tanks", fluids);
        }

        // 3. Chemical / Gas / Slurry / Infusion tanks (Mekanism etc.)
        JsonArray chemicals = probeChemicals(be);
        if (!chemicals.isEmpty()) {
            out.add("chemical_tanks", chemicals);
        }

        // 4. Item handler (IItemHandler / Fabric ItemStorage / Container) — auto-sweep 6 faces if null-side returns empty
        JsonObject items = probeItems(bridge, level, pos, be, side, player);
        if ((items == null || items.size() == 0) && side == null) {
            for (Direction d : Direction.values()) {
                items = probeItems(bridge, level, pos, be, d, player);
                if (items != null && items.size() > 0) {
                    items.addProperty("detected_on_side", d.getName());
                    break;
                }
            }
        }
        if (items != null && items.size() > 0) {
            out.add("item_handler", items);
        }

        // 5. Common machine telemetry + universal safe reflection introspector for ANY unlisted mod
        JsonObject telemetry = probeCommonTelemetry(be);
        JsonObject autoTelemetry = probeAutoTelemetry(shim, be);
        for (String k : autoTelemetry.keySet()) {
            if (!telemetry.has(k)) {
                telemetry.add(k, autoTelemetry.get(k));
            }
        }
        if (telemetry.size() > 0) {
            out.add("telemetry", telemetry);
        }

        // 6. Universal Fallback: Structured BlockEntity NBT summary (works for ALL 400+ ATM10 & unlisted mods)
        JsonObject nbtSummary = probeStructuredNbt(shim, be, level);
        if (nbtSummary.size() > 0) {
            out.add("nbt_telemetry", nbtSummary);
        }

        // 7. Mod-defined interfaces hint (useful for agents diagnosing unfamiliar mods)
        JsonArray ifaces = collectModInterfaces(be);
        if (!ifaces.isEmpty()) {
            out.add("mod_interfaces", ifaces);
        }

        return out;
    }

    /**
     * Attempts to locate the backing BlockEntity of an open GUI Screen or AbstractContainerMenu.
     */
    static BlockEntity findBlockEntityFromUi(Object screen, Object menu, Level preferredLevel) {
        BlockPos foundPos = null;
        BlockEntity foundBe = null;

        // 1. LDLib ModularUIGuiContainer -> modularUI.holder
        if (screen != null) {
            Object mui = ReflectUtil.getField(screen, "modularUI");
            if (mui != null) {
                Object holder = ReflectUtil.getField(mui, "holder");
                if (holder instanceof BlockEntity be) foundBe = be;
                else if (holder != null) {
                    Object pos = ReflectUtil.invoke(holder, "getPos");
                    if (pos instanceof BlockPos bp) foundPos = bp;
                    else {
                        Object tile = ReflectUtil.getField(holder, "holder");
                        if (tile instanceof BlockEntity be) foundBe = be;
                    }
                }
            }
        }

        // 2. Inspect common Menu getters/fields (Mekanism, Thermal, Powah, AE2, Create, EnderIO, Titanium, SophisticatedCore, MI, IE, Oritech)
        if (foundBe == null && foundPos == null && menu != null) {
            for (String mName : new String[]{
                    "getTileEntity", "getBlockEntity", "getTile", "getHost", "getTarget",
                    "getMachine", "getProvider", "getBlockEntityTarget"
            }) {
                Object cand = ReflectUtil.invoke(menu, mName);
                if (cand instanceof BlockEntity be) {
                    foundBe = be;
                    break;
                }
                if (cand != null) {
                    Object beFromHost = ReflectUtil.invoke(cand, "getBlockEntity");
                    if (beFromHost == null) beFromHost = ReflectUtil.invoke(cand, "getTileEntity");
                    if (beFromHost instanceof BlockEntity be) {
                        foundBe = be;
                        break;
                    }
                    Object posFromHost = ReflectUtil.invoke(cand, "getBlockPos");
                    if (posFromHost instanceof BlockPos bp) {
                        foundPos = bp;
                        break;
                    }
                }
            }
            if (foundBe == null && foundPos == null) {
                for (String posMethod : new String[]{"getStorageBlockPos", "getBlockPos", "getPos"}) {
                    Object cand = ReflectUtil.invoke(menu, posMethod);
                    if (cand instanceof BlockPos bp) {
                        foundPos = bp;
                        break;
                    }
                    if (cand instanceof java.util.Optional<?> opt && opt.isPresent() && opt.get() instanceof BlockPos bp) {
                        foundPos = bp;
                        break;
                    }
                }
            }
            if (foundBe == null && foundPos == null) {
                // Modern Industrialization MachineMenuClient -> guiParams.blockPos
                Object guiParams = ReflectUtil.invoke(menu, "getGuiParams");
                if (guiParams == null) guiParams = ReflectUtil.getField(menu, "guiParams");
                if (guiParams != null) {
                    Object bp = ReflectUtil.getField(guiParams, "blockPos");
                    if (bp instanceof BlockPos pos) foundPos = pos;
                }
            }
            if (foundBe == null && foundPos == null) {
                for (String fName : new String[]{
                        "blockEntity", "tile", "tileEntity", "te", "machine", "host", "be",
                        "container", "provider", "storageWrapper"
                }) {
                    Object cand = ReflectUtil.getField(menu, fName);
                    if (cand instanceof BlockEntity be) {
                        foundBe = be;
                        break;
                    }
                    if (cand != null) {
                        Object be2 = ReflectUtil.invoke(cand, "getBlockEntity");
                        if (be2 instanceof BlockEntity be) {
                            foundBe = be;
                            break;
                        }
                    }
                }
            }
            // Fallback: scan declared fields of menu hierarchy for any BlockEntity or BlockPos instance
            if (foundBe == null && foundPos == null) {
                Class<?> c = menu.getClass();
                for (int depth = 0; c != null && c != Object.class && depth < 5 && foundBe == null && foundPos == null; depth++, c = c.getSuperclass()) {
                    for (Field f : c.getDeclaredFields()) {
                        try {
                            if (BlockEntity.class.isAssignableFrom(f.getType())) {
                                f.setAccessible(true);
                                Object v = f.get(menu);
                                if (v instanceof BlockEntity be) {
                                    foundBe = be;
                                    break;
                                }
                            } else if (BlockPos.class.isAssignableFrom(f.getType())) {
                                f.setAccessible(true);
                                Object v = f.get(menu);
                                if (v instanceof BlockPos bp && !bp.equals(BlockPos.ZERO)) {
                                    foundPos = bp;
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
        }

        if (foundBe != null) {
            foundPos = foundBe.getBlockPos();
        }
        if (foundPos != null && preferredLevel != null) {
            BlockEntity serverBe = preferredLevel.getBlockEntity(foundPos);
            if (serverBe != null) return serverBe;
        }
        return foundBe;
    }

    // --- Energy ---

    private static JsonObject probeEnergy(Level level, BlockPos pos, BlockEntity be, Direction side) {
        // NeoForge 1.21+ Capabilities.EnergyStorage.BLOCK
        Object cap = getNeoForgeCapability(level, pos, side, "net.neoforged.neoforge.capabilities.Capabilities$EnergyStorage", "BLOCK");
        if (cap == null) {
            // Forge 1.19.2–1.20.x ForgeCapabilities.ENERGY
            cap = getForgeCapability(be, side, "net.minecraftforge.common.capabilities.ForgeCapabilities", "ENERGY");
        }
        if (cap == null) {
            // Forge 1.18.2 CapabilityEnergy.ENERGY
            cap = getForgeCapability(be, side, "net.minecraftforge.energy.CapabilityEnergy", "ENERGY");
        }
        if (cap != null) {
            JsonObject o = serializeFeStorage(cap, "FE");
            if (o != null) return o;
        }

        // Fabric TeamReborn Energy API
        Object fabricEnergy = getFabricSidedStorage(level, pos, side, "team.reborn.energy.api.EnergyStorage", "SIDED");
        if (fabricEnergy != null) {
            long stored = ReflectUtil.asLong(ReflectUtil.invoke(fabricEnergy, "getAmount"), -1L);
            long capacity = ReflectUtil.asLong(ReflectUtil.invoke(fabricEnergy, "getCapacity"), -1L);
            if (capacity > 0 || stored >= 0) {
                JsonObject o = new JsonObject();
                o.addProperty("unit", "E");
                o.addProperty("stored", stored);
                o.addProperty("capacity", capacity);
                if (capacity > 0) o.addProperty("fill_percent", round2((stored * 100.0) / capacity));
                return o;
            }
        }

        // Direct BlockEntity methods (Thermal, Powah, GTCEu, Mekanism, AE2, etc.)
        for (String getter : new String[]{"getEnergyStorage", "getEnergy", "getEnergyContainer"}) {
            Object obj = ReflectUtil.invoke(be, getter);
            if (obj != null) {
                JsonObject o = serializeFeStorage(obj, "FE");
                if (o != null) return o;
            }
        }

        // Direct methods on BlockEntity itself
        JsonObject direct = serializeFeStorage(be, "FE");
        if (direct != null) return direct;

        // Mekanism energy containers fallback (Joules -> FE)
        Object mekContainers = invokeNullOrZeroArg(be, "getEnergyContainers");
        if (mekContainers instanceof Collection<?> list && !list.isEmpty()) {
            Object first = list.iterator().next();
            if (first != null) {
                double j = parseDouble(ReflectUtil.invoke(first, "getEnergy"));
                double maxJ = parseDouble(ReflectUtil.invoke(first, "getMaxEnergy"));
                if (maxJ > 0) {
                    JsonObject o = new JsonObject();
                    o.addProperty("unit", "J/FE");
                    o.addProperty("stored_joules", Math.round(j));
                    o.addProperty("capacity_joules", Math.round(maxJ));
                    o.addProperty("stored", Math.round(j / 2.5));
                    o.addProperty("capacity", Math.round(maxJ / 2.5));
                    o.addProperty("fill_percent", round2((j * 100.0) / maxJ));
                    return o;
                }
            }
        }

        return null;
    }

    private static JsonObject serializeFeStorage(Object obj, String unit) {
        Object storedObj = ReflectUtil.invoke(obj, "getEnergyStored");
        Object maxObj = ReflectUtil.invoke(obj, "getMaxEnergyStored");
        if (maxObj == null) maxObj = ReflectUtil.invoke(obj, "getCapacity");
        if (maxObj == null) maxObj = ReflectUtil.invoke(obj, "getEnergyCapacity");
        if (storedObj instanceof Number sn && maxObj instanceof Number mn && mn.longValue() > 0) {
            long stored = sn.longValue();
            long max = mn.longValue();
            JsonObject o = new JsonObject();
            o.addProperty("unit", unit);
            o.addProperty("stored", stored);
            o.addProperty("capacity", max);
            o.addProperty("fill_percent", round2((stored * 100.0) / max));
            Object canExtract = ReflectUtil.invoke(obj, "canExtract");
            if (canExtract instanceof Boolean b) o.addProperty("can_extract", b);
            Object canReceive = ReflectUtil.invoke(obj, "canReceive");
            if (canReceive instanceof Boolean b) o.addProperty("can_receive", b);
            return o;
        }
        return null;
    }

    // --- Fluids ---

    private static JsonArray probeFluids(McVersionShim shim, Level level, BlockPos pos, BlockEntity be, Direction side) {
        JsonArray arr = new JsonArray();

        // 1. NeoForge 1.21+ Capabilities.FluidHandler.BLOCK
        Object handler = getNeoForgeCapability(level, pos, side, "net.neoforged.neoforge.capabilities.Capabilities$FluidHandler", "BLOCK");
        if (handler == null) {
            // 2. Forge 1.19.2–1.20.x ForgeCapabilities.FLUID_HANDLER
            handler = getForgeCapability(be, side, "net.minecraftforge.common.capabilities.ForgeCapabilities", "FLUID_HANDLER");
        }
        if (handler == null) {
            // 2b. Forge 1.18.2 CapabilityFluidHandler.FLUID_HANDLER_CAPABILITY
            handler = getForgeCapability(be, side, "net.minecraftforge.fluids.capability.CapabilityFluidHandler", "FLUID_HANDLER_CAPABILITY");
        }
        if (handler != null) {
            extractFromFluidHandler(shim, handler, arr);
            if (!arr.isEmpty()) return arr;
        }

        // 3. Fabric FluidStorage.SIDED
        Object fabricFluid = getFabricSidedStorage(level, pos, side, "net.fabricmc.fabric.api.transfer.v1.fluid.FluidStorage", "SIDED");
        if (fabricFluid instanceof Iterable<?> views) {
            int idx = 0;
            for (Object view : views) {
                long cap = ReflectUtil.asLong(ReflectUtil.invoke(view, "getCapacity"), 0L);
                long amount = ReflectUtil.asLong(ReflectUtil.invoke(view, "getAmount"), 0L);
                Object resource = ReflectUtil.invoke(view, "getResource");
                Object fluid = ReflectUtil.invoke(resource, "getFluid");
                JsonObject to = new JsonObject();
                to.addProperty("index", idx++);
                to.addProperty("empty", amount <= 0);
                // Fabric droplets: 81000 droplets = 1000 mB
                to.addProperty("amount_droplets", amount);
                to.addProperty("amount_mb", Math.round(amount / 81.0));
                to.addProperty("capacity_mb", Math.round(cap / 81.0));
                if (amount > 0 && fluid instanceof Fluid f) {
                    to.addProperty("fluid_id", shim.getFluidId(f));
                }
                if (cap > 0) to.addProperty("fill_percent", round2((amount * 100.0) / cap));
                arr.add(to);
            }
            if (!arr.isEmpty()) return arr;
        }

        // 4. Direct FluidHandler methods on BlockEntity or sub-handlers (Thermal, Powah, Mekanism)
        extractFromFluidHandler(shim, be, arr);
        if (!arr.isEmpty()) return arr;

        for (String getter : new String[]{"getTankInv", "getTank", "getFluidHandler"}) {
            Object sub = ReflectUtil.invoke(be, getter);
            if (sub != null) {
                extractFromFluidHandler(shim, sub, arr);
                if (!arr.isEmpty()) return arr;
            }
        }

        // 5. Mekanism getFluidTanks(null)
        Object mekTanks = invokeNullOrZeroArg(be, "getFluidTanks");
        if (mekTanks instanceof Collection<?> list) {
            int idx = 0;
            for (Object t : list) {
                if (t == null) continue;
                int cap = ReflectUtil.asInt(ReflectUtil.invoke(t, "getCapacity"), 0);
                Object fs = ReflectUtil.invoke(t, "getFluid");
                arr.add(serializeFluidStack(shim, idx++, fs, cap));
            }
        }

        return arr;
    }

    static void extractFromFluidHandler(McVersionShim shim, Object handler, JsonArray out) {
        if (handler == null) return;
        Object countObj = ReflectUtil.invoke(handler, "getTanks");
        if (!(countObj instanceof Number n)) return;
        int count = Math.min(n.intValue(), 64);
        for (int i = 0; i < count; i++) {
            Object fs = ReflectUtil.invoke(handler, "getFluidInTank", i);
            int cap = ReflectUtil.asInt(ReflectUtil.invoke(handler, "getTankCapacity", i), 0);
            out.add(serializeFluidStack(shim, i, fs, cap));
        }
    }

    static JsonObject serializeFluidStack(McVersionShim shim, int index, Object fluidStack, int capacityMb) {
        JsonObject to = new JsonObject();
        to.addProperty("index", index);
        int amount = ReflectUtil.asInt(ReflectUtil.invoke(fluidStack, "getAmount"), 0);
        boolean empty = amount <= 0 || ReflectUtil.asBoolean(ReflectUtil.invoke(fluidStack, "isEmpty"), false);
        to.addProperty("empty", empty);
        to.addProperty("amount_mb", amount);
        to.addProperty("capacity_mb", capacityMb);
        if (!empty && fluidStack != null) {
            Object fluidObj = ReflectUtil.invoke(fluidStack, "getFluid");
            if (fluidObj instanceof Fluid f) {
                to.addProperty("fluid_id", shim.getFluidId(f));
            } else if (fluidObj != null) {
                to.addProperty("fluid_id", fluidObj.toString());
            }
            Object name = ReflectUtil.invoke(fluidStack, "getHoverName");
            if (name == null) name = ReflectUtil.invoke(fluidStack, "getDisplayName");
            if (name != null) {
                Object str = ReflectUtil.invoke(name, "getString");
                if (str != null) to.addProperty("display_name", str.toString());
            }
        }
        if (capacityMb > 0) to.addProperty("fill_percent", round2((amount * 100.0) / capacityMb));
        return to;
    }

    // --- Chemicals / Gases ---

    private static JsonArray probeChemicals(BlockEntity be) {
        JsonArray arr = new JsonArray();
        String[][] methods = {
                {"getChemicalTanks", "chemical"},
                {"getGasTanks", "gas"},
                {"getInfusionTanks", "infusion"},
                {"getPigmentTanks", "pigment"},
                {"getSlurryTanks", "slurry"}
        };
        for (String[] pair : methods) {
            Object tanks = invokeNullOrZeroArg(be, pair[0]);
            if (!(tanks instanceof Collection<?> list)) continue;
            int idx = 0;
            for (Object t : list) {
                if (t == null) continue;
                long cap = ReflectUtil.asLong(ReflectUtil.invoke(t, "getCapacity"), 0L);
                Object stack = ReflectUtil.invoke(t, "getStack");
                long amount = ReflectUtil.asLong(ReflectUtil.invoke(stack, "getAmount"), 0L);
                boolean empty = amount <= 0 || ReflectUtil.asBoolean(ReflectUtil.invoke(stack, "isEmpty"), false);
                JsonObject o = new JsonObject();
                o.addProperty("category", pair[1]);
                o.addProperty("index", idx++);
                o.addProperty("empty", empty);
                o.addProperty("amount_mb", amount);
                o.addProperty("capacity_mb", cap);
                if (!empty && stack != null) {
                    Object reg = ReflectUtil.invoke(stack, "getTypeRegistryName");
                    if (reg == null) {
                        Object ch = ReflectUtil.invoke(stack, "getChemical");
                        if (ch == null) ch = ReflectUtil.invoke(stack, "getType");
                        reg = ReflectUtil.invoke(ch, "getRegistryName");
                        if (reg == null && ch != null) reg = ch.toString();
                    }
                    o.addProperty("chemical", String.valueOf(reg));
                }
                if (cap > 0) o.addProperty("fill_percent", round2((amount * 100.0) / cap));
                arr.add(o);
            }
        }
        return arr;
    }

    // --- Items ---

    private static JsonObject probeItems(McCommonGameBridge bridge, Level level, BlockPos pos, BlockEntity be, Direction side, Player player) {
        Object handler = getNeoForgeCapability(level, pos, side, "net.neoforged.neoforge.capabilities.Capabilities$ItemHandler", "BLOCK");
        if (handler == null) {
            handler = getForgeCapability(be, side, "net.minecraftforge.common.capabilities.ForgeCapabilities", "ITEM_HANDLER");
        }
        if (handler == null) {
            handler = getForgeCapability(be, side, "net.minecraftforge.items.CapabilityItemHandler", "ITEM_HANDLER_CAPABILITY");
        }
        if (handler != null) {
            int slots = ReflectUtil.asInt(ReflectUtil.invoke(handler, "getSlots"), 0);
            if (slots > 0) {
                JsonObject o = new JsonObject();
                o.addProperty("total_slots", slots);
                JsonArray arr = new JsonArray();
                int limit = Math.min(slots, 108);
                for (int i = 0; i < limit; i++) {
                    Object stObj = ReflectUtil.invoke(handler, "getStackInSlot", i);
                    if (stObj instanceof ItemStack st && !st.isEmpty()) {
                        JsonObject so = bridge.serializeItemStack(st, player, level, false, false);
                        so.addProperty("slot", i);
                        arr.add(so);
                    }
                }
                o.addProperty("occupied_slots", arr.size());
                o.add("items", arr);
                return o;
            }
        }

        if (be instanceof Container cont) {
            int slots = cont.getContainerSize();
            JsonObject o = new JsonObject();
            o.addProperty("total_slots", slots);
            JsonArray arr = new JsonArray();
            for (int i = 0; i < Math.min(slots, 108); i++) {
                ItemStack st = cont.getItem(i);
                if (!st.isEmpty()) {
                    JsonObject so = bridge.serializeItemStack(st, player, level, false, false);
                    so.addProperty("slot", i);
                    arr.add(so);
                }
            }
            o.addProperty("occupied_slots", arr.size());
            o.add("items", arr);
            return o;
        }
        return null;
    }

    // --- Common Machine Telemetry ---

    private static JsonObject probeCommonTelemetry(BlockEntity be) {
        JsonObject t = new JsonObject();
        putBool(t, "active", ReflectUtil.invoke(be, "isActive"));
        if (!t.has("active")) putBool(t, "active", ReflectUtil.invoke(be, "getActive"));
        if (!t.has("active")) putBool(t, "active", ReflectUtil.invoke(be, "isRunning"));

        putNum(t, "progress", ReflectUtil.invoke(be, "getProgress"));
        putNum(t, "max_progress", ReflectUtil.invoke(be, "getMaxProgress"));
        putNum(t, "scaled_progress", ReflectUtil.invoke(be, "getScaledProgress"));
        putNum(t, "temperature", ReflectUtil.invoke(be, "getTemperature"));

        Object rs = ReflectUtil.invoke(be, "getRedstoneMode");
        if (rs == null) rs = ReflectUtil.invoke(be, "getControlType");
        if (rs != null) t.addProperty("redstone_mode", rs.toString());

        return t;
    }

    // --- Universal Fallback Engine for Unlisted Mods (ATM10 & Any Modpack) ---

    private static final String[] TELEMETRY_KEYWORDS = {
            "energy", "power", "mana", "source", "pressure", "air", "heat", "temp", "progress",
            "cook", "burn", "fuel", "speed", "rate", "efficiency", "overclock", "tier", "level",
            "active", "working", "running", "formed", "assembled", "valid", "enabled", "disabled",
            "redstone", "mode", "channel", "network", "priority", "limit", "range", "radius",
            "capacity", "stored", "percent", "ratio", "charge", "shield", "saturation", "reactivity",
            "rpm", "stress", "steam", "honey", "bee", "occupant", "owner", "locked", "filter",
            "status", "error", "recipe", "stage", "phase", "cooldown", "delay", "flux", "soul",
            "blood", "essence", "ember", "aura", "vis", "aspect", "xp", "experience", "waste"
    };

    private static final String[] BLOCKED_METHOD_FRAGMENTS = {
            "create", "reset", "clear", "remove", "pop", "extract", "consume", "drain", "take",
            "next", "poll", "update", "sync", "packet", "render", "model", "shape", "voxel",
            "bounding", "aabb", "hash", "serialize", "save", "load", "write", "read", "copy",
            "clone", "destroy", "drop", "open", "close", "menu", "screen", "gui", "client",
            "server", "world", "chunk", "player", "entity", "persistent", "tiledata", "capabilit",
            "container", "inventory", "handler", "tick", "mark", "set", "add", "put", "push"
    };

    /**
     * Safely discovers zero-arg telemetry getters on ANY mod's BlockEntity returning immutable
     * scalar/value types (Number, Boolean, Enum, String, Component, BlockPos, ResourceLocation).
     */
    private static JsonObject probeAutoTelemetry(McVersionShim shim, BlockEntity be) {
        JsonObject out = new JsonObject();
        Set<String> seen = new LinkedHashSet<>();
        int count = 0;

        Class<?> cls = be.getClass();
        while (cls != null && cls != BlockEntity.class && cls != Object.class && count < 40) {
            String pkg = cls.getName();
            if (pkg.startsWith("net.minecraft.") || pkg.startsWith("java.") || pkg.startsWith("com.mojang.")) {
                break;
            }
            for (Method m : cls.getDeclaredMethods()) {
                if (count >= 40) break;
                if (!Modifier.isPublic(m.getModifiers()) || Modifier.isStatic(m.getModifiers())) continue;
                if (m.getParameterCount() != 0) continue;
                String name = m.getName();
                if (!seen.add(name)) continue;
                if (!(name.startsWith("get") || name.startsWith("is") || name.startsWith("has"))) continue;
                if (!isSafeScalarReturnType(shim, m.getReturnType())) continue;

                String lower = name.toLowerCase(Locale.ROOT);
                if (containsAny(lower, BLOCKED_METHOD_FRAGMENTS)) continue;
                if (!containsAny(lower, TELEMETRY_KEYWORDS)) continue;

                try {
                    Object val = m.invoke(be);
                    if (val == null) continue;
                    String key = toSnakeKey(name);
                    if (key.isEmpty() || out.has(key)) continue;
                    if (addScalarValue(shim, out, key, val)) {
                        count++;
                    }
                } catch (Throwable ignored) {
                }
            }
            cls = cls.getSuperclass();
        }
        return out;
    }

    private static boolean isSafeScalarReturnType(McVersionShim shim, Class<?> rt) {
        if (rt == void.class) return false;
        return rt.isPrimitive()
                || Number.class.isAssignableFrom(rt)
                || rt == Boolean.class
                || rt == String.class
                || rt.isEnum()
                || Component.class.isAssignableFrom(rt)
                || shim.isResourceIdClass(rt)
                || BlockPos.class.isAssignableFrom(rt);
    }

    private static boolean addScalarValue(McVersionShim shim, JsonObject out, String key, Object val) {
        if (val instanceof Boolean b) {
            out.addProperty(key, b);
            return true;
        }
        if (val instanceof Float f) {
            if (Float.isNaN(f) || Float.isInfinite(f)) return false;
            out.addProperty(key, round2(f));
            return true;
        }
        if (val instanceof Double d) {
            if (Double.isNaN(d) || Double.isInfinite(d)) return false;
            out.addProperty(key, round2(d));
            return true;
        }
        if (val instanceof Number n) {
            out.addProperty(key, n);
            return true;
        }
        if (val instanceof Enum<?> e) {
            out.addProperty(key, e.name());
            return true;
        }
        if (val instanceof Component c) {
            String s = c.getString();
            if (!s.isBlank() && s.length() <= 160) {
                out.addProperty(key, s);
                return true;
            }
            return false;
        }
        if (val instanceof BlockPos bp) {
            out.addProperty(key, bp.getX() + ", " + bp.getY() + ", " + bp.getZ());
            return true;
        }
        if (shim.isResourceId(val)) {
            out.addProperty(key, val.toString());
            return true;
        }
        if (val instanceof String s) {
            if (!s.isBlank() && s.length() <= 160) {
                out.addProperty(key, s);
                return true;
            }
        }
        return false;
    }

    private static boolean containsAny(String haystack, String[] needles) {
        for (String n : needles) {
            if (haystack.contains(n)) return true;
        }
        return false;
    }

    private static String toSnakeKey(String methodName) {
        String base = methodName;
        if (base.startsWith("get") && base.length() > 3) base = base.substring(3);
        else if (base.startsWith("is") && base.length() > 2) base = base.substring(2);
        else if (base.startsWith("has") && base.length() > 3) base = base.substring(3);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < base.length(); i++) {
            char c = base.charAt(i);
            if (Character.isUpperCase(c)) {
                if (i > 0 && Character.isLowerCase(base.charAt(i - 1))) sb.append('_');
                sb.append(Character.toLowerCase(c));
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /**
     * Cross-version (MC 1.20.x & 1.21.x) structured BlockEntity NBT telemetry summarizer.
     * Ensures even mods with zero public API getters expose full live state (energy, fluid, recipes,
     * upgrades, bees, cards, modules, programs, buffers) in compact LLM-friendly JSON.
     */
    private static JsonObject probeStructuredNbt(McVersionShim shim, BlockEntity be, Level level) {
        CompoundTag tag = extractCompoundTagCrossVersion(be, level);
        if (tag == null || tag.isEmpty()) return new JsonObject();
        JsonElement converted = convertNbtToCompactJson(shim, tag, 0);
        if (converted instanceof JsonObject obj) {
            obj.remove("id");
            obj.remove("x");
            obj.remove("y");
            obj.remove("z");
            obj.remove("keepPacked");
            return obj;
        }
        return new JsonObject();
    }

    private static CompoundTag extractCompoundTagCrossVersion(BlockEntity be, Level level) {
        try {
            Object regAccess = level != null ? ReflectUtil.invoke(level, "registryAccess") : null;
            if (regAccess != null) {
                for (Method m : be.getClass().getMethods()) {
                    if (m.getName().equals("saveWithoutMetadata") && m.getParameterCount() == 1
                            && m.getParameterTypes()[0].isInstance(regAccess)) {
                        Object res = m.invoke(be, regAccess);
                        if (res instanceof CompoundTag ct) return ct;
                    }
                }
            }
            Object res0 = ReflectUtil.invoke(be, "saveWithoutMetadata");
            if (res0 instanceof CompoundTag ct) return ct;
            if (regAccess != null) {
                for (Method m : be.getClass().getMethods()) {
                    if (m.getName().equals("getUpdateTag") && m.getParameterCount() == 1
                            && m.getParameterTypes()[0].isInstance(regAccess)) {
                        Object res = m.invoke(be, regAccess);
                        if (res instanceof CompoundTag ct) return ct;
                    }
                }
            }
            Object upd0 = ReflectUtil.invoke(be, "getUpdateTag");
            if (upd0 instanceof CompoundTag ct) return ct;
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static JsonElement convertNbtToCompactJson(McVersionShim shim, Tag tag, int depth) {
        if (tag == null) return null;
        if (tag instanceof NumericTag nt) {
            double d = shim.getNumericTagDouble(nt);
            long l = shim.getNumericTagLong(nt);
            if (d == (double) l) return new JsonPrimitive(l);
            return new JsonPrimitive(round2(d));
        }
        if (tag instanceof StringTag st) {
            String s = shim.getStringTagValue(st);
            if (s.length() > 240) s = s.substring(0, 237) + "...";
            return new JsonPrimitive(s);
        }
        if (tag instanceof ByteArrayTag ba) {
            return new JsonPrimitive("[byte_array: " + ba.size() + " bytes]");
        }
        if (tag instanceof IntArrayTag ia) {
            return new JsonPrimitive("[int_array: " + ia.size() + " ints]");
        }
        if (tag instanceof LongArrayTag la) {
            return new JsonPrimitive("[long_array: " + la.size() + " longs]");
        }
        if (tag instanceof CompoundTag ct) {
            if (depth >= 4) {
                return new JsonPrimitive("{compound: " + ct.size() + " keys}");
            }
            JsonObject obj = new JsonObject();
            int added = 0;
            for (String k : shim.getCompoundTagKeys(ct)) {
                if (added >= 48) {
                    obj.addProperty("_truncated_keys", ct.size() - added);
                    break;
                }
                Tag child = ct.get(k);
                JsonElement el = convertNbtToCompactJson(shim, child, depth + 1);
                if (el != null) {
                    obj.add(k, el);
                    added++;
                }
            }
            return obj;
        }
        if (tag instanceof ListTag lt) {
            if (depth >= 4 || lt.size() > 24) {
                return new JsonPrimitive("[list: " + lt.size() + " entries]");
            }
            JsonArray arr = new JsonArray();
            for (int i = 0; i < lt.size(); i++) {
                JsonElement el = convertNbtToCompactJson(shim, lt.get(i), depth + 1);
                if (el != null) arr.add(el);
            }
            return arr;
        }
        return new JsonPrimitive(shim.getTagAsString(tag));
    }

    private static JsonArray collectModInterfaces(BlockEntity be) {
        JsonArray arr = new JsonArray();
        Set<String> seen = new LinkedHashSet<>();
        Class<?> cls = be.getClass();
        while (cls != null && cls != BlockEntity.class && cls != Object.class && arr.size() < 16) {
            for (Class<?> iface : cls.getInterfaces()) {
                String name = iface.getName();
                if (name.startsWith("net.minecraft.") || name.startsWith("java.") || name.startsWith("net.neoforged.")
                        || name.startsWith("net.minecraftforge.") || name.startsWith("net.fabricmc.")) {
                    continue;
                }
                if (seen.add(name)) {
                    arr.add(iface.getSimpleName());
                }
            }
            cls = cls.getSuperclass();
        }
        return arr;
    }

    private static String suggestDeepTool(String modId) {
        if (modId == null) return null;
        return switch (modId) {
            case "mekanism", "mekanismgenerators", "mekanismtools" -> "mek_get_machine_info";
            case "thermal", "thermal_expansion", "thermal_dynamics", "thermal_cultivation", "cofh_core" -> "thermal_get_machine_info";
            case "powah" -> "powah_get_block_info";
            case "gtceu" -> "gtceu_get_machine_info";
            case "ae2" -> "ae2_get_network_summary";
            case "extendedae", "extendedae_plus" -> "eae_inspect_machine";
            case "ae2cs" -> "ae2cs_inspect";
            case "ae2lt", "thunderbolt" -> "ae2lt_inspect";
            case "molecularmanipulator" -> "omni_inspect";
            case "neoecoae", "neoecoprototype" -> "neoeco_inspect";
            case "justdirethings", "justdynathings", "jdte" -> "jdt_inspect";
            case "refinedstorage" -> "rs_get_network_summary";
            case "enderio", "enderio_machines", "enderio_conduits" -> "enderio_get_block_info";
            case "pipez" -> "pipez_get_pipe_info";
            case "extendedcrafting" -> "extcraft_get_block_info";
            case "create" -> "create_get_block_info";
            case "oritech" -> "oritech_get_machine_info";
            case "botania" -> "botania_get_block_info";
            case "modular_machinery_reborn", "modularmachinery", "custommachinery" -> "mm_get_machine_info";
            case "draconicevolution" -> "de_get_block_info";
            case "modern_industrialization" -> "mi_get_machine_info";
            case "immersiveengineering" -> "ie_get_block_info";
            case "functionalstorage" -> "fs_inspect_drawer";
            case "astralsorcery" -> "astral_get_block_info";
            case "industrialforegoing" -> "if_get_machine_info";
            case "useless_mod", "useless" -> "useless_inspect_machine";
            case "useless_stretcher" -> "stretcher_inspect_machine";
            case "ars_nouveau" -> "ars_get_block_info";
            case "irons_spellbooks" -> "irons_get_block_info";
            case "sophisticatedstorage" -> "sophstorage_inspect";
            case "sophisticatedbackpacks" -> "sbp_inspect_backpacks";
            case "pneumaticcraft" -> "pnc_get_block_info";
            case "bigreactors", "biggerreactors" -> "reactor_get_info";
            case "fluxnetworks" -> "flux_get_info";
            case "productivebees" -> "bees_get_hive_info";
            default -> null;
        };
    }

    // --- Loader Capability Reflection Helpers ---

    private static Object getNeoForgeCapability(Level level, BlockPos pos, Direction side, String capHolderClass, String fieldName) {
        if (level == null || pos == null) return null;
        try {
            Class<?> holder = Class.forName(capHolderClass);
            Field f = holder.getField(fieldName);
            Object blockCap = f.get(null);
            if (blockCap == null) return null;
            // level.getCapability(BlockCapability<T, C>, BlockPos, C)
            for (Method m : level.getClass().getMethods()) {
                if (m.getName().equals("getCapability") && m.getParameterCount() == 3) {
                    return m.invoke(level, blockCap, pos, side);
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static Object getForgeCapability(BlockEntity be, Direction side, String capHolderClass, String fieldName) {
        if (be == null) return null;
        try {
            Class<?> holder = Class.forName(capHolderClass);
            Field f = holder.getField(fieldName);
            Object cap = f.get(null);
            if (cap == null) return null;
            for (Method m : be.getClass().getMethods()) {
                if (m.getName().equals("getCapability") && m.getParameterCount() == 2) {
                    Object lazyOpt = m.invoke(be, cap, side);
                    if (lazyOpt != null) {
                        Boolean present = (Boolean) ReflectUtil.invoke(lazyOpt, "isPresent");
                        if (Boolean.TRUE.equals(present)) {
                            return ReflectUtil.invoke(lazyOpt, "orElse", new Object[]{null});
                        }
                    }
                    return null;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static Object getFabricSidedStorage(Level level, BlockPos pos, Direction side, String lookupHolderClass, String fieldName) {
        if (level == null || pos == null) return null;
        try {
            Class<?> holder = Class.forName(lookupHolderClass);
            Field f = holder.getField(fieldName);
            Object lookup = f.get(null);
            if (lookup == null) return null;
            for (Method m : lookup.getClass().getMethods()) {
                if (m.getName().equals("find") && m.getParameterCount() == 3) {
                    return m.invoke(lookup, level, pos, side);
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static Object invokeNullOrZeroArg(Object target, String method) {
        for (Method m : target.getClass().getMethods()) {
            if (m.getName().equals(method) && m.getParameterCount() == 1) {
                try {
                    return m.invoke(target, new Object[]{null});
                } catch (Throwable ignored) {
                }
            }
        }
        return ReflectUtil.invoke(target, method);
    }

    private static double parseDouble(Object val) {
        if (val == null) return 0.0;
        if (val instanceof Number n) return n.doubleValue();
        Object d = ReflectUtil.invoke(val, "doubleValue");
        if (d instanceof Number n) return n.doubleValue();
        return 0.0;
    }

    private static void putBool(JsonObject o, String key, Object val) {
        if (val instanceof Boolean b) o.addProperty(key, b);
    }

    private static void putNum(JsonObject o, String key, Object val) {
        if (val instanceof Number n) o.addProperty(key, n);
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }
}
