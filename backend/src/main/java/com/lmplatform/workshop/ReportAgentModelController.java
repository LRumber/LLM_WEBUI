package com.lmplatform.workshop;

import com.lmplatform.common.model.ReportAgentModels;
import com.lmplatform.common.repository.SystemSettingRepository;
import jakarta.servlet.http.HttpSession;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class ReportAgentModelController {
    private final SystemSettingRepository settings;
    ReportAgentModelController(SystemSettingRepository settings) { this.settings = settings; }

    @GetMapping("/api/workshop/report-agent/models")
    ReportAgentModels models(HttpSession session) {
        WorkshopController.userId(session);
        return settings.reportAgentModels();
    }
}
