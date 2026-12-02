package com.lmplatform.workshop;

import com.lmplatform.auth.web.UserSession;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.net.URI;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/workshop")
public class WorkshopController {
    private static final String VISIBLE = """
            FROM workshop_resource resource
            JOIN app_user publisher ON publisher.id = resource.publisher_id
            JOIN app_user viewer ON viewer.id = ? AND viewer.status = 1
              AND CASE WHEN resource.kind='mcp' THEN workshop_mcp_visible(resource.id, publisher.id, resource.mcp_scope,
                  viewer.id, viewer.tenant_id IS NOT DISTINCT FROM publisher.tenant_id)
                  ELSE viewer.tenant_id IS NOT DISTINCT FROM publisher.tenant_id END
            LEFT JOIN workshop_mcp_connection connection ON connection.resource_id = resource.id
              AND connection.endpoint_url = resource.mcp_url
              AND connection.tenant_id IS NOT DISTINCT FROM publisher.tenant_id
            WHERE resource.withdrawn_at IS NULL
            """;
    private static final int DEFAULT_TOOL_CALLS = 12;
    private static final int MAX_TOOL_CALLS = 30;
    private static final MediaType ZIP = MediaType.parseMediaType("application/zip");
    private final JdbcTemplate db;
    private final WorkshopMcpConnectionStore connections;

    WorkshopController(JdbcTemplate db, WorkshopMcpConnectionStore connections) {
        this.db = db;
        this.connections = connections;
    }

    @GetMapping
    public List<Resource> list(HttpSession session) {
        long userId = userId(session);
        return db.query("SELECT resource.id, kind, title, description, version, skill_name, skill_sha256, mcp_url, "
                + "required_mcp_id, published_at, max_tool_calls, publisher.display_name, resource.publisher_id, "
                + "CASE WHEN connection.resource_id IS NOT NULL THEN "
                + "CASE WHEN connection.encrypted_key IS NULL THEN 'none' ELSE 'bearer' END END AS auth_mode, "
                + "resource.mcp_scope, resource.mcp_paused, "
                + "ARRAY(SELECT t.team_id FROM workshop_mcp_team t WHERE t.resource_id=resource.id AND resource.publisher_id=viewer.id) AS team_ids, "
                + "NOT resource.mcp_paused AND EXISTS (SELECT 1 FROM workshop_chat_mcp_approval a WHERE a.resource_id=resource.id "
                + "AND a.approved_url=resource.mcp_url AND a.tenant_id IS NOT DISTINCT FROM publisher.tenant_id "
                + "AND (a.tool_names <> '[]'::jsonb OR a.workflow_tools <> '[]'::jsonb)) AS mcp_approved " + VISIBLE
                + "ORDER BY published_at DESC, resource.id", (row, index) -> resource(row, userId), userId);
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE, headers = "X-Workshop-Action=publish")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public Published publish(HttpSession session, @RequestParam String kind, @RequestParam String title,
            @RequestParam String description, @RequestParam String version,
            @RequestParam(required = false) MultipartFile file, @RequestParam(required = false) String mcpUrl,
            @RequestParam(required = false) UUID requiredMcpId,
            @RequestParam(required = false) Integer maxToolCalls,
            @RequestParam(required = false) String authMode,
            @RequestParam(required = false) String key,
            @RequestParam(required = false) String scope,
            @RequestParam(required = false) List<UUID> teamIds) throws IOException {
        long userId = userId(session);
        title = field(title, 100, "名称");
        description = field(description, 2000, "使用说明");
        version = field(version, 40, "版本");
        SkillArchive archive = null;
        String endpoint = null;
        if (kind.equals("skill")) {
            if (authMode != null || key != null || scope != null || teamIds != null) throw invalid("此设置仅适用于 MCP");
            if (maxToolCalls != null) validateToolCalls(maxToolCalls);
            if (file == null || file.isEmpty() || file.getSize() > SkillArchive.MAX_BYTES) {
                throw invalid("请上传不超过 5 MB 的 Skill ZIP");
            }
            try {
                archive = SkillArchive.read(file.getBytes());
            } catch (IllegalArgumentException exception) {
                throw invalid(exception.getMessage());
            }
        } else if (kind.equals("mcp")) {
            if (file != null || requiredMcpId != null || maxToolCalls != null) throw invalid("MCP 条目只接受服务地址");
            endpoint = endpoint(mcpUrl);
        } else {
            throw invalid("资源类型无效");
        }
        UUID id = UUID.randomUUID();
        int inserted = db.update("""
                INSERT INTO workshop_resource (id, publisher_id, kind, title, description, version,
                    skill_name, skill_zip, skill_sha256, mcp_url, required_mcp_id, max_tool_calls)
                SELECT ?, publisher.id, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?
                FROM app_user publisher WHERE publisher.id = ? AND publisher.status = 1
                    AND (CAST(? AS uuid) IS NULL OR EXISTS (
                        SELECT 1 FROM workshop_resource dependency JOIN app_user owner ON owner.id = dependency.publisher_id
                        WHERE dependency.id = ? AND dependency.kind = 'mcp' AND dependency.withdrawn_at IS NULL
                            AND owner.tenant_id IS NOT DISTINCT FROM publisher.tenant_id))
                """, id, kind, title, description, version, archive == null ? null : archive.name(),
                archive == null ? null : archive.bytes(), archive == null ? null : archive.sha256(),
                endpoint, requiredMcpId, maxToolCalls == null ? DEFAULT_TOOL_CALLS : maxToolCalls, userId, requiredMcpId, requiredMcpId);
        if (inserted != 1) throw invalid("账号不可用，或依赖的 MCP 已下架或不在本组织");
        if ("mcp".equals(kind)) share(id, userId, scope == null ? "private" : scope, teamIds);
        if (authMode != null || key != null) {
            var owner = ownedMcp(id, userId);
            connections.save(id, owner.url(), owner.tenantId(), authMode, key);
        }
        return new Published(id);
    }

