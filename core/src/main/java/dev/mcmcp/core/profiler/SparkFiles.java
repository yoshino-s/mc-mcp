package dev.mcmcp.core.profiler;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Comparator;
import java.util.PriorityQueue;

/** Restrict reads to local spark reports. Never fetch remote URLs or return raw metadata/config. */
final class SparkFiles {
    private static final int MAX_BYTES = 32 * 1024 * 1024;
    private final Path root;

    SparkFiles(Path root) throws IOException {
        if (Files.isSymbolicLink(root)) throw new IOException("Refusing a symlinked spark directory.");
        this.root = root;
    }

    private static boolean valid(String name) {
        return name.length() <= 255 && !name.startsWith(".") && !name.contains("/") && !name.contains("\\")
                && !name.contains(":") && (name.endsWith(".sparkprofile") || name.endsWith(".sparkheap"));
    }

    String save(Object data, boolean heap) throws Exception {
        int size = (int) dev.mcmcp.core.util.ReflectUtil.invokeStrict(data, "getSerializedSize");
        checkSize(size);
        byte[] bytes = (byte[]) dev.mcmcp.core.util.ReflectUtil.invokeStrict(data, "toByteArray");
        Files.createDirectories(root);
        Path file = Files.createTempFile(root, "mcmcp-", heap ? ".sparkheap" : ".sparkprofile");
        try {
            Files.write(file, bytes, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
        } catch (IOException ex) {
            Files.deleteIfExists(file);
            throw ex;
        }
        return file.getFileName().toString();
    }

    private static void checkSize(long size) throws IOException {
        if (size < 1 || size > MAX_BYTES) throw new IOException("Expected a nonempty spark report up to 32 MiB.");
    }

    byte[] read(String name) throws IOException {
        if (!valid(name)) throw new IOException("Use a report basename from spark_reports.");
        Path file = root.resolve(name);
        var attrs = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!attrs.isRegularFile()) throw new IOException("Expected a regular spark report file.");
        checkSize(attrs.size());
        try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = input.readNBytes((int) attrs.size());
            if (bytes.length != attrs.size() || input.read() != -1) throw new IOException("Report changed while reading.");
            return bytes;
        }
    }

    JsonObject list(int limit) throws IOException {
        record Entry(String name, long size, long modified) {}
        var latest = new PriorityQueue<>(Comparator.comparingLong(Entry::modified).thenComparing(Entry::name));
        int total = 0;
        if (Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
            try (var stream = Files.newDirectoryStream(root)) {
                for (Path file : stream) {
                    String name = file.getFileName().toString();
                    if (!valid(name)) continue;
                    var attrs = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                    if (!attrs.isRegularFile()) continue;
                    ++total;
                    latest.add(new Entry(name, attrs.size(), attrs.lastModifiedTime().toMillis()));
                    if (latest.size() > limit) latest.remove();
                }
            }
        }
        JsonArray reports = new JsonArray();
        latest.stream().sorted(latest.comparator().reversed()).forEach(e -> {
            JsonObject item = new JsonObject();
            item.addProperty("report", e.name());
            item.addProperty("bytes", e.size());
            item.addProperty("modified_ms", e.modified());
            reports.add(item);
        });
        JsonObject out = new JsonObject();
        out.addProperty("total", total);
        out.add("reports", reports);
        return out;
    }
}
