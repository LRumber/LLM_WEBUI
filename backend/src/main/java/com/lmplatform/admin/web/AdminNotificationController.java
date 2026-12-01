package com.lmplatform.admin.web;

import com.lmplatform.admin.model.AdminPrincipal;
import jakarta.servlet.http.HttpSession;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/admin/notifications")
public class AdminNotificationController {
    private final JdbcTemplate jdbc;

    public AdminNotificationController(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @GetMapping
    public ResponseEntity<Counts> counts(HttpSession session) {
        var admin = administrator(session);
        Counts counts = jdbc.queryForObject("""
                SELECT (SELECT COUNT(*) FROM api_credit_request WHERE status = 'pending') AS pending_credits,
                       (SELECT COUNT(*) FROM user_feedback f WHERE NOT EXISTS (
                           SELECT 1 FROM admin_feedback_read r
                           WHERE r.admin_source = ? AND r.admin_id = ? AND r.feedback_id = f.id
                       )) AS unread_feedback
                """, (rs, row) -> new Counts(rs.getLong("pending_credits"), rs.getLong("unread_feedback")),
                admin.source(), admin.id());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(counts);
    }

    @PostMapping("/feedback/read")
    public ResponseEntity<Void> markFeedbackRead(HttpSession session, @Valid @RequestBody FeedbackRead request) {
        var admin = administrator(session);
        jdbc.batchUpdate("""
                INSERT INTO admin_feedback_read(admin_source, admin_id, feedback_id)
                SELECT ?, ?, id FROM user_feedback WHERE id = ?
                ON CONFLICT DO NOTHING
                """, request.ids(), 20, (statement, id) -> {
            statement.setString(1, admin.source());
            statement.setLong(2, admin.id());
            statement.setObject(3, id);
        });
        return ResponseEntity.noContent().build();
    }

    private AdminPrincipal administrator(HttpSession session) {
        if (session.getAttribute(AdminSession.PRINCIPAL_KEY) instanceof AdminPrincipal admin) return admin;
        throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
    }

    public record Counts(long pendingCredits, long unreadFeedback) {}
    public record FeedbackRead(@NotNull @Size(min = 1, max = 20) List<@NotNull UUID> ids) {}
}
