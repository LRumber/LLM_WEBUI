package com.lmplatform.workshop;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.lmplatform.auth.web.UserSession;
import jakarta.servlet.http.HttpSession;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.*;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/report-skill")
class ReportSkillController {
    private static final String APPROVED_MCP = """
            FROM workshop_resource m
            JOIN workshop_chat_mcp_approval a ON a.resource_id=m.id AND a.approved_url=m.mcp_url
            JOIN app_user owner ON owner.id=m.publisher_id AND owner.tenant_id IS NOT DISTINCT FROM a.tenant_id
            JOIN app_user viewer ON viewer.id=? AND viewer.status=1
                AND workshop_mcp_visible(m.id,owner.id,m.mcp_scope,viewer.id,viewer.tenant_id IS NOT DISTINCT FROM a.tenant_id)
            """;
    private static final String REPORT_WORKFLOW_TOOLS = """
            ["list_experiments","get_experiment_context","list_report_templates",
              "prepare_report","render_report_document","read_report_artifact"]
            """;
    private static final String PERMITTED_REPORT = """
            WHERE m.kind='mcp' AND m.withdrawn_at IS NULL AND NOT m.mcp_paused
            AND a.workflow_tools @> '%s'::jsonb
            """.formatted(REPORT_WORKFLOW_TOOLS);
    private static final String REPORT_SERVICES = APPROVED_MCP + PERMITTED_REPORT;
    private static final String REPORT_INSTRUCTIONS =
            "按已确认的试验、模板和污染信息准备可信快照。按当前报告写作要求提供概述和四类设备说明，正式值和判定取自快照。";
    private static final String ELIGIBLE = APPROVED_MCP + """
            JOIN workshop_resource r ON r.required_mcp_id=m.id AND r.kind='skill' AND r.withdrawn_at IS NULL
            JOIN app_user publisher ON publisher.id=r.publisher_id AND publisher.tenant_id IS NOT DISTINCT FROM a.tenant_id
                AND viewer.tenant_id IS NOT DISTINCT FROM publisher.tenant_id
            """ + PERMITTED_REPORT;
    private static final String OWNED = """
            FROM report_skill_job j JOIN conversation c ON c.id=j.conversation_id
            JOIN app_user u ON u.id=j.user_id AND u.status=1
            WHERE j.user_id=? AND c.user_id=j.user_id AND c.deleted_at IS NULL
            """;
    private static final String WORD = "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
    private static final Set<String> STEPS = Set.of("READING_CONTEXT", "CHECKING_DATA", "ANALYZING", "CHECKING_COMPLIANCE",
            "GENERATING_TEXT", "RENDERING_DOCUMENT", "COMPLETED", "FAILED");
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final ReportServiceClient service;
    private final ObjectMapper mapper;
    private final WorkshopMcpRegistry registry;
    private final ReportMcpExecutor executor;

    ReportSkillController(JdbcTemplate jdbc, TransactionTemplate transaction, ReportServiceClient service, ObjectMapper mapper, WorkshopMcpRegistry registry, ReportMcpExecutor executor) {
        this.jdbc = jdbc;
        this.transaction = transaction;
        this.service = service;
        this.mapper = mapper;
        this.registry = registry;
        this.executor = executor;
    }

    record Skill(UUID id, String title, String version) {}
    private record Executable(Skill skill, String instructions, boolean direct, UUID serviceId, String url) {}
    private record Candidate(Skill skill, UUID serviceId, String url) {}
    private record ServiceStatus(UUID id, String title, String url, boolean paused,
                                 String outcome, List<String> missing, boolean chatTools, boolean experimentList) {}
    record Availability(UUID id, String title, String state, List<String> missing, boolean chatAvailable, boolean experimentListAvailable) {}
    record Experiment(String code, String name, String startedAt, String finishedAt) {}
    record Stage(String name, String code, int occurrence, String startedAt, String endedAt) {}
    record Template(String id, String name, boolean contamination) {}
    record ContaminationReadiness(String status, String provider, List<String> issues) {}
    record Preview(List<Stage> stages, boolean ready, List<String> issues, String experimentName,
                   ContaminationReadiness contamination) {}
    record Create(UUID requestId, UUID resourceId, String version, UUID conversationId, String model,
                  String experimentCode, String templateId, boolean confirmed, String commandText) {}
    record RetryDraft(Skill agent, String experimentCode, String templateId) {}
    record WorkspaceSelection(UUID conversationId, UUID serviceId, String experimentCode, String model) {}
    record SelectedWorkspace(UUID conversationId, UUID serviceId, Experiment experiment) {}
    private record FailedReport(UUID resourceId, String version, String code, String parameters) {}
    record Job(UUID id, UUID conversationId, String title, String experimentCode, String status, String step,
               int progress, String traceId, String reason, OffsetDateTime createdAt, long previewRevision, JsonNode activity,
               String commandText) {}
    private record Stored(Job job, String upstreamId, String mode) {}
    private record Claim(Stored stored, boolean created) {}
    private record ExportSource(UUID resourceId, String version, UUID serviceId, String url, String parameters, String preview) {}
    record ReviewEdit(long revision, String sectionId, String text, String anomalyId,
                      String explanation, String actualValue, String basis, String disposition,
                      String issueId, String problem, String cause, String countermeasure) {}

    @GetMapping("/approved-services")
    List<UUID> approvedServices(HttpSession session) {
        return agents(session).stream().map(Skill::id).toList();
    }

    @GetMapping("/agents")
    List<Skill> agents(HttpSession session) {
        return jdbc.query("SELECT m.id,m.version,m.mcp_url " + REPORT_SERVICES + " ORDER BY m.published_at DESC,m.id",
                (rs,n) -> new Candidate(new Skill(rs.getObject("id", UUID.class), "试验报告助手", rs.getString("version")),
                        rs.getObject("id", UUID.class), rs.getString("mcp_url")), user(session)).stream()
                .filter(x -> registry.allows(x.serviceId(), x.url())).map(Candidate::skill).toList();
    }

