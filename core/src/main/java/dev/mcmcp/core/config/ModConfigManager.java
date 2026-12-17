package dev.mcmcp.core.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import dev.mcmcp.core.bridge.GameBridge;
import dev.mcmcp.core.util.ReflectUtil;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Universal Minecraft mod configuration manager (zero hard loader dependencies).
 *
 * Supports:
 * 1. Live NeoForge (1.21.x) & Forge (1.20.x) ModConfig / ModConfigSpec / ForgeConfigSpec
 *    discovery, form-schema inspection (comments, defaults, min/max ranges, enum values, restart flags),
 *    validated in-memory mutation, and save-to-disk.
 * 2. Universal file-based mod configs across Fabric, Forge, NeoForge, and Quilt
 *    (.toml, .json, .json5, .jsonc, .properties, .cfg, .ini, .conf, .yml, .yaml)
 *    in config/, <world>/serverconfig/, and defaultconfigs/.
 */
public final class ModConfigManager {
    private static final Gson PRETTY_GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final Set<String> SUPPORTED_EXTS = Set.of(
            "toml", "json", "json5", "jsonc", "properties", "cfg", "ini", "conf", "yml", "yaml"
    );
    private static final long MAX_CONFIG_BYTES = 2 * 1024 * 1024; // 2 MiB safety cap

    private ModConfigManager() {}

    // --- Public API ---

    public static JsonObject listConfigs(GameBridge bridge, String modIdFilter, String query, String scope, String formatFilter) {
        String modLc = normLower(modIdFilter);
        String qLc = normLower(query);
        String scopeLc = normLower(scope);
        String fmtLc = normLower(formatFilter);

        Map<String, ConfigEntry> entries = collectAllConfigs(bridge);
        JsonArray arr = new JsonArray();
        Set<String> matchedMods = new LinkedHashSet<>();

        for (ConfigEntry e : entries.values()) {
            if (modLc != null && (e.modId == null || !e.modId.toLowerCase(Locale.ROOT).contains(modLc))) continue;
            if (fmtLc != null && !e.format.equalsIgnoreCase(fmtLc)) continue;
            if (scopeLc != null && !"all".equals(scopeLc)) {
                boolean matchScope = e.configType.equalsIgnoreCase(scopeLc) || e.scope.equalsIgnoreCase(scopeLc);
                if (!matchScope) continue;
            }
            if (qLc != null) {
                String hay = (e.id + " " + e.fileName + " " + (e.modId != null ? e.modId : "") + " " + e.scope + " " + e.configType)
                        .toLowerCase(Locale.ROOT);
                if (!hay.contains(qLc)) continue;
            }

            JsonObject obj = new JsonObject();
            obj.addProperty("file", e.id);
            obj.addProperty("file_name", e.fileName);
            if (e.modId != null) obj.addProperty("mod_id", e.modId);
            obj.addProperty("scope", e.scope);
            obj.addProperty("type", e.configType);
            obj.addProperty("format", e.format);
            obj.addProperty("has_live_spec", e.liveModConfig != null);
            obj.addProperty("exists_on_disk", e.path != null && Files.exists(e.path));
            if (e.path != null && Files.exists(e.path)) {
                try {
                    obj.addProperty("size_bytes", Files.size(e.path));
                } catch (IOException ignored) {}
            }
            arr.add(obj);
            if (e.modId != null) matchedMods.add(e.modId);
        }

        JsonObject out = new JsonObject();
        out.addProperty("count", arr.size());
        out.addProperty("mod_count", matchedMods.size());
        if (bridge.getConfigDir() != null) out.addProperty("config_dir", bridge.getConfigDir().toAbsolutePath().toString());
        if (bridge.getServerConfigDir() != null) out.addProperty("server_config_dir", bridge.getServerConfigDir().toAbsolutePath().toString());
        out.add("configs", arr);
        return out;
    }

    public static JsonObject getConfig(GameBridge bridge, String file, String modId, String configType, boolean includeRaw) throws Exception {
        ConfigEntry entry = resolveEntry(bridge, file, modId, configType);
        JsonObject out = buildEntryHeader(entry);

        if (entry.liveModConfig != null) {
            JsonObject liveTree = readLiveConfigTree(entry.liveModConfig);
            if (liveTree != null && liveTree.size() > 0) {
                out.add("live_values", liveTree);
            }
        }

        if (entry.path != null && Files.exists(entry.path)) {
            long size = Files.size(entry.path);
            if (size > MAX_CONFIG_BYTES) {
                throw new IllegalArgumentException("Config file exceeds 2 MiB limit: " + entry.id + " (" + size + " bytes)");
            }
            String raw = Files.readString(entry.path, StandardCharsets.UTF_8);
            if (includeRaw) {
                out.addProperty("raw", raw);
            }
            ParsedFile parsed = parseFile(entry.format, raw);
            out.add("values", parsed.tree);
            out.addProperty("entry_count", parsed.fields.size());
        } else if (entry.liveModConfig != null) {
            out.addProperty("note", "Config is registered in memory (live_values) but has not been written to disk yet.");
        } else {
            throw new IllegalArgumentException("Config file does not exist: " + entry.id);
        }
        return out;
    }

    public static JsonObject getConfigForm(GameBridge bridge, String file, String modId, String configType,
                                           String sectionFilter, String query) throws Exception {
        ConfigEntry entry = resolveEntry(bridge, file, modId, configType);
        String secLc = normLower(sectionFilter);
        String qLc = normLower(query);

        Map<String, FormField> fieldMap = new LinkedHashMap<>();

        // 1. Extract from live Forge/NeoForge ModConfigSpec first (authoritative schema: ranges, defaults, comments, enums, restart)
        if (entry.liveModConfig != null) {
            for (FormField f : extractLiveSpecFields(entry.liveModConfig)) {
                fieldMap.put(f.path, f);
            }
        }

        // 2. Parse disk file and merge (fills file-only configs or adds comments/values if live spec absent)
        if (entry.path != null && Files.exists(entry.path) && Files.size(entry.path) <= MAX_CONFIG_BYTES) {
            String raw = Files.readString(entry.path, StandardCharsets.UTF_8);
            ParsedFile parsed = parseFile(entry.format, raw);
            for (FormField f : parsed.fields) {
                FormField existing = fieldMap.get(f.path);
                if (existing == null) {
                    fieldMap.put(f.path, f);
                } else {
                    if (existing.value == null || existing.value.isJsonNull()) {
                        existing.value = f.value;
                    }
                    if ((existing.comment == null || existing.comment.isBlank()) && f.comment != null && !f.comment.isBlank()) {
                        existing.comment = f.comment;
                    }
                }
            }
        }

        // 3. Group into sections for clean form UI rendering
        Map<String, List<FormField>> sections = new LinkedHashMap<>();
        int totalFields = 0;
        for (FormField f : fieldMap.values()) {
            if (secLc != null && !f.section.toLowerCase(Locale.ROOT).contains(secLc)) continue;
            if (qLc != null) {
                String hay = (f.path + " " + f.label + " " + f.section + " " + (f.comment != null ? f.comment : ""))
                        .toLowerCase(Locale.ROOT);
                if (!hay.contains(qLc)) continue;
            }
            sections.computeIfAbsent(f.section, k -> new ArrayList<>()).add(f);
            totalFields++;
        }

        JsonObject out = buildEntryHeader(entry);
        out.addProperty("section_count", sections.size());
        out.addProperty("field_count", totalFields);

        JsonArray secArr = new JsonArray();
        for (Map.Entry<String, List<FormField>> se : sections.entrySet()) {
            JsonObject secObj = new JsonObject();
            secObj.addProperty("section", se.getKey());
            secObj.addProperty("field_count", se.getValue().size());
            JsonArray fArr = new JsonArray();
            for (FormField f : se.getValue()) {
                fArr.add(f.toJson());
            }
            secObj.add("fields", fArr);
            secArr.add(secObj);
        }
        out.add("sections", secArr);
        return out;
    }

