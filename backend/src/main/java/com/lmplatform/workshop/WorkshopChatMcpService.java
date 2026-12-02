package com.lmplatform.workshop;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
class WorkshopChatMcpService {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final WorkshopMcpRegistry registry;
    WorkshopChatMcpService(JdbcTemplate jdbc, ObjectMapper json, WorkshopMcpRegistry registry) {
        this.jdbc = jdbc; this.json = json; this.registry = registry;
    }

    private record Entry(UUID id, String url, Long tenantId, List<String> approvedTools, List<String> approvedWorkflowTools) {}
    record Tool(String name, String description, boolean chatSupported) {}
    record Skill(UUID id, String title, String version, int maxToolCalls) {}
    record Target(Skill skill, UUID serviceId, String url, List<String> tools) {}
    record Discovered(List<Tool> tools, List<String> chatTools, List<String> workflowTools) {}
    private static final String OWNER_SELECT = """
            SELECT m.id,m.mcp_url,u.tenant_id,
                CASE WHEN a.approved_url=m.mcp_url AND a.tenant_id IS NOT DISTINCT FROM u.tenant_id THEN a.tool_names::text END AS tools,
                CASE WHEN a.approved_url=m.mcp_url AND a.tenant_id IS NOT DISTINCT FROM u.tenant_id THEN a.workflow_tools::text END AS workflow_tools
            FROM workshop_resource m JOIN app_user u ON u.id=m.publisher_id
            LEFT JOIN workshop_chat_mcp_approval a ON a.resource_id=m.id
            WHERE m.kind='mcp' AND m.withdrawn_at IS NULL
            """;
    private static final String VISIBLE = """
            FROM workshop_resource r JOIN workshop_resource m ON m.id=r.required_mcp_id
            JOIN workshop_chat_mcp_approval a ON a.resource_id=m.id AND a.approved_url=m.mcp_url
            JOIN app_user mp ON mp.id=m.publisher_id AND mp.tenant_id IS NOT DISTINCT FROM a.tenant_id
            JOIN app_user rp ON rp.id=r.publisher_id AND rp.tenant_id IS NOT DISTINCT FROM a.tenant_id
            JOIN app_user viewer ON viewer.id=? AND viewer.status=1 AND viewer.tenant_id IS NOT DISTINCT FROM rp.tenant_id
                AND workshop_mcp_visible(m.id,mp.id,m.mcp_scope,viewer.id,viewer.tenant_id IS NOT DISTINCT FROM a.tenant_id)
            WHERE r.kind='skill' AND m.kind='mcp' AND r.withdrawn_at IS NULL AND m.withdrawn_at IS NULL AND NOT m.mcp_paused
            """;

    private Entry mapEntry(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new Entry(rs.getObject("id", UUID.class), rs.getString("mcp_url"), rs.getObject("tenant_id", Long.class),
                names(rs.getString("tools")), names(rs.getString("workflow_tools")));
    }

    private Entry entry(UUID id, long owner) {
        return jdbc.query(OWNER_SELECT + " AND m.id=? AND u.id=? AND u.status=1", this::mapEntry, id, owner)
                .stream().findFirst().orElseThrow(WorkshopChatMcpService::notFound);
    }
    ReportMcpClient client(Target target) { return registry.client(target.serviceId(), target.url()); }


    static boolean chatSupported(JsonNode tool) {
        var annotations = tool.path("annotations");
        return WorkshopToolSchema.supported(tool.path("inputSchema"))
                && !annotations.path("destructiveHint").asBoolean()
                && !annotations.path("readOnlyHint").equals(com.fasterxml.jackson.databind.node.BooleanNode.FALSE);
    }

    Discovered discover(UUID id, long owner) {
        var target = entry(id, owner);
        return new Discovered(tools(target), target.approvedTools(), target.approvedWorkflowTools());
    }

    private List<Tool> tools(Entry target) {
        try (var session = registry.client(target.id(), target.url()).open()) {
            return session.discover().values().stream().map(tool -> new Tool(tool.path("name").asText(),
                    description(tool), chatSupported(tool))).toList();
        }
    }

    void approve(UUID id, long owner, List<String> tools, List<String> workflowTools) {
        approve(entry(id, owner), tools, workflowTools);
    }

    private void approve(Entry target, List<String> tools, List<String> workflowTools) {
        UUID id = target.id();
        if (workflowTools == null) workflowTools = List.of();
        validateNames(tools);
        validateNames(workflowTools);
        if (tools.isEmpty() && workflowTools.isEmpty()) {
            jdbc.update("DELETE FROM workshop_chat_mcp_approval WHERE resource_id=?", id);
            return;
        }
        try (var session = registry.client(id, target.url()).open()) {
            var discovered = session.discover();
            for (var name : tools) if (!discovered.containsKey(name) || !chatSupported(discovered.get(name)))
                throw bad("所选工具不可用于自动对话：工具不存在、声明了副作用或参数结构不受支持。");
            var missing = new TreeSet<>(workflowTools);
            missing.removeAll(discovered.keySet());
            if (!missing.isEmpty()) throw bad("所选的工作区工具不存在：" + String.join("、", missing));
        }
        if (jdbc.update("""
                INSERT INTO workshop_chat_mcp_approval(resource_id,approved_url,tenant_id,tool_names,workflow_tools)
                SELECT m.id,m.mcp_url,u.tenant_id,CAST(? AS jsonb),CAST(? AS jsonb) FROM workshop_resource m JOIN app_user u ON u.id=m.publisher_id
                WHERE m.id=? AND m.mcp_url=? AND u.tenant_id IS NOT DISTINCT FROM CAST(? AS bigint)
                    AND m.kind='mcp' AND m.withdrawn_at IS NULL AND NOT m.mcp_paused
                ON CONFLICT(resource_id) DO UPDATE SET approved_url=EXCLUDED.approved_url,
                    tenant_id=EXCLUDED.tenant_id,tool_names=EXCLUDED.tool_names,workflow_tools=EXCLUDED.workflow_tools
                """, json.valueToTree(tools).toString(), json.valueToTree(workflowTools).toString(),
                id, target.url(), target.tenantId()) == 0) throw notFound();
    }

