package dev.mcmcp.mc1218;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.datafixers.util.Pair;
import dev.mcmcp.core.bridge.GameBridge;
import dev.mcmcp.mc.McVersionShim;
import dev.mcmcp.mc.RecipeShim;
import net.minecraft.SharedConstants;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.NumericTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.TagKey;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.crafting.PlacementInfo;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.display.SlotDisplayContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Minecraft 1.21.8 shim (covers 1.21.6-1.21.8). Zero client-only class references.
 */
public final class Mc1218Shim implements McVersionShim {
    @Override
    public String getMinecraftVersion() {
        try {
            return SharedConstants.getCurrentVersion().name();
        } catch (Throwable t) {
            return "1.21.8";
        }
    }

    @Override
    public void forEachRecipe(Level level, BiConsumer<String, Recipe<?>> consumer) {
        if (!(level instanceof ServerLevel server)) {
            throw new IllegalStateException("Minecraft 1.21.2+ does not sync full recipes to clients. "
                    + "Use the bridge on the server or in a single-player world.");
        }
        for (var holder : server.recipeAccess().getRecipes()) {
            consumer.accept(getResourceKeyId(holder.id()), holder.value());
        }
    }

    @Override public Registry<RecipeType<?>> recipeTypes() { return BuiltInRegistries.RECIPE_TYPE; }
    @Override public Registry<RecipeSerializer<?>> recipeSerializers() { return BuiltInRegistries.RECIPE_SERIALIZER; }

    @Override
    public List<String> recipeTagMembers(String id, boolean fluid) {
        var tag = ResourceLocation.tryParse(id);
        if (tag == null) return List.of();
        if (fluid) {
            return RecipeShim.tagMembers(BuiltInRegistries.FLUID.get(TagKey.create(Registries.FLUID, tag)), this::getFluidId);
        }
        return RecipeShim.tagMembers(BuiltInRegistries.ITEM.get(TagKey.create(Registries.ITEM, tag)), this::getItemId);
    }

    @Override
    public Function<Recipe<?>, JsonElement> recipeEncoder(Level level) {
        return RecipeShim.codecEncoder(level, Recipe.CODEC);
    }

    @Override
    public void readRecipeItems(Level level, Recipe<?> recipe, Consumer<ItemStack[]> inputSlot, Consumer<ItemStack> output) {
        var placement = recipe.placementInfo();
        var context = SlotDisplayContext.fromLevel(level);
        for (int index : placement.slotsToIngredientIndex()) {
            inputSlot.accept(index == PlacementInfo.EMPTY_SLOT ? new ItemStack[0]
                    : placement.ingredients().get(index).display().resolveForStacks(context).toArray(ItemStack[]::new));
        }
        for (var display : recipe.display()) {
            display.result().resolveForStacks(context).forEach(output);
        }
    }

    @Override
    public String getBlockId(Block block) {
        ResourceLocation key = BuiltInRegistries.BLOCK.getKey(block);
        return key != null ? key.toString() : "minecraft:air";
    }

    @Override
    public String getItemId(Item item) {
        ResourceLocation key = BuiltInRegistries.ITEM.getKey(item);
        return key != null ? key.toString() : "minecraft:air";
    }

    @Override
    public String getFluidId(Fluid fluid) {
        ResourceLocation key = BuiltInRegistries.FLUID.getKey(fluid);
        return key != null ? key.toString() : "minecraft:empty";
    }

    @Override
    public String getEntityTypeId(EntityType<?> type) {
        ResourceLocation key = BuiltInRegistries.ENTITY_TYPE.getKey(type);
        return key != null ? key.toString() : "unknown";
    }

    @Override
    public String getBlockEntityTypeId(BlockEntityType<?> type) {
        ResourceLocation key = BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(type);
        return key != null ? key.toString() : null;
    }

    @Override
    public String getTagId(TagKey<?> tag) {
        return tag.location().toString();
    }

    @Override
    public String getResourceKeyId(ResourceKey<?> key) {
        return key.location().toString();
    }

    @Override
    public Optional<Item> findItem(String itemId) {
        ResourceLocation rl = ResourceLocation.tryParse(itemId);
        if (rl == null || !BuiltInRegistries.ITEM.containsKey(rl)) return Optional.empty();
        return Optional.of(BuiltInRegistries.ITEM.getValue(rl));
    }

    @Override
    public void forEachItem(BiConsumer<String, Item> consumer) {
        for (Item item : BuiltInRegistries.ITEM) {
            consumer.accept(BuiltInRegistries.ITEM.getKey(item).toString(), item);
        }
    }