    @GetMapping("/agents/availability")
    List<Availability> availability(HttpSession session) {
        return jdbc.query("""
                SELECT m.id,m.title,m.mcp_url,m.mcp_paused,h.outcome,
                    COALESCE(jsonb_exists_any(a.tool_names, ARRAY['list_experiments','get_experiment_context',
                        'check_report_data_quality','analyze_device','evaluate_compliance','calculate_contamination']), FALSE) AS chat_tools,
                    COALESCE(jsonb_exists(a.workflow_tools, 'list_experiments') OR jsonb_exists(a.tool_names, 'list_experiments'), FALSE) AS experiment_list,
                    ARRAY(SELECT tool FROM jsonb_array_elements_text(CAST(? AS jsonb)) AS required(tool)
                        WHERE NOT COALESCE(jsonb_exists(a.workflow_tools, tool), FALSE)) AS missing
                FROM workshop_resource m
                JOIN app_user owner ON owner.id=m.publisher_id
                JOIN app_user viewer ON viewer.id=? AND viewer.status=1
                    AND workshop_mcp_visible(m.id,owner.id,m.mcp_scope,viewer.id,viewer.tenant_id IS NOT DISTINCT FROM owner.tenant_id)
                LEFT JOIN workshop_chat_mcp_approval a ON a.resource_id=m.id AND a.approved_url=m.mcp_url
                    AND a.tenant_id IS NOT DISTINCT FROM owner.tenant_id
                LEFT JOIN workshop_mcp_health h ON h.resource_id=m.id
                WHERE m.kind='mcp' AND m.withdrawn_at IS NULL
                ORDER BY experiment_list DESC, chat_tools DESC, COALESCE(jsonb_array_length(a.workflow_tools), 0) DESC,
                    m.published_at DESC
                LIMIT 8
                """, (rs,n) -> new ServiceStatus(rs.getObject("id", UUID.class), rs.getString("title"), rs.getString("mcp_url"),
                rs.getBoolean("mcp_paused"), rs.getString("outcome"),
                List.of((String[]) rs.getArray("missing").getArray()), rs.getBoolean("chat_tools"), rs.getBoolean("experiment_list")), REPORT_WORKFLOW_TOOLS,
                user(session)).stream().map(status -> {
                    boolean connected = !status.paused() && registry.allows(status.id(), status.url());
                    String state = status.paused() ? "paused"
                            : !connected ? "unavailable"
                            : status.outcome() == null && !status.missing().isEmpty() ? "untested"
                            : "timeout".equals(status.outcome()) ? "timeout"
                            : "error".equals(status.outcome()) ? "connection_error"
                            : status.missing().isEmpty() ? "ready" : "missing_tools";
                    return new Availability(status.id(), status.title(), state, status.missing(), connected && status.chatTools(),
                            connected && status.experimentList());
                }).toList();
    }

    @GetMapping("/skills")
    List<Skill> skills(HttpSession session) {
        return jdbc.query("SELECT r.id,r.title,r.version,m.id AS mcp_id,m.mcp_url " + ELIGIBLE + " ORDER BY r.published_at DESC",
                (rs,n) -> new Candidate(new Skill(rs.getObject("id", UUID.class), rs.getString("title"), rs.getString("version")),
                        rs.getObject("mcp_id", UUID.class), rs.getString("mcp_url")), user(session)).stream()
                .filter(x -> registry.allows(x.serviceId(), x.url())).map(Candidate::skill).toList();
    }

    @GetMapping({"/skills/{id}/experiments", "/agents/{id}/experiments"})
    List<Experiment> experiments(HttpSession session, @PathVariable UUID id, @RequestParam String version) {
        return listExperiments(client(skill(user(session), id, version)));
    }

    @GetMapping("/agents/{id}/experiment-choices")
    List<Experiment> experimentChoices(HttpSession session, @PathVariable UUID id) {
        String url = jdbc.query("SELECT m.mcp_url " + APPROVED_MCP + """
                WHERE m.id=? AND m.kind='mcp' AND m.withdrawn_at IS NULL AND NOT m.mcp_paused
                    AND (jsonb_exists(a.workflow_tools, 'list_experiments') OR jsonb_exists(a.tool_names, 'list_experiments'))
                """, (rs,n) -> rs.getString(1), user(session), id).stream().findFirst().orElseThrow(ReportSkillController::notFound);
        return listExperiments(registry.client(id, url));
    }

    private List<Experiment> listExperiments(ReportMcpClient mcp) {
        var results = new ArrayList<Experiment>();
        for (JsonNode data : dataArray(mcp, "list_experiments")) {
            String code = text(data, "code", 160);
            if (!code.isBlank()) results.add(new Experiment(code, text(data, "name", 240), text(data,"started_at", 50), text(data,"finished_at", 50)));
        }
        return results;
    }

    @PostMapping(value="/workspace/conversations", headers="X-Workshop-Action=select-experiment")
    SelectedWorkspace selectExperiment(HttpSession session, @RequestBody WorkspaceSelection input) {
        long user = user(session);
        if (input.conversationId() == null || input.serviceId() == null || input.experimentCode() == null
                || input.experimentCode().isBlank() || input.experimentCode().length() > 160
                || input.model() == null || !input.model().matches("[A-Za-z0-9_.:/-]{1,128}"))
            throw bad("请选择有效的试验和模型。");
        Experiment experiment = experimentChoices(session, input.serviceId()).stream()
                .filter(item -> item.code().equals(input.experimentCode())).findFirst()
                .orElseThrow(() -> bad("该试验已不在可用列表中，请重新选择。"));
        String name = experiment.name().isBlank() ? experiment.code() : experiment.name();
        String title = "试验对话 · " + name.substring(0, Math.min(name.length(), 64));
        int updated = jdbc.update("""
                INSERT INTO conversation(id,user_id,model_key,title,title_source,report_mcp_id,report_experiment_code,report_experiment_name)
                VALUES (?,?,?,?,'manual',?,?,?)
                ON CONFLICT(id) DO UPDATE SET report_mcp_id=EXCLUDED.report_mcp_id,
                    report_experiment_code=EXCLUDED.report_experiment_code, report_experiment_name=EXCLUDED.report_experiment_name
                WHERE conversation.user_id=EXCLUDED.user_id AND conversation.deleted_at IS NULL
                    AND (conversation.report_experiment_code IS NULL OR conversation.report_experiment_code=EXCLUDED.report_experiment_code)
                    AND (conversation.report_mcp_id IS NULL OR conversation.report_mcp_id=EXCLUDED.report_mcp_id)
                """, input.conversationId(), user, input.model(), title, input.serviceId(), experiment.code(), experiment.name());
        if (updated != 1) throw notFound();
        return new SelectedWorkspace(input.conversationId(), input.serviceId(), experiment);
    }

