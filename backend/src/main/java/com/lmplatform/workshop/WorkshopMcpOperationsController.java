package com.lmplatform.workshop;

import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/admin/workshop/mcp-operations")
class WorkshopMcpOperationsController {
    private final WorkshopMcpOperations operations;
    WorkshopMcpOperationsController(WorkshopMcpOperations operations) { this.operations = operations; }

    @GetMapping List<WorkshopMcpOperations.Status> services() { return operations.services(); }
    @GetMapping("/networks") List<String> networks() { return operations.networks(); }

    @PutMapping(value="/networks", headers="X-Workshop-Action=save-mcp-networks")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void networks(@RequestBody List<String> networks) { operations.saveNetworks(networks); }

    @PutMapping(value="/{id}/pause", headers="X-Workshop-Action=set-mcp-pause")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void pause(@PathVariable UUID id, @RequestBody Pause input) { operations.pause(id, input.paused(), input.reason()); }

    record Pause(Boolean paused, String reason) {}
}