    @Override
    public String getDimensionId(Level level) {
        return level.dimension().location().toString();
    }

    @Override
    public ServerLevel findDimension(MinecraftServer server, String dimensionQuery) {
        if (server == null) return null;
        if (dimensionQuery == null || dimensionQuery.isBlank()) return server.overworld();
        String q = dimensionQuery.trim().toLowerCase(Locale.ROOT);
        ResourceLocation rl = ResourceLocation.tryParse(q);
        if (rl != null) {
            ServerLevel exact = server.getLevel(ResourceKey.create(Registries.DIMENSION, rl));
            if (exact != null) return exact;
        }
        for (ServerLevel sl : server.getAllLevels()) {
            String full = sl.dimension().location().toString().toLowerCase(Locale.ROOT);
            String path = sl.dimension().location().getPath().toLowerCase(Locale.ROOT);
            if (full.equals(q) || path.equals(q) || full.contains(q)) {
                return sl;
            }
        }
        return null;
    }

    @Override
    public boolean isResourceId(Object obj) {
        return obj instanceof ResourceLocation;
    }

    @Override
    public boolean isResourceIdClass(Class<?> cls) {
        return ResourceLocation.class.isAssignableFrom(cls);
    }

    @Override
    public int getMinBuildHeight(Level level) {
        return level.getMinY();
    }

    @Override
    public int getMaxBuildHeight(Level level) {
        return level.getMaxY() + 1;
    }

    @Override
    public BlockPos getSharedSpawnPos(Level level) {
        return level.getSharedSpawnPos();
    }

    @Override
    public boolean isDay(Level level) {
        return level.isBrightOutside();
    }

    @Override
    public void fillDimensionTypeAttributes(Level level, JsonObject out) {
        DimensionType dt = level.dimensionType();
        out.addProperty("min_y", dt.minY());
        out.addProperty("height", dt.height());
        out.addProperty("logical_height", dt.logicalHeight());
        out.addProperty("coordinate_scale", dt.coordinateScale());
        out.addProperty("has_skylight", dt.hasSkyLight());
        out.addProperty("has_ceiling", dt.hasCeiling());
        out.addProperty("ultra_warm", dt.ultraWarm());
        out.addProperty("natural", dt.natural());
        out.addProperty("bed_works", dt.bedWorks());
        out.addProperty("respawn_anchor_works", dt.respawnAnchorWorks());
    }

    @Override
    public boolean isBlockReplaceable(BlockState state) {
        return state.canBeReplaced();
    }

    @Override
    public ServerLevel getServerPlayerLevel(ServerPlayer player) {
        return player.level();
    }

    @Override
    public Level getEntityLevel(Entity entity) {
        return entity.level();
    }

    @Override
    public boolean isEntityOnGround(Entity entity) {
        return entity.onGround();
    }

    @Override
    public int getSelectedHotbarSlot(Inventory inv) {
        return inv.getSelectedSlot();
    }

    @Override
    public void setSelectedHotbarSlot(Inventory inv, int slot) {
        inv.setSelectedSlot(slot);
    }

    @Override
    public boolean interactionConsumesAction(InteractionResult res) {
        return res instanceof InteractionResult.Success;
    }

    @Override
    public boolean interactionShouldSwing(InteractionResult res) {
        return res instanceof InteractionResult.Success s
                && s.swingSource() == InteractionResult.SwingSource.CLIENT;
    }

    @Override
    public String interactionResultName(InteractionResult res) {
        if (res == null) return "NULL";
        return res.getClass().getSimpleName().toUpperCase(Locale.ROOT);
    }

    @Override
    public List<String> listMatchingBiomes(Level level, String query) {
        List<String> matches = new ArrayList<>();
        String q = query != null ? query.trim().toLowerCase(Locale.ROOT) : "";
        Registry<Biome> reg = level.registryAccess().lookupOrThrow(Registries.BIOME);
        for (ResourceLocation rl : reg.keySet()) {
            String full = rl.toString();
            if (q.isEmpty() || full.toLowerCase(Locale.ROOT).contains(q)) {
                matches.add(full);
            }
        }
        matches.sort(String::compareTo);
        return matches;
    }

