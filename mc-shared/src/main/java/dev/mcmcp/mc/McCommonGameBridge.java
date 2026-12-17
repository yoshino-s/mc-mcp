package dev.mcmcp.mc;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.datafixers.util.Pair;
import dev.mcmcp.core.bridge.GameBridge;
import dev.mcmcp.core.config.McpBridgeConfig;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.TagKey;
import net.minecraft.world.Container;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

/**
 * Shared cross-version (MC 1.20.x & 1.21.x) and cross-loader (Fabric, Forge, NeoForge)
 * implementation of GameBridge. All client-only classes live in McClientOps so this class
 * loads cleanly on Dedicated Servers as well as Clients.
 */
public class McCommonGameBridge implements GameBridge {

    private final PlatformBridge platform;
    private final McVersionShim shim;
    private final McpBridgeConfig config;
    private final McClientOps clientOps;

    private volatile MinecraftServer activeServer;

    public McCommonGameBridge(PlatformBridge platform, McVersionShim shim, McpBridgeConfig config) {
        this.platform = platform;
        this.shim = shim;
        this.config = config;
        this.clientOps = platform.isClientEnvironment() ? new McClientOps(this, shim) : null;
    }

    public void setActiveServer(MinecraftServer server) {
        if (this.activeServer != server) {
            this.activeServer = server;
        }
    }

    public void clearActiveServer(MinecraftServer server) {
        if (this.activeServer == server) {
            this.activeServer = null;
        }
    }

    public void onClientTick() {
        if (clientOps != null) {
            clientOps.onClientTick();
        }
    }

    // --- Environment ---

    @Override public String getLoaderName() { return platform.getLoaderName(); }
    @Override public String getMinecraftVersion() { return shim.getMinecraftVersion(); }
    @Override public String getModVersion() { return platform.getModVersion(); }
    @Override public boolean isClient() { return clientOps != null; }
    @Override public boolean isModLoaded(String modId) { return platform.isModLoaded(modId); }
    @Override public List<ModInfo> getLoadedMods() { return platform.getLoadedMods(); }
    @Override public Path getConfigDir() { return platform.getConfigDir(); }

    @Override
    public Path getServerConfigDir() {
        MinecraftServer server = resolveServer();
        if (server == null) return null;
        try {
            Path root = server.getWorldPath(LevelResource.ROOT);
            return root != null ? root.resolve("serverconfig") : null;
        } catch (Throwable t) {
            return null;
        }
    }

    @Override
    public boolean isInWorld() {
        if (clientOps != null) return clientOps.isInWorld();
        return activeServer != null;
    }

    @Override
    public boolean hasIntegratedOrDedicatedServer() {
        return resolveServer() != null;
    }

    private MinecraftServer resolveServer() {
        if (activeServer != null) return activeServer;
        if (clientOps != null) return clientOps.getSingleplayerServer();
        return null;
    }

    // --- Thread Dispatch ---

    @Override
    public <T> T runOnMainThread(Callable<T> task) throws Exception {
        if (clientOps != null) {
            return awaitFuture(clientOps.submitMainThread(task));
        }
        return runOnServerThread(task);
    }

    @Override
    public <T> T runOnServerThread(Callable<T> task) throws Exception {
        MinecraftServer server = resolveServer();
        if (server == null) {
            throw new IllegalStateException("No integrated or dedicated MinecraftServer is active.");
        }
        if (server.isSameThread()) return task.call();
        CompletableFuture<T> fut = new CompletableFuture<>();
        server.execute(() -> {
            try {
                fut.complete(task.call());
            } catch (Throwable t) {
                fut.completeExceptionally(t);
            }
        });
        return awaitFuture(fut);
    }

