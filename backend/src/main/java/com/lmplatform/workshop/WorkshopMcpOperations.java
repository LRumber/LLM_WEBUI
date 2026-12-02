package com.lmplatform.workshop;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
class WorkshopMcpOperations {
    private final JdbcTemplate db;

    WorkshopMcpOperations(JdbcTemplate db) { this.db = db; }

    boolean legacyAccess(UUID id, String url) {
        return Boolean.TRUE.equals(db.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM workshop_resource m JOIN workshop_chat_mcp_approval a
                    ON a.resource_id=m.id AND a.approved_url=m.mcp_url
                  JOIN app_user u ON u.id=m.publisher_id AND u.tenant_id IS NOT DISTINCT FROM a.tenant_id
                  WHERE m.id=? AND m.mcp_url=? AND m.mcp_scope IS NULL)
                """, Boolean.class, id, url));
    }

    boolean permits(UUID id, String url, boolean legacy) {
        if (url == null || !Boolean.TRUE.equals(db.query("""
                SELECT NOT mcp_paused FROM workshop_resource
                WHERE id=? AND mcp_url=? AND kind='mcp' AND withdrawn_at IS NULL
                """, (rs,n) -> rs.getBoolean(1), id, url).stream().findFirst().orElse(false))) return false;
        if (legacy) return true;
        String host = URI.create(url).getHost();
        if (host == null) return false;
        host = host.replace("[", "").replace("]", "");
        if (!literal(host)) return false;
        try {
            InetAddress address = parseLiteral(host);
            if (address.isAnyLocalAddress() || address.isLinkLocalAddress() || address.isMulticastAddress()
                    || host.equals("255.255.255.255") || host.equals("100.100.100.200")) return false;
            return Boolean.TRUE.equals(db.queryForObject("""
                    SELECT EXISTS(SELECT 1 FROM workshop_mcp_network WHERE CAST(? AS inet) <<= ANY(networks))
                    """, Boolean.class, address.getHostAddress()));
        } catch (UnknownHostException ex) {
            return false;
        }
    }

    private static boolean literal(String value) {
        return value.matches("(?:0|[1-9][0-9]{0,2})(?:\\.(?:0|[1-9][0-9]{0,2})){3}")
                || (value.contains(":") && value.matches("[0-9a-fA-F:]+"));
    }

    private static InetAddress parseLiteral(String value) throws UnknownHostException {
        if (value.contains(":")) return InetAddress.getByName(value);
        String[] parts = value.split("\\.");
        byte[] bytes = new byte[4];
        for (int i = 0; i < bytes.length; i++) {
            int number = Integer.parseInt(parts[i]);
            if (number > 255) throw new UnknownHostException();
            bytes[i] = (byte) number;
        }
        return InetAddress.getByAddress(bytes);
    }

    List<String> networks() {
        return db.queryForList("""
                SELECT network::text FROM workshop_mcp_network CROSS JOIN LATERAL unnest(networks) AS n(network)
                ORDER BY network
                """, String.class);
    }

    record Status(UUID id, String title, String url, String scope, boolean paused, String reason,
                  java.time.OffsetDateTime checkedAt, String outcome, long failures, long timeouts) {}

    List<Status> services() {
        return db.query("""
                SELECT m.id,m.title,m.mcp_url,m.mcp_scope,m.mcp_paused,m.mcp_pause_reason,
                    h.checked_at,h.outcome,h.failures,h.timeouts
                FROM workshop_resource m LEFT JOIN workshop_mcp_health h ON h.resource_id=m.id
                WHERE m.kind='mcp' AND m.withdrawn_at IS NULL ORDER BY m.published_at DESC
                """, (rs,n) -> new Status(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4),
                rs.getBoolean(5), rs.getString(6), rs.getObject(7, java.time.OffsetDateTime.class), rs.getString(8),
                rs.getLong(9), rs.getLong(10)));
    }

    public void saveNetworks(List<String> networks) {
        if (networks == null || networks.size() > 128) throw WorkshopChatMcpService.bad("最多可配置 128 个 IP 网段。");
        var normalized = networks.stream().map(WorkshopMcpOperations::network).distinct().toList();
        try {
            db.update("""
                    INSERT INTO workshop_mcp_network(networks) VALUES (CAST(? AS cidr[]))
                    ON CONFLICT(singleton) DO UPDATE SET networks=EXCLUDED.networks
                    """, "{" + String.join(",", normalized) + "}");
        } catch (DataIntegrityViolationException ex) {
            throw WorkshopChatMcpService.bad("网段无效，请填写网络地址，例如 192.168.10.0/24。");
        }
    }

    private static String network(String raw) {
        if (raw == null || raw.length() > 64) throw WorkshopChatMcpService.bad("请输入 IP 地址或 CIDR 网段。");
        var parts = raw.strip().split("/", -1);
        if (parts.length > 2 || !literal(parts[0]) || (parts.length == 2 && !parts[1].matches("[0-9]{1,3}")))
            throw WorkshopChatMcpService.bad("请输入 IP 地址或 CIDR 网段，例如 192.168.10.0/24。");
        try {
            InetAddress address = parseLiteral(parts[0]);
            if (parts[0].contains(":") && address.getAddress().length != 16) throw new UnknownHostException();
            return address.getHostAddress() + "/" + (parts.length == 2 ? parts[1] : address.getAddress().length * 8);
        } catch (UnknownHostException ex) {
            throw WorkshopChatMcpService.bad("IP 地址无效。");
        }
    }

    void pause(UUID id, Boolean paused, String reason) {
        if (paused == null || (paused && (reason == null || reason.isBlank() || reason.length() > 500)))
            throw WorkshopChatMcpService.bad("暂停服务时请填写 500 字以内的原因。");
        if (db.update("""
                UPDATE workshop_resource SET mcp_paused=?,mcp_pause_reason=?
                WHERE id=? AND kind='mcp' AND withdrawn_at IS NULL
                """, paused, paused ? reason.strip() : null, id) != 1) throw WorkshopChatMcpService.notFound();
    }

    void observe(UUID id, String url, String outcome) {
        db.update("""
                INSERT INTO workshop_mcp_health(resource_id,outcome,failures,timeouts)
                SELECT id,?,CASE WHEN ? IN ('error','timeout') THEN 1 ELSE 0 END,CASE WHEN ?='timeout' THEN 1 ELSE 0 END
                FROM workshop_resource WHERE id=? AND mcp_url=? AND withdrawn_at IS NULL
                ON CONFLICT(resource_id) DO UPDATE SET checked_at=now(),outcome=EXCLUDED.outcome,
                    failures=workshop_mcp_health.failures+EXCLUDED.failures,
                    timeouts=workshop_mcp_health.timeouts+EXCLUDED.timeouts
                """, outcome, outcome, outcome, id, url);
    }
}