    @Override
    public LocatedTarget locateBiome(ServerLevel level, String query, BlockPos origin,
                                     int radius, int horizontalStep, int verticalStep,
                                     List<String> matchedIdsOut) {
        String q = query.trim().toLowerCase(Locale.ROOT);
        boolean isTag = q.startsWith("#");
        String target = isTag ? q.substring(1) : q;
        Registry<Biome> reg = level.registryAccess().lookupOrThrow(Registries.BIOME);

        Set<ResourceLocation> matchedKeys = new LinkedHashSet<>();
        if (isTag) {
            ResourceLocation tagRl = ResourceLocation.tryParse(target);
            if (tagRl != null) {
                TagKey<Biome> tagKey = TagKey.create(Registries.BIOME, tagRl);
                reg.get(tagKey).ifPresent(hs -> {
                    for (Holder<Biome> h : hs) {
                        h.unwrapKey().ifPresent(k -> matchedKeys.add(k.location()));
                    }
                });
            }
        } else {
            ResourceLocation exact = ResourceLocation.tryParse(target);
            if (exact != null && reg.containsKey(exact)) {
                matchedKeys.add(exact);
            } else {
                for (ResourceLocation rl : reg.keySet()) {
                    String full = rl.toString().toLowerCase(Locale.ROOT);
                    String path = rl.getPath().toLowerCase(Locale.ROOT);
                    if (full.equals(target) || path.equals(target) || full.contains(target)) {
                        matchedKeys.add(rl);
                    }
                }
            }
        }
        for (ResourceLocation rl : matchedKeys) matchedIdsOut.add(rl.toString());
        if (matchedKeys.isEmpty()) return null;

        Pair<BlockPos, Holder<Biome>> found = level.findClosestBiome3d(
                h -> h.unwrapKey().map(k -> matchedKeys.contains(k.location())).orElse(false),
                origin, radius, horizontalStep, verticalStep);
        if (found == null) return null;
        String foundId = found.getSecond().unwrapKey().map(k -> k.location().toString()).orElse("unknown");
        return new LocatedTarget(foundId, found.getFirst());
    }

    @Override
    public List<String> listMatchingStructures(Level level, String query) {
        List<String> matches = new ArrayList<>();
        String q = query != null ? query.trim().toLowerCase(Locale.ROOT) : "";
        Registry<Structure> reg = level.registryAccess().lookupOrThrow(Registries.STRUCTURE);
        for (ResourceLocation rl : reg.keySet()) {
            String full = rl.toString();
            if (q.isEmpty() || full.toLowerCase(Locale.ROOT).contains(q)) {
                matches.add(full);
            }
        }
        matches.sort(String::compareTo);
        return matches;
    }

    @Override
    public LocatedTarget locateStructure(ServerLevel level, String query, BlockPos origin,
                                         int radiusChunks, boolean skipExplored,
                                         List<String> matchedIdsOut) {
        String q = query.trim().toLowerCase(Locale.ROOT);
        boolean isTag = q.startsWith("#");
        String target = isTag ? q.substring(1) : q;
        Registry<Structure> reg = level.registryAccess().lookupOrThrow(Registries.STRUCTURE);

        HolderSet<Structure> holderSet = null;
        if (isTag) {
            ResourceLocation tagRl = ResourceLocation.tryParse(target);
            if (tagRl != null) {
                TagKey<Structure> tagKey = TagKey.create(Registries.STRUCTURE, tagRl);
                Optional<HolderSet.Named<Structure>> named = reg.get(tagKey);
                if (named.isPresent()) {
                    holderSet = named.get();
                    for (Holder<Structure> h : holderSet) {
                        h.unwrapKey().ifPresent(k -> matchedIdsOut.add(k.location().toString()));
                    }
                }
            }
        } else {
            List<Holder<Structure>> holders = new ArrayList<>();
            ResourceLocation exact = ResourceLocation.tryParse(target);
            if (exact != null) {
                reg.get(ResourceKey.create(Registries.STRUCTURE, exact)).ifPresent(holders::add);
            }
            if (holders.isEmpty()) {
                for (ResourceLocation rl : reg.keySet()) {
                    String full = rl.toString().toLowerCase(Locale.ROOT);
                    String path = rl.getPath().toLowerCase(Locale.ROOT);
                    if (full.equals(target) || path.equals(target) || full.contains(target)) {
                        reg.get(ResourceKey.create(Registries.STRUCTURE, rl)).ifPresent(holders::add);
                    }
                }
                holders.sort(Comparator.comparing(h -> h.unwrapKey().map(k -> k.location().toString()).orElse("")));
            }
            if (!holders.isEmpty()) {
                for (Holder<Structure> h : holders) {
                    h.unwrapKey().ifPresent(k -> matchedIdsOut.add(k.location().toString()));
                }
                holderSet = HolderSet.direct(holders);
            }
        }
        if (holderSet == null) return null;

        Pair<BlockPos, Holder<Structure>> found = level.getChunkSource().getGenerator()
                .findNearestMapStructure(level, holderSet, origin, radiusChunks, skipExplored);
        if (found == null) return null;
        String foundId = found.getSecond().unwrapKey().map(k -> k.location().toString()).orElse("unknown");
        return new LocatedTarget(foundId, found.getFirst());
    }