    private <T> T awaitFuture(CompletableFuture<T> fut) throws Exception {
        try {
            return fut.get(config.requestTimeoutMs, TimeUnit.MILLISECONDS);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Exception ex) throw ex;
            throw new RuntimeException(cause);
        }
    }

    // --- Native Object Accessors ---

    @Override
    public Object getClientPlayerObject() {
        return clientOps != null ? clientOps.getClientPlayer() : null;
    }

    @Override
    public Object getServerPlayerObject() {
        MinecraftServer server = resolveServer();
        if (server == null) return null;
        if (clientOps != null) {
            Player cp = clientOps.getClientPlayer();
            if (cp != null) {
                return server.getPlayerList().getPlayer(cp.getUUID());
            }
        }
        List<ServerPlayer> players = server.getPlayerList().getPlayers();
        return players.isEmpty() ? null : players.get(0);
    }

    @Override
    public Object getClientLevelObject() {
        return clientOps != null ? clientOps.getClientLevel() : null;
    }

    @Override
    public Object getServerLevelObject() {
        Object sp = getServerPlayerObject();
        if (sp instanceof ServerPlayer serverPlayer) {
            return serverPlayer.serverLevel();
        }
        MinecraftServer server = resolveServer();
        return server != null ? server.overworld() : null;
    }

    @Override
    public Object getCurrentScreenObject() {
        return clientOps != null ? clientOps.getCurrentScreen() : null;
    }

    @Override
    public Object getCurrentMenuObject() {
        return clientOps != null ? clientOps.getCurrentMenu() : null;
    }

    @Override
    public Object getBlockEntityObject(int x, int y, int z, boolean preferServer) {
        BlockPos pos = new BlockPos(x, y, z);
        if (preferServer) {
            Object sl = getServerLevelObject();
            if (sl instanceof Level lvl) return lvl.getBlockEntity(pos);
        }
        Object cl = getClientLevelObject();
        if (cl instanceof Level lvl) return lvl.getBlockEntity(pos);
        Object sl = getServerLevelObject();
        if (sl instanceof Level lvl) return lvl.getBlockEntity(pos);
        return null;
    }

    @Override
    public Object getBlockPosObject(int x, int y, int z) {
        return new BlockPos(x, y, z);
    }

    @Override
    public int[] getPlayerBlockCoords() {
        Player p = resolveAnyPlayer();
        if (p == null) return null;
        BlockPos pos = p.blockPosition();
        return new int[]{pos.getX(), pos.getY(), pos.getZ()};
    }

    @Override
    public int[] getTargetedBlockCoords(double maxDistance) {
        Player p = resolveAnyPlayer();
        Level lvl = resolveAnyLevel();
        if (p == null || lvl == null) return null;
        BlockHitResult hit = raycastBlock(p, lvl, maxDistance);
        if (hit != null && hit.getType() == HitResult.Type.BLOCK) {
            BlockPos bp = hit.getBlockPos();
            return new int[]{bp.getX(), bp.getY(), bp.getZ()};
        }
        return null;
    }

    @Override
    public JsonObject serializeItemStackObject(Object itemStack) {
        if (!(itemStack instanceof ItemStack stack)) {
            JsonObject empty = new JsonObject();
            empty.addProperty("empty", true);
            return empty;
        }
        return serializeItemStack(stack, resolveAnyPlayer(), resolveAnyLevel(), false, false);
    }

    @Override
    public String extractTextFromComponent(Object component) {
        if (component instanceof Component comp) return comp.getString();
        return component != null ? component.toString() : null;
    }

    @Override
    public Object resolveItemStackById(String itemId, int count) {
        ResourceLocation rl = ResourceLocation.tryParse(itemId);
        if (rl == null) return null;
        Optional<Item> opt = BuiltInRegistries.ITEM.getOptional(rl);
        return opt.map(item -> new ItemStack(item, Math.max(1, count))).orElse(null);
    }

    // --- Screenshot ---

    @Override
    public ScreenshotData takeScreenshot(int maxWidth, int maxHeight, String savePath) throws Exception {
        return takeScreenshot(maxWidth, maxHeight, savePath, false);
    }

    @Override
    public ScreenshotData takeScreenshot(int maxWidth, int maxHeight, String savePath, boolean cropToGui) throws Exception {
        if (clientOps == null) {
            throw new IllegalStateException("Screenshots are only available on Minecraft clients.");
        }
        return runOnMainThread(() -> clientOps.captureScreenshot(maxWidth, maxHeight, savePath, cropToGui));
    }

    // --- World Info ---

    @Override
    public JsonObject getWorldInfo() throws Exception {
        return runOnMainThread(() -> {
            Level level = resolveAnyLevel();
            if (level == null) throw new IllegalStateException("Not currently in a Minecraft world.");
            Player player = resolveAnyPlayer();

            JsonObject out = new JsonObject();
            out.addProperty("dimension", level.dimension().location().toString());
            out.addProperty("game_time", level.getGameTime());
            out.addProperty("day_time", level.getDayTime());
            out.addProperty("time_of_day", level.getDayTime() % 24000L);
            out.addProperty("day_number", level.getDayTime() / 24000L);
            out.addProperty("is_day", level.isDay());
            out.addProperty("is_raining", level.isRaining());
            out.addProperty("is_thundering", level.isThundering());
            out.addProperty("rain_level", level.getRainLevel(1.0F));
            out.addProperty("difficulty", level.getDifficulty().getKey());
            out.addProperty("hardcore", level.getLevelData().isHardcore());
            out.addProperty("sea_level", level.getSeaLevel());
            out.addProperty("min_build_height", level.getMinBuildHeight());
            out.addProperty("max_build_height", level.getMaxBuildHeight());
            out.addProperty("is_client_side", level.isClientSide());

            BlockPos spawn = level.getSharedSpawnPos();
            JsonObject spawnObj = new JsonObject();
            spawnObj.addProperty("x", spawn.getX());
            spawnObj.addProperty("y", spawn.getY());
            spawnObj.addProperty("z", spawn.getZ());
            out.add("spawn", spawnObj);

            if (player != null) {
                BlockPos pp = player.blockPosition();
                level.getBiome(pp).unwrapKey().ifPresent(key ->
                        out.addProperty("biome_at_player", key.location().toString()));
                out.addProperty("light_level_at_player", level.getMaxLocalRawBrightness(pp));
            }

            if (clientOps != null) {
                int ec = clientOps.countClientEntities();
                if (ec >= 0) out.addProperty("loaded_client_entities", ec);
            }

            JsonArray players = new JsonArray();
            for (Player p : level.players()) {
                JsonObject po = new JsonObject();
                po.addProperty("name", p.getName().getString());
                po.addProperty("uuid", p.getUUID().toString());
                po.addProperty("x", round2(p.getX()));
                po.addProperty("y", round2(p.getY()));
                po.addProperty("z", round2(p.getZ()));
                players.add(po);
            }
            out.add("players", players);
            return out;
        });
    }

    @Override
    public JsonObject listDimensions(String filter) throws Exception {
        String lcFilter = (filter != null && !filter.isBlank()) ? filter.toLowerCase(Locale.ROOT) : null;
        if (hasIntegratedOrDedicatedServer()) {
            return runOnServerThread(() -> {
                MinecraftServer server = resolveServer();
                if (server == null) throw new IllegalStateException("Server not running.");
                Object spObj = getServerPlayerObject();
                String currentDim = (spObj instanceof ServerPlayer sp)
                        ? sp.serverLevel().dimension().location().toString()
                        : server.overworld().dimension().location().toString();

                JsonObject out = new JsonObject();
                out.addProperty("current_dimension", currentDim);
                out.addProperty("source", "server");

                JsonArray dims = new JsonArray();
                for (ServerLevel lvl : server.getAllLevels()) {
                    String id = lvl.dimension().location().toString();
                    if (lcFilter != null && !id.toLowerCase(Locale.ROOT).contains(lcFilter)) continue;
                    dims.add(serializeDimensionInfo(lvl, id.equals(currentDim)));
                }
                out.addProperty("count", dims.size());
                out.add("dimensions", dims);
                return out;
            });
        }

        return runOnMainThread(() -> {
            Level level = resolveAnyLevel();
            if (level == null) throw new IllegalStateException("Not currently in a Minecraft world.");
            String currentDim = level.dimension().location().toString();

            JsonObject out = new JsonObject();
            out.addProperty("current_dimension", currentDim);
            out.addProperty("source", "client");

            JsonArray dims = new JsonArray();
            Set<String> seen = new LinkedHashSet<>();
            if (lcFilter == null || currentDim.toLowerCase(Locale.ROOT).contains(lcFilter)) {
                dims.add(serializeDimensionInfo(level, true));
                seen.add(currentDim);
            }
            if (clientOps != null) {
                for (String knownId : clientOps.getKnownClientDimensionIds()) {
                    if (seen.contains(knownId)) continue;
                    if (lcFilter != null && !knownId.toLowerCase(Locale.ROOT).contains(lcFilter)) continue;
                    JsonObject d = new JsonObject();
                    d.addProperty("id", knownId);
                    d.addProperty("is_current", false);
                    d.addProperty("loaded_locally", false);
                    dims.add(d);
                    seen.add(knownId);
                }
            }
            out.addProperty("count", dims.size());
            out.add("dimensions", dims);
            return out;
        });
    }

    private JsonObject serializeDimensionInfo(Level lvl, boolean isCurrent) {
        JsonObject d = new JsonObject();
        DimensionType dt = lvl.dimensionType();
        d.addProperty("id", lvl.dimension().location().toString());
        d.addProperty("is_current", isCurrent);
        d.addProperty("loaded_locally", true);
        d.addProperty("coordinate_scale", dt.coordinateScale());
        d.addProperty("min_build_height", lvl.getMinBuildHeight());
        d.addProperty("max_build_height", lvl.getMaxBuildHeight());
        d.addProperty("height", dt.height());
        d.addProperty("logical_height", dt.logicalHeight());
        d.addProperty("sea_level", lvl.getSeaLevel());
        d.addProperty("has_skylight", dt.hasSkyLight());
        d.addProperty("has_ceiling", dt.hasCeiling());
        d.addProperty("ultra_warm", dt.ultraWarm());
        d.addProperty("natural", dt.natural());
        d.addProperty("bed_works", dt.bedWorks());
        d.addProperty("respawn_anchor_works", dt.respawnAnchorWorks());
        d.addProperty("piglin_safe", dt.piglinSafe());
        d.addProperty("has_raids", dt.hasRaids());
        d.addProperty("day_time", lvl.getDayTime());
        d.addProperty("is_day", lvl.isDay());
        d.addProperty("is_raining", lvl.isRaining());
        d.addProperty("is_thundering", lvl.isThundering());

        BlockPos spawn = lvl.getSharedSpawnPos();
        JsonObject spawnObj = new JsonObject();
        spawnObj.addProperty("x", spawn.getX());
        spawnObj.addProperty("y", spawn.getY());
        spawnObj.addProperty("z", spawn.getZ());
        d.add("spawn", spawnObj);

        JsonArray players = new JsonArray();
        for (Player p : lvl.players()) {
            JsonObject po = new JsonObject();
            po.addProperty("name", p.getName().getString());
            po.addProperty("x", round2(p.getX()));
            po.addProperty("y", round2(p.getY()));
            po.addProperty("z", round2(p.getZ()));
            players.add(po);
        }
        d.addProperty("player_count", players.size());
        d.add("players", players);
        return d;
    }

    @Override
    public JsonObject locateBiome(String biome, String dimension, Integer x, Integer y, Integer z,
                                  int radius, int horizontalStep, int verticalStep, boolean listOnly) throws Exception {
        if (!hasIntegratedOrDedicatedServer()) {
            return runOnMainThread(() -> {
                Level level = resolveAnyLevel();
                if (level == null) throw new IllegalStateException("Not currently in a Minecraft world.");
                Optional<Registry<Biome>> regOpt = level.registryAccess().registry(Registries.BIOME);
                JsonObject out = new JsonObject();
                out.addProperty("dimension", level.dimension().location().toString());
                out.addProperty("query", biome != null ? biome : "");
                List<String> matchedIds = new ArrayList<>();
                if (regOpt.isPresent()) {
                    for (Holder.Reference<Biome> ref : matchHolders(regOpt.get(), Registries.BIOME, biome)) {
                        matchedIds.add(ref.key().location().toString());
                    }
                }
                if (listOnly) {
                    out.addProperty("list_only", true);
                    out.addProperty("total_matches", matchedIds.size());
                    out.add("biomes", toStringArray(matchedIds, 200));
                    return out;
                }
                out.addProperty("found", false);
                out.addProperty("requires_server", true);
                out.addProperty("reason", "Biome terrain search requires integrated or dedicated server access.");
                out.add("matched_biomes", toStringArray(matchedIds, 30));
                if (!matchedIds.isEmpty()) {
                    out.addProperty("suggested_command", "locate biome " + matchedIds.get(0));
                }
                return out;
            });
        }

        return runOnServerThread(() -> {
            MinecraftServer server = resolveServer();
            if (server == null) throw new IllegalStateException("Server not running.");
            ServerLevel targetLevel = resolveTargetServerLevel(server, dimension);
            Registry<Biome> biomeReg = targetLevel.registryAccess().registryOrThrow(Registries.BIOME);

            List<Holder.Reference<Biome>> matched = matchHolders(biomeReg, Registries.BIOME, biome);
            List<String> matchedIds = matched.stream().map(r -> r.key().location().toString()).sorted().toList();

            JsonObject out = new JsonObject();
            out.addProperty("dimension", targetLevel.dimension().location().toString());
            out.addProperty("query", biome != null ? biome : "");

            if (listOnly) {
                out.addProperty("list_only", true);
                out.addProperty("total_matches", matchedIds.size());
                out.add("biomes", toStringArray(matchedIds, 200));
                return out;
            }

            BlockPos origin = resolveLocateOrigin(targetLevel, x, y, z);
            out.add("origin", blockPosJson(origin));
            out.addProperty("radius", radius);

            if (matched.isEmpty()) {
                out.addProperty("found", false);
                out.addProperty("reason", "No registered biome matched '" + biome + "'. Use list_only=true to browse biomes.");
                return out;
            }

            Set<ResourceKey<Biome>> keySet = new LinkedHashSet<>();
            for (Holder.Reference<Biome> ref : matched) {
                keySet.add(ref.key());
            }
            Predicate<Holder<Biome>> predicate = holder -> holder.unwrapKey().map(keySet::contains).orElse(false);

            Pair<BlockPos, Holder<Biome>> result = targetLevel.findClosestBiome3d(
                    predicate, origin, radius, horizontalStep, verticalStep);
            out.add("matched_biomes", toStringArray(matchedIds, 30));

            if (result == null) {
                out.addProperty("found", false);
                out.addProperty("reason", "No matching biome found within " + radius + " blocks in " + targetLevel.dimension().location() + ".");
                return out;
            }

            BlockPos foundPos = result.getFirst();
            String foundId = result.getSecond().unwrapKey().map(k -> k.location().toString()).orElse("unknown");
            double dx = foundPos.getX() - origin.getX();
            double dy = foundPos.getY() - origin.getY();
            double dz = foundPos.getZ() - origin.getZ();

            out.addProperty("found", true);
            out.addProperty("biome", foundId);
            out.addProperty("x", foundPos.getX());
            out.addProperty("y", foundPos.getY());
            out.addProperty("z", foundPos.getZ());
            out.addProperty("distance_2d", round2(Math.hypot(dx, dz)));
            out.addProperty("distance_3d", round2(Math.sqrt(dx * dx + dy * dy + dz * dz)));
            out.addProperty("tp_command", buildTeleportCommand(targetLevel, foundPos.getX(), foundPos.getY(), foundPos.getZ(), false));
            return out;
        });
    }

    @Override
    public JsonObject locateStructure(String structure, String dimension, Integer x, Integer y, Integer z,
                                      int radiusChunks, boolean skipExplored, boolean listOnly) throws Exception {
        if (!hasIntegratedOrDedicatedServer()) {
            return runOnMainThread(() -> {
                Level level = resolveAnyLevel();
                if (level == null) throw new IllegalStateException("Not currently in a Minecraft world.");
                Optional<Registry<Structure>> regOpt = level.registryAccess().registry(Registries.STRUCTURE);
                JsonObject out = new JsonObject();
                out.addProperty("dimension", level.dimension().location().toString());
                out.addProperty("query", structure != null ? structure : "");
                List<String> matchedIds = new ArrayList<>();
                if (regOpt.isPresent()) {
                    for (Holder.Reference<Structure> ref : matchHolders(regOpt.get(), Registries.STRUCTURE, structure)) {
                        matchedIds.add(ref.key().location().toString());
                    }
                }
                if (listOnly) {
                    out.addProperty("list_only", true);
                    out.addProperty("total_matches", matchedIds.size());
                    out.add("structures", toStringArray(matchedIds, 200));
                    return out;
                }
                out.addProperty("found", false);
                out.addProperty("requires_server", true);
                out.addProperty("reason", "Structure search requires integrated or dedicated server access.");
                out.add("matched_structures", toStringArray(matchedIds, 30));
                if (!matchedIds.isEmpty()) {
                    out.addProperty("suggested_command", "locate structure " + matchedIds.get(0));
                }
                return out;
            });
        }

        return runOnServerThread(() -> {
            MinecraftServer server = resolveServer();
            if (server == null) throw new IllegalStateException("Server not running.");
            ServerLevel targetLevel = resolveTargetServerLevel(server, dimension);
            Registry<Structure> structureReg = targetLevel.registryAccess().registryOrThrow(Registries.STRUCTURE);

            List<Holder.Reference<Structure>> matched = matchHolders(structureReg, Registries.STRUCTURE, structure);
            List<String> matchedIds = matched.stream().map(r -> r.key().location().toString()).sorted().toList();

            JsonObject out = new JsonObject();
            out.addProperty("dimension", targetLevel.dimension().location().toString());
            out.addProperty("query", structure != null ? structure : "");

            if (listOnly) {
                out.addProperty("list_only", true);
                out.addProperty("total_matches", matchedIds.size());
                out.add("structures", toStringArray(matchedIds, 200));
                return out;
            }

            BlockPos origin = resolveLocateOrigin(targetLevel, x, y, z);
            out.add("origin", blockPosJson(origin));
            out.addProperty("radius_chunks", radiusChunks);
            out.addProperty("skip_explored", skipExplored);

            if (matched.isEmpty()) {
                out.addProperty("found", false);
                out.addProperty("reason", "No registered structure matched '" + structure + "'. Use list_only=true to browse structures.");
                return out;
            }

            HolderSet<Structure> holderSet = HolderSet.direct(matched);
            Pair<BlockPos, Holder<Structure>> result = targetLevel.getChunkSource().getGenerator()
                    .findNearestMapStructure(targetLevel, holderSet, origin, radiusChunks, skipExplored);
            out.add("matched_structures", toStringArray(matchedIds, 30));

            if (result == null) {
                out.addProperty("found", false);
                out.addProperty("reason", "No matching structure found within " + radiusChunks + " chunks in " + targetLevel.dimension().location() + ".");
                return out;
            }

            BlockPos foundPos = result.getFirst();
            String foundId = result.getSecond().unwrapKey().map(k -> k.location().toString()).orElse("unknown");
            double dx = foundPos.getX() - origin.getX();
            double dz = foundPos.getZ() - origin.getZ();

            out.addProperty("found", true);
            out.addProperty("structure", foundId);
            out.addProperty("x", foundPos.getX());
            out.addProperty("y", foundPos.getY());
            out.addProperty("z", foundPos.getZ());
            if (targetLevel.hasChunk(foundPos.getX() >> 4, foundPos.getZ() >> 4)) {
                int surfY = targetLevel.getHeight(Heightmap.Types.WORLD_SURFACE, foundPos.getX(), foundPos.getZ());
                out.addProperty("surface_y", surfY);
            }
            out.addProperty("distance_2d", round2(Math.hypot(dx, dz)));
            out.addProperty("tp_command", buildTeleportCommand(targetLevel, foundPos.getX(), null, foundPos.getZ(), true));
            return out;
        });
    }

    private ServerLevel resolveTargetServerLevel(MinecraftServer server, String dimension) {
        if (dimension != null && !dimension.isBlank()) {
            String trimmed = dimension.trim();
            ResourceLocation exact = ResourceLocation.tryParse(trimmed);
            if (exact != null) {
                ResourceKey<Level> key = ResourceKey.create(Registries.DIMENSION, exact);
                ServerLevel lvl = server.getLevel(key);
                if (lvl != null) return lvl;
            }
            String lc = trimmed.toLowerCase(Locale.ROOT);
            for (ServerLevel lvl : server.getAllLevels()) {
                String id = lvl.dimension().location().toString().toLowerCase(Locale.ROOT);
                String path = lvl.dimension().location().getPath().toLowerCase(Locale.ROOT);
                if (id.equals(lc) || path.equals(lc) || id.contains(lc)) {
                    return lvl;
                }
            }
            throw new IllegalArgumentException("Unknown dimension '" + dimension + "'. Use mc_list_dimensions to see loaded dimensions.");
        }
        Object sl = getServerLevelObject();
        if (sl instanceof ServerLevel serverLevel) return serverLevel;
        return server.overworld();
    }

    private BlockPos resolveLocateOrigin(ServerLevel targetLevel, Integer x, Integer y, Integer z) {
        if (x != null && z != null) {
            return new BlockPos(x, y != null ? y : targetLevel.getSeaLevel(), z);
        }
        Object spObj = getServerPlayerObject();
        if (spObj instanceof ServerPlayer sp && sp.serverLevel().dimension().equals(targetLevel.dimension())) {
            BlockPos bp = sp.blockPosition();
            return new BlockPos(x != null ? x : bp.getX(), y != null ? y : bp.getY(), z != null ? z : bp.getZ());
        }
        BlockPos spawn = targetLevel.getSharedSpawnPos();
        return new BlockPos(x != null ? x : spawn.getX(), y != null ? y : Math.max(targetLevel.getSeaLevel(), spawn.getY()), z != null ? z : spawn.getZ());
    }

    private static <T> List<Holder.Reference<T>> matchHolders(
            Registry<T> registry,
            ResourceKey<? extends Registry<T>> registryKey,
            String query
    ) {
        List<Holder.Reference<T>> all = registry.holders().toList();
        if (query == null || query.isBlank()) {
            return all;
        }
        String trimmed = query.trim();
        if (trimmed.startsWith("#")) {
            String tagStr = trimmed.substring(1);
            ResourceLocation tagRl = ResourceLocation.tryParse(tagStr);
            if (tagRl != null) {
                TagKey<T> tagKey = TagKey.create(registryKey, tagRl);
                Optional<HolderSet.Named<T>> named = registry.getTag(tagKey);
                if (named.isPresent()) {
                    List<Holder.Reference<T>> tagMatches = new ArrayList<>();
                    for (Holder<T> h : named.get()) {
                        if (h instanceof Holder.Reference<T> ref) {
                            tagMatches.add(ref);
                        } else {
                            h.unwrapKey().flatMap(registry::getHolder).ifPresent(tagMatches::add);
                        }
                    }
                    return tagMatches;
                }
            }
            // Fuzzy fallback on tag names
            String lcTag = tagStr.toLowerCase(Locale.ROOT);
            Set<ResourceKey<T>> matchedKeys = new LinkedHashSet<>();
            List<Holder.Reference<T>> fuzzyTagMatches = new ArrayList<>();
            registry.getTags().forEach(pair -> {
                String loc = pair.getFirst().location().toString().toLowerCase(Locale.ROOT);
                if (loc.contains(lcTag)) {
                    for (Holder<T> h : pair.getSecond()) {
                        h.unwrapKey().ifPresent(k -> {
                            if (matchedKeys.add(k)) {
                                registry.getHolder(k).ifPresent(fuzzyTagMatches::add);
                            }
                        });
                    }
                }
            });
            return fuzzyTagMatches;
        }

        String lc = trimmed.toLowerCase(Locale.ROOT);
        // 1. Exact full ID match (or minecraft:<query>)
        List<Holder.Reference<T>> exactMatches = new ArrayList<>();
        List<Holder.Reference<T>> pathExactMatches = new ArrayList<>();
        List<Holder.Reference<T>> substringMatches = new ArrayList<>();
        for (Holder.Reference<T> ref : all) {
            ResourceLocation loc = ref.key().location();
            String full = loc.toString().toLowerCase(Locale.ROOT);
            String path = loc.getPath().toLowerCase(Locale.ROOT);
            if (full.equals(lc) || (!lc.contains(":") && full.equals("minecraft:" + lc))) {
                exactMatches.add(ref);
            } else if (path.equals(lc)) {
                pathExactMatches.add(ref);
            } else if (full.contains(lc)) {
                substringMatches.add(ref);
            }
        }
        if (!exactMatches.isEmpty()) return exactMatches;
        if (!pathExactMatches.isEmpty()) return pathExactMatches;
        return substringMatches;
    }

    private static JsonObject blockPosJson(BlockPos pos) {
        JsonObject o = new JsonObject();
        o.addProperty("x", pos.getX());
        o.addProperty("y", pos.getY());
        o.addProperty("z", pos.getZ());
        return o;
    }

    private static JsonArray toStringArray(List<String> items, int max) {
        JsonArray arr = new JsonArray();
        int count = 0;
        for (String item : items) {
            if (count >= max) break;
            arr.add(item);
            count++;
        }
        return arr;
    }

    private String buildTeleportCommand(ServerLevel targetLevel, int x, Integer y, int z, boolean useTildeY) {
        String yStr = (useTildeY || y == null) ? "~" : String.valueOf(y);
        String dimId = targetLevel.dimension().location().toString();
        Object spObj = getServerPlayerObject();
        if (spObj instanceof ServerPlayer sp && sp.serverLevel().dimension().equals(targetLevel.dimension())) {
            return "tp @s " + x + " " + yStr + " " + z;
        }
        return "execute in " + dimId + " run tp @s " + x + " " + yStr + " " + z;
    }

    // --- Block Info ---

    @Override
    public JsonObject getBlockInfo(Integer x, Integer y, Integer z, boolean useTargeted, boolean includeNbt) throws Exception {
        return runOnMainThread(() -> {
            Level level = resolveAnyLevel();
            if (level == null) throw new IllegalStateException("Not currently in a world.");

            BlockPos pos;
            if (x != null && y != null && z != null) {
                pos = new BlockPos(x, y, z);
            } else {
                Player p = resolveAnyPlayer();
                if (p == null) throw new IllegalStateException("No player available for targeted block lookup.");
                BlockHitResult hit = raycastBlock(p, level, 8.0);
                if (hit == null || hit.getType() != HitResult.Type.BLOCK) {
                    JsonObject none = new JsonObject();
                    none.addProperty("found", false);
                    none.addProperty("reason", "Player is not looking at a block within 8 blocks.");
                    return none;
                }
                pos = hit.getBlockPos();
            }

            Level beLevel = level;
            Object serverLevelObj = getServerLevelObject();
            if (serverLevelObj instanceof ServerLevel sl && sl.dimension().equals(level.dimension())) {
                beLevel = sl;
            }

            BlockState state = level.getBlockState(pos);
            ResourceLocation id = BuiltInRegistries.BLOCK.getKey(state.getBlock());

            JsonObject out = new JsonObject();
            out.addProperty("found", true);
            out.addProperty("x", pos.getX());
            out.addProperty("y", pos.getY());
            out.addProperty("z", pos.getZ());
            out.addProperty("id", id.toString());
            out.addProperty("display_name", state.getBlock().getName().getString());
            out.addProperty("is_air", state.isAir());
            out.addProperty("replaceable", state.canBeReplaced());
            out.addProperty("light_emission", state.getLightEmission());
            out.addProperty("destroy_speed", state.getDestroySpeed(level, pos));

            JsonObject props = new JsonObject();
            for (Map.Entry<Property<?>, Comparable<?>> entry : state.getValues().entrySet()) {
                props.addProperty(entry.getKey().getName(), String.valueOf(entry.getValue()));
            }
            out.add("properties", props);

            JsonArray tags = new JsonArray();
            state.getTags().forEach(t -> tags.add(t.location().toString()));
            out.add("tags", tags);

            if (!state.getFluidState().isEmpty()) {
                out.addProperty("fluid", BuiltInRegistries.FLUID.getKey(state.getFluidState().getType()).toString());
                out.addProperty("fluid_source", state.getFluidState().isSource());
            }

            BlockEntity be = beLevel.getBlockEntity(pos);
            if (be == null) be = level.getBlockEntity(pos);
            if (be != null) {
                JsonObject beObj = new JsonObject();
                ResourceLocation beId = BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(be.getType());
                beObj.addProperty("type", beId != null ? beId.toString() : be.getClass().getName());
                beObj.addProperty("class", be.getClass().getName());

                if (includeNbt) {
                    String nbtStr = shim.serializeBlockEntityNbt(be, beLevel);
                    if (nbtStr != null && nbtStr.length() > 4000) {
                        nbtStr = nbtStr.substring(0, 4000) + "... (truncated)";
                    }
                    beObj.addProperty("nbt", nbtStr != null ? nbtStr : "");
                }

                if (be instanceof Container cont) {
                    JsonArray slots = new JsonArray();
                    int size = cont.getContainerSize();
                    for (int i = 0; i < Math.min(size, 108); i++) {
                        ItemStack stack = cont.getItem(i);
                        if (!stack.isEmpty()) {
                            JsonObject s = serializeItemStack(stack, resolveAnyPlayer(), beLevel, false, false);
                            s.addProperty("slot", i);
                            slots.add(s);
                        }
                    }
                    beObj.addProperty("container_size", size);
                    beObj.add("container_items", slots);
                }

                // Universal tech-mod capabilities (Energy FE/RF/EU/J, Fluid tanks, Chemical tanks, Item handlers, Telemetry)
                JsonObject capabilities = TechCapabilityProbe.probeBlockEntity(this, beLevel, pos, be, null, resolveAnyPlayer());
                if (capabilities.size() > 0) {
                    beObj.add("capabilities", capabilities);
                }

                out.add("block_entity", beObj);
            }
            return out;
        });
    }

    @Override
    public JsonObject inspectMachine(Integer x, Integer y, Integer z, String side, boolean fromOpenUi) throws Exception {
        Callable<JsonObject> task = () -> {
            Level level = getServerLevelObject() instanceof Level sl ? sl : resolveAnyLevel();
            if (level == null) throw new IllegalStateException("Not currently in a world.");

            BlockEntity be = null;
            BlockPos pos = null;

            if (x != null && y != null && z != null) {
                pos = new BlockPos(x, y, z);
                be = level.getBlockEntity(pos);
            } else {
                if (fromOpenUi && clientOps != null) {
                    be = TechCapabilityProbe.findBlockEntityFromUi(
                            clientOps.getCurrentScreen(), clientOps.getCurrentMenu(), level);
                    if (be != null) pos = be.getBlockPos();
                }
                if (be == null) {
                    int[] target = getTargetedBlockCoords(8.0);
                    if (target != null) {
                        pos = new BlockPos(target[0], target[1], target[2]);
                        be = level.getBlockEntity(pos);
                    }
                }
            }

            if (pos == null) {
                throw new IllegalArgumentException("No target machine found from coordinates, open UI, or crosshair.");
            }

            Direction dir = (side != null && !side.isBlank()) ? parseDirection(side) : null;
            BlockState state = level.getBlockState(pos);
            ResourceLocation blockId = BuiltInRegistries.BLOCK.getKey(state.getBlock());

            JsonObject out = new JsonObject();
            out.addProperty("x", pos.getX());
            out.addProperty("y", pos.getY());
            out.addProperty("z", pos.getZ());
            out.addProperty("block_id", blockId.toString());
            out.addProperty("display_name", state.getBlock().getName().getString());
            if (dir != null) out.addProperty("queried_side", dir.getName());
            out.addProperty("has_block_entity", be != null);

            if (be != null) {
                ResourceLocation beId = BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(be.getType());
                out.addProperty("block_entity_type", beId != null ? beId.toString() : be.getClass().getName());
                out.addProperty("block_entity_class", be.getClass().getName());
                JsonObject probed = TechCapabilityProbe.probeBlockEntity(this, level, pos, be, dir, resolveAnyPlayer());
                for (String key : probed.keySet()) {
                    out.add(key, probed.get(key));
                }
            }
            return out;
        };

        return hasIntegratedOrDedicatedServer() ? runOnServerThread(task) : runOnMainThread(task);
    }

    @Override
    public JsonObject scanBlocks(Integer centerX, Integer centerY, Integer centerZ, int radius, String filter, int maxResults) throws Exception {
        return runOnMainThread(() -> {
            Level level = resolveAnyLevel();
            if (level == null) throw new IllegalStateException("Not currently in a world.");

            int cx, cy, cz;
            if (centerX != null && centerY != null && centerZ != null) {
                cx = centerX; cy = centerY; cz = centerZ;
            } else {
                Player p = resolveAnyPlayer();
                if (p == null) throw new IllegalStateException("No center coordinates or player available.");
                BlockPos bp = p.blockPosition();
                cx = bp.getX(); cy = bp.getY(); cz = bp.getZ();
            }

            boolean tagFilter = filter != null && filter.startsWith("#");
            String needle = filter != null && !filter.isBlank()
                    ? (tagFilter ? filter.substring(1).toLowerCase(Locale.ROOT) : filter.toLowerCase(Locale.ROOT))
                    : null;

            record FoundBlock(int x, int y, int z, String id, double distSq, boolean hasBe) {}
            List<FoundBlock> matches = new ArrayList<>();
            BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();

            for (int dx = -radius; dx <= radius; dx++) {
                for (int dy = -radius; dy <= radius; dy++) {
                    for (int dz = -radius; dz <= radius; dz++) {
                        cursor.set(cx + dx, cy + dy, cz + dz);
                        BlockState state = level.getBlockState(cursor);
                        if (state.isAir()) continue;
                        String id = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
                        if (needle != null) {
                            if (tagFilter) {
                                boolean tagHit = state.getTags().anyMatch(t -> t.location().toString().toLowerCase(Locale.ROOT).contains(needle));
                                if (!tagHit) continue;
                            } else {
                                if (!id.toLowerCase(Locale.ROOT).contains(needle)) continue;
                            }
                        }
                        double dSq = (double) dx * dx + (double) dy * dy + (double) dz * dz;
                        matches.add(new FoundBlock(cursor.getX(), cursor.getY(), cursor.getZ(), id, dSq, state.hasBlockEntity()));
                    }
                }
            }

            matches.sort(Comparator.comparingDouble(FoundBlock::distSq));
            JsonArray arr = new JsonArray();
            int limit = Math.min(maxResults, matches.size());
            for (int i = 0; i < limit; i++) {
                FoundBlock fb = matches.get(i);
                JsonObject o = new JsonObject();
                o.addProperty("x", fb.x());
                o.addProperty("y", fb.y());
                o.addProperty("z", fb.z());
                o.addProperty("id", fb.id());
                o.addProperty("distance", round2(Math.sqrt(fb.distSq())));
                o.addProperty("has_block_entity", fb.hasBe());
                arr.add(o);
            }

            JsonObject out = new JsonObject();
            out.addProperty("center_x", cx);
            out.addProperty("center_y", cy);
            out.addProperty("center_z", cz);
            out.addProperty("radius", radius);
            out.addProperty("total_matched", matches.size());
            out.addProperty("returned", arr.size());
            out.add("blocks", arr);
            return out;
        });
    }

    // --- Inventory & Items ---

    @Override
    public JsonObject getInventory(boolean includeTooltips, boolean includeContainer) throws Exception {
        return runOnMainThread(() -> {
            Player player = resolveAnyPlayer();
            Level level = resolveAnyLevel();
            if (player == null) throw new IllegalStateException("No player available.");
            Inventory inv = player.getInventory();

            JsonObject out = new JsonObject();
            out.addProperty("selected_hotbar_slot", inv.selected);
            out.add("main_hand", serializeItemStack(player.getMainHandItem(), player, level, includeTooltips, false));
            out.add("off_hand", serializeItemStack(player.getOffhandItem(), player, level, includeTooltips, false));

            JsonObject armor = new JsonObject();
            armor.add("head", serializeItemStack(player.getItemBySlot(EquipmentSlot.HEAD), player, level, includeTooltips, false));
            armor.add("chest", serializeItemStack(player.getItemBySlot(EquipmentSlot.CHEST), player, level, includeTooltips, false));
            armor.add("legs", serializeItemStack(player.getItemBySlot(EquipmentSlot.LEGS), player, level, includeTooltips, false));
            armor.add("feet", serializeItemStack(player.getItemBySlot(EquipmentSlot.FEET), player, level, includeTooltips, false));
            out.add("armor", armor);

            JsonArray items = new JsonArray();
            for (int i = 0; i < inv.items.size(); i++) {
                ItemStack st = inv.items.get(i);
                if (!st.isEmpty()) {
                    JsonObject o = serializeItemStack(st, player, level, includeTooltips, false);
                    o.addProperty("slot", i);
                    o.addProperty("section", i < 9 ? "hotbar" : "main");
                    items.add(o);
                }
            }
            out.add("items", items);

            if (includeContainer && player.containerMenu != null && player.containerMenu != player.inventoryMenu) {
                AbstractContainerMenu menu = player.containerMenu;
                JsonObject cont = new JsonObject();
                cont.addProperty("menu_class", menu.getClass().getName());
                cont.addProperty("container_id", menu.containerId);
                cont.add("carried", serializeItemStack(menu.getCarried(), player, level, false, false));
                JsonArray cSlots = new JsonArray();
                for (int i = 0; i < menu.slots.size(); i++) {
                    Slot s = menu.slots.get(i);
                    if (s.hasItem()) {
                        JsonObject so = serializeItemStack(s.getItem(), player, level, includeTooltips, false);
                        so.addProperty("slot_index", i);
                        so.addProperty("container_slot", s.getContainerSlot());
                        cSlots.add(so);
                    }
                }
                cont.add("slots", cSlots);
                out.add("open_container", cont);
            }
            return out;
        });
    }

    @Override
    public JsonObject getItemInfo(String slot, String itemId, boolean includeTooltips, boolean includeNbt) throws Exception {
        return runOnMainThread(() -> {
            Player player = resolveAnyPlayer();
            Level level = resolveAnyLevel();
            ItemStack stack = ItemStack.EMPTY;

            if (slot != null && !slot.isBlank()) {
                if (player == null) throw new IllegalStateException("No player available for slot inspection.");
                stack = switch (slot.toLowerCase(Locale.ROOT)) {
                    case "mainhand", "main", "hand" -> player.getMainHandItem();
                    case "offhand", "off" -> player.getOffhandItem();
                    case "head", "helmet" -> player.getItemBySlot(EquipmentSlot.HEAD);
                    case "chest", "chestplate" -> player.getItemBySlot(EquipmentSlot.CHEST);
                    case "legs", "leggings" -> player.getItemBySlot(EquipmentSlot.LEGS);
                    case "feet", "boots" -> player.getItemBySlot(EquipmentSlot.FEET);
                    default -> {
                        int idx = Integer.parseInt(slot);
                        if (idx >= 0 && idx < player.getInventory().getContainerSize()) {
                            yield player.getInventory().getItem(idx);
                        }
                        throw new IllegalArgumentException("Invalid slot index: " + slot);
                    }
                };
            } else if (itemId != null && !itemId.isBlank()) {
                ResourceLocation rl = ResourceLocation.tryParse(itemId);
                if (rl == null) throw new IllegalArgumentException("Invalid item_id: " + itemId);
                Item item = BuiltInRegistries.ITEM.getOptional(rl)
                        .orElseThrow(() -> new IllegalArgumentException("Unknown item_id: " + itemId));
                stack = new ItemStack(item);
            }

            return serializeItemStack(stack, player, level, includeTooltips, includeNbt);
        });
    }

    @Override
    public JsonObject searchItems(String query, String modId, String tag, int limit, int offset) throws Exception {
        return runOnMainThread(() -> {
            String qLc = query != null && !query.isBlank() ? query.toLowerCase(Locale.ROOT) : null;
            String modLc = modId != null && !modId.isBlank() ? modId.toLowerCase(Locale.ROOT) : null;
            String tagLc = tag != null && !tag.isBlank() ? (tag.startsWith("#") ? tag.substring(1) : tag).toLowerCase(Locale.ROOT) : null;

            JsonArray arr = new JsonArray();
            int totalMatched = 0;

            for (ResourceLocation rl : BuiltInRegistries.ITEM.keySet()) {
                if (modLc != null && !rl.getNamespace().toLowerCase(Locale.ROOT).equals(modLc)) continue;
                Item item = BuiltInRegistries.ITEM.get(rl);
                ItemStack st = new ItemStack(item);
                String idStr = rl.toString();
                String nameStr = st.getHoverName().getString();

                if (qLc != null && !idStr.toLowerCase(Locale.ROOT).contains(qLc) && !nameStr.toLowerCase(Locale.ROOT).contains(qLc)) {
                    continue;
                }
                if (tagLc != null) {
                    boolean hasTag = st.getTags().anyMatch(t -> t.location().toString().toLowerCase(Locale.ROOT).contains(tagLc));
                    if (!hasTag) continue;
                }

                if (totalMatched >= offset && arr.size() < limit) {
                    JsonObject o = new JsonObject();
                    o.addProperty("id", idStr);
                    o.addProperty("mod_id", rl.getNamespace());
                    o.addProperty("display_name", nameStr);
                    o.addProperty("max_stack_size", st.getMaxStackSize());
                    arr.add(o);
                }
                totalMatched++;
            }

            JsonObject out = new JsonObject();
            out.addProperty("total_matched", totalMatched);
            out.addProperty("offset", offset);
            out.addProperty("returned", arr.size());
            out.add("items", arr);
            return out;
        });
    }

    JsonObject serializeItemStack(ItemStack stack, Player player, Level level, boolean includeTooltips, boolean includeNbt) {
        JsonObject o = new JsonObject();
        if (stack == null || stack.isEmpty()) {
            o.addProperty("empty", true);
            o.addProperty("id", "minecraft:air");
            o.addProperty("count", 0);
            return o;
        }
        ResourceLocation id = BuiltInRegistries.ITEM.getKey(stack.getItem());
        o.addProperty("empty", false);
        o.addProperty("id", id.toString());
        o.addProperty("mod_id", id.getNamespace());
        o.addProperty("display_name", stack.getHoverName().getString());
        o.addProperty("count", stack.getCount());
        o.addProperty("max_stack_size", stack.getMaxStackSize());
        if (stack.isDamageableItem()) {
            o.addProperty("damage", stack.getDamageValue());
            o.addProperty("max_damage", stack.getMaxDamage());
            o.addProperty("durability_remaining", stack.getMaxDamage() - stack.getDamageValue());
        }
        JsonArray tags = new JsonArray();
        stack.getTags().forEach(t -> tags.add(t.location().toString()));
        o.add("tags", tags);

        shim.fillItemExtraInfo(stack, player, level, includeTooltips, includeNbt, o);
        return o;
    }

    // --- Player & Entities ---

    @Override
    public JsonObject getPlayerInfo(double raycastDistance) throws Exception {
        return runOnMainThread(() -> {
            Player player = resolveAnyPlayer();
            Level level = resolveAnyLevel();
            if (player == null || level == null) throw new IllegalStateException("No player in world.");

            JsonObject out = new JsonObject();
            out.addProperty("name", player.getName().getString());
            out.addProperty("uuid", player.getUUID().toString());
            out.addProperty("dimension", level.dimension().location().toString());

            if (player instanceof ServerPlayer sp) {
                out.addProperty("gamemode", sp.gameMode.getGameModeForPlayer().getName());
            } else if (clientOps != null) {
                String gm = clientOps.getClientGamemode(player);
                if (gm != null) out.addProperty("gamemode", gm);
            }

            JsonObject pos = new JsonObject();
            pos.addProperty("x", round3(player.getX()));
            pos.addProperty("y", round3(player.getY()));
            pos.addProperty("z", round3(player.getZ()));
            out.add("position", pos);

            JsonObject blockPos = new JsonObject();
            BlockPos bp = player.blockPosition();
            blockPos.addProperty("x", bp.getX());
            blockPos.addProperty("y", bp.getY());
            blockPos.addProperty("z", bp.getZ());
            out.add("block_position", blockPos);

            JsonObject rot = new JsonObject();
            rot.addProperty("yaw", round2(player.getYRot()));
            rot.addProperty("pitch", round2(player.getXRot()));
            rot.addProperty("facing", player.getDirection().getName());
            out.add("rotation", rot);

            Vec3 vel = player.getDeltaMovement();
            JsonObject velObj = new JsonObject();
            velObj.addProperty("x", round3(vel.x));
            velObj.addProperty("y", round3(vel.y));
            velObj.addProperty("z", round3(vel.z));
            out.add("velocity", velObj);

            out.addProperty("health", round2(player.getHealth()));
            out.addProperty("max_health", round2(player.getMaxHealth()));
            out.addProperty("absorption", round2(player.getAbsorptionAmount()));
            out.addProperty("armor", player.getArmorValue());
            out.addProperty("food", player.getFoodData().getFoodLevel());
            out.addProperty("saturation", round2(player.getFoodData().getSaturationLevel()));
            out.addProperty("air", player.getAirSupply());
            out.addProperty("max_air", player.getMaxAirSupply());
            out.addProperty("xp_level", player.experienceLevel);
            out.addProperty("xp_progress", round3(player.experienceProgress));
            out.addProperty("total_xp", player.totalExperience);
            out.addProperty("on_ground", player.onGround());
            out.addProperty("in_water", player.isInWater());
            out.addProperty("on_fire", player.isOnFire());
            out.addProperty("sneaking", player.isCrouching());
            out.addProperty("sprinting", player.isSprinting());
            out.addProperty("flying", player.getAbilities().flying);

            if (player.getVehicle() != null) {
                Entity veh = player.getVehicle();
                JsonObject vObj = new JsonObject();
                vObj.addProperty("id", veh.getId());
                vObj.addProperty("type", BuiltInRegistries.ENTITY_TYPE.getKey(veh.getType()).toString());
                vObj.addProperty("name", veh.getDisplayName().getString());
                out.add("vehicle", vObj);
            }

            JsonArray effects = new JsonArray();
            for (MobEffectInstance eff : player.getActiveEffects()) {
                JsonObject eo = new JsonObject();
                eo.addProperty("id", shim.getStatusEffectId(eff));
                eo.addProperty("name", shim.getStatusEffectName(eff));
                eo.addProperty("amplifier", eff.getAmplifier());
                eo.addProperty("duration_ticks", eff.getDuration());
                effects.add(eo);
            }
            out.add("status_effects", effects);

            out.addProperty("selected_hotbar_slot", player.getInventory().selected);
            out.add("main_hand", serializeItemStack(player.getMainHandItem(), player, level, false, false));
            out.add("off_hand", serializeItemStack(player.getOffhandItem(), player, level, false, false));

            if (clientOps != null) {
                clientOps.fillCrosshairTarget(out, player, level);
            } else {
                BlockHitResult bhr = raycastBlock(player, level, raycastDistance);
                if (bhr != null && bhr.getType() == HitResult.Type.BLOCK) {
                    BlockPos tbp = bhr.getBlockPos();
                    BlockState bs = level.getBlockState(tbp);
                    JsonObject tb = new JsonObject();
                    tb.addProperty("x", tbp.getX());
                    tb.addProperty("y", tbp.getY());
                    tb.addProperty("z", tbp.getZ());
                    tb.addProperty("face", bhr.getDirection().getName());
                    tb.addProperty("id", BuiltInRegistries.BLOCK.getKey(bs.getBlock()).toString());
                    out.add("targeted_block", tb);
                }
            }
            return out;
        });
    }

    @Override
    public JsonObject getNearbyEntities(double radius, String typeFilter, int limit) throws Exception {
        return runOnMainThread(() -> {
            Player player = resolveAnyPlayer();
            Level level = resolveAnyLevel();
            if (player == null || level == null) throw new IllegalStateException("No player in world.");

            AABB box = player.getBoundingBox().inflate(radius);
            List<Entity> found = level.getEntities(player, box);
            found.sort(Comparator.comparingDouble(e -> e.distanceToSqr(player)));

            String filterLc = typeFilter != null && !typeFilter.isBlank() ? typeFilter.toLowerCase(Locale.ROOT) : null;
            JsonArray arr = new JsonArray();
            int totalMatched = 0;

            for (Entity e : found) {
                String typeId = BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).toString();
                String name = e.getDisplayName().getString();
                if (filterLc != null && !typeId.toLowerCase(Locale.ROOT).contains(filterLc)
                        && !name.toLowerCase(Locale.ROOT).contains(filterLc)) {
                    continue;
                }
                totalMatched++;
                if (arr.size() < limit) arr.add(serializeEntity(e, player));
            }

            JsonObject out = new JsonObject();
            out.addProperty("radius", radius);
            out.addProperty("total_matched", totalMatched);
            out.addProperty("returned", arr.size());
            out.add("entities", arr);
            return out;
        });
    }

    JsonObject serializeEntity(Entity e, Player ref) {
        JsonObject o = new JsonObject();
        o.addProperty("entity_id", e.getId());
        o.addProperty("uuid", e.getUUID().toString());
        o.addProperty("type", BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).toString());
        o.addProperty("name", e.getDisplayName().getString());
        o.addProperty("x", round2(e.getX()));
        o.addProperty("y", round2(e.getY()));
        o.addProperty("z", round2(e.getZ()));
        if (ref != null) o.addProperty("distance", round2(e.distanceTo(ref)));
        if (e instanceof LivingEntity le) {
            o.addProperty("health", round2(le.getHealth()));
            o.addProperty("max_health", round2(le.getMaxHealth()));
        }
        if (e instanceof ItemEntity ie) {
            o.add("item", serializeItemStack(ie.getItem(), ref, e.level(), false, false));
        }
        return o;
    }

    // --- Actions ---

    @Override
    public JsonObject executeCommand(String command) throws Exception {
        return executeCommand(command, null, null, null, null, false, false);
    }

    @Override
    public JsonObject executeCommand(String command, String dimension, Double x, Double y, Double z,
                                     boolean asClient, boolean asConsole) throws Exception {
        String cleaned = command != null ? command.trim() : "";
        if (cleaned.startsWith("/")) cleaned = cleaned.substring(1);
        if (cleaned.isEmpty()) throw new IllegalArgumentException("Command cannot be empty.");
        final String cmd = cleaned;

        if (!asClient && hasIntegratedOrDedicatedServer()) {
            return runOnServerThread(() -> {
                MinecraftServer server = resolveServer();
                if (server == null) throw new IllegalStateException("Server not running.");

                List<String> outputLines = new ArrayList<>();
                CommandSource collector = new CommandSource() {
                    @Override
                    public void sendSystemMessage(Component component) {
                        if (component != null) {
                            outputLines.add(component.getString());
                        }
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

                Object spObj = asConsole ? null : getServerPlayerObject();
                CommandSourceStack source = (spObj instanceof ServerPlayer sp)
                        ? sp.createCommandSourceStack()
                        : server.createCommandSourceStack();
                source = source.withSource(collector).withPermission(4);

                if (dimension != null && !dimension.isBlank()) {
                    ServerLevel targetLvl = resolveTargetServerLevel(server, dimension);
                    source = source.withLevel(targetLvl);
                }
                if (x != null || y != null || z != null) {
                    Vec3 curPos = source.getPosition();
                    source = source.withPosition(new Vec3(
                            x != null ? x : curPos.x,
                            y != null ? y : curPos.y,
                            z != null ? z : curPos.z
                    ));
                }

                McVersionShim.CommandExecResult exec = shim.executeServerCommand(server, source, cmd);
                JsonObject o = new JsonObject();
                o.addProperty("executed", true);
                o.addProperty("success", exec.success());
                o.addProperty("return_value", exec.returnValue());
                o.addProperty("mode", "server_dispatcher");
                o.addProperty("command", cmd);
                o.addProperty("dimension", source.getLevel().dimension().location().toString());
                if (exec.error() != null && !exec.error().isBlank()) {
                    o.addProperty("error", exec.error());
                }
                JsonArray outArr = new JsonArray();
                for (String line : outputLines) {
                    outArr.add(line);
                }
                o.add("output", outArr);
                o.addProperty("output_text", String.join("\n", outputLines));
                return o;
            });
        }

        if (clientOps != null) {
            return runOnMainThread(() -> clientOps.sendClientCommand(cmd));
        }
        throw new IllegalStateException("No Minecraft server or client connection available to execute command.");
    }

    @Override
    public JsonObject sendChat(String message) throws Exception {
        if (message == null || message.isEmpty()) throw new IllegalArgumentException("Message cannot be empty.");
        requireClientOps("mc_send_chat");
        return runOnMainThread(() -> clientOps.sendChat(message));
    }

    @Override
    public JsonObject playerLook(Double yaw, Double pitch, Double targetX, Double targetY, Double targetZ) throws Exception {
        return playerLook(yaw, pitch, null, null, targetX, targetY, targetZ, null);
    }

    @Override
    public JsonObject playerLook(Double yaw, Double pitch, Double deltaYaw, Double deltaPitch,
                                 Double targetX, Double targetY, Double targetZ, Integer entityId) throws Exception {
        requireClientOps("mc_player_look");
        return runOnMainThread(() -> clientOps.playerLook(yaw, pitch, deltaYaw, deltaPitch, targetX, targetY, targetZ, entityId));
    }

    @Override
    public JsonObject playerMove(boolean forward, boolean backward, boolean left, boolean right,
                                 boolean jump, boolean sneak, boolean sprint, int durationTicks) throws Exception {
        requireClientOps("mc_player_move");
        return runOnMainThread(() -> clientOps.playerMove(forward, backward, left, right, jump, sneak, sprint, durationTicks));
    }

    @Override
    public JsonObject selectHotbar(int slot) throws Exception {
        if (slot < 0 || slot > 8) throw new IllegalArgumentException("Hotbar slot must be between 0 and 8.");
        requireClientOps("mc_select_hotbar");
        return runOnMainThread(() -> clientOps.selectHotbar(slot));
    }

    @Override
    public JsonObject interactBlock(int x, int y, int z, String face, String hand, boolean lookAt) throws Exception {
        return interactBlock(Integer.valueOf(x), Integer.valueOf(y), Integer.valueOf(z), face, hand, lookAt, false);
    }

    @Override
    public JsonObject interactBlock(Integer x, Integer y, Integer z, String face, String hand, boolean lookAt, boolean sneak) throws Exception {
        requireClientOps("mc_interact_block");
        Direction dir = parseDirection(face);
        boolean offHand = "off".equalsIgnoreCase(hand);
        return runOnMainThread(() -> clientOps.interactBlock(x, y, z, dir, offHand, lookAt, sneak));
    }

    @Override
    public JsonObject clickBlock(Integer x, Integer y, Integer z, String button, String face, String hand,
                                 boolean sneak, boolean lookAt, int holdTicks) throws Exception {
        requireClientOps("mc_click_block");
        Direction dir = parseDirection(face);
        boolean offHand = "off".equalsIgnoreCase(hand);
        int clampedHold = Math.max(0, Math.min(holdTicks, 200));
        return runOnMainThread(() -> clientOps.clickBlock(x, y, z, button, dir, offHand, sneak, lookAt, clampedHold));
    }

    @Override
    public JsonObject interactEntity(int entityId, String hand) throws Exception {
        return interactEntity(entityId, hand, false, true);
    }

    @Override
    public JsonObject interactEntity(int entityId, String hand, boolean sneak, boolean lookAt) throws Exception {
        requireClientOps("mc_interact_entity");
        boolean offHand = "off".equalsIgnoreCase(hand);
        return runOnMainThread(() -> clientOps.interactEntity(entityId, offHand, sneak, lookAt));
    }

    @Override
    public JsonObject useItem(String hand) throws Exception {
        return useItem(hand, "right", false, "air", null, null, null, "up", null, true, 0);
    }

    @Override
    public JsonObject useItem(String hand, String button, boolean sneak, String targetType,
                              Integer x, Integer y, Integer z, String face, Integer entityId,
                              boolean lookAt, int holdTicks) throws Exception {
        requireClientOps("mc_use_item");
        Direction dir = parseDirection(face);
        boolean offHand = "off".equalsIgnoreCase(hand);
        int clampedHold = Math.max(0, Math.min(holdTicks, 200));
        return runOnMainThread(() -> clientOps.useItem(offHand, button, sneak, targetType, x, y, z, dir, entityId, lookAt, clampedHold));
    }

    @Override
    public JsonObject attack(Integer entityId) throws Exception {
        return attack(entityId, null, null, null, "up", false, true);
    }

    @Override
    public JsonObject attack(Integer entityId, Integer x, Integer y, Integer z, String face,
                             boolean sneak, boolean lookAt) throws Exception {
        requireClientOps("mc_attack");
        Direction dir = parseDirection(face);
        return runOnMainThread(() -> clientOps.attack(entityId, x, y, z, dir, sneak, lookAt));
    }

    @Override
    public JsonObject dropItem(boolean all) throws Exception {
        requireClientOps("mc_drop_item");
        return runOnMainThread(() -> clientOps.dropItem(all));
    }

    @Override
    public JsonObject openUi(String type, Integer x, Integer y, Integer z, Integer entityId,
                             String face, String hand, boolean sneak) throws Exception {
        requireClientOps("mc_ui_open");
        Direction dir = parseDirection(face);
        boolean offHand = "off".equalsIgnoreCase(hand);
        return runOnMainThread(() -> clientOps.openUi(type, x, y, z, entityId, dir, offHand, sneak));
    }

    // --- UI ---

    @Override
    public JsonObject getUiInfo(boolean includeEmptySlots) throws Exception {
        requireClientOps("mc_get_ui_info");
        return runOnMainThread(() -> clientOps.getUiInfo(includeEmptySlots));
    }

    @Override
    public JsonObject uiClick(Double x, Double y, Integer widgetIndex, String widgetText, int button, boolean doubleClick) throws Exception {
        return uiClick(x, y, widgetIndex, null, widgetText, button, doubleClick, false, false, false);
    }

    @Override
    public JsonObject uiClick(Double x, Double y, Integer widgetIndex, Integer slotIndex, String widgetText, int button, boolean doubleClick) throws Exception {
        return uiClick(x, y, widgetIndex, slotIndex, widgetText, button, doubleClick, false, false, false);
    }

    @Override
    public JsonObject uiClick(Double x, Double y, Integer widgetIndex, Integer slotIndex, String widgetText,
                              int button, boolean doubleClick, boolean shift, boolean ctrl, boolean alt) throws Exception {
        requireClientOps("mc_ui_click");
        return runOnMainThread(() -> clientOps.uiClick(x, y, widgetIndex, slotIndex, widgetText, button, doubleClick, shift, ctrl, alt));
    }

    @Override
    public JsonObject uiHover(Double x, Double y, Integer widgetIndex, Integer slotIndex, String widgetText) throws Exception {
        requireClientOps("mc_ui_hover");
        return runOnMainThread(() -> clientOps.uiHover(x, y, widgetIndex, slotIndex, widgetText));
    }

    @Override
    public JsonObject uiDrag(Double fromX, Double fromY, Double toX, Double toY,
                             Integer fromSlot, Integer toSlot, int button, int steps) throws Exception {
        requireClientOps("mc_ui_drag");
        return runOnMainThread(() -> clientOps.uiDrag(fromX, fromY, toX, toY, fromSlot, toSlot, button, steps));
    }

    @Override
    public JsonObject uiClickSlot(int slotIndex, String clickType, int button) throws Exception {
        requireClientOps("mc_ui_click_slot");
        return runOnMainThread(() -> clientOps.uiClickSlot(slotIndex, clickType, button));
    }

    @Override
    public JsonObject uiTypeText(String text, Integer widgetIndex, boolean clearFirst, boolean submit) throws Exception {
        requireClientOps("mc_ui_type_text");
        return runOnMainThread(() -> clientOps.uiTypeText(text, widgetIndex, clearFirst, submit));
    }

    @Override
    public JsonObject uiKeyPress(String key, Integer keyCode, boolean shift, boolean ctrl, boolean alt) throws Exception {
        requireClientOps("mc_ui_key_press");
        int code = GlfwKeys.resolve(key, keyCode);
        int mods = GlfwKeys.modifiers(shift, ctrl, alt);
        return runOnMainThread(() -> clientOps.uiKeyPress(code, mods));
    }

    @Override
    public JsonObject uiScroll(Double x, Double y, double deltaX, double deltaY) throws Exception {
        return uiScroll(x, y, deltaX, deltaY, false, false, false);
    }

    @Override
    public JsonObject uiScroll(Double x, Double y, double deltaX, double deltaY, boolean shift, boolean ctrl, boolean alt) throws Exception {
        requireClientOps("mc_ui_scroll");
        return runOnMainThread(() -> clientOps.uiScroll(x, y, deltaX, deltaY, shift, ctrl, alt));
    }

    @Override
    public JsonObject uiClose() throws Exception {
        requireClientOps("mc_ui_close");
        return runOnMainThread(clientOps::uiClose);
    }

    // --- Helpers ---

    private void requireClientOps(String op) {
        if (clientOps == null) {
            throw new IllegalStateException(op + " is only available on Minecraft clients.");
        }
    }

    private Player resolveAnyPlayer() {
        if (clientOps != null) {
            Player cp = clientOps.getClientPlayer();
            if (cp != null) return cp;
        }
        Object sp = getServerPlayerObject();
        return sp instanceof Player p ? p : null;
    }

    private Level resolveAnyLevel() {
        if (clientOps != null) {
            Level cl = clientOps.getClientLevel();
            if (cl != null) return cl;
        }
        Object sl = getServerLevelObject();
        return sl instanceof Level l ? l : null;
    }

    private static BlockHitResult raycastBlock(Player player, Level level, double distance) {
        Vec3 eye = player.getEyePosition();
        Vec3 look = player.getLookAngle();
        Vec3 end = eye.add(look.scale(distance));
        return level.clip(new ClipContext(eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
    }

    private static Direction parseDirection(String face) {
        if (face == null) return Direction.UP;
        return switch (face.toLowerCase(Locale.ROOT)) {
            case "down" -> Direction.DOWN;
            case "north" -> Direction.NORTH;
            case "south" -> Direction.SOUTH;
            case "east" -> Direction.EAST;
            case "west" -> Direction.WEST;
            default -> Direction.UP;
        };
    }

    static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    static double round3(double v) {
        return Math.round(v * 1000.0) / 1000.0;
    }
}
