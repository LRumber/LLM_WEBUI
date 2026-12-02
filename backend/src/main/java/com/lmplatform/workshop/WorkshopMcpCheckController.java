package com.lmplatform.workshop;

import jakarta.servlet.http.HttpSession;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/workshop/{id}/mcp")
class WorkshopMcpCheckController {
    private final WorkshopChatMcpService services;

    WorkshopMcpCheckController(WorkshopChatMcpService services) { this.services = services; }

    @PostMapping(value="/check", headers="X-Workshop-Action=check-mcp")
    WorkshopChatMcpService.Discovered check(HttpSession session, @PathVariable UUID id) {
        return services.discover(id, WorkshopController.userId(session));
    }

    @PutMapping(value="/tools", headers="X-Workshop-Action=save-mcp-tools")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void saveTools(HttpSession session, @PathVariable UUID id, @RequestBody ToolSelection selection) {
        services.approve(id, WorkshopController.userId(session), selection.tools(), selection.workflowTools());
    }

    record ToolSelection(List<String> tools, List<String> workflowTools) {}
}
