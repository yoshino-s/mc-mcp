package dev.mcmcp.core.tools;

import com.google.gson.JsonObject;
import dev.mcmcp.core.bridge.GameBridge;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class ModClassIndexTest {
    private static GameBridge bridge(String loader, String... ids) {
        var mods = Arrays.stream(ids).map(id -> new GameBridge.ModInfo(id, id, "1")).toList();
        return (GameBridge) Proxy.newProxyInstance(GameBridge.class.getClassLoader(), new Class<?>[]{GameBridge.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getLoaderName" -> loader;
                    case "getLoadedMods" -> mods;
                    default -> throw new AssertionError(method);
                });
    }

    record Type(String getClassName) {}
    record Data(Type clazz) {}
    record ForgeFile(List<Data> getClasses, Path getRootPath) {
        public ForgeFile getModFileById(String id) { return this; }
        public ForgeFile getFile() { return this; }
        public ForgeFile getScanResult() { return this; }
        public ForgeFile getSecureJar() { return this; }
    }
    record Fabric(List<Path> getRootPaths) {
        public Optional<Fabric> getModContainer(String id) {
            return id.equals("example") ? Optional.of(this) : Optional.empty();
        }
    }

    private String first(JsonObject result) {
        return result.getAsJsonArray("classes").get(0).getAsJsonObject().get("class_name").getAsString();
    }

    @Test
    void searchesClassMetadataWithoutResolvingTheClasses() {
        var file = new ForgeFile(List.of(new Data(new Type("fake.Zed")), new Data(new Type("fake.Abc$Inner")),
                new Data(new Type("fake.Zed")), new Data(new Type("fake.package-info"))), null);
        var index = new ModClassIndex(bridge("NeoForge", "xyz", "abc"), file);
        var page = index.search("  FAKE.  ", "abc", 1, -1);
        assertEquals("fake.Abc$Inner", first(page));
        assertEquals(2, page.get("total_matched").getAsInt());
        assertTrue(page.get("has_more").getAsBoolean());
        assertEquals("fake.Zed", first(index.search(null, "abc", 1, 1)));
        assertEquals(4, index.search(null, null, 100, 0).get("returned").getAsInt());
        assertEquals(0, index.search(null, "ab", 100, 0).get("returned").getAsInt());
        assertEquals("ab", index.search(null, "ab", 100, 0).getAsJsonArray("unavailable_mods").get(0).getAsString());
    }

    @Test
    void readsOnlyClassEntriesUnderModRootsAndCachesNames(@TempDir Path dir) throws IOException {
        Path root = Files.createDirectory(dir.resolve("mod"));
        Path pkg = Files.createDirectories(root.resolve("org/test"));
        Path entry = Files.createFile(pkg.resolve("Example.class"));
        Files.createFile(pkg.resolve("readme.txt"));
        Files.createFile(root.resolve("module-info.class"));
        Files.createFile(Files.createDirectories(root.resolve("META-INF/versions/17")).resolve("Version.class"));
        Path external = Files.createDirectory(dir.resolve("outside"));
        Files.createFile(external.resolve("Private.class"));
        try {
            Files.createSymbolicLink(root.resolve("link"), external);
        } catch (IOException | UnsupportedOperationException ignored) {
            // Some Windows environments do not allow symlink creation.
        }
        var fabric = new ModClassIndex(bridge("Fabric", "example", "missing"), new Fabric(List.of(root)));
        var result = fabric.search(null, null, 100, 0);
        assertEquals(1, result.get("returned").getAsInt());
        assertEquals("org.test.Example", first(result));
        assertEquals("missing", result.getAsJsonArray("unavailable_mods").get(0).getAsString());
        var forge = new ModClassIndex(bridge("Forge", "minecraft"), new ForgeFile(List.of(), root));
        assertEquals("org.test.Example", first(forge.search(null, null, 100, 0)));
        Files.delete(entry);
        assertEquals("org.test.Example", first(fabric.search("Example", "example", 100, 0)));
    }
}
