package com.lmplatform.workshop;

import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.server.ResponseStatusException;

@RestControllerAdvice(assignableTypes = {ReportSkillController.class, WorkshopSkillChatController.class,
        WorkshopMcpCheckController.class, WorkshopMcpOperationsController.class})
class ReportSkillErrors {
    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<Map<String, String>> error(ResponseStatusException ex) {
        return ResponseEntity.status(ex.getStatusCode()).body(Map.of("message", ex.getReason() == null ? "无法完成请求。" : ex.getReason()));
    }
}