    @GetMapping({"/skills/{id}/preview", "/agents/{id}/preview"})
    Preview preview(HttpSession session, @PathVariable UUID id, @RequestParam String version, @RequestParam String code) {
        return readPreview(client(skill(user(session), id, version)), code);
    }

    @GetMapping({"/skills/{id}/templates", "/agents/{id}/templates"})
    List<Template> templates(HttpSession session, @PathVariable UUID id, @RequestParam String version) {
        return readTemplates(client(skill(user(session), id, version)));
    }

    @PostMapping(value = "/jobs", headers = "X-Workshop-Action=prepare-report-preview")
    @ResponseStatus(HttpStatus.ACCEPTED)
    Job create(HttpSession session, @RequestBody Create input) {
        long user = user(session);
        if (input.requestId() == null || !input.confirmed()) throw bad("请明确确认生成报告。");
        if (input.commandText() != null && input.commandText().length() > 200) throw bad("报告指令最多 200 字。");
        if (input.conversationId() != null) verifyConversation(user, input.conversationId());
        Stored existing = existing(user, input.requestId());
        if (existing != null) return replay(input, existing);
        Executable executable = skill(user, input.resourceId(), input.version());
        Skill skill = executable.skill();
        var mcp = client(executable);
        if (input.model() == null || !input.model().matches("[A-Za-z0-9_.:/-]{1,128}")) throw bad("请选择支持工具调用的聊天模型。");
        String traceId = "REPORT-" + UUID.randomUUID().toString().replace("-", "").toUpperCase(Locale.ROOT);
        String templateId = input.templateId();
        if (templateId == null || templateId.length() > 100) throw bad("请选择 Word 模板。");
        Template template = readTemplates(mcp).stream().filter(t -> t.id().equals(templateId)).findFirst()
                .orElseThrow(() -> bad("该模板已不可用，请重新选择。"));
        if (!template.contamination()) throw bad("请选择支持污染测试的 Word 模板。");
        Preview preview = readPreview(mcp, input.experimentCode());
        if (!preview.ready()) throw new ResponseStatusException(HttpStatus.CONFLICT,
                "阶段记录不完整，请到采集智能体补录或确认后重新检查。" + String.join("；", preview.issues()));
        if (!"ready".equals(preview.contamination().status())) throw new ResponseStatusException(HttpStatus.CONFLICT,
                String.join("；", preview.contamination().issues()));
        ObjectNode retryParameters = mapper.createObjectNode().put("templateId", templateId)
                .put("experimentName", preview.experimentName());
        if (input.commandText() != null && !input.commandText().isBlank())
            retryParameters.put("commandText", input.commandText());

        Claim claim = transaction.execute(tx -> {
            // Serialize retries (including first use without a conversation) without holding a lock during HTTP.
            jdbc.query("SELECT pg_advisory_xact_lock(?)", rs -> {}, input.requestId().getMostSignificantBits());
            Stored prior = existing(user, input.requestId());
            if (prior != null) return new Claim(prior, false);
            UUID conversation = input.conversationId();
            if (conversation == null) {
                conversation = UUID.randomUUID();
                String model = input.model();
                jdbc.update("INSERT INTO conversation(id,user_id,model_key,title,title_source) VALUES (?,?,?,?,'manual')",
                        conversation, user, model, "试验报告 · " + input.experimentCode().substring(0, Math.min(48, input.experimentCode().length())));
            } else {
                verifyConversation(user, conversation);
            }
            String resource = executable.direct() ? "m" : "r";
            String permission = executable.direct() ? REPORT_SERVICES : ELIGIBLE;
            int inserted = jdbc.update("""
                    INSERT INTO report_skill_job(id,user_id,conversation_id,resource_id,version,title,experiment_code,execution_mode,trace_id,
                        retry_parameters,report_mcp_id,report_mcp_url)
                    SELECT ?,?,?,%1$s.id,%1$s.version,?,?,'mcp',?,CAST(? AS jsonb),m.id,m.mcp_url
                    """.formatted(resource) + permission + " AND m.mcp_url=? AND " + resource + ".id=? AND " + resource + ".version=? ON CONFLICT (id) DO NOTHING",
                    input.requestId(), user, conversation, skill.title(), input.experimentCode(), traceId, retryParameters.toString(),
                    user, executable.url(), skill.id(), skill.version());
            if (inserted == 0) throw notFound();
            jdbc.update("""
                    UPDATE conversation SET updated_at=now(),
                        report_experiment_code=COALESCE(report_experiment_code,?),
                        report_mcp_id=CASE WHEN report_experiment_code IS NULL OR report_experiment_code=?
                            THEN COALESCE(report_mcp_id,?) ELSE report_mcp_id END
                    WHERE id=? AND user_id=?
                    """, input.experimentCode(), input.experimentCode(), executable.serviceId(), conversation, user);
            return new Claim(owned(user, input.requestId()), true);
        });
        if (!claim.created()) return replay(input, claim.stored());
        ObjectNode request = mapper.createObjectNode().put("experiment_code", input.experimentCode()).put("template_id", templateId)
                .put("include_preview", true);
        Set<String> review = reviewApproved(executable.serviceId(), executable.url(), ReportMcpClient.REVIEW_TOOLS)
                ? ReportMcpClient.REVIEW_TOOLS : Set.of();
        executor.submit(input.requestId(), traceId, executable.instructions(), input.model(), request, mcp.guarded(() -> {
            var current = skill(user, skill.id(), skill.version());
            if (!current.serviceId().equals(executable.serviceId()) || !current.url().equals(executable.url())) throw notFound();
            if (!review.isEmpty() && !reviewApproved(current.serviceId(), current.url(), review)) throw notFound();
        }), review);
        return owned(user, input.requestId()).job();
    }

