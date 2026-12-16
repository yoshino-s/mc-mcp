package dev.mcmcp.core.mcp;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.mcmcp.core.bridge.GameBridge;
import dev.mcmcp.core.config.McpBridgeConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Lightweight zero-external-dependency HTTP server exposing MCP over:
 *  - Streamable HTTP: POST/GET/DELETE /mcp (MCP 2025-03-26+)
 *  - Legacy HTTP+SSE: GET /sse + POST /messages?sessionId=... (MCP 2024-11-05)
 *  - Diagnostic REST: GET /health, GET /tools, GET /screenshot.png
 */
public class McpHttpServer {
    private static final Logger LOGGER = LoggerFactory.getLogger("mcmcp");
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();

    private final McpBridgeConfig config;
    private final GameBridge bridge;
    private final McpToolRegistry registry;
    private final McpProtocolHandler protocol;

    private HttpServer server;
    private ExecutorService executor;
    private final AtomicBoolean running = new AtomicBoolean(false);

    // Active Streamable HTTP sessions & Legacy SSE queues
    private final Map<String, Long> streamableSessions = new ConcurrentHashMap<>();
    private final Map<String, BlockingQueue<String>> sseSessions = new ConcurrentHashMap<>();

    public McpHttpServer(McpBridgeConfig config, GameBridge bridge, McpToolRegistry registry) {
        this.config = config;
        this.bridge = bridge;
        this.registry = registry;
        this.protocol = new McpProtocolHandler(bridge, registry);
    }