    private static void validateNames(List<String> names) {
        if (names == null || names.size() > 16 || names.stream().anyMatch(t -> t == null || !t.matches("[A-Za-z0-9_-]{1,64}"))
                || new HashSet<>(names).size() != names.size()) throw bad("每种调用范围最多可选 16 个不同的工具。");
    }

    List<Target> directTargets(long user, UUID serviceId) {
        return directTargets(user, serviceId, false);
    }

    List<Target> directTargets(long user, UUID serviceId, boolean reportWorkspace) {
        String suffix = serviceId == null ? "" : " AND m.id=?";
        Object[] args = serviceId == null ? new Object[] {user} : new Object[] {user, serviceId};
        return jdbc.query("""
                SELECT m.id,m.title,m.version,a.tool_names::text AS tools,a.workflow_tools::text AS workflow_tools,m.mcp_url
                FROM workshop_resource m
                JOIN workshop_chat_mcp_approval a ON a.resource_id=m.id AND a.approved_url=m.mcp_url
                JOIN app_user owner ON owner.id=m.publisher_id AND owner.tenant_id IS NOT DISTINCT FROM a.tenant_id
                JOIN app_user viewer ON viewer.id=? AND viewer.status=1
                    AND workshop_mcp_visible(m.id,owner.id,m.mcp_scope,viewer.id,viewer.tenant_id IS NOT DISTINCT FROM a.tenant_id)
                WHERE m.kind='mcp' AND m.withdrawn_at IS NULL AND NOT m.mcp_paused
                """ + suffix + " ORDER BY m.published_at DESC,m.id", (rs,n) -> {
            String url = rs.getString("mcp_url");
            var names = new LinkedHashSet<>(names(rs.getString("tools")));
            if (reportWorkspace) {
                var workspaceTools = names(rs.getString("workflow_tools"));
                for (String tool : List.of("get_experiment_context", "check_report_data_quality", "analyze_device"))
                    if (workspaceTools.contains(tool)) names.add(tool);
            }
            UUID id = rs.getObject("id", UUID.class);
            return new Target(new Skill(id, rs.getString("title"), rs.getString("version"), 12), id, url, List.copyOf(names));
        }, args).stream().filter(t -> !t.tools().isEmpty() && registry.allows(t.serviceId(), t.url())).toList();
    }

    List<Target> targets(long user, UUID id, String version) {
        return genericTargets(user, id, version);
    }

    private List<Target> genericTargets(long user, UUID id, String version) {
        var query = "SELECT r.id,r.title,r.version,r.max_tool_calls,m.id AS mcp_id,m.mcp_url,a.tool_names::text AS tools " + VISIBLE;
        var parameters = new ArrayList<Object>(); parameters.add(user);
        if (id != null) { query += " AND r.id=? AND r.version=?"; parameters.add(id); parameters.add(version); }
        return jdbc.query(query + " ORDER BY r.published_at DESC", (rs,n) -> new Target(
                new Skill(rs.getObject("id", UUID.class), rs.getString("title"), rs.getString("version"), rs.getInt("max_tool_calls")),
                rs.getObject("mcp_id", UUID.class), rs.getString("mcp_url"), names(rs.getString("tools"))), parameters.toArray()).stream()
                .filter(t -> !t.tools().isEmpty() && registry.allows(t.serviceId(), t.url())).toList();
    }
    Target target(long user, UUID id, String version) {
        if (id == null || version == null || version.length() > 40) throw notFound();
        return targets(user, id, version).stream().findFirst().orElseThrow(WorkshopChatMcpService::notFound);
    }
    String instructions(Skill skill) {
        return SkillArchive.read(jdbc.queryForObject("SELECT skill_zip FROM workshop_resource WHERE id=? AND version=?",
                byte[].class, skill.id(), skill.version())).instructions();
    }
    private List<String> names(String raw) {
        if (raw == null) return List.of();
        try { return json.readValue(raw, new com.fasterxml.jackson.core.type.TypeReference<List<String>>() {}); }
        catch (java.io.IOException ex) { throw new IllegalStateException("Invalid tool approval", ex); }
    }
    static String description(JsonNode tool) {
        String value = tool.path("description").asText("");
        return value.substring(0, Math.min(800, value.length()));
    }
    static ResponseStatusException notFound() { return new ResponseStatusException(HttpStatus.NOT_FOUND, "Skill 或 MCP 已停用、撤回或不可访问。"); }
    static ResponseStatusException bad(String message) { return new ResponseStatusException(HttpStatus.BAD_REQUEST, message); }
}
