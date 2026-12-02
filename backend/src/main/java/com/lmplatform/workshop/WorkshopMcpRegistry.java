package com.lmplatform.workshop;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
class WorkshopMcpRegistry {
    private final Map<String, ReportMcpClient> endpoints;
    private final ObjectMapper mapper;
    private final WorkshopMcpConnectionStore store;
    private final int timeout;
    private final WorkshopMcpOperations operations;

    WorkshopMcpRegistry(ObjectMapper mapper, @Value("${WORKSHOP_MCP_ENDPOINTS:}") String configuration) {
        this(mapper, configuration, null, null, 12, null);
    }

    WorkshopMcpRegistry(ObjectMapper mapper, String configuration, int timeout) {
        this(mapper, configuration, null, null, timeout, null);
    }

    WorkshopMcpRegistry(ObjectMapper mapper, String configuration, ReportMcpClient legacy, WorkshopMcpConnectionStore store) {
        this(mapper, configuration, legacy, store, 12, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    WorkshopMcpRegistry(ObjectMapper mapper, @Value("${WORKSHOP_MCP_ENDPOINTS:}") String configuration,
                        ReportMcpClient legacy, WorkshopMcpConnectionStore store, WorkshopMcpOperations operations) {
        this(mapper, configuration, legacy, store, 12, operations);
    }

    private WorkshopMcpRegistry(ObjectMapper mapper, String configuration, ReportMcpClient legacy,
                                WorkshopMcpConnectionStore store, int timeout, WorkshopMcpOperations operations) {
        this.mapper = mapper;
        this.store = store;
        this.timeout = timeout;
        this.operations = operations;
        var configured = new HashMap<String, ReportMcpClient>();
        try {
            JsonNode entries = mapper.readTree(configuration.isBlank() ? "{}" : configuration);
            if (!entries.isObject()) throw new IllegalArgumentException();
            entries.fields().forEachRemaining(entry -> {
                String url = entry.getKey();
                if (!url.equals(WorkshopController.endpoint(url)) || !entry.getValue().isTextual()) throw new IllegalArgumentException();
                configured.put(url, new ReportMcpClient(url, entry.getValue().asText(), timeout, mapper));
            });
        } catch (Exception ex) {
            throw new IllegalArgumentException("Invalid WORKSHOP_MCP_ENDPOINTS configuration");
        }
        // Migration bridge only: legacy configuration enters the same endpoint registry.
        if (legacy != null && !legacy.approvedUrl().isBlank()) configured.putIfAbsent(legacy.approvedUrl(), legacy);
        endpoints = Map.copyOf(configured);
    }

    boolean legacyConfigured(String url) { return url != null && endpoints.containsKey(url); }

    boolean allows(UUID id, String url) {
        boolean legacy = legacy(id, url);
        return (operations == null || operations.permits(id, url, legacy))
                && (legacy || connection(id, url).isPresent());
    }

    private boolean legacy(UUID id, String url) {
        return legacyConfigured(url) && (operations == null || operations.legacyAccess(id, url));
    }

    private Optional<WorkshopMcpConnectionStore.Connection> connection(UUID id, String url) {
        return store == null || url == null ? Optional.empty() : store.find(id, url);
    }

    ReportMcpClient client(UUID id, String url) {
        boolean legacy = legacy(id, url);
        requirePermitted(id, url, legacy);
        var connection = connection(id, url);
        var client = connection.isPresent()
                ? new ReportMcpClient(url, store.bearer(id, url, connection.get()), timeout, mapper)
                : legacy ? endpoints.get(url) : null;
        if (client == null) throw new ResponseStatusException(HttpStatus.CONFLICT, "请在「我的发布」保存此服务的连接设置。");
        return operations == null ? client : client.monitored(outcome -> operations.observe(id, url, outcome),
                () -> requirePermitted(id, url, legacy(id, url)));
    }

    private void requirePermitted(UUID id, String url, boolean legacy) {
        if (operations != null && !operations.permits(id, url, legacy)) {
            operations.observe(id, url, "blocked");
            throw new ResponseStatusException(HttpStatus.CONFLICT, "服务已暂停、地址已变更，或地址不在允许的 IP 网段内。");
        }
    }
}
