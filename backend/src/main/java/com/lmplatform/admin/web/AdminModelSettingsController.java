package com.lmplatform.admin.web;

import com.lmplatform.common.model.ModelDefaults;
import com.lmplatform.common.model.ReportAgentModels;
import com.lmplatform.common.repository.SystemSettingRepository;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Administration API for platform-level model choices stored in the business database. */
@RestController
@RequestMapping("/api/admin/model-settings")
public class AdminModelSettingsController {

    private final SystemSettingRepository repository;

    public AdminModelSettingsController(SystemSettingRepository repository) {
        this.repository = repository;
    }

    @GetMapping
    public ModelDefaults defaults() {
        return repository.modelDefaults();
    }

    @PutMapping
    public ModelDefaults saveDefaults(@RequestBody ModelDefaults defaults) {
        return repository.saveModelDefaults(defaults);
    }

    @GetMapping("/report-agent")
    public ReportAgentModels reportAgentModels() { return repository.reportAgentModels(); }

    @PutMapping(value="/report-agent", headers="X-Workshop-Action=save-report-agent-models")
    public ReportAgentModels saveReportAgentModels(@RequestBody ReportAgentModels models) {
        validateModelKey(models.languageModel());
        validateModelKey(models.visionModel());
        return repository.saveReportAgentModels(models);
    }

    private static void validateModelKey(String key) {
        if (key != null && !key.matches("[A-Za-z0-9_.:/-]{0,128}"))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "模型标识无效。");
    }
}