    @PutMapping(value="/{id}/mcp", headers="X-Workshop-Action=edit-mcp")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    public void editMcp(HttpSession session, @PathVariable UUID id, @RequestBody McpEdit input) {
        var owner = ownedMcp(id, userId(session));
        String title = field(input.title(), 100, "名称");
        String description = field(input.description(), 2000, "使用说明");
        String version = field(input.version(), 40, "版本");
        String url = endpoint(input.mcpUrl());
        boolean addressChanged = !url.equals(owner.url());
        if (addressChanged && "bearer".equals(input.authMode()) && (input.key() == null || input.key().isEmpty()))
            throw invalid("服务地址变更后，请为新地址填写 Key。");
        if (addressChanged) {
            db.update("DELETE FROM workshop_chat_mcp_approval WHERE resource_id=?", id);
            db.update("DELETE FROM workshop_mcp_connection WHERE resource_id=?", id);
            db.update("DELETE FROM workshop_mcp_health WHERE resource_id=?", id);
        }
        db.update("UPDATE workshop_resource SET title=?,description=?,version=?,mcp_url=? WHERE id=?",
                title, description, version, url, id);
        if (input.authMode() != null || input.key() != null)
            connections.save(id, url, owner.tenantId(), input.authMode(), input.key());
        if (input.scope() != null) share(id, userId(session), input.scope(), input.teamIds());
    }

    private void share(UUID id, long owner, String scope, List<UUID> teamIds) {
        var teams = teamIds == null ? List.<UUID>of() : teamIds.stream().distinct().toList();
        if (!List.of("private", "teams", "everyone").contains(scope)
                || ("teams".equals(scope) != !teams.isEmpty()) || teams.size() > 100 || teams.stream().anyMatch(java.util.Objects::isNull))
            throw invalid("请选择共享范围。指定团队时，请至少选择一个团队。");
        db.update("DELETE FROM workshop_mcp_team WHERE resource_id=?", id);
        for (UUID team : teams) {
            if (db.update("""
                    INSERT INTO workshop_mcp_team(resource_id,team_id)
                    SELECT ?,t.id FROM team_space t JOIN team_member tm ON tm.team_id=t.id AND tm.user_id=?
                    WHERE t.id=? AND t.status='active'
                    """, id, owner, team) != 1) throw invalid("只能向自己所在且启用的团队共享。");
        }
        db.update("UPDATE workshop_resource SET mcp_scope=? WHERE id=?", scope, id);
    }

    private OwnedMcp ownedMcp(UUID id, long userId) {
        return db.query("""
                SELECT r.mcp_url,u.tenant_id FROM workshop_resource r JOIN app_user u ON u.id=r.publisher_id
                WHERE r.id=? AND r.publisher_id=? AND r.kind='mcp' AND r.withdrawn_at IS NULL AND u.status=1
                FOR UPDATE OF r
                """, (row, index) -> new OwnedMcp(row.getString("mcp_url"), row.getObject("tenant_id", Long.class)),
                id, userId).stream().findFirst().orElseThrow(WorkshopController::notFound);
    }