    @GetMapping("/jobs/{id}/retry-draft")
    RetryDraft retryDraft(HttpSession session, @PathVariable UUID id) {
        long user = user(session);
        FailedReport failed = jdbc.query("SELECT j.resource_id,j.version,j.experiment_code,j.retry_parameters::text "
                + OWNED + " AND j.id=? AND j.status IN ('FAILED','PREVIEW_READY','NEEDS_REVIEW')", (rs,n) -> new FailedReport(
                rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4)),
                user, id).stream().findFirst().orElseThrow(ReportSkillController::notFound);
        var executable = skill(user, failed.resourceId(), failed.version());
        JsonNode parameters = failed.parameters() == null ? mapper.createObjectNode() : parseStoredJson(failed.parameters());
        return new RetryDraft(executable.skill(), failed.code(), parameters.path("templateId").textValue());
    }

    private JsonNode parseStoredJson(String json) {
        try { return mapper.readTree(json); }
        catch (com.fasterxml.jackson.core.JsonProcessingException ex) { throw new IllegalStateException("Invalid stored report JSON", ex); }
    }

    @GetMapping("/jobs/{id}/report-preview")
    ResponseEntity<JsonNode> reportPreview(HttpSession session, @PathVariable UUID id) {
        long user = user(session);
        JsonNode preview = jdbc.query("SELECT j.preview_content::text,j.preview_revision " + OWNED + " AND j.id=? AND j.preview_content IS NOT NULL",
                (rs, n) -> ((ObjectNode) parseStoredJson(rs.getString(1))).put("previewRevision", rs.getLong(2)), user, id)
                .stream().findFirst().orElseThrow(ReportSkillController::notFound);
        for (var section : preview.path("sections")) {
            if (section instanceof ObjectNode entry && ReportReview.isReadOnlyProse(entry.path("section_id").asText()))
                entry.remove(List.of("editable_field", "editable_text", "fixed_text"));
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(preview);
    }

    @PostMapping(value = "/jobs/{id}/report-preview", headers = "X-Workshop-Action=update-report-preview")
    Job editPreview(HttpSession session, @PathVariable UUID id, @RequestBody ReviewEdit edit) {
        long user = user(session);
        var stored = owned(user, id).job();
        if (ReportReview.isReadOnlyProse(edit.sectionId())) throw bad("概述和总结为只读内容。");
        var source = reviewSource(user, id);
        if (source == null || edit.revision() != stored.previewRevision()) throw previewConflict();
        var parameters = (ObjectNode) parseStoredJson(source.parameters());
        if (parameters.has("_task_id")) return editPreparation(user, id, stored, source, parameters, edit);
        if (!parameters.has("snapshot_version")) throw new ResponseStatusException(HttpStatus.CONFLICT, "当前报告服务只支持整份预览。");
        if (parameters.path("snapshot_version").asLong() != edit.revision()) throw previewConflict();
        var preview = parseStoredJson(source.preview());
        var section = findItem(preview.path("sections"), "section_id", edit.sectionId());
        var change = parameters.deepCopy().put("section_id", edit.sectionId());
        if (edit.anomalyId() == null) {
            if (!section.path("editable_text").isTextual()) throw bad("该小节没有可修改的文字。");
            change.put("text", reviewText(edit.text(), 4000));
        } else {
            var anomaly = findItem(preview.path("anomalies"), "anomaly_id", edit.anomalyId());
            if (!section.path("section_id").asText().equals(anomaly.path("section_id").asText())
                    || !"pending".equals(anomaly.path("status").asText())) throw bad("该条异常不在当前待核实小节中。");
            String value = reviewText(edit.actualValue(), 80);
            try {
                if (!value.matches("[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][+-]?[0-9]{1,3})?"))
                    throw new NumberFormatException();
                new BigDecimal(value);
            } catch (NumberFormatException ex) { throw bad("请输入有效指标值，例如 0.001 或 1e-3。"); }
            change.putObject("anomaly").put("anomaly_id", edit.anomalyId())
                    .put("explanation", reviewText(edit.explanation(), 2000)).put("actual_value", value)
                    .put("basis", reviewText(edit.basis(), 2000));
        }
        var mcp = guardedReviewClient(user, source, ReportMcpClient.REVIEW_TOOLS);
        if (claimReview(user, id, edit.revision(), "EDITING_PREVIEW", "SAVING_REVIEW", 75) == 0) throw previewConflict();
        try (var connection = mcp.open()) {
            var result = executor.callWithActivity(id, connection, "update_report_preview", change, 0);
            if (!result.path("ok").asBoolean() && "INVALID_INPUT".equals(result.path("error").path("code").asText())) {
                jdbc.update("""
                        UPDATE report_skill_job SET status='PREVIEW_READY',step='REVIEWING_REPORT',step_updated_at=now()
                        WHERE id=? AND status='EDITING_PREVIEW'
                        """, id);
            }
            var output = ReportMcpExecutor.checkedPreview(result, stored.traceId());
            var updated = ReportReview.read(output, mapper);
            ReportMcpExecutor.requireContamination(updated.content());
            if (!updated.reviewing() || updated.revision() <= edit.revision()
                    || !stored.experimentCode().equals(output.path("experiment_code").asText())) throw ReportMcpClient.invalid();
            var next = executor.reviewExportParameters(output, updated);
            if (jdbc.update("""
                    UPDATE report_skill_job SET status='PREVIEW_READY',step='REVIEWING_REPORT',preview_content=CAST(? AS jsonb),
                        export_parameters=CAST(? AS jsonb),preview_revision=?,preview_expires_at=now()+(? * interval '1 second'),
                        step_updated_at=now(),reason=null WHERE id=? AND status='EDITING_PREVIEW'
                    """, updated.content().toString(), next.toString(), updated.revision(), ReportMcpExecutor.previewTtl(output), id) == 0)
                throw previewConflict();
        } catch (RuntimeException ex) {
            jdbc.update("""
                    UPDATE report_skill_job SET status='FAILED',reason='无法确认修改结果，请重新生成预览。',export_parameters=null
                    WHERE id=? AND status='EDITING_PREVIEW'
                    """, id);
            throw ex;
        }
        return owned(user, id).job();
    }

    private Job editPreparation(long user, UUID id, Job stored, ExportSource source, ObjectNode parameters, ReviewEdit edit) {
        var preview = parseStoredJson(source.preview());
        var change = parameters.deepCopy();
        String taskId = change.remove("_task_id").asText();
        String command = "update_report_section";
        var section = findItem(preview.path("sections"), "section_id", edit.sectionId());
        if (edit.issueId() != null) {
            if (!"issues".equals(edit.sectionId())) throw bad("请选择要补充的问题。");
            findItem(preview.path("issues"), "issue_id", edit.issueId());
            change.put("section_id", "issues").putObject("changes").put("issue_id", edit.issueId())
                    .put("problem", reviewText(edit.problem(), 1000)).put("cause", reviewText(edit.cause(), 1000))
                    .put("countermeasure", reviewText(edit.countermeasure(), 1000));
        } else if (edit.anomalyId() != null) {
            var anomaly = findItem(preview.path("anomalies"), "anomaly_id", edit.anomalyId());
            if (!"vacuum".equals(edit.sectionId()) || !"pending".equals(anomaly.path("status").asText())
                    || !anomaly.path("blocks_export").asBoolean() || edit.disposition() == null
                    || !Set.of("real_exceedance", "invalid_record").contains(edit.disposition()))
                throw bad("请选择当前待核实异常和核实结果。");
            String value = reviewText(edit.actualValue(), 80);
            double pressure;
            try { pressure = new BigDecimal(value).doubleValue(); }
            catch (NumberFormatException ex) { throw bad("请输入有效的最大压力。"); }
            if (!Double.isFinite(pressure) || pressure <= 0) throw bad("最大压力必须为正数。");
            command = "review_report_anomaly";
            change.put("anomaly_id", edit.anomalyId()).put("disposition", edit.disposition()).put("actual_value_pa", pressure)
                    .put("explanation", reviewText(edit.explanation(), 2000)).put("basis", reviewText(edit.basis(), 2000));
        } else {
            if (!section.path("editable_text").isTextual()) throw bad("此小节不可编辑。");
            var changes = change.put("section_id", edit.sectionId()).putObject("changes");
            if ("text".equals(section.path("editable_field").asText())) {
                changes.put("text", reviewText(edit.text(), 4000));
            } else {
                String notes = edit.text();
                if (notes == null || notes.length() > 2000) throw bad("备注最多2000字。");
                changes.put("notes", notes.isBlank() ? "" : reviewText(notes, 2000));
            }
        }
        var mcp = guardedReviewClient(user, source, Set.of());
        if (claimReview(user, id, edit.revision(), "EDITING_PREVIEW", "SAVING_REVIEW", 75) == 0) throw previewConflict();
        try (var connection = mcp.open()) {
            var response = executor.callWithActivity(id, connection, command, change, 0);
            if (!response.path("ok").asBoolean() && Set.of("INVALID_SECTION_EDIT", "INVALID_ANOMALY_REVIEW")
                    .contains(response.path("error").path("code").asText())) {
                jdbc.update("""
                        UPDATE report_skill_job SET status=?,step=?,step_updated_at=now()
                        WHERE id=? AND status='EDITING_PREVIEW'
                        """, stored.status(), ReportMcpExecutor.preparationStep(stored.status()), id);
            }
            var revision = ReportMcpExecutor.checkedPreview(response, stored.traceId());
            var latest = executor.readPreparation(connection, taskId, stored.traceId());
            int version = ReportMcpExecutor.preparationVersion(latest);
            if (version <= parameters.path("version").asInt() || version < ReportMcpExecutor.preparationVersion(revision)
                    || !parameters.path("snapshot_id").asText().equals(latest.path("snapshot_id").asText())) throw ReportMcpClient.invalid();
            var content = ReportReview.preparationContent(latest, mapper);
            ReportMcpExecutor.requireContamination(content);
            String status = ReportMcpExecutor.preparationStatus(content);
            parameters.put("version", version);
            if (jdbc.update("""
                    UPDATE report_skill_job SET status=?,step=?,preview_content=CAST(? AS jsonb),export_parameters=CAST(? AS jsonb),
                        preview_revision=preview_revision+1,step_updated_at=now(),reason=null WHERE id=? AND status='EDITING_PREVIEW'
                    """, status, ReportMcpExecutor.preparationStep(status), content.toString(), parameters.toString(), id) == 0) throw previewConflict();
        } catch (RuntimeException ex) {
            jdbc.update("""
                    UPDATE report_skill_job SET status='FAILED',reason='无法确认修改结果，请重新生成预览。',export_parameters=null
                    WHERE id=? AND status='EDITING_PREVIEW'
                    """, id);
            throw ex;
        }
        return owned(user, id).job();
    }

    private static JsonNode findItem(JsonNode items, String key, String value) {
        for (JsonNode item : items) if (Objects.equals(value, item.path(key).textValue())) return item;
        throw bad("该小节或异常已变更，请重新打开预览。");
    }

    private static String reviewText(String text, int max) {
        if (text == null || text.isBlank() || text.length() > max || text.matches("(?s).*[\\p{Cntrl}&&[^\\r\\n\\t]].*"))
            throw bad("请核对填写内容和长度。");
        return text.strip();
    }

    private static ResponseStatusException previewConflict() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "当前预览已变更、正在保存或已过期，请刷新后核对。");
    }

    @PostMapping(value = "/jobs/{id}/export", headers = "X-Workshop-Action=export-report")
    @ResponseStatus(HttpStatus.ACCEPTED)
    Job export(HttpSession session, @PathVariable UUID id, @RequestParam(required = false) Long revision) {
        long user = user(session);
        Stored stored = owned(user, id);
        if (Set.of("EXPORT_QUEUED", "COMPLETED").contains(stored.job().status())) return stored.job();
        var source = reviewSource(user, id);
        if (source == null) {
            var current = owned(user, id).job();
            if (("RUNNING".equals(current.status()) && current.progress() >= 80) || "EXPORT_QUEUED".equals(current.status())
                    || "COMPLETED".equals(current.status())) return current;
            throw new ResponseStatusException(HttpStatus.CONFLICT, "请先生成有效的报告预览。预览过期后，请重新生成。");
        }
        var parameters = (ObjectNode) parseStoredJson(source.parameters());
        boolean published = parameters.has("_task_id");
        boolean review = published || parameters.has("snapshot_version");
        if (review && (!Objects.equals(revision, stored.job().previewRevision())
                || (!published && parameters.path("snapshot_version").asLong() != stored.job().previewRevision()))) throw previewConflict();
        if (review && !parseStoredJson(source.preview()).path("exportReady").asBoolean())
            throw new ResponseStatusException(HttpStatus.CONFLICT, "请完成异常补录，待报告服务重新判定后再导出。");
        var mcp = guardedReviewClient(user, source, review && !published ? ReportMcpClient.REVIEW_TOOLS : Set.of());
        int claimed = claimReview(user, id, stored.job().previewRevision(), "EXPORT_QUEUED", "EXPORT_QUEUED", 79);
        if (claimed == 1) executor.submitExport(id, stored.job().traceId(), parameters, mcp);
        expireSubmissions(user);
        var current = owned(user, id).job();
        if (claimed == 0 && !Set.of("EXPORT_QUEUED", "COMPLETED").contains(current.status())
                && !("RUNNING".equals(current.status()) && current.progress() >= 80)) throw previewConflict();
        return current;
    }

    private ExportSource reviewSource(long user, UUID id) {
        return jdbc.query("""
                SELECT j.resource_id,j.version,j.report_mcp_id,j.report_mcp_url,j.export_parameters::text,j.preview_content::text
                """ + OWNED + " AND j.id=? AND j.status IN ('PREVIEW_READY','NEEDS_REVIEW') AND j.preview_expires_at>now()",
                (rs, n) -> new ExportSource(rs.getObject(1, UUID.class), rs.getString(2), rs.getObject(3, UUID.class),
                        rs.getString(4), rs.getString(5), rs.getString(6)), user, id).stream().findFirst().orElse(null);
    }

    private boolean reviewApproved(UUID serviceId, String url, Set<String> approvedTools) {
        var tools = mapper.createArrayNode();
        approvedTools.forEach(tools::add);
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM workshop_chat_mcp_approval
                    WHERE resource_id=? AND approved_url=? AND workflow_tools @> CAST(? AS jsonb))
                """, Boolean.class, serviceId, url, tools.toString()));
    }

    private ReportMcpClient guardedReviewClient(long user, ExportSource source, Set<String> review) {
        Runnable guard = () -> {
            var current = skill(user, source.resourceId(), source.version());
            if (!current.serviceId().equals(source.serviceId()) || !current.url().equals(source.url())) throw notFound();
            if (!review.isEmpty() && !reviewApproved(source.serviceId(), source.url(), review)) throw notFound();
        };
        guard.run();
        return registry.client(source.serviceId(), source.url()).guarded(guard);
    }

    private int claimReview(long user, UUID id, long revision, String status, String step, int progress) {
        return jdbc.update("""
                UPDATE report_skill_job j SET status=?,step=?,progress=?,step_updated_at=now(),reason=null
                FROM conversation c
                WHERE j.id=? AND j.user_id=? AND (j.status='PREVIEW_READY' OR (j.status='NEEDS_REVIEW' AND ?='EDITING_PREVIEW'))
                  AND j.preview_expires_at>now()
                  AND j.preview_revision=?
                  AND c.id=j.conversation_id AND c.user_id=j.user_id AND c.deleted_at IS NULL
                """, status, step, progress, id, user, status, revision);
    }

    @GetMapping("/jobs")
    List<Job> jobs(HttpSession session, @RequestParam UUID conversationId) {
        long user = user(session);
        verifyConversation(user, conversationId);
        expireSubmissions(user);
        return jdbc.query("SELECT j.id,j.conversation_id,j.title,j.experiment_code,j.status,j.step,j.progress,j.trace_id,j.reason,j.created_at,j.upstream_id,j.execution_mode,j.preview_revision,j.activity,j.retry_parameters->>'commandText' AS command_text " + OWNED + " AND j.conversation_id=? ORDER BY j.created_at", (rs, n) -> stored(rs).job(), user, conversationId);
    }

    @GetMapping("/jobs/{id}")
    Job status(HttpSession session, @PathVariable UUID id) {
        long user = user(session);
        expireSubmissions(user);
        Stored stored = owned(user, id);
        if ("mcp".equals(stored.mode()) || stored.upstreamId() == null || Set.of("COMPLETED", "FAILED").contains(stored.job().status())) return stored.job();
        JsonNode response = service.get("/api/report/jobs/" + stored.upstreamId());
        String status = text(response, "status", 32);
        String step = text(response, "current_step", 40);
        int progress = Math.clamp(response.path("progress").asInt(), 0, 100);
        if (!STEPS.contains(step)) step = null;
        if (!Set.of("FAILED", "COMPLETED", "CREATED", "RUNNING").contains(status)) throw ReportServiceClient.unavailable();
        String reason = "FAILED".equals(status) ? failure(response, stored.job(), progress) : null;
        jdbc.update("""
                UPDATE report_skill_job SET status=?,step=?,progress=?,trace_id=COALESCE(?,trace_id),reason=?
                WHERE id=? AND status NOT IN ('COMPLETED','FAILED') AND (progress<=? OR ?='FAILED')
                """, status, step, progress, trace(response), reason, id, progress, status);
        return owned(user, id).job();
    }

    @GetMapping("/jobs/{id}/download")
    ResponseEntity<byte[]> download(HttpSession session, @PathVariable UUID id) {
        long user = user(session);
        Stored job = owned(user, id);
        if (!"COMPLETED".equals(job.job().status())) throw notFound();
        String experimentName = jdbc.query("""
                SELECT COALESCE(NULLIF(j.retry_parameters->>'experimentName',''),
                    CASE WHEN c.report_experiment_code=j.experiment_code THEN NULLIF(c.report_experiment_name,'') END,
                    j.experiment_code)
                """ + OWNED + " AND j.id=?", (rs,n) -> rs.getString(1), user, id)
                .stream().findFirst().orElseThrow(ReportSkillController::notFound);
        byte[] bytes;
        if ("mcp".equals(job.mode())) {
            bytes = jdbc.query("SELECT j.word_bytes " + OWNED + " AND j.id=?",
                    (rs, n) -> rs.getBytes(1), user, id).stream().filter(Objects::nonNull).findFirst().orElseThrow(ReportSkillController::notFound);
        } else {
            if (job.upstreamId() == null) throw notFound();
            bytes = service.download(job.upstreamId());
        }
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(WORD)).cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename(downloadFilename(experimentName, job.job().experimentCode()), StandardCharsets.UTF_8).build().toString())
                .header("X-Content-Type-Options", "nosniff").body(bytes);
    }

    private static String downloadFilename(String name, String experimentCode) {
        String safe = safeFilenamePart(name);
        if (safe.isBlank()) safe = safeFilenamePart(experimentCode);
        String suffix = "试验运行报告.docx";
        int maxBytes = 255 - suffix.getBytes(StandardCharsets.UTF_8).length;
        while (safe.getBytes(StandardCharsets.UTF_8).length > maxBytes)
            safe = safe.substring(0, safe.offsetByCodePoints(safe.length(), -1));
        return safe + suffix;
    }

    private static String safeFilenamePart(String value) {
        return value.replaceAll("[\\p{Cntrl}\\p{Cf}<>:\"/\\\\|?*]", "_").strip();
    }

    private Executable skill(long user, UUID id, String version) {
        if (id == null || version == null || version.length() > 40) throw notFound();
        var direct = jdbc.query("SELECT m.mcp_url " + REPORT_SERVICES + " AND m.id=? AND m.version=?",
                (rs,n) -> new Executable(new Skill(id, "试验报告助手", version), REPORT_INSTRUCTIONS, true, id, rs.getString("mcp_url")),
                user, id, version).stream().filter(x -> registry.allows(x.serviceId(), x.url())).findFirst();
        if (direct.isPresent()) return direct.get();
        return jdbc.query("SELECT r.title,r.skill_zip,m.id AS mcp_id,m.mcp_url " + ELIGIBLE + " AND r.id=? AND r.version=?", (rs,n) ->
                new Executable(new Skill(id, rs.getString("title"), version), SkillArchive.read(rs.getBytes("skill_zip")).instructions(), false,
                        rs.getObject("mcp_id", UUID.class), rs.getString("mcp_url")), user, id, version).stream()
                .filter(x -> registry.allows(x.serviceId(), x.url())).findFirst()
                .orElseThrow(ReportSkillController::notFound);
    }

    private ReportMcpClient client(Executable executable) {
        return registry.client(executable.serviceId(), executable.url());
    }

    private void verifyConversation(long user, UUID id) {
        if (jdbc.queryForList("SELECT 1 FROM conversation c JOIN app_user u ON u.id=c.user_id AND u.status=1 WHERE c.id=? AND c.user_id=? AND c.deleted_at IS NULL",
                Integer.class, id, user).isEmpty()) throw notFound();
    }

    private Stored existing(long user, UUID id) {
        return jdbc.query("SELECT j.id,j.conversation_id,j.title,j.experiment_code,j.status,j.step,j.progress,j.trace_id,j.reason,j.created_at,j.upstream_id,j.execution_mode,j.preview_revision,j.activity,j.retry_parameters->>'commandText' AS command_text " + OWNED + " AND j.id=?", (rs, n) -> stored(rs), user, id).stream().findFirst().orElse(null);
    }

    private Stored owned(long user, UUID id) {
        Stored result = existing(user, id);
        if (result == null) throw notFound();
        return result;
    }

    private static Job replay(Create input, Stored result) {
        if (input.conversationId() != null && !input.conversationId().equals(result.job().conversationId())) throw notFound();
        return result.job();
    }

    private Stored stored(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new Stored(new Job(rs.getObject("id", UUID.class), rs.getObject("conversation_id", UUID.class), rs.getString("title"),
                rs.getString("experiment_code"), rs.getString("status"), rs.getString("step"), rs.getInt("progress"),
                rs.getString("trace_id"), rs.getString("reason"), rs.getObject("created_at", OffsetDateTime.class),
                rs.getLong("preview_revision"), parseStoredJson(rs.getString("activity")), rs.getString("command_text")),
                rs.getString("upstream_id"), rs.getString("execution_mode"));
    }

    private void expireSubmissions(long user) {
        jdbc.update("UPDATE report_skill_job SET status='FAILED',reason=?,export_parameters=null WHERE user_id=? AND ((execution_mode='http' AND status='SUBMITTING' AND created_at<now()-interval '2 minutes') OR (execution_mode='mcp' AND ((status='SUBMITTING' AND created_at<now()-interval '1 hour') OR (status IN ('RUNNING','EXPORT_QUEUED','EDITING_PREVIEW') AND step_updated_at<now()-interval '3 minutes'))))",
                "未能确认任务是否提交，请联系维护人员核对后再试。", user);
        jdbc.update("""
                UPDATE report_skill_job SET status='FAILED',reason='报告预览已过期，请重新生成预览。',export_parameters=null
                WHERE user_id=? AND status IN ('PREVIEW_READY','NEEDS_REVIEW') AND preview_expires_at<=now()
                """, user);
    }

    private JsonNode dataArray(ReportMcpClient mcp, String tool) {
        try (var session = mcp.open()) {
            var result = session.call(tool, mapper.createObjectNode());
            if (!result.path("ok").asBoolean() || !result.path("data").isArray()) throw ReportMcpClient.invalid();
            return result.path("data");
        }
    }

    private List<Template> readTemplates(ReportMcpClient mcp) {
        var templates = new ArrayList<Template>();
        for (JsonNode item : dataArray(mcp, "list_report_templates")) {
            String id = text(item, "id", 100);
            if (item.path("id").isTextual() && item.path("id").asText().equals(id))
                templates.add(new Template(id, text(item, "name", 240), item.path("supports_contamination").asBoolean()));
        }
        return templates;
    }

    private Preview readPreview(ReportMcpClient mcp, String code) {
        if (code == null || code.isBlank() || code.length() > 160 || code.matches(".*[/\\\\?#%\\p{Cntrl}].*") || code.equals(".") || code.equals("..")) {
            throw bad("请选择有效的试验编号。");
        }
        JsonNode context;
        try (var session = mcp.open()) {
            var response = session.call("get_experiment_context", mapper.createObjectNode().put("experiment_code", code));
            if (!response.path("ok").asBoolean()) {
                if ("INVALID_EXPERIMENT".equals(response.path("error").path("code").asText())) throw bad("该试验不可用，请重新选择。");
                throw ReportMcpClient.invalid();
            }
            context = response.path("data");
        }
        JsonNode stages = context.path("stages");
        JsonNode readiness = context.path("stage_readiness");
        if (!stages.isArray() || !readiness.path("ready").isBoolean()
                || !code.equals(context.path("experiment").path("code").asText())) throw ReportMcpClient.invalid();
        var rows = new ArrayList<Stage>();
        stages.forEach(item -> rows.add(new Stage(text(item,"name",150), text(item,"code",60), item.path("occurrence").asInt(1),
                text(item,"started_at",50), text(item,"ended_at",50))));
        var issues = new ArrayList<String>();
        for (JsonNode issue : readiness.path("issues")) {
            String value = clean(issue.asText(), 300);
            if (!value.isBlank()) issues.add(value);
        }
        boolean stageReady = readiness.path("ready").asBoolean();
        if (!stageReady && issues.isEmpty()) issues.add("报告服务未确认阶段齐全。");
        return new Preview(rows, stageReady && issues.isEmpty(), issues, text(context.path("experiment"), "name", 240),
                contaminationReadiness(context.path("contamination_readiness")));
    }

    private static ContaminationReadiness contaminationReadiness(JsonNode readiness) {
        if (!readiness.path("ready").isBoolean())
            return new ContaminationReadiness("unavailable", null, List.of("当前报告服务尚未提供污染测试记录查询，请联系维护人员。"));
        String provider = readiness.path("provider").asText();
        if (!Set.of("internal", "product").contains(provider)) provider = null;
        var issues = new ArrayList<String>();
        for (var issue : readiness.path("issues")) {
            String message = clean(issue.asText(), 300);
            if (!message.isBlank()) issues.add(message);
            if (issues.size() == 20) break;
        }
        if (readiness.path("ready").asBoolean() && provider != null && issues.isEmpty())
            return new ContaminationReadiness("ready", provider, List.of());
        if (issues.isEmpty()) issues.add("污染测试记录未确认。");
        issues.add("请在采集智能体补录并确认污染测试记录后重新检查。");
        return new ContaminationReadiness("missing", provider, List.copyOf(issues));
    }

    private static String failure(JsonNode response, Job job, int progress) {
        String error = response.path("error").asText("");
        if (error.startsWith("阶段记录不完整") || progress <= 20) return "请到采集智能体核对阶段、试验时间和关键测点后重新生成。";
        if (progress >= 90 || "RENDERING_DOCUMENT".equals(job.step())) return "请联系维护人员检查 Word 模板与报告文件存储。";
        return "请联系维护人员按追踪编号检查报告处理步骤后重试。";
    }

    private static long user(HttpSession session) {
        if (session.getAttribute(UserSession.USER_ID_KEY) instanceof Number id) return id.longValue();
        throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
    }

    private static String trace(JsonNode node) {
        String value = text(node,"trace_id",80);
        return value.matches("[A-Za-z0-9_-]{1,80}") ? value : null;
    }

    private static String text(JsonNode node, String key, int limit) { return clean(node.path(key).asText(""), limit); }
    private static String clean(String value, int limit) {
        String text = value.replaceAll("[\\p{Cntrl}]", " ").strip();
        return text.length() > limit ? text.substring(0, limit) : text;
    }
    private static ResponseStatusException bad(String reason) { return new ResponseStatusException(HttpStatus.BAD_REQUEST, reason); }
    private static ResponseStatusException notFound() { return new ResponseStatusException(HttpStatus.NOT_FOUND, "该会话、任务或 Skill 版本不可用。"); }
}
