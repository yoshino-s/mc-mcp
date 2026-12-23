package dev.mcmcp.core.profiler;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcmcp.core.bridge.GameBridge.ProfileTarget;

import java.util.Comparator;
import java.util.Locale;
import java.util.PriorityQueue;

/** Detached timing data. Keep only the costliest locations in very large worlds. */
final class TickReport {
    private static final int MAX_ROWS = 20_000;
    private record Row(ProfileTarget target, long nanos, long calls) {}
    private static final Comparator<Row> COST = Comparator.comparingLong(Row::nanos);
    private final PriorityQueue<Row> rows = new PriorityQueue<>(COST);
    private final String mode;
    private final long elapsedMs;
    private final int ticks;
    private int samples;
    private long measuredNanos;
    private long tickNanos;

    TickReport(String mode, long elapsedMs, int ticks) {
        this.mode = mode;
        this.elapsedMs = elapsedMs;
        this.ticks = ticks;
    }

    void setTickNanos(long tickNanos) {
        this.tickNanos = tickNanos;
    }

    void add(ProfileTarget target, long nanos, long calls) {
        if (target == null || nanos <= 0) return;
        measuredNanos += nanos;
        samples++;
        if (rows.size() == MAX_ROWS) {
            if (rows.element().nanos >= nanos) return;
            rows.remove();
        }
        rows.add(new Row(target, nanos, calls));
    }

    // Ranking and JSON serialization happen off the game thread after the snapshot.
    void analyze(JsonObject result, String query, int limit) {
        result.addProperty("mode", mode);
        result.addProperty("ticks", ticks);
        result.addProperty("elapsed_ms", elapsedMs);
        result.addProperty("total_entries", samples);
        result.addProperty("retained_entries", rows.size());
        result.addProperty("truncated", samples > rows.size());
        result.addProperty("measured_ms", measuredNanos / 1e6);
        if (ticks > 0 && tickNanos > 0) result.addProperty("mspt", tickNanos / 1e6 / ticks);

        String filter = query.toLowerCase(Locale.ROOT);
        var matches = rows.stream().filter(row -> filter.isEmpty()
                        || contains(row.target.kind(), filter) || contains(row.target.name(), filter)
                        || contains(row.target.dimension(), filter))
                .sorted(COST.reversed()).toList();
        JsonArray hotspots = new JsonArray();
        for (Row row : matches.subList(0, Math.min(limit, matches.size()))) {
            ProfileTarget target = row.target;
            JsonObject item = new JsonObject();
            item.addProperty("kind", target.kind());
            item.addProperty("name", target.name());
            if (target.dimension() != null) item.addProperty("dimension", target.dimension());
            if (target.entityId() != null) item.addProperty("entity_id", target.entityId());
            if (target.position() != null) {
                item.addProperty("x", target.position().x());
                item.addProperty("y", target.position().y());
                item.addProperty("z", target.position().z());
            }
            item.addProperty("total_ms", row.nanos / 1e6);
            item.addProperty("measured_percent", row.nanos * 100.0 / measuredNanos);
            if (ticks > 0) item.addProperty("ms_per_tick", row.nanos / 1e6 / ticks);
            if (row.calls > 0) {
                item.addProperty("calls", row.calls);
                item.addProperty("us_per_call", row.nanos / 1e3 / row.calls);
            }
            hotspots.add(item);
        }
        result.addProperty("total_matched", matches.size());
        result.add("hotspots", hotspots);
    }

    private static boolean contains(String value, String filter) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(filter);
    }
}