    public synchronized void start() throws IOException {
        if (running.get()) return;
        InetSocketAddress addr = new InetSocketAddress(config.host, config.port);
        server = HttpServer.create(addr, 32);

        executor = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "mcmcp-http-worker");
            t.setDaemon(true);
            return t;
        });
        server.setExecutor(executor);

        server.createContext("/mcp", this::handleStreamableMcp);
        server.createContext("/sse", this::handleLegacySse);
        server.createContext("/messages", this::handleLegacyMessages);
        server.createContext("/health", this::handleHealth);
        server.createContext("/tools", this::handleToolsEndpoint);
        server.createContext("/screenshot.png", this::handleScreenshotEndpoint);
        server.createContext("/", this::handleRoot);

        server.start();
        running.set(true);
        LOGGER.info("MC MCP Bridge HTTP server listening on http://{}:{} (Streamable HTTP: /mcp, SSE: /sse, Health: /health, Tools: {})",
                config.host, getBoundPort(), registry.size());
    }

    public synchronized void stop() {
        if (!running.compareAndSet(true, false)) return;
        sseSessions.clear();
        streamableSessions.clear();
        if (server != null) {
            try {
                server.stop(0);
            } catch (Exception ignored) {
            }
            server = null;
        }
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
        }
        LOGGER.info("MC MCP Bridge HTTP server stopped.");
    }

    public boolean isRunning() {
        return running.get();
    }

    public int getBoundPort() {
        return server != null ? server.getAddress().getPort() : config.port;
    }

    private void applyCors(HttpExchange ex) {
        Headers h = ex.getResponseHeaders();
        h.set("Access-Control-Allow-Origin", "*");
        h.set("Access-Control-Allow-Methods", "GET, POST, DELETE, OPTIONS");
        h.set("Access-Control-Allow-Headers", "Content-Type, Accept, Authorization, Mcp-Session-Id, MCP-Protocol-Version, X-MCP-Token");
        h.set("Access-Control-Expose-Headers", "Mcp-Session-Id");
    }

    private boolean checkAuth(HttpExchange ex) throws IOException {
        if (config.authToken == null || config.authToken.isBlank()) return true;
        String auth = ex.getRequestHeaders().getFirst("Authorization");
        String custom = ex.getRequestHeaders().getFirst("X-MCP-Token");
        if (auth != null && auth.startsWith("Bearer ") && auth.substring(7).equals(config.authToken)) {
            return true;
        }
        if (config.authToken.equals(custom)) {
            return true;
        }
        sendJson(ex, 401, "{\"error\":\"Unauthorized\"}");
        return false;
    }

    private void handleRoot(HttpExchange ex) throws IOException {
        applyCors(ex);
        if ("OPTIONS".equalsIgnoreCase(ex.getRequestMethod())) {
            ex.sendResponseHeaders(204, -1);
            ex.close();
            return;
        }
        JsonObject info = protocol.buildStatusSnapshot();
        JsonObject endpoints = new JsonObject();
        endpoints.addProperty("streamable_http", "/mcp");
        endpoints.addProperty("legacy_sse", "/sse");
        endpoints.addProperty("legacy_messages", "/messages");
        endpoints.addProperty("health", "/health");
        endpoints.addProperty("tools", "/tools");
        endpoints.addProperty("screenshot", "/screenshot.png");
        info.add("endpoints", endpoints);
        sendJson(ex, 200, GSON.toJson(info));
    }

    private void handleHealth(HttpExchange ex) throws IOException {
        applyCors(ex);
        if ("OPTIONS".equalsIgnoreCase(ex.getRequestMethod())) {
            ex.sendResponseHeaders(204, -1);
            ex.close();
            return;
        }
        sendJson(ex, 200, GSON.toJson(protocol.buildStatusSnapshot()));
    }

    private void handleToolsEndpoint(HttpExchange ex) throws IOException {
        applyCors(ex);
        if ("OPTIONS".equalsIgnoreCase(ex.getRequestMethod())) {
            ex.sendResponseHeaders(204, -1);
            ex.close();
            return;
        }
        if (!checkAuth(ex)) return;
        JsonObject resp = new JsonObject();
        resp.addProperty("count", registry.size());
        resp.add("tools", registry.toMcpToolsArray());
        resp.add("integrations", registry.toIntegrationsJson());
        sendJson(ex, 200, GSON.toJson(resp));
    }

    private void handleScreenshotEndpoint(HttpExchange ex) throws IOException {
        applyCors(ex);
        if ("OPTIONS".equalsIgnoreCase(ex.getRequestMethod())) {
            ex.sendResponseHeaders(204, -1);
            ex.close();
            return;
        }
        if (!checkAuth(ex)) return;
        try {
            GameBridge.ScreenshotData data = bridge.takeScreenshot(
                    config.defaultScreenshotMaxWidth,
                    config.defaultScreenshotMaxHeight,
                    null);
            ex.getResponseHeaders().set("Content-Type", "image/png");
            ex.getResponseHeaders().set("Cache-Control", "no-store");
            ex.sendResponseHeaders(200, data.pngBytes().length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(data.pngBytes());
            }
        } catch (Exception e) {
            JsonObject err = new JsonObject();
            err.addProperty("error", e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
            sendJson(ex, 503, GSON.toJson(err));
        } finally {
            ex.close();
        }
    }

    /**
     * Streamable HTTP MCP endpoint (/mcp) per MCP 2025-03-26 / 2025-06-18.
     */
    private void handleStreamableMcp(HttpExchange ex) throws IOException {
        applyCors(ex);
        String method = ex.getRequestMethod().toUpperCase();
        if ("OPTIONS".equals(method)) {
            ex.sendResponseHeaders(204, -1);
            ex.close();
            return;
        }
        if (!checkAuth(ex)) return;

        if ("DELETE".equals(method)) {
            String sid = ex.getRequestHeaders().getFirst("Mcp-Session-Id");
            if (sid != null) {
                streamableSessions.remove(sid);
                sseSessions.remove(sid);
            }
            ex.sendResponseHeaders(204, -1);
            ex.close();
            return;
        }

        if ("GET".equals(method)) {
            String sid = ex.getRequestHeaders().getFirst("Mcp-Session-Id");
            if (sid == null || sid.isBlank()) {
                sid = UUID.randomUUID().toString();
            }
            streamableSessions.put(sid, System.currentTimeMillis());
            streamSseLoop(ex, sid, false);
            return;
        }

        if (!"POST".equals(method)) {
            sendJson(ex, 405, "{\"error\":\"Method Not Allowed\"}");
            return;
        }

        String sid = ex.getRequestHeaders().getFirst("Mcp-Session-Id");
        if (sid == null || sid.isBlank()) {
            sid = UUID.randomUUID().toString();
        }
        streamableSessions.put(sid, System.currentTimeMillis());
        ex.getResponseHeaders().set("Mcp-Session-Id", sid);

        String body = readBody(ex.getRequestBody());
        String responseJson = protocol.handleRawMessage(body);
        if (responseJson == null) {
            // Notification only -> 202 Accepted
            ex.sendResponseHeaders(202, -1);
            ex.close();
            return;
        }

        sendJson(ex, 200, responseJson);
    }

    /**
     * Legacy HTTP+SSE transport (GET /sse).
     */
    private void handleLegacySse(HttpExchange ex) throws IOException {
        applyCors(ex);
        if ("OPTIONS".equalsIgnoreCase(ex.getRequestMethod())) {
            ex.sendResponseHeaders(204, -1);
            ex.close();
            return;
        }
        if (!checkAuth(ex)) return;
        String sid = UUID.randomUUID().toString();
        streamSseLoop(ex, sid, true);
    }

    private void streamSseLoop(HttpExchange ex, String sessionId, boolean sendLegacyEndpointEvent) throws IOException {
        BlockingQueue<String> queue = new LinkedBlockingQueue<>();
        sseSessions.put(sessionId, queue);

        Headers headers = ex.getResponseHeaders();
        headers.set("Content-Type", "text/event-stream; charset=utf-8");
        headers.set("Cache-Control", "no-cache");
        headers.set("Connection", "keep-alive");
        headers.set("Mcp-Session-Id", sessionId);
        ex.sendResponseHeaders(200, 0);

        try (OutputStream os = ex.getResponseBody()) {
            if (sendLegacyEndpointEvent) {
                String endpointMsg = "event: endpoint\ndata: /messages?sessionId=" + sessionId + "\n\n";
                os.write(endpointMsg.getBytes(StandardCharsets.UTF_8));
                os.flush();
            } else {
                os.write(": connected\n\n".getBytes(StandardCharsets.UTF_8));
                os.flush();
            }

            while (running.get() && sseSessions.containsKey(sessionId)) {
                String msg = queue.poll(15, TimeUnit.SECONDS);
                if (msg != null) {
                    String sseFrame = "event: message\ndata: " + msg.replace("\n", "") + "\n\n";
                    os.write(sseFrame.getBytes(StandardCharsets.UTF_8));
                    os.flush();
                } else {
                    os.write(": keepalive\n\n".getBytes(StandardCharsets.UTF_8));
                    os.flush();
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException ignored) {
            // Client disconnected
        } finally {
            sseSessions.remove(sessionId);
            ex.close();
        }
    }

    /**
     * Legacy HTTP+SSE message endpoint (POST /messages?sessionId=...).
     */
    private void handleLegacyMessages(HttpExchange ex) throws IOException {
        applyCors(ex);
        if ("OPTIONS".equalsIgnoreCase(ex.getRequestMethod())) {
            ex.sendResponseHeaders(204, -1);
            ex.close();
            return;
        }
        if (!checkAuth(ex)) return;
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            sendJson(ex, 405, "{\"error\":\"Method Not Allowed\"}");
            return;
        }

        String sessionId = getQueryParam(ex.getRequestURI(), "sessionId");
        String body = readBody(ex.getRequestBody());
        String responseJson = protocol.handleRawMessage(body);

        if (sessionId != null) {
            BlockingQueue<String> queue = sseSessions.get(sessionId);
            if (queue != null) {
                if (responseJson != null) {
                    queue.offer(responseJson);
                }
                sendJson(ex, 202, "{\"status\":\"accepted\"}");
                return;
            }
        }

        // Fallback if client posted without an active SSE stream
        if (responseJson == null) {
            ex.sendResponseHeaders(202, -1);
            ex.close();
        } else {
            sendJson(ex, 200, responseJson);
        }
    }

    private static String readBody(InputStream is) throws IOException {
        byte[] bytes = is.readAllBytes();
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static void sendJson(HttpExchange ex, int statusCode, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(statusCode, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        } finally {
            ex.close();
        }
    }

    private static String getQueryParam(URI uri, String key) {
        if (uri == null || uri.getRawQuery() == null) return null;
        for (String pair : uri.getRawQuery().split("&")) {
            int idx = pair.indexOf('=');
            if (idx > 0) {
                String k = URLDecoder.decode(pair.substring(0, idx), StandardCharsets.UTF_8);
                if (key.equals(k)) {
                    return URLDecoder.decode(pair.substring(idx + 1), StandardCharsets.UTF_8);
                }
            }
        }
        return null;
    }
}