    @Override
    public String serializeBlockEntityNbt(BlockEntity blockEntity, Level level) {
        if (blockEntity == null || level == null) return null;
        try {
            CompoundTag tag = blockEntity.saveWithFullMetadata(level.registryAccess());
            return tag != null ? tag.toString() : null;
        } catch (Throwable t) {
            return null;
        }
    }

    @Override
    public void fillItemExtraInfo(ItemStack stack, Player player, Level level, boolean includeTooltips, boolean includeNbt, JsonObject out) {
        if (includeTooltips) {
            try {
                Item.TooltipContext ctx = level != null ? Item.TooltipContext.of(level) : Item.TooltipContext.EMPTY;
                List<Component> lines = stack.getTooltipLines(ctx, player, TooltipFlag.Default.NORMAL);
                JsonArray tips = new JsonArray();
                for (Component c : lines) {
                    tips.add(c.getString());
                }
                out.add("tooltips", tips);
            } catch (Throwable ignored) {
            }
        }
        if (includeNbt) {
            try {
                if (level != null && !stack.isEmpty()) {
                    ItemStack.CODEC.encodeStart(level.registryAccess().createSerializationContext(NbtOps.INSTANCE), stack)
                            .result()
                            .ifPresent(saved -> out.addProperty("nbt", saved.toString()));
                }
                if (!stack.getComponentsPatch().isEmpty()) {
                    out.addProperty("components_patch", stack.getComponentsPatch().toString());
                }
            } catch (Throwable ignored) {
            }
        }
    }

    @Override
    public String getStatusEffectId(MobEffectInstance effect) {
        if (effect == null || effect.getEffect() == null) return "unknown";
        return effect.getEffect().unwrapKey().map(k -> k.location().toString()).orElse("unknown");
    }

    @Override
    public String getStatusEffectName(MobEffectInstance effect) {
        if (effect == null || effect.getEffect() == null) return "unknown";
        return effect.getEffect().value().getDisplayName().getString();
    }

    @Override
    public double getNumericTagDouble(NumericTag tag) {
        return tag.doubleValue();
    }

    @Override
    public long getNumericTagLong(NumericTag tag) {
        return tag.longValue();
    }

    @Override
    public String getStringTagValue(StringTag tag) {
        return tag.value();
    }

    @Override
    public Set<String> getCompoundTagKeys(CompoundTag tag) {
        return tag.keySet();
    }

    @Override
    public String getTagAsString(Tag tag) {
        return tag.asString().orElse(tag.toString());
    }

    @Override
    public CommandExecResult executeServerCommand(MinecraftServer server,
                                                  ServerPlayer playerOrNull,
                                                  ServerLevel targetLevelOrNull,
                                                  Double x, Double y, Double z,
                                                  String command,
                                                  List<String> outputLines,
                                                  String[] outDimension) {
        CommandSource capturingSource = new CommandSource() {
            @Override
            public void sendSystemMessage(Component component) {
                outputLines.add(component.getString());
            }

            @Override
            public boolean acceptsSuccess() {
                return true;
            }

            @Override
            public boolean acceptsFailure() {
                return true;
            }

            @Override
            public boolean shouldInformAdmins() {
                return false;
            }
        };

        ServerLevel execLevel;
        Vec3 pos;
        Vec2 rot;
        String name;
        Component displayName;
        Entity entity;
        if (playerOrNull != null) {
            execLevel = targetLevelOrNull != null ? targetLevelOrNull : playerOrNull.level();
            pos = (x != null && y != null && z != null) ? new Vec3(x, y, z) : playerOrNull.position();
            rot = playerOrNull.getRotationVector();
            name = playerOrNull.getName().getString();
            displayName = playerOrNull.getDisplayName();
            entity = playerOrNull;
        } else {
            execLevel = targetLevelOrNull != null ? targetLevelOrNull : server.overworld();
            pos = (x != null && y != null && z != null) ? new Vec3(x, y, z) : Vec3.atLowerCornerOf(execLevel.getSharedSpawnPos());
            rot = Vec2.ZERO;
            name = "MCP";
            displayName = Component.literal("MCP");
            entity = null;
        }

        if (outDimension != null && outDimension.length > 0) {
            outDimension[0] = execLevel.dimension().location().toString();
        }

        CommandSourceStack source = new CommandSourceStack(
                capturingSource, pos, rot, execLevel, 4, name, displayName, server, entity);

        final boolean[] callbackFired = {false};
        final boolean[] succeeded = {false};
        final int[] resultVal = {0};
        CommandSourceStack wrapped = source.withCallback((success, result) -> {
            callbackFired[0] = true;
            succeeded[0] = success;
            resultVal[0] = result;
        });
        try {
            server.getCommands().performPrefixedCommand(wrapped, command);
            return new CommandExecResult(callbackFired[0] && succeeded[0], resultVal[0], null);
        } catch (Throwable t) {
            return new CommandExecResult(false, 0, t.getMessage());
        }
    }