    @GetMapping("/{id}/download")
    public ResponseEntity<byte[]> download(HttpSession session, @PathVariable UUID id) {
        var file = db.query("SELECT skill_name, skill_zip, skill_sha256 " + VISIBLE
                        + "AND resource.id = ? AND kind = 'skill'", (row, index) -> new Download(
                        row.getString("skill_name") + ".zip", row.getBytes("skill_zip"), row.getString("skill_sha256")),
                userId(session), id).stream().findFirst().orElseThrow(WorkshopController::notFound);
        return ResponseEntity.ok().contentType(ZIP)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(file.filename()).build().toString())
                .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
                .header("X-Skill-SHA256", file.sha256()).body(file.bytes());
    }

    @PatchMapping(value = "/{id}/settings", headers = "X-Workshop-Action=update-skill-settings")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void updateSkillSettings(HttpSession session, @PathVariable UUID id,
                                    @RequestBody com.fasterxml.jackson.databind.JsonNode input) {
        var value = input.path("maxToolCalls");
        if (!value.isIntegralNumber() || !value.canConvertToInt()) throw invalid("工具调用上限必须为 1 至 30 的整数。");
        int limit = validateToolCalls(value.intValue());
        if (db.update("""
                UPDATE workshop_resource SET max_tool_calls=?
                WHERE id=? AND publisher_id=? AND kind='skill' AND withdrawn_at IS NULL
                  AND EXISTS (SELECT 1 FROM app_user WHERE id=publisher_id AND status=1)
                """, limit, id, userId(session)) != 1) throw notFound();
    }

    private static int validateToolCalls(int limit) {
        if (limit < 1 || limit > MAX_TOOL_CALLS) throw invalid("工具调用上限必须为 1 至 30 的整数。");
        return limit;
    }

    @DeleteMapping(value = "/{id}", headers = "X-Workshop-Action=withdraw")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void withdraw(HttpSession session, @PathVariable UUID id) {
        if (db.update("""
                UPDATE workshop_resource SET withdrawn_at = now()
                WHERE id = ? AND publisher_id = ? AND withdrawn_at IS NULL
                """, id, userId(session)) != 1) throw notFound();
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Problem> problem(ResponseStatusException exception) {
        return ResponseEntity.status(exception.getStatusCode()).body(new Problem(exception.getReason()));
    }

    private static Resource resource(ResultSet row, long userId) throws SQLException {
        boolean owned = row.getLong("publisher_id") == userId;
        return new Resource(row.getObject("id", UUID.class), row.getString("kind"), row.getString("title"),
                row.getString("description"), row.getString("version"), row.getString("skill_name"),
                row.getString("skill_sha256"), row.getString("mcp_url"), row.getObject("required_mcp_id", UUID.class),
                row.getObject("published_at", OffsetDateTime.class), row.getString("display_name"), owned,
                "skill".equals(row.getString("kind")) ? row.getInt("max_tool_calls") : null,
                owned ? row.getString("auth_mode") : null, row.getBoolean("mcp_approved"),
                row.getString("mcp_scope"), List.of((UUID[]) row.getArray("team_ids").getArray()), row.getBoolean("mcp_paused"));
    }

    static String endpoint(String value) {
        String address = field(value, 1000, "MCP 地址");
        try {
            URI uri = URI.create(address);
            if (("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                    && uri.getHost() != null && uri.getRawUserInfo() == null && uri.getRawQuery() == null
                    && uri.getRawFragment() == null && !uri.getRawPath().isBlank()
                    && uri.toASCIIString().length() <= 1000) return uri.toASCIIString();
        } catch (IllegalArgumentException ignored) {
        }
        throw invalid("请填写不含凭据、查询参数和片段的 HTTP(S) MCP 服务地址");
    }

    private static String field(String value, int max, String label) {
        if (value == null || value.isBlank() || value.strip().length() > max || value.indexOf(0) >= 0) {
            throw invalid(label + "不能为空且不得超过 " + max + " 个字符");
        }
        return value.strip();
    }

    static long userId(HttpSession session) {
        if (session.getAttribute(UserSession.USER_ID_KEY) instanceof Number id) return id.longValue();
        throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "请先登录");
    }

    private static ResponseStatusException invalid(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "资源不存在或不可访问");
    }

    public record Resource(UUID id, String kind, String title, String description, String version,
                           String skillName, String sha256, String mcpUrl, UUID requiredMcpId,
                           OffsetDateTime publishedAt, String publisher, boolean owned, Integer maxToolCalls,
                           String authMode, boolean mcpApproved, String scope, List<UUID> teamIds, boolean mcpPaused) {}
    public record McpEdit(String title, String description, String version, String mcpUrl, String authMode, String key,
                          String scope, List<UUID> teamIds) {}
    public record Published(UUID id) {}
    public record Problem(String message) {}
    private record Download(String filename, byte[] bytes, String sha256) {}
    private record OwnedMcp(String url, Long tenantId) {}
}
