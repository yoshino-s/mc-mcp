package dev.mcmcp.core.tools;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcmcp.core.bridge.GameBridge;
import dev.mcmcp.core.util.ReflectUtil;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;

/** Index the names advertised by the loader, without resolving the classes themselves. */
public final class ModClassIndex {
    private final GameBridge bridge;
    private final Object loader;
    private final Map<String, List<String>> names = new ConcurrentHashMap<>();

    public ModClassIndex(GameBridge bridge) {
        this(bridge, switch (bridge.getLoaderName().toLowerCase(Locale.ROOT)) {
            case "fabric", "quilt" -> ReflectUtil.invokeStatic("net.fabricmc.loader.api.FabricLoader", "getInstance");
            case "forge" -> ReflectUtil.invokeStatic("net.minecraftforge.fml.ModList", "get");
            case "neoforge" -> ReflectUtil.invokeStatic("net.neoforged.fml.ModList", "get");
            default -> null;
        });
    }

    ModClassIndex(GameBridge bridge, Object loader) {
        this.bridge = bridge;
        this.loader = loader;
    }

    public JsonObject search(String query, String modId, int limit, int offset) {
        String filter = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        String selected = modId == null ? "" : modId.trim().toLowerCase(Locale.ROOT);
        limit = Math.min(100, limit <= 0 ? 50 : limit);
        offset = Math.max(0, offset);
        JsonArray rows = new JsonArray();
        JsonArray unavailable = new JsonArray();
        int total = 0;
        List<String> mods = bridge.getLoadedMods().stream().map(GameBridge.ModInfo::id)
                .filter(id -> selected.isEmpty() || selected.equals(id)).distinct().sorted().toList();
        if (mods.isEmpty() && !selected.isEmpty()) unavailable.add(selected);
        for (String id : mods) {
            List<String> classes = names.computeIfAbsent(id, this::scan);
            if (classes == null) {
                unavailable.add(id);
                continue;
            }
            for (String name : classes) {
                if (!filter.isEmpty() && !name.toLowerCase(Locale.ROOT).contains(filter)) continue;
                if (total++ < offset || rows.size() >= limit) continue;
                JsonObject row = new JsonObject();
                row.addProperty("class_name", name);
                row.addProperty("mod_id", id);
                rows.add(row);
            }
        }
        JsonObject result = new JsonObject();
        result.add("classes", rows);
        result.addProperty("total_matched", total);
        result.addProperty("offset", offset);
        result.addProperty("returned", rows.size());
        result.addProperty("has_more", total > offset + rows.size());
        result.add("unavailable_mods", unavailable);
        return result;
    }

    private List<String> scan(String id) {
        if (loader == null || id.equals("java")) return null;
        Set<String> classes = new TreeSet<>();
        try {
            if ("Fabric".equalsIgnoreCase(bridge.getLoaderName()) || "Quilt".equalsIgnoreCase(bridge.getLoaderName())) {
                Object container = ReflectUtil.invoke(loader, "getModContainer", id);
                if (!(container instanceof Optional<?> mod) ||
                        !(ReflectUtil.invoke(mod.orElse(null), "getRootPaths") instanceof Iterable<?> roots)) return null;
                for (Object root : roots) if (root instanceof Path path) walk(path, classes);
            } else {
                Object info = ReflectUtil.invoke(loader, "getModFileById", id);
                Object file = ReflectUtil.invoke(info, "getFile");
                Object scan = ReflectUtil.invoke(file, "getScanResult");
                if (ReflectUtil.invoke(scan, "getClasses") instanceof Iterable<?> entries) {
                    Method clazz = null;
                    Method className = null;
                    for (Object entry : entries) {
                        if (clazz == null) clazz = entry.getClass().getMethod("clazz");
                        Object type = clazz.invoke(entry);
                        if (className == null) className = type.getClass().getMethod("getClassName");
                        add(classes, (String) className.invoke(type));
                    }
                }
                if (classes.isEmpty()) {
                    Object jar = ReflectUtil.invoke(file, "getSecureJar");
                    if (!(ReflectUtil.invoke(jar, "getRootPath") instanceof Path root)) return null;
                    walk(root, classes);
                }
            }
            return List.copyOf(classes);
        } catch (IOException | ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            // One unsupported loader container should not hide results from other mods.
            return null;
        }
    }

    private static void walk(Path path, Set<String> classes) throws IOException {
        Path root = path.toAbsolutePath().normalize();
        String scheme = root.getFileSystem().provider().getScheme();
        if (scheme.equals("file")) {
            if (root.getParent() == null || !root.equals(root.toRealPath())) throw new IOException("Unsafe mod root");
        } else if (!scheme.equals("jar") && !scheme.equals("union")) {
            throw new IOException("Unsupported mod filesystem");
        }
        try (var paths = Files.walk(root)) {
            paths.filter(p -> p.toString().endsWith(".class") && Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS))
                    .map(p -> root.relativize(p).toString().replace('\\', '/'))
                    .filter(name -> !name.startsWith("META-INF/"))
                    .forEach(name -> add(classes, name.substring(0, name.length() - 6).replace('/', '.')));
        }
    }

    private static void add(Set<String> classes, String name) {
        if (!name.endsWith("module-info") && !name.endsWith("package-info")) classes.add(name);
    }
}