    public static JsonObject setConfigValues(GameBridge bridge, String file, String modId, String configType,
                                             String singlePath, JsonElement singleValue, JsonObject batchUpdates,
                                             boolean createBackup, boolean dryRun) throws Exception {
        ConfigEntry entry = resolveEntry(bridge, file, modId, configType);

        Map<String, JsonElement> updates = new LinkedHashMap<>();
        if (singlePath != null && !singlePath.isBlank()) {
            updates.put(singlePath.trim(), singleValue != null ? singleValue : JsonNull.INSTANCE);
        }
        if (batchUpdates != null && batchUpdates.size() > 0) {
            for (Map.Entry<String, JsonElement> e : batchUpdates.entrySet()) {
                if (e.getKey() != null && !e.getKey().isBlank()) {
                    updates.put(e.getKey().trim(), e.getValue() != null ? e.getValue() : JsonNull.INSTANCE);
                }
            }
        }
        if (updates.isEmpty()) {
            throw new IllegalArgumentException("Provide either (path + value) or a non-empty updates object.");
        }

        JsonObject out = buildEntryHeader(entry);
        out.addProperty("dry_run", dryRun);
        JsonArray results = new JsonArray();

        // Validate against live spec if available
        Map<String, Object> coercedForLive = new LinkedHashMap<>();
        if (entry.liveModConfig != null) {
            Map<String, Object> valueSpecs = collectLiveValueSpecs(entry.liveModConfig);
            for (Map.Entry<String, JsonElement> u : updates.entrySet()) {
                String key = u.getKey();
                JsonElement rawVal = u.getValue();
                Object vs = valueSpecs.get(key);
                if (vs != null) {
                    Object coerced = coerceForValueSpec(vs, rawVal);
                    Object okObj = ReflectUtil.invoke(vs, "test", new Class<?>[]{Object.class}, coerced);
                    if (Boolean.FALSE.equals(okObj)) {
                        Object range = ReflectUtil.invoke(vs, "getRange");
                        String rangeStr = range != null ? " (allowed: " + range + ")" : "";
                        throw new IllegalArgumentException("Value for '" + key + "' failed config spec validation: " + rawVal + rangeStr);
                    }
                    coercedForLive.put(key, coerced);
                } else {
                    coercedForLive.put(key, jsonToJavaObject(rawVal));
                }
            }
        }

        if (dryRun) {
            for (Map.Entry<String, JsonElement> u : updates.entrySet()) {
                JsonObject r = new JsonObject();
                r.addProperty("path", u.getKey());
                r.add("new_value", u.getValue());
                r.addProperty("validated", true);
                results.add(r);
            }
            out.addProperty("saved", false);
            out.add("changes", results);
            return out;
        }

        // Create backup if requested
        String backupPath = null;
        if (createBackup && entry.path != null && Files.exists(entry.path)) {
            Path bak = entry.path.resolveSibling(entry.path.getFileName().toString() + ".bak");
            Files.copy(entry.path, bak, StandardCopyOption.REPLACE_EXISTING);
            backupPath = bak.toAbsolutePath().toString();
        }

        boolean liveUpdated = false;
        boolean diskSaved = false;

        // 1. Apply to live Forge/NeoForge ModConfig (updates in-memory + saves through NightConfig if backed by file)
        if (entry.liveModConfig != null) {
            liveUpdated = applyLiveConfigUpdates(entry.liveModConfig, coercedForLive, results);
            diskSaved = liveUpdated && entry.path != null && Files.exists(entry.path);
        }

        // 2. Apply directly to disk file when no live ModConfig handled the save
        if (!liveUpdated) {
            if (entry.path == null) {
                throw new IllegalStateException("Cannot save config without a backing file path.");
            }
            if (!Files.exists(entry.path)) {
                throw new IllegalArgumentException("Config file does not exist on disk: " + entry.id);
            }
            String existing = Files.readString(entry.path, StandardCharsets.UTF_8);
            String updatedContent = applyFileUpdates(entry.format, existing, updates, results);
            Files.writeString(entry.path, updatedContent, StandardCharsets.UTF_8);
            diskSaved = true;
        }

        out.addProperty("live_updated", liveUpdated);
        out.addProperty("saved", diskSaved);
        if (backupPath != null) out.addProperty("backup_path", backupPath);
        out.add("changes", results);
        return out;
    }

    // --- Discovery & Resolution ---

    private static Map<String, ConfigEntry> collectAllConfigs(GameBridge bridge) {
        Map<String, ConfigEntry> byKey = new LinkedHashMap<>();
        Path configDir = bridge.getConfigDir();
        Path serverConfigDir = bridge.getServerConfigDir();
        Path defaultConfigDir = configDir != null && configDir.getParent() != null
                ? configDir.getParent().resolve("defaultconfigs") : null;

        Set<String> loadedModIds = new LinkedHashSet<>();
        for (GameBridge.ModInfo m : bridge.getLoadedMods()) {
            loadedModIds.add(m.id());
        }

        // 1. Discover live Forge / NeoForge ModConfig instances
        List<Object> liveConfigs = discoverLiveModConfigs();
        Map<Path, Object> liveByPath = new LinkedHashMap<>();
        for (Object mc : liveConfigs) {
            String modId = ReflectUtil.asString(ReflectUtil.invoke(mc, "getModId"));
            String fileName = ReflectUtil.asString(ReflectUtil.invoke(mc, "getFileName"));
            Object typeObj = ReflectUtil.invoke(mc, "getType");
            String typeName = typeObj != null ? typeObj.toString().toLowerCase(Locale.ROOT) : "common";
            Path fullPath = null;
            Object fp = ReflectUtil.invoke(mc, "getFullPath");
            if (fp instanceof Path p) fullPath = p.toAbsolutePath().normalize();

            String scope = "server".equals(typeName) ? "serverconfig" : "config";
            String id = computeEntryId(fullPath, fileName, scope, configDir, serverConfigDir, defaultConfigDir);
            String format = detectFormat(fileName != null ? fileName : id);

            ConfigEntry entry = new ConfigEntry(id, fileName != null ? fileName : id, modId, scope, typeName, format, fullPath, mc);
            byKey.put(id, entry);
            if (fullPath != null) liveByPath.put(fullPath, mc);
        }

        // 2. Scan config/, <world>/serverconfig/, and defaultconfigs/
        scanDirectory(configDir, "config", loadedModIds, liveByPath, byKey);
        scanDirectory(serverConfigDir, "serverconfig", loadedModIds, liveByPath, byKey);
        scanDirectory(defaultConfigDir, "defaultconfigs", loadedModIds, liveByPath, byKey);

        // Sort deterministically
        List<ConfigEntry> sorted = new ArrayList<>(byKey.values());
        sorted.sort(Comparator.comparing(e -> e.id.toLowerCase(Locale.ROOT)));
        Map<String, ConfigEntry> out = new LinkedHashMap<>();
        for (ConfigEntry e : sorted) out.put(e.id, e);
        return out;
    }

    private static void scanDirectory(Path root, String scope, Set<String> loadedModIds,
                                      Map<Path, Object> liveByPath, Map<String, ConfigEntry> out) {
        if (root == null || !Files.isDirectory(root)) return;
        Path normRoot = root.toAbsolutePath().normalize();
        try (Stream<Path> walk = Files.walk(normRoot, 3)) {
            walk.filter(Files::isRegularFile).forEach(p -> {
                Path norm = p.toAbsolutePath().normalize();
                if (liveByPath.containsKey(norm)) return; // already captured with live ModConfig metadata
                String fname = norm.getFileName().toString();
                if (fname.endsWith(".bak") || fname.startsWith(".")) return;
                String ext = detectFormat(fname);
                if (!SUPPORTED_EXTS.contains(ext)) return;

                String rel = normRoot.relativize(norm).toString().replace('\\', '/');
                String id = "config".equals(scope) ? rel : (scope + "/" + rel);
                if (out.containsKey(id)) return;

                String inferredMod = inferModId(rel, loadedModIds);
                String inferredType = inferConfigType(rel, scope);
                out.put(id, new ConfigEntry(id, rel, inferredMod, scope, inferredType, ext, norm, null));
            });
        } catch (IOException ignored) {
        }
    }

