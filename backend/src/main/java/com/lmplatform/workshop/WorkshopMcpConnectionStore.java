package com.lmplatform.workshop;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Optional;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
class WorkshopMcpConnectionStore {
    private static final int NONCE_BYTES = 12;
    private static final int KEY_BYTES = 32;
    private final JdbcTemplate jdbc;
    private final Path keyFile;
    private final SecureRandom random = new SecureRandom();

    WorkshopMcpConnectionStore(JdbcTemplate jdbc,
            @Value("${WORKSHOP_MCP_KEY_FILE:./tmp/mcp-keys/master.key}") String keyFile) {
        this.jdbc = jdbc;
        this.keyFile = Path.of(keyFile).toAbsolutePath();
    }

    record Connection(Long tenantId, byte[] encryptedKey) {
        boolean hasKey() { return encryptedKey != null; }
    }

    Optional<Connection> find(UUID id, String url) {
        return jdbc.query("""
                SELECT c.tenant_id,c.encrypted_key FROM workshop_mcp_connection c
                JOIN workshop_resource m ON m.id=c.resource_id AND m.mcp_url=c.endpoint_url
                JOIN app_user u ON u.id=m.publisher_id AND u.tenant_id IS NOT DISTINCT FROM c.tenant_id
                WHERE c.resource_id=? AND c.endpoint_url=? AND m.kind='mcp' AND m.withdrawn_at IS NULL
                """, (rs, n) -> new Connection(rs.getObject("tenant_id", Long.class), rs.getBytes("encrypted_key")),
                id, url).stream().findFirst();
    }

    void save(UUID id, String url, Long tenantId, String authMode, String key) {
        WorkshopController.endpoint(url);
        if (!"bearer".equals(authMode) && !"none".equals(authMode))
            throw WorkshopChatMcpService.bad("请选择 MCP 的认证方式。");
        byte[] encrypted = null;
        if ("bearer".equals(authMode)) {
            if (key == null || key.isEmpty()) {
                int kept = jdbc.update("""
                        UPDATE workshop_mcp_connection c SET encrypted_key=c.encrypted_key
                        FROM workshop_resource m JOIN app_user u ON u.id=m.publisher_id
                        WHERE c.resource_id=m.id AND m.id=? AND c.endpoint_url=m.mcp_url AND m.mcp_url=?
                            AND c.tenant_id IS NOT DISTINCT FROM u.tenant_id AND u.tenant_id IS NOT DISTINCT FROM CAST(? AS bigint)
                            AND m.kind='mcp' AND m.withdrawn_at IS NULL AND c.encrypted_key IS NOT NULL
                        """, id, url, tenantId);
                if (kept == 0) throw WorkshopChatMcpService.bad("请输入服务提供方给你的 MCP Key。");
                return;
            }
            if (!key.matches("[!-~]{1,4096}"))
                throw WorkshopChatMcpService.bad("请输入有效的 MCP Key，省略 Bearer 前缀和空格。");
            encrypted = encrypt(id, url, tenantId, key);
        }
        if (jdbc.update("""
                INSERT INTO workshop_mcp_connection(resource_id,endpoint_url,tenant_id,encrypted_key)
                SELECT m.id,m.mcp_url,u.tenant_id,? FROM workshop_resource m JOIN app_user u ON u.id=m.publisher_id
                WHERE m.id=? AND m.mcp_url=? AND u.tenant_id IS NOT DISTINCT FROM CAST(? AS bigint)
                    AND m.kind='mcp' AND m.withdrawn_at IS NULL
                ON CONFLICT(resource_id) DO UPDATE SET endpoint_url=EXCLUDED.endpoint_url,
                    tenant_id=EXCLUDED.tenant_id,encrypted_key=EXCLUDED.encrypted_key
                """, encrypted, id, url, tenantId) == 0) throw WorkshopChatMcpService.notFound();
    }

    private byte[] encrypt(UUID id, String url, Long tenantId, String key) {
        try {
            byte[] nonce = new byte[NONCE_BYTES];
            random.nextBytes(nonce);
            byte[] ciphertext = cipher(Cipher.ENCRYPT_MODE, id, url, tenantId, nonce)
                    .doFinal(key.getBytes(StandardCharsets.UTF_8));
            return ByteBuffer.allocate(nonce.length + ciphertext.length).put(nonce).put(ciphertext).array();
        } catch (IOException | GeneralSecurityException e) {
            throw keyUnavailable();
        }
    }

    String bearer(UUID id, String url, Connection connection) {
        if (!connection.hasKey()) return "";
        var encrypted = ByteBuffer.wrap(connection.encryptedKey());
        if (encrypted.remaining() < NONCE_BYTES + 16) throw keyUnavailable();
        byte[] nonce = new byte[NONCE_BYTES];
        encrypted.get(nonce);
        byte[] ciphertext = new byte[encrypted.remaining()];
        encrypted.get(ciphertext);
        try {
            return new String(cipher(Cipher.DECRYPT_MODE, id, url, connection.tenantId(), nonce)
                    .doFinal(ciphertext), StandardCharsets.UTF_8);
        } catch (IOException | GeneralSecurityException e) {
            throw keyUnavailable();
        }
    }

    private Cipher cipher(int mode, UUID id, String url, Long tenantId, byte[] nonce)
            throws IOException, GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, new SecretKeySpec(masterKey(mode == Cipher.ENCRYPT_MODE), "AES"),
                new GCMParameterSpec(128, nonce));
        cipher.updateAAD((id + "\n" + tenantId + "\n" + url).getBytes(StandardCharsets.UTF_8));
        return cipher;
    }

    private synchronized byte[] masterKey(boolean create) throws IOException {
        if (create && Files.notExists(keyFile)) {
            if (Boolean.TRUE.equals(jdbc.queryForObject(
                    "SELECT EXISTS(SELECT 1 FROM workshop_mcp_connection WHERE encrypted_key IS NOT NULL)", Boolean.class))
                    && Files.notExists(keyFile)) throw new IOException("Missing MCP master key");
            Path directory = Files.createDirectories(keyFile.getParent());
            var permissions = Files.getFileStore(directory).supportsFileAttributeView("posix")
                    ? new java.nio.file.attribute.FileAttribute<?>[] {PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))}
                    : new java.nio.file.attribute.FileAttribute<?>[0];
            Path pending = Files.createTempFile(directory, ".mcp-key-", ".tmp", permissions);
            try {
                byte[] key = new byte[KEY_BYTES];
                random.nextBytes(key);
                Files.write(pending, key, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING);
                try { Files.move(pending, keyFile); }
                catch (FileAlreadyExistsException concurrentWriter) { /* Use the existing key. */ }
            } finally {
                Files.deleteIfExists(pending);
            }
        }
        byte[] key = Files.readAllBytes(keyFile);
        if (key.length != KEY_BYTES) throw new IOException("Invalid MCP master key");
        return key;
    }

    private static ResponseStatusException keyUnavailable() {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "MCP 凭据暂不可用，请联系平台管理员。");
    }
}