    @Override
    public CompletableFuture<GameBridge.ScreenshotData> captureScreenshotAsync(int maxWidth, int maxHeight, String savePath, boolean cropToGui) {
        return Mc1218ClientShim.captureScreenshotAsync(maxWidth, maxHeight, savePath, cropToGui);
    }

    @Override
    public void sendClientCommand(Object localPlayerObj, String cmd) {
        Mc1218ClientShim.sendClientCommand(localPlayerObj, cmd);
    }

    @Override
    public void sendClientChat(Object localPlayerObj, String message) {
        Mc1218ClientShim.sendClientChat(localPlayerObj, message);
    }

    @Override
    public void sendSneakPacket(Object localPlayerObj, boolean sneaking) {
        // MC 1.21.6+ communicates sneak state via ServerboundPlayerInputPacket / player input.
    }

    @Override
    public InteractionResult useItemOn(Object gameModeObj, Object localPlayerObj, Object clientLevelObj, InteractionHand hand, BlockHitResult hit) {
        return Mc1218ClientShim.useItemOn(gameModeObj, localPlayerObj, hand, hit);
    }

    @Override
    public InteractionResult useItem(Object gameModeObj, Object localPlayerObj, Object clientLevelObj, InteractionHand hand) {
        return Mc1218ClientShim.useItem(gameModeObj, localPlayerObj, hand);
    }

    @Override
    public int[] getContainerScreenBounds(Object containerScreenObj) {
        return Mc1218ClientShim.getContainerScreenBounds(containerScreenObj);
    }

    @Override
    public Slot getHoveredSlot(Object containerScreenObj) {
        return Mc1218ClientShim.getHoveredSlot(containerScreenObj);
    }

    @Override
    public int getWidgetX(Object abstractWidgetObj) {
        return Mc1218ClientShim.getWidgetX(abstractWidgetObj);
    }

    @Override
    public int getWidgetY(Object abstractWidgetObj) {
        return Mc1218ClientShim.getWidgetY(abstractWidgetObj);
    }

    @Override
    public void setWidgetFocused(Object widgetObj, boolean focused) {
        Mc1218ClientShim.setWidgetFocused(widgetObj, focused);
    }

    @Override
    public int[] getListenerBounds(Object listenerObj) {
        return Mc1218ClientShim.getListenerBounds(listenerObj);
    }

    @Override
    public boolean dispatchMouseClicked(Object guiListenerObj, double mouseX, double mouseY, int button) {
        return Mc1218ClientShim.dispatchMouseClicked(guiListenerObj, mouseX, mouseY, button);
    }

    @Override
    public boolean dispatchMouseReleased(Object guiListenerObj, double mouseX, double mouseY, int button) {
        return Mc1218ClientShim.dispatchMouseReleased(guiListenerObj, mouseX, mouseY, button);
    }

    @Override
    public boolean dispatchMouseDragged(Object guiListenerObj, double mouseX, double mouseY, int button, double dragX, double dragY) {
        return Mc1218ClientShim.dispatchMouseDragged(guiListenerObj, mouseX, mouseY, button, dragX, dragY);
    }

    @Override
    public boolean dispatchMouseScrolled(Object screenObj, double mouseX, double mouseY, double deltaX, double deltaY) {
        return Mc1218ClientShim.dispatchMouseScrolled(screenObj, mouseX, mouseY, deltaX, deltaY);
    }

    @Override
    public boolean dispatchKeyPressed(Object guiListenerObj, int keyCode, int scanCode, int modifiers) {
        return Mc1218ClientShim.dispatchKeyPressed(guiListenerObj, keyCode, scanCode, modifiers);
    }

    @Override
    public boolean dispatchKeyReleased(Object guiListenerObj, int keyCode, int scanCode, int modifiers) {
        return Mc1218ClientShim.dispatchKeyReleased(guiListenerObj, keyCode, scanCode, modifiers);
    }

    @Override
    public boolean dispatchCharTyped(Object guiListenerObj, char ch, int modifiers) {
        return Mc1218ClientShim.dispatchCharTyped(guiListenerObj, ch, modifiers);
    }
}