    private static ConfigEntry resolveEntry(GameBridge bridge, String file, String modId, String configType) {
        Map<String, ConfigEntry> all = collectAllConfigs(bridge);

        if (file != null && !file.isBlank()) {
            String cleaned = file.trim().replace('\\', '/');
            if (cleaned.startsWith("/")) cleaned = cleaned.substring(1);
            if (cleaned.contains("..")) {
                throw new IllegalArgumentException("Invalid config path (path traversal rejected): " + file);
            }
            // Exact ID match
            ConfigEntry exact = all.get(cleaned);
            if (exact != null) return exact;
            // Prefix/suffix match
            String lc = cleaned.toLowerCase(Locale.ROOT);
            List<ConfigEntry> matches = new ArrayList<>();
            for (ConfigEntry e : all.values()) {
                if (e.id.equalsIgnoreCase(cleaned) || e.fileName.equalsIgnoreCase(cleaned)) {
                    return e;
                }
                if (e.id.toLowerCase(Locale.ROOT).endsWith("/" + lc) || e.fileName.toLowerCase(Locale.ROOT).endsWith(lc)) {
                    matches.add(e);
                }
            }
            if (matches.size() == 1) return matches.get(0);
            if (matches.size() > 1) {
                throw new IllegalArgumentException("Ambiguous config file '" + file + "'. Matches: " +
                        matches.stream().map(e -> e.id).limit(8).toList());
            }
            throw new IllegalArgumentException("Config file not found: " + file + ". Use mc_config_list to discover available configs.");
        }

        if (modId != null && !modId.isBlank()) {
            String mLc = modId.trim().toLowerCase(Locale.ROOT);
            String tLc = normLower(configType);
            List<ConfigEntry> matches = new ArrayList<>();
            for (ConfigEntry e : all.values()) {
                if (e.modId != null && e.modId.equalsIgnoreCase(mLc)) {
                    if (tLc == null || e.configType.equalsIgnoreCase(tLc)) {
                        matches.add(e);
                    }
                }
            }
            if (matches.isEmpty()) {
                // fallback substring match on file id
                for (ConfigEntry e : all.values()) {
                    if (e.id.toLowerCase(Locale.ROOT).contains(mLc)
                            && (tLc == null || e.configType.equalsIgnoreCase(tLc))) {
                        matches.add(e);
                    }
                }
            }
            if (matches.size() == 1) return matches.get(0);
            if (matches.size() > 1) {
                // Prefer common > server > client if no type specified
                if (tLc == null) {
                    for (String pref : List.of("common", "server", "client")) {
                        for (ConfigEntry c : matches) {
                            if (pref.equalsIgnoreCase(c.configType)) return c;
                        }
                    }
                }
                throw new IllegalArgumentException("Multiple configs found for mod '" + modId + "': " +
                        matches.stream().map(e -> e.id).limit(10).toList() + ". Specify 'file' or 'type'.");
            }
            throw new IllegalArgumentException("No config found for mod_id: " + modId);
        }

        throw new IllegalArgumentException("Specify either 'file' or 'mod_id'. Use mc_config_list to see available configs.");
    }

    // --- Live NeoForge / Forge ConfigTracker Reflection ---

    private static List<Object> discoverLiveModConfigs() {
        List<Object> result = new ArrayList<>();
        Set<Object> seen = new LinkedHashSet<>();

        // NeoForge 1.21.x: net.neoforged.fml.config.ModConfigs (getConfigSet / getFileMap)
        for (String clsName : List.of(
                "net.neoforged.fml.config.ModConfigs",
                "net.neoforged.fml.config.ConfigTracker",
                "net.minecraftforge.fml.config.ConfigTracker"
        )) {
            Class<?> cls = ReflectUtil.findClass(clsName);
            if (cls == null) continue;
            Object instance = ReflectUtil.getStaticField(cls, "INSTANCE");

            // Try static or instance fileMap() / getFileMap()
            Object fileMap = instance != null ? ReflectUtil.invoke(instance, "fileMap") : null;
            if (fileMap == null) fileMap = ReflectUtil.invokeStatic(cls, "getFileMap");
            if (fileMap instanceof Map<?, ?> m) {
                for (Object v : m.values()) {
                    if (v != null && seen.add(v)) result.add(v);
                }
            }

            // Try configSets()
            Object sets = instance != null ? ReflectUtil.invoke(instance, "configSets") : null;
            if (sets instanceof Map<?, ?> m) {
                for (Object v : m.values()) {
                    if (v instanceof Collection<?> col) {
                        for (Object item : col) {
                            if (item != null && seen.add(item)) result.add(item);
                        }
                    }
                }
            }

            // NeoForge ModConfigs.getConfigSet(ModConfig.Type)
            Class<?> typeCls = ReflectUtil.findClass("net.neoforged.fml.config.ModConfig$Type");
            if (typeCls != null && typeCls.isEnum()) {
                for (Object enumConst : typeCls.getEnumConstants()) {
                    Object set = ReflectUtil.invokeStatic(cls, "getConfigSet", new Class<?>[]{typeCls}, enumConst);
                    if (set instanceof Collection<?> col) {
                        for (Object item : col) {
                            if (item != null && seen.add(item)) result.add(item);
                        }
                    }
                }
            }
        }
        return result;
    }

    private static Object getLiveCommentedConfig(Object modConfig) {
        // NeoForge 1.21.1: modConfig.getLoadedConfig().config()
        Object loaded = ReflectUtil.invoke(modConfig, "getLoadedConfig");
        if (loaded != null) {
            Object cfg = ReflectUtil.invoke(loaded, "config");
            if (cfg != null) return cfg;
        }
        // Forge 1.20.1: modConfig.getConfigData()
        Object data = ReflectUtil.invoke(modConfig, "getConfigData");
        if (data != null) return data;
        // Fallback: spec.getValues()
        Object spec = ReflectUtil.invoke(modConfig, "getSpec");
        if (spec != null) {
            return ReflectUtil.invoke(spec, "getValues");
        }
        return null;
    }

    private static JsonObject readLiveConfigTree(Object modConfig) {
        Object cfg = getLiveCommentedConfig(modConfig);
        if (cfg == null) return null;
        return unmodifiableConfigToJson(cfg);
    }

