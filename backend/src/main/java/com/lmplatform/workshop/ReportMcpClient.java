package com.lmplatform.workshop;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
final class ReportMcpClient {
    static final Set<String> REQUIRED = Set.of("list_experiments", "get_experiment_context", "check_report_data_quality",
            "list_report_templates", "analyze_device", "evaluate_compliance", "prepare_report", "render_report_document", "read_report_artifact");
    static final Set<String> REVIEW_TOOLS = Set.of("start_report_preview", "get_report_preview", "update_report_preview");
    static final Set<String> PREPARATION_TOOLS = Set.of("start_report_preparation", "get_report_preparation",
            "update_report_section", "review_report_anomaly");
    private static final Set<String> PROTOCOLS = Set.of("2024-11-05", "2025-03-26", "2025-06-18", "2025-11-25");
    // Uvicorn does not accept the JDK client's cleartext HTTP/2 upgrade.
    private static final HttpClient HTTP = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(4))
            .proxy(java.net.ProxySelector.of(null)).followRedirects(HttpClient.Redirect.NEVER).build();
    private final String url, token;
    private final int timeout;
    private final ObjectMapper mapper;
    private final java.util.function.Consumer<String> observe;
    private final Runnable guard;

    @org.springframework.beans.factory.annotation.Autowired
    ReportMcpClient(@Value("${REPORT_MCP_URL:}") String url, @Value("${REPORT_MCP_BEARER_TOKEN:}") String token,
                    @Value("${REPORT_MCP_TIMEOUT_SECONDS:20}") int timeout, ObjectMapper mapper) {
        this(url, token, timeout, mapper, outcome -> {}, () -> {});
    }

    private ReportMcpClient(String url, String token, int timeout, ObjectMapper mapper, java.util.function.Consumer<String> observe,
                            Runnable guard) {
        this.url = url.strip();
        this.token = token.strip();
        this.timeout = Math.clamp(timeout, 1, 60);
        this.mapper = mapper;
        this.observe = observe;
        this.guard = guard;
        if (!this.url.isEmpty()) {
            URI uri = URI.create(this.url);
            if (!("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                    || uri.getHost() == null || uri.getUserInfo() != null
                    || uri.getFragment() != null || uri.getQuery() != null) throw new IllegalArgumentException("Invalid REPORT_MCP_URL");
        }
    }

    String approvedUrl() { return url; }
    ReportMcpClient monitored(java.util.function.Consumer<String> observer, Runnable check) {
        return new ReportMcpClient(url, token, timeout, mapper, observer, check);
    }
    ReportMcpClient guarded(Runnable check) {
        return monitored(observe, () -> { guard.run(); check.run(); });
    }
    boolean matches(String candidate) { return !url.isEmpty() && url.equals(candidate); }

    Session open() {
        if (url.isEmpty()) throw fail(HttpStatus.SERVICE_UNAVAILABLE, "报告 MCP 尚未配置，请联系管理员。");
        var session = new Session();
        var parameters = mapper.createObjectNode().put("protocolVersion", "2025-06-18");
        parameters.putObject("capabilities");
        parameters.putObject("clientInfo").put("name", "LM_web report").put("version", "1");
        try {
            JsonNode init = session.rpc("initialize", parameters, 1024 * 1024);
            session.protocol = init.path("protocolVersion").asText();
            if (!PROTOCOLS.contains(session.protocol) || !init.path("capabilities").has("tools")) throw invalid();
            session.send("notifications/initialized", mapper.createObjectNode(), false, 1024);
            return session;
        } catch (RuntimeException ex) {
            session.close();
            throw ex;
        }
    }

    void verifyTools() {
        try (var session = open()) {
            var found = new HashSet<String>();
            var params = mapper.createObjectNode();
            for (int page = 0; page < 5; page++) {
                var result = session.rpc("tools/list", params, 1024 * 1024);
                for (JsonNode tool : result.path("tools")) found.add(tool.path("name").asText());
                if (found.containsAll(REQUIRED)) return;
                String cursor = result.path("nextCursor").asText();
                if (cursor.isBlank() || cursor.length() > 512) break;
                params.put("cursor", cursor);
            }
            var missing = new TreeSet<>(REQUIRED);
            missing.removeAll(found);
            throw fail(HttpStatus.CONFLICT, "报告 MCP 缺少工具：" + String.join("、", missing));
        }
    }

    final class Session implements AutoCloseable {
        private String sessionId, protocol;
        private int next;
        Map<String, JsonNode> discover() {
            var tools = new LinkedHashMap<String, JsonNode>();
            var params = mapper.createObjectNode();
            for (int page = 0; page < 5; page++) {
                var result = rpc("tools/list", params, 1024 * 1024);
                if (!result.path("tools").isArray()) throw invalid();
                for (var tool : result.path("tools")) {
                    String name = tool.path("name").asText();
                    if (name.matches("[A-Za-z0-9_-]{1,64}") && tools.putIfAbsent(name, tool) != null) throw invalid();
                }
                String cursor = result.path("nextCursor").asText();
                if (cursor.isEmpty()) return tools;
                if (cursor.length() > 512) throw invalid();
                params.put("cursor", cursor);
            }
            throw invalid();
        }

        JsonNode invoke(String name, JsonNode args) {
            var params = mapper.createObjectNode().put("name", name);
            params.set("arguments", args);
            return rpc("tools/call", params, 2 * 1024 * 1024);
        }

        JsonNode call(String name, ObjectNode args) {
            return call(name, args, timeout);
        }

        JsonNode call(String name, ObjectNode args, int timeoutSeconds) {
            if (!REQUIRED.contains(name) && !REVIEW_TOOLS.contains(name) && !PREPARATION_TOOLS.contains(name)) throw invalid();
            var params = mapper.createObjectNode().put("name", name);
            params.set("arguments", args);
            boolean preview = REVIEW_TOOLS.contains(name) || PREPARATION_TOOLS.contains(name)
                    || ("prepare_report".equals(name) && args.path("include_preview").asBoolean());
            var result = rpc("tools/call", params, (preview ? 4 : 2) * 1024 * 1024,
                    Math.max(timeout, timeoutSeconds));
            if (result.path("isError").asBoolean()) throw invalid();
            var structured = result.path("structuredContent");
            if (structured.isObject() && structured.path("ok").isBoolean()) return structured;
            for (var item : result.path("content")) {
                if ("text".equals(item.path("type").asText())) {
                    try {
                        var decoded = mapper.readTree(item.path("text").asText());
                        if (decoded != null && decoded.isObject() && decoded.path("ok").isBoolean()) return decoded;
                    } catch (java.io.IOException ex) { throw invalid(); }
                }
            }
            throw invalid();
        }

        private JsonNode rpc(String method, ObjectNode params, int limit) {
            return rpc(method, params, limit, timeout);
        }

        private JsonNode rpc(String method, ObjectNode params, int limit, int timeoutSeconds) {
            try {
                var result = send(method, params, true, limit, timeoutSeconds);
                if (!"initialize".equals(method)) observe.accept(result.path("isError").asBoolean() ? "error" : "ok");
                return result;
            } catch (ResponseStatusException ex) {
                observe.accept(switch (ex.getStatusCode().value()) {
                    case 404, 409 -> "blocked";
                    case 504 -> "timeout";
                    default -> "error";
                });
                throw ex;
            }
        }

        private JsonNode send(String method, ObjectNode params, boolean expectResult, int limit) {
            return send(method, params, expectResult, limit, timeout);
        }

        private JsonNode send(String method, ObjectNode params, boolean expectResult, int limit, int timeoutSeconds) {
            guard.run();
            var payload = mapper.createObjectNode().put("jsonrpc", "2.0").put("method", method);
            int id = ++next;
            if (expectResult) payload.put("id", id);
            payload.set("params", params);
            var request = request().timeout(Duration.ofSeconds(timeoutSeconds)).header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(payload.toString()));
            var future = HTTP.sendAsync(request.build(), info -> new BoundedReportBody(limit));
            try {
                var response = future.get(timeoutSeconds, TimeUnit.SECONDS);
                if (response.statusCode() == 401 || response.statusCode() == 403)
                    throw fail(HttpStatus.BAD_GATEWAY, "MCP 服务拒绝了连接，请核对连接设置中的 Key 和服务端授权。");
                if (response.statusCode() < 200 || response.statusCode() >= 300) throw invalid();
                if ("initialize".equals(method)) {
                    sessionId = response.headers().firstValue("Mcp-Session-Id").orElse(null);
                    if (sessionId != null && !sessionId.matches("[!-~]{1,512}")) { sessionId = null; throw invalid(); }
                }
                if (!expectResult) return mapper.createObjectNode();
                String type = response.headers().firstValue("Content-Type").orElse("");
                JsonNode reply = null;
                if (type.startsWith("text/event-stream")) {
                    String body = new String(response.body(), java.nio.charset.StandardCharsets.UTF_8);
                    for (String event : body.split("\\r?\\n\\r?\\n")) {
                        String data = event.lines().filter(line -> line.startsWith("data:"))
                                .map(line -> line.substring(5).stripLeading()).collect(java.util.stream.Collectors.joining("\n"));
                        if (!data.isBlank()) {
                            JsonNode message = mapper.readTree(data);
                            if (message != null && message.path("id").isIntegralNumber() && message.path("id").asInt() == id) { reply = message; break; }
                        }
                    }
                } else if (type.startsWith("application/json")) {
                    reply = mapper.readTree(response.body());
                }
                if (reply == null || !"2.0".equals(reply.path("jsonrpc").asText()) || !reply.path("id").isIntegralNumber()
                        || reply.path("id").asInt() != id || !reply.path("result").isObject()) throw invalid();
                return reply.path("result");
            } catch (TimeoutException ex) {
                future.cancel(true);
                throw timedOut(timeoutSeconds);
            } catch (InterruptedException ex) {
                future.cancel(true);
                Thread.currentThread().interrupt();
                throw invalid();
            } catch (ExecutionException ex) {
                if (ex.getCause() instanceof HttpTimeoutException)
                    throw timedOut(timeoutSeconds);
                throw invalid();
            } catch (java.io.IOException ex) { throw invalid(); }
        }

        private ResponseStatusException timedOut(int seconds) {
            return fail(HttpStatus.GATEWAY_TIMEOUT, "报告 MCP 调用超时，" + seconds + " 秒内未返回结果。请重试或联系维护人员核对试验数据。");
        }

        private HttpRequest.Builder request() {
            var request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(timeout))
                    .header("Accept", "application/json, text/event-stream");
            if (!token.isEmpty()) request.header("Authorization", "Bearer " + token);
            if (sessionId != null) request.header("Mcp-Session-Id", sessionId);
            if (protocol != null) request.header("MCP-Protocol-Version", protocol);
            return request;
        }

        @Override public void close() {
            if (sessionId == null) return;
            try { guard.run(); }
            catch (ResponseStatusException blocked) { return; }
            HTTP.sendAsync(request().DELETE().build(), HttpResponse.BodyHandlers.discarding())
                    .orTimeout(timeout, TimeUnit.SECONDS).exceptionally(ex -> null);
        }
    }

    static ResponseStatusException invalid() {
        return fail(HttpStatus.BAD_GATEWAY, "报告 MCP 未返回有效结果，请联系维护人员。");
    }
    static ResponseStatusException fail(HttpStatus status, String message) { return new ResponseStatusException(status, message); }
}
