package com.lmplatform.workshop;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;


@Component
/** Read-only compatibility for jobs created before the MCP migration. */
final class ReportServiceClient {
    private final String base;
    private final ObjectMapper mapper;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    ReportServiceClient(@Value("${REPORT_SERVICE_BASE_URL:}") String base, ObjectMapper mapper) {
        this.base = base.strip().replaceAll("/+$", "");
        this.mapper = mapper;
        if (!this.base.isEmpty()) {
            URI uri = URI.create(this.base);
            if (!("http".equals(uri.getScheme()) || "https".equals(uri.getScheme())) || uri.getHost() == null
                    || uri.getUserInfo() != null || uri.getFragment() != null || uri.getQuery() != null) {
                throw new IllegalArgumentException("Invalid REPORT_SERVICE_BASE_URL configuration");
            }
        }
    }

    boolean configured() { return !base.isEmpty(); }



    JsonNode get(String path) { return json(path); }



    private JsonNode json(String path) {
        byte[] bytes = send(path, 4 * 1024 * 1024);
        try {
            JsonNode node = mapper.readTree(bytes);
            if (node == null || !node.isObject() || (node.has("ok") && !node.path("ok").asBoolean())) throw unavailable();
            return node;
        } catch (IOException ex) {
            throw unavailable();
        }
    }

    byte[] download(String id) {
        byte[] bytes = send("/api/report/jobs/" + id + "/download", 64 * 1024 * 1024);
        if (bytes.length < 4 || bytes[0] != 'P' || bytes[1] != 'K' || bytes[2] != 3 || bytes[3] != 4) throw unavailable();
        return bytes;
    }

    private byte[] send(String path, int maxBytes) {
        if (!configured()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "报告服务尚未配置，请联系管理员。");
        var request = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(20));
        var pending = http.sendAsync(request.build(), info -> new BoundedReportBody(maxBytes));
        try {
            var response = pending.get(20, java.util.concurrent.TimeUnit.SECONDS);
            if (response.statusCode() < 200 || response.statusCode() >= 300) throw unavailable();
            return response.body();
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException ex) {
            pending.cancel(true);
            throw unavailable();
        } catch (InterruptedException ex) {
            pending.cancel(true);
            Thread.currentThread().interrupt();
            throw unavailable();
        }
    }

    static ResponseStatusException unavailable() {
        return new ResponseStatusException(HttpStatus.BAD_GATEWAY, "报告服务暂不可用，请稍后重试或联系维护人员。");
    }
}