    private static JsonObject unmodifiableConfigToJson(Object cfg) {
        JsonObject out = new JsonObject();
        Object valueMap = ReflectUtil.invoke(cfg, "valueMap");
        if (valueMap instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> e : map.entrySet()) {
                String k = String.valueOf(e.getKey());
                Object v = e.getValue();
                if (v != null && ReflectUtil.invoke(v, "valueMap") instanceof Map<?, ?>) {
                    out.add(k, unmodifiableConfigToJson(v));
                } else {
                    out.add(k, javaToJsonElement(v));
                }
            }
        }
        return out;
    }

    private static List<FormField> extractLiveSpecFields(Object modConfig) {
        List<FormField> fields = new ArrayList<>();
        Object spec = ReflectUtil.invoke(modConfig, "getSpec");
        if (spec == null) return fields;
        Object specTree = ReflectUtil.invoke(spec, "getSpec");
        if (specTree == null) return fields;
        Object liveCfg = getLiveCommentedConfig(modConfig);

        walkSpecTree(specTree, liveCfg, new ArrayList<>(), fields);
        return fields;
    }

    private static Map<String, Object> collectLiveValueSpecs(Object modConfig) {
        Map<String, Object> map = new LinkedHashMap<>();
        Object spec = ReflectUtil.invoke(modConfig, "getSpec");
        if (spec == null) return map;
        Object specTree = ReflectUtil.invoke(spec, "getSpec");
        if (specTree == null) return map;
        collectValueSpecsRecursive(specTree, new ArrayList<>(), map);
        return map;
    }

    private static void collectValueSpecsRecursive(Object node, List<String> prefix, Map<String, Object> out) {
        Object valueMap = ReflectUtil.invoke(node, "valueMap");
        if (!(valueMap instanceof Map<?, ?> map)) return;
        for (Map.Entry<?, ?> e : map.entrySet()) {
            String key = String.valueOf(e.getKey());
            Object val = e.getValue();
            if (val == null) continue;
            List<String> next = new ArrayList<>(prefix);
            next.add(key);
            if (ReflectUtil.invoke(val, "valueMap") instanceof Map<?, ?>) {
                collectValueSpecsRecursive(val, next, out);
            } else if (val.getClass().getSimpleName().contains("ValueSpec")) {
                out.put(String.join(".", next), val);
            }
        }
    }

    private static void walkSpecTree(Object node, Object liveCfg, List<String> prefix, List<FormField> out) {
        Object valueMap = ReflectUtil.invoke(node, "valueMap");
        if (!(valueMap instanceof Map<?, ?> map)) return;
        for (Map.Entry<?, ?> e : map.entrySet()) {
            String key = String.valueOf(e.getKey());
            Object val = e.getValue();
            if (val == null) continue;
            List<String> next = new ArrayList<>(prefix);
            next.add(key);
            if (ReflectUtil.invoke(val, "valueMap") instanceof Map<?, ?>) {
                walkSpecTree(val, liveCfg, next, out);
            } else if (val.getClass().getSimpleName().contains("ValueSpec")) {
                String path = String.join(".", next);
                String section = prefix.isEmpty() ? "general" : String.join(".", prefix);

                Object currentVal = null;
                if (liveCfg != null) {
                    currentVal = ReflectUtil.invoke(liveCfg, "get", new Class<?>[]{List.class}, next);
                    if (currentVal == null) {
                        currentVal = ReflectUtil.invoke(liveCfg, "get", new Class<?>[]{String.class}, path);
                    }
                }

                Object defaultVal = ReflectUtil.invoke(val, "getDefault");
                String comment = ReflectUtil.asString(ReflectUtil.invoke(val, "getComment"));
                String translationKey = ReflectUtil.asString(ReflectUtil.invoke(val, "getTranslationKey"));
                Object needsRestartObj = ReflectUtil.invoke(val, "needsWorldRestart");
                Boolean needsRestart = needsRestartObj instanceof Boolean b ? b : null;
                if (needsRestart == null) {
                    Object restartType = ReflectUtil.invoke(val, "restartType");
                    if (restartType != null && !"NONE".equalsIgnoreCase(restartType.toString())) {
                        needsRestart = true;
                    }
                }

                Object clazzObj = ReflectUtil.invoke(val, "getClazz");
                Class<?> clazz = clazzObj instanceof Class<?> c ? c : null;
                String fieldType = inferFieldType(clazz, currentVal != null ? currentVal : defaultVal);

                JsonElement minEl = null;
                JsonElement maxEl = null;
                JsonArray allowedArr = null;

                Object range = ReflectUtil.invoke(val, "getRange");
                if (range != null) {
                    Object minObj = ReflectUtil.invoke(range, "getMin");
                    Object maxObj = ReflectUtil.invoke(range, "getMax");
                    if (minObj != null) minEl = javaToJsonElement(minObj);
                    if (maxObj != null) maxEl = javaToJsonElement(maxObj);
                }
                if (clazz != null && clazz.isEnum()) {
                    fieldType = "enum";
                    allowedArr = new JsonArray();
                    for (Object ec : clazz.getEnumConstants()) {
                        allowedArr.add(ec.toString());
                    }
                }

                FormField f = new FormField(
                        path, section, key, fieldType,
                        javaToJsonElement(currentVal != null ? currentVal : defaultVal),
                        javaToJsonElement(defaultVal),
                        minEl, maxEl, allowedArr,
                        cleanComment(comment), translationKey,
                        Boolean.TRUE.equals(needsRestart), "live_spec"
                );
                out.add(f);
            }
        }
    }

    private static boolean applyLiveConfigUpdates(Object modConfig, Map<String, Object> updates, JsonArray results) {
        Object cfg = getLiveCommentedConfig(modConfig);
        if (cfg == null) return false;

        for (Map.Entry<String, Object> u : updates.entrySet()) {
            List<String> pathParts = List.of(u.getKey().split("\\."));
            Object oldVal = ReflectUtil.invoke(cfg, "get", new Class<?>[]{List.class}, pathParts);
            // NightConfig CommentedConfig.set(List<String>, Object)
            ReflectUtil.invoke(cfg, "set", new Class<?>[]{List.class, Object.class}, pathParts, u.getValue());

            JsonObject r = new JsonObject();
            r.addProperty("path", u.getKey());
            r.add("old_value", javaToJsonElement(oldVal));
            r.add("new_value", javaToJsonElement(u.getValue()));
            r.addProperty("applied_live", true);
            results.add(r);
        }

        // Save to disk via LoadedConfig.save() (NeoForge 1.21) or ModConfig.save() / CommentedFileConfig.save() (Forge 1.20)
        boolean saved = false;
        Object loaded = ReflectUtil.invoke(modConfig, "getLoadedConfig");
        if (loaded != null) {
            if (ReflectUtil.hasMethod(loaded, "save")) {
                ReflectUtil.invoke(loaded, "save");
                saved = true;
            }
        }
        if (!saved && ReflectUtil.hasMethod(modConfig, "save")) {
            ReflectUtil.invoke(modConfig, "save");
            saved = true;
        }
        if (!saved && ReflectUtil.hasMethod(cfg, "save")) {
            ReflectUtil.invoke(cfg, "save");
            saved = true;
        }

        // Clear cached ConfigValue values so mods reading ConfigValue.get() immediately observe the new values
        Object spec = ReflectUtil.invoke(modConfig, "getSpec");
        if (spec != null) {
            if (ReflectUtil.hasMethod(spec, "afterReload")) {
                ReflectUtil.invoke(spec, "afterReload");
            }
        }
        return saved;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Object coerceForValueSpec(Object valueSpec, JsonElement el) {
        Object clazzObj = ReflectUtil.invoke(valueSpec, "getClazz");
        Class<?> clazz = clazzObj instanceof Class<?> c ? c : null;
        Object def = ReflectUtil.invoke(valueSpec, "getDefault");
        if (clazz == null && def != null) clazz = def.getClass();
        if (clazz == null) return jsonToJavaObject(el);

        if (clazz == Boolean.class || clazz == boolean.class) {
            if (el.isJsonPrimitive()) {
                JsonPrimitive p = el.getAsJsonPrimitive();
                if (p.isBoolean()) return p.getAsBoolean();
                if (p.isString()) return Boolean.parseBoolean(p.getAsString().trim());
            }
        } else if (clazz == Integer.class || clazz == int.class) {
            if (el.isJsonPrimitive()) return el.getAsInt();
        } else if (clazz == Long.class || clazz == long.class) {
            if (el.isJsonPrimitive()) return el.getAsLong();
        } else if (clazz == Double.class || clazz == double.class) {
            if (el.isJsonPrimitive()) return el.getAsDouble();
        } else if (clazz == Float.class || clazz == float.class) {
            if (el.isJsonPrimitive()) return el.getAsFloat();
        } else if (clazz == String.class) {
            if (el.isJsonPrimitive()) return el.getAsString();
        } else if (clazz.isEnum()) {
            String name = el.isJsonPrimitive() ? el.getAsString().trim() : el.toString();
            for (Object ec : clazz.getEnumConstants()) {
                if (ec.toString().equalsIgnoreCase(name)) return ec;
            }
            return Enum.valueOf((Class<Enum>) clazz, name);
        } else if (List.class.isAssignableFrom(clazz) && el.isJsonArray()) {
            List<Object> list = new ArrayList<>();
            for (JsonElement item : el.getAsJsonArray()) {
                list.add(jsonToJavaObject(item));
            }
            return list;
        }
        return jsonToJavaObject(el);
    }

    // --- File Parsers & Comment-Preserving Updaters ---

    private record ParsedFile(JsonObject tree, List<FormField> fields) {}

    private static ParsedFile parseFile(String format, String content) {
        return switch (format.toLowerCase(Locale.ROOT)) {
            case "json", "json5", "jsonc" -> parseJsonFile(content);
            case "toml" -> parseTomlFile(content);
            case "properties", "cfg", "ini", "conf" -> parsePropertiesFile(content);
            default -> parseLineKvFallback(content);
        };
    }

    private static String applyFileUpdates(String format, String content,
                                           Map<String, JsonElement> updates, JsonArray results) {
        return switch (format.toLowerCase(Locale.ROOT)) {
            case "json", "json5", "jsonc" -> updateJsonFile(content, updates, results);
            case "toml" -> updateTomlFile(content, updates, results);
            case "properties", "cfg", "ini", "conf" -> updatePropertiesFile(content, updates, results);
            default -> throw new IllegalArgumentException("Modifying format '." + format + "' is not supported automatically.");
        };
    }

    // --- JSON / JSON5 / JSONC ---

    private static ParsedFile parseJsonFile(String content) {
        String stripped = stripJsonCommentsAndTrailingCommas(content);
        JsonElement rootEl = JsonParser.parseString(stripped.isBlank() ? "{}" : stripped);
        JsonObject root = rootEl.isJsonObject() ? rootEl.getAsJsonObject() : new JsonObject();
        List<FormField> fields = new ArrayList<>();
        flattenJsonObject(root, "", fields);
        return new ParsedFile(root, fields);
    }

    private static void flattenJsonObject(JsonObject obj, String prefix, List<FormField> fields) {
        for (Map.Entry<String, JsonElement> e : obj.entrySet()) {
            String key = e.getKey();
            String path = prefix.isEmpty() ? key : (prefix + "." + key);
            JsonElement val = e.getValue();
            if (val != null && val.isJsonObject() && val.getAsJsonObject().size() > 0) {
                flattenJsonObject(val.getAsJsonObject(), path, fields);
            } else {
                String section = prefix.isEmpty() ? "general" : prefix;
                fields.add(new FormField(
                        path, section, key, inferJsonElementType(val),
                        val != null ? val : JsonNull.INSTANCE, null,
                        null, null, null, null, null, false, "file"
                ));
            }
        }
    }

    private static String updateJsonFile(String content, Map<String, JsonElement> updates, JsonArray results) {
        String stripped = stripJsonCommentsAndTrailingCommas(content);
        JsonElement rootEl = JsonParser.parseString(stripped.isBlank() ? "{}" : stripped);
        if (!rootEl.isJsonObject()) {
            throw new IllegalArgumentException("JSON config root must be an object to update dotted paths.");
        }
        JsonObject root = rootEl.getAsJsonObject();
        for (Map.Entry<String, JsonElement> u : updates.entrySet()) {
            String[] parts = u.getKey().split("\\.");
            JsonObject curr = root;
            for (int i = 0; i < parts.length - 1; i++) {
                JsonElement child = curr.get(parts[i]);
                if (child == null || !child.isJsonObject()) {
                    JsonObject created = new JsonObject();
                    curr.add(parts[i], created);
                    curr = created;
                } else {
                    curr = child.getAsJsonObject();
                }
            }
            String leaf = parts[parts.length - 1];
            JsonElement oldVal = curr.get(leaf);
            curr.add(leaf, u.getValue());

            JsonObject r = new JsonObject();
            r.addProperty("path", u.getKey());
            r.add("old_value", oldVal != null ? oldVal : JsonNull.INSTANCE);
            r.add("new_value", u.getValue());
            results.add(r);
        }
        return PRETTY_GSON.toJson(root) + "\n";
    }

    static String stripJsonCommentsAndTrailingCommas(String input) {
        StringBuilder sb = new StringBuilder(input.length());
        boolean inStr = false;
        char strQuote = '"';
        int n = input.length();
        for (int i = 0; i < n; i++) {
            char c = input.charAt(i);
            if (inStr) {
                sb.append(c);
                if (c == '\\' && i + 1 < n) {
                    sb.append(input.charAt(++i));
                } else if (c == strQuote) {
                    inStr = false;
                }
                continue;
            }
            if (c == '"' || c == '\'') {
                inStr = true;
                strQuote = c;
                sb.append('"');
                continue;
            }
            if (c == '/' && i + 1 < n && input.charAt(i + 1) == '/') {
                i += 2;
                while (i < n && input.charAt(i) != '\n') i++;
                if (i < n) sb.append('\n');
                continue;
            }
            if (c == '/' && i + 1 < n && input.charAt(i + 1) == '*') {
                i += 2;
                while (i + 1 < n && !(input.charAt(i) == '*' && input.charAt(i + 1) == '/')) i++;
                i++;
                continue;
            }
            sb.append(c);
        }
        // Remove trailing commas before } or ]
        return sb.toString().replaceAll(",\\s*([}\\]])", "$1");
    }

    // --- TOML ---

    private static ParsedFile parseTomlFile(String content) {
        JsonObject root = new JsonObject();
        List<FormField> fields = new ArrayList<>();
        String[] lines = content.split("\\r?\\n", -1);
        String currentSection = "";
        List<String> pendingComments = new ArrayList<>();

        for (int i = 0; i < lines.length; i++) {
            String trimmed = lines[i].trim();
            if (trimmed.isEmpty()) {
                pendingComments.clear();
                continue;
            }
            if (trimmed.startsWith("#")) {
                pendingComments.add(trimmed.substring(1).trim());
                continue;
            }
            if (trimmed.startsWith("[") && !trimmed.startsWith("[[")) {
                int close = trimmed.indexOf(']');
                if (close > 1) {
                    currentSection = unquoteTomlSection(trimmed.substring(1, close).trim());
                    pendingComments.clear();
                    continue;
                }
            }
            int eq = findUnquotedChar(trimmed, '=');
            if (eq > 0) {
                String rawKey = trimmed.substring(0, eq).trim();
                String key = unquoteTomlKey(rawKey);
                String rawVal = trimmed.substring(eq + 1).trim();

                // Multiline array support: [ ... \n ... ]
                StringBuilder valBuf = new StringBuilder(stripInlineTomlComment(rawVal));
                if (valBuf.toString().trim().startsWith("[") && !isBracketsBalanced(valBuf.toString())) {
                    while (i + 1 < lines.length && !isBracketsBalanced(valBuf.toString())) {
                        i++;
                        valBuf.append(' ').append(stripInlineTomlComment(lines[i].trim()));
                    }
                }

                String inlineComment = extractInlineTomlComment(rawVal);
                if (inlineComment != null && !inlineComment.isBlank()) {
                    pendingComments.add(inlineComment);
                }

                JsonElement parsedVal = parseTomlValue(valBuf.toString().trim());
                String fullPath = currentSection.isEmpty() ? key : (currentSection + "." + key);
                String section = currentSection.isEmpty() ? "general" : currentSection;
                putNested(root, fullPath, parsedVal);

                String comment = pendingComments.isEmpty() ? null : String.join("\n", pendingComments);
                fields.add(new FormField(
                        fullPath, section, key, inferJsonElementType(parsedVal),
                        parsedVal, null, null, null, null,
                        cleanComment(comment), null, false, "file"
                ));
                pendingComments.clear();
            }
        }
        return new ParsedFile(root, fields);
    }

    private static String updateTomlFile(String content, Map<String, JsonElement> updates, JsonArray results) {
        List<String> lines = new ArrayList<>(List.of(content.split("\\r?\\n", -1)));
        Map<String, JsonElement> remaining = new LinkedHashMap<>(updates);
        String currentSection = "";

        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
            if (trimmed.startsWith("[") && !trimmed.startsWith("[[")) {
                int close = trimmed.indexOf(']');
                if (close > 1) {
                    currentSection = unquoteTomlSection(trimmed.substring(1, close).trim());
                }
                continue;
            }
            int eq = findUnquotedChar(trimmed, '=');
            if (eq > 0) {
                String rawKey = trimmed.substring(0, eq).trim();
                String key = unquoteTomlKey(rawKey);
                String fullPath = currentSection.isEmpty() ? key : (currentSection + "." + key);

                if (remaining.containsKey(fullPath)) {
                    JsonElement newEl = remaining.remove(fullPath);
                    String rawValPart = trimmed.substring(eq + 1).trim();
                    String inlineComment = extractInlineTomlComment(rawValPart);

                    // Consume multiline array lines if needed
                    StringBuilder oldValBuf = new StringBuilder(stripInlineTomlComment(rawValPart));
                    int endLine = i;
                    if (oldValBuf.toString().trim().startsWith("[") && !isBracketsBalanced(oldValBuf.toString())) {
                        while (endLine + 1 < lines.size() && !isBracketsBalanced(oldValBuf.toString())) {
                            endLine++;
                            oldValBuf.append(' ').append(stripInlineTomlComment(lines.get(endLine).trim()));
                        }
                    }

                    JsonElement oldEl = parseTomlValue(oldValBuf.toString().trim());
                    String indent = leadingWhitespace(line);
                    String formatted = formatTomlValue(newEl);
                    String commentSuffix = (inlineComment != null && !inlineComment.isBlank()) ? (" # " + inlineComment) : "";
                    lines.set(i, indent + rawKey + " = " + formatted + commentSuffix);
                    for (int rm = endLine; rm > i; rm--) {
                        lines.remove(rm);
                    }

                    JsonObject r = new JsonObject();
                    r.addProperty("path", fullPath);
                    r.add("old_value", oldEl);
                    r.add("new_value", newEl);
                    results.add(r);
                }
            }
        }

        // Append any keys that did not previously exist in the TOML file
        if (!remaining.isEmpty()) {
            Map<String, List<Map.Entry<String, JsonElement>>> bySection = new LinkedHashMap<>();
            for (Map.Entry<String, JsonElement> e : remaining.entrySet()) {
                int lastDot = e.getKey().lastIndexOf('.');
                String sec = lastDot > 0 ? e.getKey().substring(0, lastDot) : "";
                bySection.computeIfAbsent(sec, k -> new ArrayList<>()).add(e);
            }
            for (Map.Entry<String, List<Map.Entry<String, JsonElement>>> secEntry : bySection.entrySet()) {
                String sec = secEntry.getKey();
                if (!sec.isEmpty()) {
                    lines.add("");
                    lines.add("[" + sec + "]");
                }
                for (Map.Entry<String, JsonElement> kv : secEntry.getValue()) {
                    int lastDot = kv.getKey().lastIndexOf('.');
                    String leaf = lastDot > 0 ? kv.getKey().substring(lastDot + 1) : kv.getKey();
                    lines.add(leaf + " = " + formatTomlValue(kv.getValue()));

                    JsonObject r = new JsonObject();
                    r.addProperty("path", kv.getKey());
                    r.add("old_value", JsonNull.INSTANCE);
                    r.add("new_value", kv.getValue());
                    r.addProperty("created", true);
                    results.add(r);
                }
            }
        }

        return String.join("\n", lines);
    }

    // --- Properties / CFG / INI ---

    private static ParsedFile parsePropertiesFile(String content) {
        JsonObject root = new JsonObject();
        List<FormField> fields = new ArrayList<>();
        String[] lines = content.split("\\r?\\n", -1);
        String section = "";
        List<String> comments = new ArrayList<>();

        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                comments.clear();
                continue;
            }
            if (trimmed.startsWith("#") || trimmed.startsWith("!") || trimmed.startsWith(";")) {
                comments.add(trimmed.substring(1).trim());
                continue;
            }
            if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
                section = trimmed.substring(1, trimmed.length() - 1).trim();
                comments.clear();
                continue;
            }
            int sep = trimmed.indexOf('=');
            if (sep < 0) sep = trimmed.indexOf(':');
            if (sep > 0) {
                String key = trimmed.substring(0, sep).trim();
                String valStr = trimmed.substring(sep + 1).trim();
                JsonElement parsed = parseScalarString(valStr);
                String path = section.isEmpty() ? key : (section + "." + key);
                putNested(root, path, parsed);

                String comment = comments.isEmpty() ? null : String.join("\n", comments);
                fields.add(new FormField(
                        path, section.isEmpty() ? "general" : section, key,
                        inferJsonElementType(parsed), parsed, null,
                        null, null, null, cleanComment(comment), null, false, "file"
                ));
                comments.clear();
            }
        }
        return new ParsedFile(root, fields);
    }

    private static String updatePropertiesFile(String content, Map<String, JsonElement> updates, JsonArray results) {
        List<String> lines = new ArrayList<>(List.of(content.split("\\r?\\n", -1)));
        Map<String, JsonElement> remaining = new LinkedHashMap<>(updates);
        String section = "";

        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("!") || trimmed.startsWith(";")) continue;
            if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
                section = trimmed.substring(1, trimmed.length() - 1).trim();
                continue;
            }
            int sep = trimmed.indexOf('=');
            if (sep > 0) {
                String key = trimmed.substring(0, sep).trim();
                String path = section.isEmpty() ? key : (section + "." + key);
                if (remaining.containsKey(path)) {
                    JsonElement newEl = remaining.remove(path);
                    JsonElement oldEl = parseScalarString(trimmed.substring(sep + 1).trim());
                    String formatted = formatPropertiesValue(newEl);
                    lines.set(i, leadingWhitespace(line) + key + "=" + formatted);

                    JsonObject r = new JsonObject();
                    r.addProperty("path", path);
                    r.add("old_value", oldEl);
                    r.add("new_value", newEl);
                    results.add(r);
                }
            }
        }

        for (Map.Entry<String, JsonElement> kv : remaining.entrySet()) {
            lines.add(kv.getKey() + "=" + formatPropertiesValue(kv.getValue()));
            JsonObject r = new JsonObject();
            r.addProperty("path", kv.getKey());
            r.add("old_value", JsonNull.INSTANCE);
            r.add("new_value", kv.getValue());
            r.addProperty("created", true);
            results.add(r);
        }
        return String.join("\n", lines);
    }

    private static ParsedFile parseLineKvFallback(String content) {
        JsonObject root = new JsonObject();
        List<FormField> fields = new ArrayList<>();
        for (String line : content.split("\\r?\\n")) {
            String t = line.trim();
            if (t.isEmpty() || t.startsWith("#")) continue;
            int idx = t.indexOf(':');
            if (idx > 0) {
                String key = t.substring(0, idx).trim();
                String val = t.substring(idx + 1).trim();
                if (!val.isEmpty()) {
                    JsonElement el = parseScalarString(val);
                    putNested(root, key, el);
                    fields.add(new FormField(key, "general", key, inferJsonElementType(el),
                            el, null, null, null, null, null, null, false, "file"));
                }
            }
        }
        return new ParsedFile(root, fields);
    }

    // --- Parsing & Formatting Helpers ---

    private static JsonElement parseTomlValue(String raw) {
        if (raw == null || raw.isEmpty()) return new JsonPrimitive("");
        String t = raw.trim();
        if (t.startsWith("[") && t.endsWith("]")) {
            JsonArray arr = new JsonArray();
            String inner = t.substring(1, t.length() - 1).trim();
            if (!inner.isEmpty()) {
                for (String item : splitTopLevelCommas(inner)) {
                    String it = item.trim();
                    if (!it.isEmpty()) arr.add(parseTomlValue(it));
                }
            }
            return arr;
        }
        if ((t.startsWith("\"") && t.endsWith("\"") && t.length() >= 2)
                || (t.startsWith("'") && t.endsWith("'") && t.length() >= 2)) {
            if (t.startsWith("\"")) {
                try {
                    return JsonParser.parseString(t);
                } catch (Exception ignored) {}
            }
            return new JsonPrimitive(t.substring(1, t.length() - 1));
        }
        return parseScalarString(t);
    }

    private static JsonElement parseScalarString(String raw) {
        if (raw == null) return JsonNull.INSTANCE;
        String t = raw.trim();
        if ("true".equalsIgnoreCase(t)) return new JsonPrimitive(true);
        if ("false".equalsIgnoreCase(t)) return new JsonPrimitive(false);
        try {
            if (t.matches("[-+]?\\d+")) return new JsonPrimitive(Long.parseLong(t));
            if (t.matches("[-+]?(\\d+\\.\\d*|\\.\\d+)([eE][-+]?\\d+)?") || t.matches("[-+]?\\d+[eE][-+]?\\d+")) {
                return new JsonPrimitive(Double.parseDouble(t));
            }
        } catch (NumberFormatException ignored) {}
        return new JsonPrimitive(t);
    }

    private static String formatTomlValue(JsonElement el) {
        if (el == null || el.isJsonNull()) return "\"\"";
        if (el.isJsonPrimitive()) {
            JsonPrimitive p = el.getAsJsonPrimitive();
            if (p.isBoolean()) return Boolean.toString(p.getAsBoolean());
            if (p.isNumber()) return p.getAsNumber().toString();
            return PRETTY_GSON.toJson(p.getAsString());
        }
        if (el.isJsonArray()) {
            List<String> parts = new ArrayList<>();
            for (JsonElement item : el.getAsJsonArray()) {
                parts.add(formatTomlValue(item));
            }
            return "[" + String.join(", ", parts) + "]";
        }
        return PRETTY_GSON.toJson(el.toString());
    }

    private static String formatPropertiesValue(JsonElement el) {
        if (el == null || el.isJsonNull()) return "";
        if (el.isJsonPrimitive()) return el.getAsString();
        return el.toString();
    }

    private static List<String> splitTopLevelCommas(String s) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean inQuote = false;
        char quoteChar = '"';
        int depth = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (inQuote) {
                cur.append(c);
                if (c == '\\' && i + 1 < s.length()) cur.append(s.charAt(++i));
                else if (c == quoteChar) inQuote = false;
                continue;
            }
            if (c == '"' || c == '\'') {
                inQuote = true;
                quoteChar = c;
                cur.append(c);
            } else if (c == '[' || c == '{') {
                depth++;
                cur.append(c);
            } else if (c == ']' || c == '}') {
                depth = Math.max(0, depth - 1);
                cur.append(c);
            } else if (c == ',' && depth == 0) {
                out.add(cur.toString());
                cur.setLength(0);
            } else {
                cur.append(c);
            }
        }
        if (cur.length() > 0) out.add(cur.toString());
        return out;
    }

    private static int findUnquotedChar(String line, char target) {
        boolean inQuote = false;
        char q = '"';
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (inQuote) {
                if (c == '\\' && i + 1 < line.length()) i++;
                else if (c == q) inQuote = false;
            } else if (c == '"' || c == '\'') {
                inQuote = true;
                q = c;
            } else if (c == target) {
                return i;
            }
        }
        return -1;
    }

    private static String stripInlineTomlComment(String s) {
        int hash = findUnquotedChar(s, '#');
        return hash >= 0 ? s.substring(0, hash).trim() : s.trim();
    }

    private static String extractInlineTomlComment(String s) {
        int hash = findUnquotedChar(s, '#');
        return hash >= 0 ? s.substring(hash + 1).trim() : null;
    }

    private static boolean isBracketsBalanced(String s) {
        boolean inQuote = false;
        char q = '"';
        int depth = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (inQuote) {
                if (c == '\\' && i + 1 < s.length()) i++;
                else if (c == q) inQuote = false;
            } else if (c == '"' || c == '\'') {
                inQuote = true;
                q = c;
            } else if (c == '[') depth++;
            else if (c == ']') depth--;
        }
        return depth <= 0;
    }

    private static String unquoteTomlSection(String s) {
        List<String> parts = new ArrayList<>();
        for (String p : s.split("\\.")) {
            parts.add(unquoteTomlKey(p.trim()));
        }
        return String.join(".", parts);
    }

    private static String unquoteTomlKey(String k) {
        if ((k.startsWith("\"") && k.endsWith("\"") && k.length() >= 2)
                || (k.startsWith("'") && k.endsWith("'") && k.length() >= 2)) {
            return k.substring(1, k.length() - 1);
        }
        return k;
    }

    private static String leadingWhitespace(String s) {
        int i = 0;
        while (i < s.length() && (s.charAt(i) == ' ' || s.charAt(i) == '\t')) i++;
        return s.substring(0, i);
    }

    private static void putNested(JsonObject root, String dottedPath, JsonElement value) {
        String[] parts = dottedPath.split("\\.");
        JsonObject cur = root;
        for (int i = 0; i < parts.length - 1; i++) {
            JsonElement existing = cur.get(parts[i]);
            if (existing != null && existing.isJsonObject()) {
                cur = existing.getAsJsonObject();
            } else {
                JsonObject child = new JsonObject();
                cur.add(parts[i], child);
                cur = child;
            }
        }
        cur.add(parts[parts.length - 1], value);
    }

    private static JsonElement javaToJsonElement(Object v) {
        if (v == null) return JsonNull.INSTANCE;
        if (v instanceof JsonElement je) return je;
        if (v instanceof Boolean b) return new JsonPrimitive(b);
        if (v instanceof Number n) return new JsonPrimitive(n);
        if (v instanceof Character c) return new JsonPrimitive(c);
        if (v instanceof String s) return new JsonPrimitive(s);
        if (v instanceof Enum<?> e) return new JsonPrimitive(e.name());
        if (v instanceof Collection<?> col) {
            JsonArray arr = new JsonArray();
            for (Object item : col) arr.add(javaToJsonElement(item));
            return arr;
        }
        if (v instanceof Map<?, ?> m) {
            JsonObject o = new JsonObject();
            for (Map.Entry<?, ?> e : m.entrySet()) {
                o.add(String.valueOf(e.getKey()), javaToJsonElement(e.getValue()));
            }
            return o;
        }
        return new JsonPrimitive(v.toString());
    }

    private static Object jsonToJavaObject(JsonElement el) {
        if (el == null || el.isJsonNull()) return null;
        if (el.isJsonPrimitive()) {
            JsonPrimitive p = el.getAsJsonPrimitive();
            if (p.isBoolean()) return p.getAsBoolean();
            if (p.isNumber()) {
                String raw = p.getAsString();
                if (raw.contains(".") || raw.contains("e") || raw.contains("E")) return p.getAsDouble();
                long l = p.getAsLong();
                if (l >= Integer.MIN_VALUE && l <= Integer.MAX_VALUE) return (int) l;
                return l;
            }
            return p.getAsString();
        }
        if (el.isJsonArray()) {
            List<Object> list = new ArrayList<>();
            for (JsonElement item : el.getAsJsonArray()) list.add(jsonToJavaObject(item));
            return list;
        }
        if (el.isJsonObject()) {
            Map<String, Object> map = new LinkedHashMap<>();
            for (Map.Entry<String, JsonElement> e : el.getAsJsonObject().entrySet()) {
                map.put(e.getKey(), jsonToJavaObject(e.getValue()));
            }
            return map;
        }
        return el.toString();
    }

    private static String inferFieldType(Class<?> clazz, Object sample) {
        Class<?> c = clazz != null ? clazz : (sample != null ? sample.getClass() : null);
        if (c == null) return "string";
        if (c == Boolean.class || c == boolean.class) return "boolean";
        if (c == Integer.class || c == int.class || c == Long.class || c == long.class
                || c == Short.class || c == Byte.class) return "integer";
        if (c == Double.class || c == double.class || c == Float.class || c == float.class) return "number";
        if (c.isEnum()) return "enum";
        if (Collection.class.isAssignableFrom(c) || c.isArray()) return "list";
        if (Map.class.isAssignableFrom(c)) return "object";
        return "string";
    }

    private static String inferJsonElementType(JsonElement el) {
        if (el == null || el.isJsonNull()) return "null";
        if (el.isJsonArray()) return "list";
        if (el.isJsonObject()) return "object";
        if (el.isJsonPrimitive()) {
            JsonPrimitive p = el.getAsJsonPrimitive();
            if (p.isBoolean()) return "boolean";
            if (p.isNumber()) {
                String s = p.getAsString();
                return (s.contains(".") || s.contains("e") || s.contains("E")) ? "number" : "integer";
            }
            return "string";
        }
        return "string";
    }

    private static String computeEntryId(Path fullPath, String fileName, String scope,
                                         Path configDir, Path serverConfigDir, Path defaultConfigDir) {
        if (fullPath != null) {
            if (configDir != null && fullPath.startsWith(configDir.toAbsolutePath().normalize())) {
                return configDir.toAbsolutePath().normalize().relativize(fullPath).toString().replace('\\', '/');
            }
            if (serverConfigDir != null && fullPath.startsWith(serverConfigDir.toAbsolutePath().normalize())) {
                return "serverconfig/" + serverConfigDir.toAbsolutePath().normalize().relativize(fullPath).toString().replace('\\', '/');
            }
            if (defaultConfigDir != null && fullPath.startsWith(defaultConfigDir.toAbsolutePath().normalize())) {
                return "defaultconfigs/" + defaultConfigDir.toAbsolutePath().normalize().relativize(fullPath).toString().replace('\\', '/');
            }
        }
        String fn = fileName != null ? fileName.replace('\\', '/') : "unknown";
        return "config".equals(scope) ? fn : (scope + "/" + fn);
    }

    private static String detectFormat(String name) {
        if (name == null) return "unknown";
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) return "unknown";
        return name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private static String inferModId(String relPath, Set<String> loadedModIds) {
        String lower = relPath.toLowerCase(Locale.ROOT);
        int slash = lower.indexOf('/');
        if (slash > 0) {
            String dir = lower.substring(0, slash);
            if (loadedModIds.contains(dir)) return dir;
            String normalizedDir = dir.replace('-', '_');
            if (loadedModIds.contains(normalizedDir)) return normalizedDir;
        }
        String base = slash > 0 ? lower.substring(slash + 1) : lower;
        int dot = base.lastIndexOf('.');
        if (dot > 0) base = base.substring(0, dot);

        // Strip common suffixes (-common, -client, -server, -startup, _common, etc.)
        String stripped = base.replaceAll("[-_](common|client|server|startup|config)$", "");
        if (loadedModIds.contains(stripped)) return stripped;
        String underscored = stripped.replace('-', '_');
        if (loadedModIds.contains(underscored)) return underscored;
        if (loadedModIds.contains(base)) return base;

        // Longest prefix match among loaded mods
        String best = null;
        for (String mod : loadedModIds) {
            if (mod.length() < 3) continue;
            if (stripped.startsWith(mod + "-") || stripped.startsWith(mod + "_") || stripped.equals(mod)) {
                if (best == null || mod.length() > best.length()) best = mod;
            }
        }
        return best != null ? best : (slash > 0 ? lower.substring(0, slash) : stripped);
    }

    private static String inferConfigType(String relPath, String scope) {
        if ("serverconfig".equals(scope)) return "server";
        String lc = relPath.toLowerCase(Locale.ROOT);
        if (lc.contains("-client.") || lc.contains("_client.") || lc.endsWith("/client.toml") || lc.endsWith("/client.json")) return "client";
        if (lc.contains("-server.") || lc.contains("_server.") || lc.endsWith("/server.toml") || lc.endsWith("/server.json")) return "server";
        if (lc.contains("-startup.") || lc.contains("_startup.")) return "startup";
        if (lc.contains("-common.") || lc.contains("_common.") || lc.endsWith("/common.toml") || lc.endsWith("/common.json")) return "common";
        return "file";
    }

    private static String cleanComment(String c) {
        if (c == null) return null;
        String trimmed = c.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String normLower(String s) {
        return (s != null && !s.isBlank()) ? s.trim().toLowerCase(Locale.ROOT) : null;
    }

    private static JsonObject buildEntryHeader(ConfigEntry e) {
        JsonObject out = new JsonObject();
        out.addProperty("file", e.id);
        out.addProperty("file_name", e.fileName);
        if (e.modId != null) out.addProperty("mod_id", e.modId);
        out.addProperty("scope", e.scope);
        out.addProperty("type", e.configType);
        out.addProperty("format", e.format);
        out.addProperty("has_live_spec", e.liveModConfig != null);
        if (e.path != null) out.addProperty("absolute_path", e.path.toAbsolutePath().toString());
        return out;
    }

    // --- Internal Records ---

    private record ConfigEntry(
            String id,
            String fileName,
            String modId,
            String scope,
            String configType,
            String format,
            Path path,
            Object liveModConfig
    ) {}

    private static final class FormField {
        final String path;
        final String section;
        final String label;
        final String type;
        JsonElement value;
        final JsonElement defaultValue;
        final JsonElement min;
        final JsonElement max;
        final JsonArray allowedValues;
        String comment;
        final String translationKey;
        final boolean needsRestart;
        final String source;

        FormField(String path, String section, String label, String type,
                  JsonElement value, JsonElement defaultValue,
                  JsonElement min, JsonElement max, JsonArray allowedValues,
                  String comment, String translationKey, boolean needsRestart, String source) {
            this.path = path;
            this.section = section;
            this.label = label;
            this.type = type;
            this.value = value;
            this.defaultValue = defaultValue;
            this.min = min;
            this.max = max;
            this.allowedValues = allowedValues;
            this.comment = comment;
            this.translationKey = translationKey;
            this.needsRestart = needsRestart;
            this.source = source;
        }

        JsonObject toJson() {
            JsonObject o = new JsonObject();
            o.addProperty("path", path);
            o.addProperty("label", label);
            o.addProperty("type", type);
            o.add("value", value != null ? value : JsonNull.INSTANCE);
            if (defaultValue != null && !defaultValue.isJsonNull()) o.add("default", defaultValue);
            if (min != null && !min.isJsonNull()) o.add("min", min);
            if (max != null && !max.isJsonNull()) o.add("max", max);
            if (allowedValues != null && allowedValues.size() > 0) o.add("allowed_values", allowedValues);
            if (comment != null && !comment.isBlank()) o.addProperty("comment", comment);
            if (translationKey != null && !translationKey.isBlank()) o.addProperty("translation_key", translationKey);
            if (needsRestart) o.addProperty("needs_restart", true);
            o.addProperty("source", source);
            return o;
        }
    }
}
