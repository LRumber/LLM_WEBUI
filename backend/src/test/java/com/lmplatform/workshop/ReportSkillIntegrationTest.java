package com.lmplatform.workshop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.lmplatform.auth.config.UserAuthenticationInterceptor;
import com.lmplatform.auth.web.UserSession;
import com.lmplatform.chat.config.AiServiceProperties;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;

@EnabledIfEnvironmentVariable(named = "CREDIT_TEST_DB_URL", matches = ".+")
class ReportSkillIntegrationTest {
    private static final String BASE = "/api/report-skill";
    private static final String WORKSHOP = "/api/workshop/";
    private static final String UPSTREAM = "0123456789abcdef0123456789abcdef";
    private static final String SNAPSHOT = "a".repeat(64);
    private static final String ARTIFACT = "b".repeat(64);
    private static final String TRACE = "REPORT-MCP-SNAPSHOT";
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void publishesEnablesValidatesGeneratesRestoresAndDownloadsOnlyForOwner() throws Exception {
        String url = System.getenv("CREDIT_TEST_DB_URL");
        String username = System.getenv("CREDIT_TEST_DB_USER");
        String password = System.getenv("CREDIT_TEST_DB_PASSWORD");
        var adminDb = new JdbcTemplate(new DriverManagerDataSource(url, username, password));
        String schema = "report_skill_test_" + UUID.randomUUID().toString().replace("-", "");
        byte[] word = word();
        AtomicInteger modelCalls = new AtomicInteger();
        AtomicInteger renders = new AtomicInteger();
        AtomicInteger chunks = new AtomicInteger();
        AtomicInteger oldDownloads = new AtomicInteger();
        AtomicInteger reviewRevision = new AtomicInteger(1);
        AtomicInteger preparationVersion = new AtomicInteger(1);
        AtomicInteger preparationReads = new AtomicInteger();
        var received = new AtomicReference<JsonNode>();
        var state = new AtomicReference<>("RUNNING");
        var allowRender = new CountDownLatch(1);
        HttpServer mock = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var mockWorkers = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor();
        mock.setExecutor(mockWorkers);
        mock.createContext("/compat/api/report/jobs/" + UPSTREAM + "/download", exchange -> {
            oldDownloads.incrementAndGet();
            exchange.sendResponseHeaders(200, word.length);
            try (var body = exchange.getResponseBody()) { body.write(word); }
        });
        mock.createContext("/mcp", exchange -> {
            if ("DELETE".equals(exchange.getRequestMethod())) { exchange.sendResponseHeaders(204, -1); exchange.close(); return; }
            var request = JSON.readTree(exchange.getRequestBody());
            var result = JSON.createObjectNode();
            switch (request.path("method").asText()) {
                case "initialize" -> {
                    result.put("protocolVersion", "2025-06-18").putObject("capabilities").putObject("tools");
                    exchange.getResponseHeaders().set("Mcp-Session-Id", "mock-session");
                }
                case "notifications/initialized" -> { exchange.sendResponseHeaders(202, -1); exchange.close(); return; }
                case "tools/list" -> java.util.stream.Stream.concat(ReportMcpClient.REQUIRED.stream(),
                            switch (state.get()) {
                                case "REVIEW" -> ReportMcpClient.REVIEW_TOOLS.stream();
                                case "PUBLISHED" -> ReportMcpClient.PREPARATION_TOOLS.stream();
                                default -> java.util.stream.Stream.empty();
                            })
                        .filter(name -> !state.get().equals("MISSING_TOOL") || !name.equals("render_report_document"))
                        .forEach(name -> {
                            var toolSchema = result.withArray("tools").addObject().put("name", name).putObject("inputSchema").put("type","object");
                            if ("analyze_device".equals(name)) {
                                var fields = toolSchema.putObject("properties");
                                fields.putObject("experiment_code").put("type","string");
                                fields.putObject("kind").put("type","string").putArray("enum").add("vacuum");
                                toolSchema.putArray("required").add("experiment_code").add("kind");
                            }
                        });
                case "tools/call" -> {
                    var params = request.path("params");
                    var args = params.path("arguments");
                    var output = result.putObject("structuredContent").put("ok", true);
                    switch (params.path("name").asText()) {
                        case "start_report_preparation" -> {
                            assertThat(args.fieldNames()).toIterable().containsExactlyInAnyOrder("experiment_code", "template_id");
                            output.put("trace_id", TRACE).putObject("data").put("task_id", ARTIFACT);
                        }
                        case "get_report_preparation" -> {
                            assertThat(args.path("task_id").asText()).isEqualTo(ARTIFACT);
                            preparationReads.incrementAndGet();
                            output.put("trace_id", TRACE).set("data", preparationState(preparationVersion.get()));
                        }
                        case "update_report_section" -> {
                            assertThat(args.path("snapshot_id").asText()).isEqualTo(SNAPSHOT);
                            assertThat(args.path("version").asInt()).isEqualTo(preparationVersion.get());
                            if (preparationVersion.get() == 1) {
                                assertThat(args.path("section_id").asText()).isEqualTo("cryo");
                                assertThat(args.path("changes").path("notes").asText()).isEqualTo("人工备注");
                            } else if (preparationVersion.get() == 2) {
                                assertThat(args.path("section_id").asText()).isEqualTo("issues");
                                assertThat(args.path("changes").path("issue_id").asText()).isEqualTo("vacuum");
                                assertThat(args.path("changes").path("countermeasure").asText()).isEqualTo("已检查真空管路");
                            } else {
                                assertThat(args.path("section_id").asText()).isEqualTo("vacuum");
                                assertThat(args.path("changes").fieldNames()).toIterable().containsExactly("text");
                                assertThat(args.path("changes").path("text").asText()).isEqualTo("人工改写的真空度正文。");
                            }
                            output.put("trace_id", TRACE).putObject("data").put("version", preparationVersion.incrementAndGet());
                        }
                        case "start_report_preview" -> {
                            assertThat(args.path("experiment_code").asText()).isEqualTo("GOOD");
                            assertThat(args.has("contamination")).isFalse();
                            assertThat(args.path("request_id").asText()).isNotBlank();
                            output.put("trace_id", TRACE).putObject("data").put("preview_id", SNAPSHOT);
                        }
                        case "get_report_preview" -> {
                            assertThat(args.path("preview_id").asText()).isEqualTo(SNAPSHOT);
                            output.put("trace_id", TRACE).set("data", reviewState(reviewRevision.get()));
                        }
                        case "update_report_preview" -> {
                            assertThat(args.path("snapshot_version").asInt()).isEqualTo(reviewRevision.get());
                            assertThat(args.path("snapshot_id").asText()).isEqualTo(SNAPSHOT);
                            if (reviewRevision.get() == 2) {
                                assertThat(args.path("section_id").asText()).isEqualTo("vacuum");
                                assertThat(args.path("text").asText()).isEqualTo("真空度说明已修订");
                            } else {
                                assertThat(args.path("section_id").asText()).isEqualTo("vacuum");
                                assertThat(args.path("anomaly").path("actual_value").asText()).isEqualTo("1e-3");
                            }
                            output.put("trace_id", TRACE).set("data", reviewState(reviewRevision.incrementAndGet()));
                        }
                        case "list_experiments" -> output.putArray("data").addObject().put("code", "GOOD").put("name","完整试验");
                        case "list_report_templates" -> output.putArray("data").addObject().put("id", "").put("name", "内置基础报告")
                                .put("supports_contamination", true);
                        case "get_experiment_context" -> {
                            if (args.size() != 1) throw new AssertionError("Legacy preview arguments");
                            String code = args.path("experiment_code").asText();
                            var context = output.putObject("data");
                            context.putObject("experiment").put("code", code).put("name", "完整试验/光校");
                            context.putArray("stages").addObject().put("name", "开盖").put("code", "OPEN_LID")
                                    .put("started_at", "2026-11-20 10:00:00").put("ended_at", "2026-11-20 10:05:00");
                            var readiness = context.putObject("stage_readiness").put("ready", "GOOD".equals(code));
                            if (!"GOOD".equals(code)) readiness.putArray("issues").add("缺少阶段：开盖");
                            if (!state.get().equals("OLD_CONTAMINATION")) {
                                var pollution = context.putObject("contamination_readiness")
                                        .put("provider", state.get().equals("REVIEW") ? "product" : "internal")
                                        .put("ready", !state.get().equals("MISSING_CONTAMINATION"));
                                if (state.get().equals("MISSING_CONTAMINATION")) pollution.putArray("issues").add("缺少污染测试照片");
                            }
                        }
                        case "analyze_device" -> {
                            if (!"GOOD".equals(args.path("experiment_code").asText()) || !"vacuum".equals(args.path("kind").asText()))
                                throw new AssertionError("unexpected analysis arguments");
                            output.putObject("data").putObject("metrics").put("min", 1).put("mean", 2).put("max", 4).put("unit", "Pa");
                        }
                        case "prepare_report" -> {
                            if (args.size() != 3 || args.has("contamination") || !args.path("include_preview").asBoolean()
                                    || !"GOOD".equals(args.path("experiment_code").asText()) || !"".equals(args.path("template_id").asText("missing")))
                                throw new AssertionError("Confirmation parameters changed");
                            if (state.get().equals("TIMEOUT") || state.get().equals("SLOW_PREPARE")) {
                                try { Thread.sleep(state.get().equals("TIMEOUT") ? 4700 : 2500); }
                                catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
                            }
                            received.set(args);
                            output.put("trace_id", TRACE);
                            var snapshot = output.putObject("data").put("snapshot_id", SNAPSHOT).put("expires_in", 1800);
                            if (state.get().endsWith("PLACEHOLDER_TEXT")) snapshot.put("narrative_placeholder_version", 1);
                            snapshot.putObject("experiment").put("code", "GOOD");
                            snapshot.putObject("analyses").putObject("vacuum").putObject("metrics").put("max", 42);
                            snapshot.putArray("compliance").addObject().put("key", "vacuum").put("passed", true);
                            var preview = snapshot.putObject("preview").put("title", "完整试验");
                            preview.putObject("narrative").put("overview", "已校验的试验概述").put("conclusion", "符合要求")
                                    .putObject("device_summaries").put("vacuum", "真空度记录");
                            preview.putArray("stages").addArray().add("开盖").add("2026-11-19").add("2026-11-20");
                            preview.putArray("compliance").addObject().put("符合性", "符合");
                            var pollution = preview.putObject("contamination").put("provider", "internal").put("conclusion", "污染测试记录已核对。");
                            pollution.putArray("measurements").addObject().put("label", "第一次降温");
                            pollution.putArray("images").addObject().put("media_type", "image/png")
                                    .put("content_base64", "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+/l8sAAAAASUVORK5CYII=");
                            preview.putObject("charts").putObject("vacuum").put("message", "未生成曲线");
                        }
                        case "render_report_document" -> {
                            if (state.get().equals("PUBLISHED")) {
                                assertThat(args.path("version").asInt()).isEqualTo(4);
                                assertThat(args.has("_task_id")).isFalse();
                                renders.incrementAndGet();
                                output.put("trace_id", TRACE).putObject("data").put("artifact_id", ARTIFACT)
                                        .put("media_type", "application/vnd.openxmlformats-officedocument.wordprocessingml.document").put("size_bytes", word.length);
                                break;
                            }
                            if (state.get().equals("REVIEW")) {
                                assertThat(args.path("snapshot_version").asInt()).isEqualTo(4);
                                assertThat(args.path("snapshot_id").asText()).isEqualTo(SNAPSHOT);
                                renders.incrementAndGet();
                                output.put("trace_id", TRACE).putObject("data").put("artifact_id", ARTIFACT)
                                        .put("media_type", "application/vnd.openxmlformats-officedocument.wordprocessingml.document").put("size_bytes", word.length);
                                break;
                            }
                            if (args.size() != 3 || !SNAPSHOT.equals(args.path("snapshot_id").asText())
                                    || args.path("device_summaries").size() != 4) throw new AssertionError("Invalid rendering arguments");
                            if (state.get().equals("BAD_PROSE")) {
                                assertThat(args.path("overview").asText()).isEqualTo("本报告总结本次试验的环境设备运行情况。");
                                assertThat(args.path("device_summaries").path("vacuum").asText()).isEqualTo("设备统计见正文");
                            }
                            if (state.get().endsWith("PLACEHOLDER_TEXT")) {
                                assertThat(args.path("overview").asText()).contains("{{开始日期}}", "{{试验名称}}").doesNotContain("{{虚构字段}}");
                                var devices = args.path("device_summaries");
                                assertThat(devices.path("vacuum").asText()).isEqualTo("{{真空度统计时段}}，真空度最高记录值为 {{真空度最大值}} Pa。");
                                assertThat(devices.path("cryo").asText()).contains("{{热沉最高温度}}");
                                assertThat(devices.path("turntable").asText()).contains("{{转台最低温度}}", "{{转台最高温度}}");
                                assertThat(devices.path("collimator").asText()).contains("{{光管最低温度}}", "{{光管最高温度}}");
                            } else {
                                assertThat(args.toString()).doesNotContain("{{");
                            }
                            renders.incrementAndGet();
                            try { allowRender.await(5, TimeUnit.SECONDS); } catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
                            output.put("trace_id", TRACE).putObject("data").put("artifact_id", ARTIFACT)
                                    .put("media_type", "application/vnd.openxmlformats-officedocument.wordprocessingml.document").put("size_bytes", word.length);
                        }
                        case "read_report_artifact" -> {
                            if (!ARTIFACT.equals(args.path("artifact_id").asText()) || args.size() != 2) throw new AssertionError();
                            chunks.incrementAndGet();
                            int offset = args.path("offset").asInt();
                            int endOffset = Math.min(word.length, offset + 65536);
                            var part = output.putObject("data").put("offset", offset).put("total_bytes", word.length)
                                    .put("content_base64", Base64.getEncoder().encodeToString(java.util.Arrays.copyOfRange(word, offset, endOffset)));
                            if (endOffset == word.length) part.putNull("next_offset");
                            else part.put("next_offset", state.get().equals("BAD_OFFSET") ? offset : endOffset);
                        }
                        default -> throw new AssertionError();
                    }
                }
                default -> throw new AssertionError();
            }
            var envelope = JSON.createObjectNode().put("jsonrpc","2.0").put("id",request.path("id").asInt()).set("result", result);
            if (request.path("method").asText().equals("tools/call")) {
                byte[] body = ("event: message\ndata: " + envelope + "\n\n").getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                exchange.sendResponseHeaders(200, body.length);
                try (var stream = exchange.getResponseBody()) { stream.write(body); }
            } else send(exchange, 200, envelope.toString());
        });
        mock.createContext("/v1/chat/completions", exchange -> {
            assertThat(exchange.getRequestHeaders().getFirst("Upgrade")).isNull();
            assertThat(exchange.getRequestHeaders().getFirst("HTTP2-Settings")).isNull();
            var request = JSON.readTree(exchange.getRequestBody());
            if (!request.has("tools")) {
                if (!request.path("messages").toString().contains("stored_by_platform")) throw new AssertionError();
                send(exchange, 200, "{\"choices\":[{\"message\":{\"content\":\"Done\"}}]}");
                return;
            }
            if (request.path("messages").toString().contains("设备统计值不是时序曲线")) {
                var names = new java.util.HashSet<String>();
                for (var tool : request.path("tools")) names.add(tool.path("function").path("name").asText());
                if (request.path("messages").toString().contains("当前已选定试验")) {
                    assertThat(names).containsExactlyInAnyOrder("get_experiment_context","check_report_data_quality","analyze_device","list_report_templates");
                } else {
                    assertThat(names).containsExactlyInAnyOrder("list_experiments","get_experiment_context","check_report_data_quality","analyze_device","list_report_templates");
                }
                if (request.path("messages").toString().contains("追问这次试验")) {
                    String context = request.path("messages").toString();
                    assertThat(context).contains("当前对话关联的报告任务", "GOOD", "COMPLETED");
                }
                var result = JSON.createObjectNode();
                var message = result.putArray("choices").addObject().putObject("message");
                if (request.path("messages").toString().contains("structuredContent")) message.put("content","真空度统计见下图。");
                else message.putArray("tool_calls").addObject().put("id","analysis_1").put("type","function")
                        .putObject("function").put("name","analyze_device").put("arguments","{\"experiment_code\":\"GOOD\",\"kind\":\"vacuum\"}");
                send(exchange,200,result.toString());
                return;
            }
            modelCalls.incrementAndGet();
            assertThat(request.path("tool_choice").asText()).isEqualTo("auto");
            if (!request.path("messages").toString().contains("按已确认的试验、模板和污染信息准备可信快照"))
                throw new AssertionError("report workflow instructions missing");
            var output = JSON.createObjectNode().putArray("choices").addObject().putObject("message");
            if (!state.get().equals("UNSUPPORTED")) {
                var tool = request.path("tools").get(0).path("function");
                String name = tool.path("name").asText();
                var args = JSON.createObjectNode();
                if (name.equals("render_report_document")) {
                    if (!request.path("messages").toString().contains("42") || request.path("messages").toString().contains(SNAPSHOT))
                        throw new AssertionError("Missing evidence or leaked snapshot");
                    boolean correction = request.path("messages").toString().contains("请重新提交报告文字");
                    boolean invalidProse = state.get().equals("BAD_PROSE") || (state.get().equals("BAD_PROSE_ONCE") && !correction);
                    args.put("overview", invalidProse ? "真空度为42，符合要求。" : "依据试验记录整理");
                    var summaries = args.putObject("device_summaries");
                    for (String device : new String[] {"vacuum", "cryo", "turntable", "collimator"}) summaries.put(device, "设备统计见正文");
                    if (state.get().endsWith("PLACEHOLDER_TEXT")) {
                        args.put("overview", state.get().equals("BAD_PLACEHOLDER_TEXT") ? "{{虚构字段}}" :
                                "{{开始日期}}至{{结束日期}}，在{{试验地点}}开展了{{试验名称}}。本文总结该试验的环境设备运行情况。");
                        summaries.put("vacuum", "{{真空度统计时段}}，真空度最高记录值为 {{真空度最大值}} Pa。")
                                .put("cryo", "{{热沉统计时段}}，热沉最高温度为 {{热沉最高温度}} ℃。")
                                .put("turntable", "{{转台统计阶段}}，转台代表测点的温度范围为 {{转台最低温度}}～{{转台最高温度}} ℃。")
                                .put("collimator", "{{光管统计时段}}，平行光管温度范围为 {{光管最低温度}}～{{光管最高温度}} ℃。");
                    }
                }
                if (state.get().equals("MALICIOUS")) args.put("experiment_code", "OTHER");
                output.putArray("tool_calls").addObject().put("type","function").put("id","call_" + modelCalls.get())
                        .putObject("function").put("name",name).put("arguments",args.toString());
            }
            send(exchange, 200, "{\"choices\":[{\"message\":" + output + "}]}");
        });
        adminDb.execute("CREATE SCHEMA " + schema);
        mock.start();
        ReportMcpExecutor executor = null;
        try {
            var source = new DriverManagerDataSource(url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema, username, password);
            var jdbc = new JdbcTemplate(source);
            jdbc.execute("CREATE TABLE app_user (id bigint PRIMARY KEY, display_name text, tenant_id bigint, status int DEFAULT 1)");
            jdbc.execute("""
                    CREATE TABLE conversation (id uuid PRIMARY KEY, user_id bigint REFERENCES app_user(id), model_key varchar(128) NOT NULL,
                        title varchar(255), title_source varchar(20), title_updated_at timestamptz, deleted_at timestamptz,
                        prompt_template_id uuid, prompt_template_name text, message_count int DEFAULT 0,
                        created_at timestamptz DEFAULT now(), updated_at timestamptz DEFAULT now())
                    """);
            jdbc.execute("CREATE TABLE conversation_knowledge_base (conversation_id uuid, knowledge_base_name text, position integer)");
            new ResourceDatabasePopulator(new ClassPathResource("db/migration/V2__conversation_messages.sql"), new ClassPathResource("db/migration/V33__workshop_resources.sql"),
                    new ClassPathResource("db/migration/V34__report_skill.sql"), new ClassPathResource("db/migration/V35__report_skill_mcp.sql"), new ClassPathResource("db/migration/V36__reapprove_report_mcp_snapshot.sql"), new ClassPathResource("db/migration/V37__approve_workshop_report_mcp.sql"), new ClassPathResource("db/migration/V38__workshop_chat_mcp.sql"), new ClassPathResource("db/migration/V39__workshop_skill_tool_calls.sql")).execute(source);
            jdbc.execute("ALTER TABLE conversation_message ADD version_group_id uuid, ADD version_index int, ADD active_version boolean, ADD superseded_at timestamptz");
            jdbc.update("INSERT INTO app_user(id,display_name,tenant_id) VALUES (1,'作者',7),(2,'报告人',7),(3,'同事',7),(4,'外组织',8)");
            UUID migratedService = UUID.randomUUID();
            jdbc.update("""
                    INSERT INTO workshop_resource(id,publisher_id,kind,title,description,version,mcp_url)
                    VALUES (?,1,'mcp','历史服务','旧报告授权','1','http://127.0.0.1:1/mcp')
                    """, migratedService);
            jdbc.update("""
                    INSERT INTO workshop_report_mcp_approval(resource_id,approved_url,tenant_id,enabled)
                    VALUES (?,'http://127.0.0.1:1/mcp',7,true)
                    """, migratedService);
            new ResourceDatabasePopulator(new ClassPathResource("db/migration/V40__unify_mcp_approval.sql"),
                    new ClassPathResource("db/migration/V41__generic_mcp_tool_scopes.sql"),
                    new ClassPathResource("db/migration/V42__workshop_mcp_connections.sql"), new ClassPathResource("db/migration/V13__teams_and_team_administrators.sql"), new ClassPathResource("db/migration/V43__workshop_mcp_sharing_and_operations.sql"),
                    new ClassPathResource("db/migration/V44__report_retry_parameters.sql"),
                    new ClassPathResource("db/migration/V45__report_workspace_conversation.sql"),
                    new ClassPathResource("db/migration/V47__report_preview.sql"),
                    new ClassPathResource("db/migration/V50__report_preview_revisions.sql")).execute(source);
            var activityMigration = new ResourceDatabasePopulator(new ClassPathResource("db/migration/V51__report_activity.sql"));
            activityMigration.setSeparator(org.springframework.jdbc.datasource.init.ScriptUtils.EOF_STATEMENT_SEPARATOR);
            activityMigration.execute(source);
            assertThat(jdbc.queryForObject("SELECT workflow_tools::text FROM workshop_chat_mcp_approval WHERE resource_id=? AND tenant_id=7",
                    String.class, migratedService)).contains("render_report_document");

            String origin = "http://127.0.0.1:" + mock.getAddress().getPort();
            var client = new ReportServiceClient("", JSON);
            var registry = new WorkshopMcpRegistry(JSON, JSON.createObjectNode().put(origin+"/mcp","").toString(), 2);
            executor = new ReportMcpExecutor(jdbc, JSON, new AiServiceProperties(origin, 30, "", 10), 4);
            var services = new WorkshopChatMcpService(jdbc, JSON, registry);
            var workflowTx = new TransactionTemplate(new DataSourceTransactionManager(source));
            var chat = new WorkshopSkillChatController(services, JSON, new com.lmplatform.chat.repository.ConversationRepository(jdbc),
                    jdbc, workflowTx, new AiServiceProperties(origin, 30, "", 10));
            var mvc = MockMvcBuilders.standaloneSetup(new WorkshopController(jdbc, null), new WorkshopMcpCheckController(services), chat,
                            new ReportSkillController(jdbc, new TransactionTemplate(new DataSourceTransactionManager(source)), client, JSON, registry, executor))
                    .setControllerAdvice(new ReportSkillErrors())
                    .addMappedInterceptors(new String[] {"/api/report-skill/**", "/api/workshop/**", "/api/workshop"}, new UserAuthenticationInterceptor()).build();
            var publisher = session(1);
            var owner = session(2);
            var colleague = session(3);
            var outsider = session(4);
            String mcpId = JSON.readTree(mvc.perform(multipart("/api/workshop").session(publisher)
                    .header("X-Workshop-Action","publish").param("kind","mcp").param("title","报告 MCP")
                    .param("description","报告工具").param("version","1").param("mcpUrl",origin + "/mcp"))
                    .andExpect(status().isCreated()).andReturn().getResponse().getContentAsByteArray()).path("id").asText();
            jdbc.update("UPDATE workshop_resource SET mcp_scope=NULL WHERE id=?", UUID.fromString(mcpId));
            String skillId = JSON.readTree(mvc.perform(multipart("/api/workshop")
                    .file(new MockMultipartFile("file", "thermal-report.zip", "application/zip", Files.readAllBytes(Path.of("../examples/workshop/thermal-report.zip"))))
                    .session(publisher).header("X-Workshop-Action", "publish").param("kind", "skill").param("title", "试验报告助手")
                    .param("description", "确认并生成报告").param("version", "1.0.0").param("requiredMcpId",mcpId))
                    .andExpect(status().isCreated()).andReturn().getResponse().getContentAsByteArray()).path("id").asText();
            String skill = BASE + "/skills/" + skillId;
            String binding = """
                    {"workflowTools":%s,"tools":["list_experiments","get_experiment_context","check_report_data_quality","analyze_device","list_report_templates"]}
                    """;
            String workflow = "[\"list_experiments\",\"get_experiment_context\",\"list_report_templates\",\"prepare_report\",\"render_report_document\",\"read_report_artifact\"]";
            mvc.perform(get(BASE + "/skills")).andExpect(status().isUnauthorized());
            mvc.perform(get(BASE + "/skills").session(owner)).andExpect(content().json("[]"));
            mvc.perform(put(WORKSHOP + mcpId + "/mcp/tools").session(owner).header("X-Workshop-Action", "save-mcp-tools")
                    .contentType(MediaType.APPLICATION_JSON).content(binding.formatted(workflow))).andExpect(status().isNotFound());
            mvc.perform(put(WORKSHOP + skillId + "/mcp/tools").session(publisher).header("X-Workshop-Action", "save-mcp-tools")
                    .contentType(MediaType.APPLICATION_JSON).content(binding.formatted(workflow))).andExpect(status().isNotFound());
            String wrongMcp = JSON.readTree(mvc.perform(multipart("/api/workshop").session(owner)
                    .header("X-Workshop-Action","publish").param("kind","mcp").param("title","其他 MCP")
                    .param("description","与后端地址不同").param("version","1").param("mcpUrl",origin + "/other"))
                    .andExpect(status().isCreated()).andReturn().getResponse().getContentAsByteArray()).path("id").asText();
            mvc.perform(put(WORKSHOP + wrongMcp + "/mcp/tools").session(owner).header("X-Workshop-Action", "save-mcp-tools")
                    .contentType(MediaType.APPLICATION_JSON).content(binding.formatted(workflow))).andExpect(status().isConflict());
            state.set("MISSING_TOOL");
            mvc.perform(put(WORKSHOP + mcpId + "/mcp/tools").session(publisher).header("X-Workshop-Action", "save-mcp-tools")
                    .contentType(MediaType.APPLICATION_JSON).content(binding.formatted(workflow))).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("render_report_document")));
            mvc.perform(get(BASE + "/skills").session(owner)).andExpect(content().json("[]"));
            state.set("RUNNING");
            mvc.perform(post(WORKSHOP + mcpId + "/mcp/check").session(publisher).header("X-Workshop-Action","check-mcp"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.tools[*].name").value(org.hamcrest.Matchers.hasItem("render_report_document")));
            mvc.perform(put(WORKSHOP + mcpId + "/mcp/tools").session(publisher).header("X-Workshop-Action", "save-mcp-tools")
                    .contentType(MediaType.APPLICATION_JSON).content(binding.formatted("[]"))).andExpect(status().isNoContent());
            assertThat(services.directTargets(2, UUID.fromString(mcpId))).hasSize(1);
            mvc.perform(get(BASE + "/agents").session(owner)).andExpect(content().json("[]"));
            mvc.perform(get(BASE + "/agents/availability").session(owner))
                    .andExpect(jsonPath("$[?(@.title=='报告 MCP')].state").value("untested"))
                    .andExpect(jsonPath("$[?(@.title=='报告 MCP')].chatAvailable").value(true))
                    .andExpect(jsonPath("$[?(@.title=='报告 MCP')].missing[*]", org.hamcrest.Matchers.hasItem("render_report_document")));
            mvc.perform(get(BASE + "/agents/availability").session(outsider)).andExpect(content().json("[]"));
            String choices = BASE + "/agents/" + mcpId + "/experiment-choices";
            mvc.perform(get(choices).session(owner)).andExpect(status().isOk()).andExpect(jsonPath("$[0].code").value("GOOD"));
            mvc.perform(get(choices).session(outsider)).andExpect(status().isNotFound());
            UUID selectedConversation = UUID.randomUUID();
            String select = BASE + "/workspace/conversations";
            var selection = JSON.createObjectNode().put("conversationId", selectedConversation.toString())
                    .put("serviceId", mcpId).put("experimentCode", "GOOD").put("model", "mock-tool-model");
            for (int attempt = 0; attempt < 2; attempt++)
                mvc.perform(post(select).session(owner).header("X-Workshop-Action","select-experiment")
                        .contentType(MediaType.APPLICATION_JSON).content(selection.toString()))
                        .andExpect(status().isOk()).andExpect(jsonPath("$.experiment.code").value("GOOD"));
            mvc.perform(post(select).session(colleague).header("X-Workshop-Action","select-experiment")
                    .contentType(MediaType.APPLICATION_JSON).content(selection.toString())).andExpect(status().isNotFound());
            var history = new com.lmplatform.chat.repository.ConversationRepository(jdbc);
            var saved = history.listConversations(2, "report");
            assertThat(saved).hasSize(1);
            assertThat(saved.getFirst().id()).isEqualTo(selectedConversation);
            assertThat(saved.getFirst().reportWorkspace().experimentCode()).isEqualTo("GOOD");
            assertThat(history.listConversations(2, "chat")).isEmpty();
            var scopedChat = JSON.createObjectNode().put("serviceId", mcpId).put("model", "mock-tool-model").put("content", "分析真空度");
            mvc.perform(post(BASE + "/general/auto-chat").session(owner).header("X-Workshop-Action","run-mcp-chat")
                    .contentType(MediaType.APPLICATION_JSON).content(scopedChat.put("experimentCode","GOOD").toString()))
                    .andExpect(status().isOk());
            mvc.perform(post(BASE + "/general/auto-chat").session(owner).header("X-Workshop-Action","run-mcp-chat")
                    .contentType(MediaType.APPLICATION_JSON).content(scopedChat.put("experimentCode","OTHER").toString()))
                    .andExpect(status().isBadGateway()).andExpect(jsonPath("$.message")
                        .value(org.hamcrest.Matchers.containsString("与当前选择不一致")));
            mvc.perform(put(WORKSHOP + mcpId + "/mcp/tools").session(publisher).header("X-Workshop-Action", "save-mcp-tools")
                    .contentType(MediaType.APPLICATION_JSON).content(binding.formatted(workflow))).andExpect(status().isNoContent());
            mvc.perform(get(BASE + "/skills").session(owner)).andExpect(jsonPath("$[0].id").value(skillId));
            mvc.perform(get(BASE + "/skills").session(outsider)).andExpect(content().json("[]"));
            mvc.perform(get(BASE + "/approved-services").session(owner)).andExpect(jsonPath("$[0]").value(mcpId));
            mvc.perform(get(BASE + "/agents").session(owner)).andExpect(jsonPath("$[0].id").value(mcpId));
            mvc.perform(get(BASE + "/agents").session(outsider)).andExpect(content().json("[]"));
            mvc.perform(get(BASE + "/agents/" + mcpId + "/templates").session(owner).param("version","1"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$[0].id").value(""));

            mvc.perform(get(BASE + "/approved-services").session(outsider)).andExpect(content().json("[]"));
            mvc.perform(get(BASE + "/general/skills").session(owner)).andExpect(jsonPath("$[0].id").value(skillId));
            mvc.perform(get(BASE + "/general/skills").session(outsider)).andExpect(content().json("[]"));
            var analysis = JSON.createObjectNode().put("skillId", skillId).put("version","1.0.0")
                    .put("model","mock-tool-model").put("content","分析 GOOD 的真空度并画图");
            mvc.perform(post(BASE + "/general/chat").session(owner).header("X-Workshop-Action","run-skill")
                    .contentType(MediaType.APPLICATION_JSON).content(analysis.toString())).andExpect(status().isOk())
                    .andExpect(jsonPath("$.content").value(org.hamcrest.Matchers.allOf(
                            org.hamcrest.Matchers.containsString("lmweb-mcp-stats"), org.hamcrest.Matchers.containsString("\"mean\":2"))));
            assertThat(jdbc.queryForObject("SELECT count(*) FROM report_skill_job", Integer.class)).isZero();

            String secondSkill = JSON.readTree(mvc.perform(multipart("/api/workshop")
                    .file(new MockMultipartFile("file", "thermal-report.zip", "application/zip", Files.readAllBytes(Path.of("../examples/workshop/thermal-report.zip"))))
                    .session(owner).header("X-Workshop-Action", "publish").param("kind", "skill").param("title", "新版试验报告助手")
                    .param("description", "改进说明").param("version", "2.0.0").param("requiredMcpId",mcpId))
                    .andExpect(status().isCreated()).andReturn().getResponse().getContentAsByteArray()).path("id").asText();
            mvc.perform(get(BASE + "/skills").session(colleague)).andExpect(jsonPath("$[?(@.id=='" + secondSkill + "')].version", org.hamcrest.Matchers.hasItem("2.0.0")));

            mvc.perform(get(skill + "/experiments").session(owner).param("version", "1.0.0")).andExpect(jsonPath("$[0].code").value("GOOD"));
            mvc.perform(get(skill + "/templates").session(owner).param("version", "1.0.0")).andExpect(jsonPath("$[0].contamination").value(true));
            mvc.perform(get(skill + "/preview").session(owner).param("version", "1.0.0").param("code", "BAD"))
                    .andExpect(jsonPath("$.ready").value(false)).andExpect(jsonPath("$.issues[0]").value("缺少阶段：开盖"));
            mvc.perform(get(skill + "/preview").session(owner).param("version", "1.0.0").param("code", "GOOD"))
                    .andExpect(jsonPath("$.ready").value(true)).andExpect(jsonPath("$.stages[0].name").value("开盖"));
            UUID id = UUID.randomUUID();
            ObjectNode request = JSON.createObjectNode().put("requestId", id.toString()).put("resourceId", mcpId).put("version", "1")
                    .put("model","mock-tool-model").put("experimentCode", "BAD").put("templateId", "").put("confirmed", true);
            mvc.perform(post(BASE + "/jobs").session(owner).header("X-Workshop-Action", "prepare-report-preview")
                    .contentType(MediaType.APPLICATION_JSON).content(request.toString()))
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("缺少阶段：开盖")));
            assertThat(modelCalls.get()).isZero();
            request.put("experimentCode", "GOOD").put("confirmed", false);
            mvc.perform(post(BASE + "/jobs").session(owner).header("X-Workshop-Action", "prepare-report-preview")
                    .contentType(MediaType.APPLICATION_JSON).content(request.toString())).andExpect(status().isBadRequest());
            request.put("confirmed", true);
            state.set("MISSING_CONTAMINATION");
            mvc.perform(post(BASE + "/jobs").session(owner).header("X-Workshop-Action", "prepare-report-preview")
                    .contentType(MediaType.APPLICATION_JSON).content(request.toString())).andExpect(status().isConflict())
                    .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("缺少污染测试照片")));
            state.set("OLD_CONTAMINATION");
            mvc.perform(post(BASE + "/jobs").session(owner).header("X-Workshop-Action", "prepare-report-preview")
                    .contentType(MediaType.APPLICATION_JSON).content(request.toString())).andExpect(status().isConflict())
                    .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("尚未提供污染测试记录查询")));
            state.set("RUNNING");
            request.put("commandText", "请生成报告。");
            String conversation = JSON.readTree(mvc.perform(post(BASE + "/jobs").session(owner).header("X-Workshop-Action", "prepare-report-preview")
                    .contentType(MediaType.APPLICATION_JSON).content(request.toString())).andExpect(status().isAccepted())
                    .andExpect(jsonPath("$.id").value(id.toString())).andExpect(jsonPath("$.traceId").isNotEmpty())
                    .andReturn().getResponse().getContentAsByteArray()).path("conversationId").asText();
            mvc.perform(post(BASE + "/jobs").session(owner).header("X-Workshop-Action", "prepare-report-preview")
                    .contentType(MediaType.APPLICATION_JSON).content(request.toString())).andExpect(status().isAccepted())
                    .andExpect(jsonPath("$.conversationId").value(conversation));
            var refreshed = session(2);
            String job = BASE + "/jobs/" + id;
            waitFor(() -> "PREVIEW_READY".equals(jdbc.queryForObject("SELECT status FROM report_skill_job WHERE id=?", String.class, id)));
            assertThat(renders.get()).isZero();
            mvc.perform(get(BASE + "/jobs").session(refreshed).param("conversationId", conversation))
                    .andExpect(jsonPath("$[0].status").value("PREVIEW_READY"))
                    .andExpect(jsonPath("$[0].commandText").value("请生成报告。"))
                    .andExpect(jsonPath("$[0].activity[*].step", org.hamcrest.Matchers.hasItems("CONNECTING_MCP", "PREPARING_REPORT", "REVIEWING_REPORT")))
                    .andExpect(jsonPath("$[0].activity[?(@.tool == 'prepare_report')].phase", org.hamcrest.Matchers.hasItems("sent", "returned")))
                    .andExpect(jsonPath("$[0].activity[?(@.tool == 'prepare_report')].detail.snapshot_id").isEmpty());
            assertThat(jdbc.queryForObject("SELECT count(*) FROM conversation_message WHERE conversation_id=? AND content=?",
                    Long.class, UUID.fromString(conversation), "请生成报告。")).isZero();
            request.remove("commandText");
            mvc.perform(get(job + "/report-preview").session(refreshed))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.narrative.overview").value("已校验的试验概述"));
            mvc.perform(get(job + "/report-preview").session(colleague)).andExpect(status().isNotFound());
            mvc.perform(get(job + "/download").session(owner)).andExpect(status().isNotFound());
            mvc.perform(post(job + "/export").session(colleague).header("X-Workshop-Action", "export-report"))
                    .andExpect(status().isNotFound());
            mvc.perform(post(job + "/export").session(refreshed).header("X-Workshop-Action", "export-report"))
                    .andExpect(status().isAccepted());
            waitFor(() -> renders.get() == 1);
            mvc.perform(get(BASE + "/jobs").session(refreshed).param("conversationId", conversation))
                    .andExpect(jsonPath("$[0].status").value("RUNNING")).andExpect(jsonPath("$[0].step").value("RENDERING_DOCUMENT"));
            allowRender.countDown();
            mvc.perform(post(job + "/export").session(refreshed).header("X-Workshop-Action", "export-report"))
                    .andExpect(status().isAccepted());
            assertThat(modelCalls.get()).isEqualTo(2);
            assertThat(received.get().path("experiment_code").asText()).isEqualTo("GOOD");
            assertThat(received.get().has("contamination")).isFalse();
            mvc.perform(get(BASE + "/jobs").session(colleague).param("conversationId", conversation)).andExpect(status().isNotFound());
            mvc.perform(get(job).session(colleague)).andExpect(status().isNotFound());
            waitFor(() -> "COMPLETED".equals(jdbc.queryForObject("SELECT status FROM report_skill_job WHERE id=?",String.class,id)));
            mvc.perform(get(job).session(refreshed)).andExpect(jsonPath("$.status").value("COMPLETED")).andExpect(jsonPath("$.traceId").value(TRACE));
            assertThat(chunks.get()).isGreaterThan(1);
            var followup = JSON.createObjectNode().put("serviceId", mcpId)
                    .put("conversationId", conversation).put("model", "mock-tool-model").put("content", "追问这次试验：真空度如何？");
            mvc.perform(post(BASE + "/general/auto-chat").session(refreshed).header("X-Workshop-Action","run-mcp-chat")
                    .contentType(MediaType.APPLICATION_JSON).content(followup.toString())).andExpect(status().isOk())
                    .andExpect(jsonPath("$.conversationId").value(conversation))
                    .andExpect(jsonPath("$.content").value(org.hamcrest.Matchers.containsString("真空度统计")));

            mvc.perform(put(WORKSHOP + mcpId + "/mcp/tools").session(publisher).header("X-Workshop-Action", "save-mcp-tools")
                    .contentType(MediaType.APPLICATION_JSON).content("{\"tools\":[],\"workflowTools\":" + workflow + "}"))
                    .andExpect(status().isNoContent());
            var stagesQuestion = followup.deepCopy().put("experimentCode", "GOOD").put("content", "请列出这场试验已记录的各个阶段和起止时间。");
            var stageStream = mvc.perform(post(BASE + "/general/auto-chat/stream").session(refreshed).header("X-Workshop-Action", "run-mcp-chat")
                    .accept(MediaType.TEXT_EVENT_STREAM).contentType(MediaType.APPLICATION_JSON).content(stagesQuestion.toString()))
                    .andExpect(request().asyncStarted()).andReturn();
            var stageEvents = mvc.perform(asyncDispatch(stageStream)).andExpect(status().isOk())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_EVENT_STREAM)).andReturn()
                    .getResponse().getContentAsString(StandardCharsets.UTF_8).lines()
                    .filter(line -> line.startsWith("data: ")).toList();
            assertThat(stageEvents).hasSize(3);
            var started = JSON.readTree(stageEvents.get(0).substring(6)).path("data");
            var completed = JSON.readTree(stageEvents.get(1).substring(6)).path("data");
            assertThat(started.path("phase").asText()).isEqualTo("running");
            assertThat(started.path("tool").asText()).isEqualTo("get_experiment_context");
            assertThat(completed.path("id").asText()).isEqualTo(started.path("id").asText());
            assertThat(completed.path("phase").asText()).isEqualTo("completed");
            assertThat(JSON.readTree(stageEvents.get(2).substring(6)).path("data").path("content").asText())
                    .contains("| 开盖 | 2026-11-20 10:00:00 | 2026-11-20 10:05:00 |");
            mvc.perform(post(BASE + "/general/auto-chat").session(refreshed).header("X-Workshop-Action", "run-mcp-chat")
                    .contentType(MediaType.APPLICATION_JSON).content(stagesQuestion.deepCopy().put("experimentCode", "OTHER").toString()))
                    .andExpect(status().isConflict());
            stagesQuestion.remove(List.of("experimentCode", "conversationId"));
            mvc.perform(post(BASE + "/general/auto-chat").session(refreshed).header("X-Workshop-Action", "run-mcp-chat")
                    .contentType(MediaType.APPLICATION_JSON).content(stagesQuestion.toString())).andExpect(status().isNoContent());
            mvc.perform(put(WORKSHOP + mcpId + "/mcp/tools").session(publisher).header("X-Workshop-Action", "save-mcp-tools")
                    .contentType(MediaType.APPLICATION_JSON).content(binding.formatted(workflow))).andExpect(status().isNoContent());

            mvc.perform(get(job + "/download").session(colleague)).andExpect(status().isNotFound());
            mvc.perform(get(job + "/download").session(refreshed)).andExpect(status().isOk()).andExpect(content().bytes(word))
                    .andExpect(result -> assertThat(org.springframework.http.ContentDisposition
                            .parse(result.getResponse().getHeader("Content-Disposition")).getFilename())
                            .isEqualTo("完整试验_光校试验运行报告.docx"));
            for (String failure : new String[] {"TIMEOUT", "UNSUPPORTED", "MALICIOUS", "BAD_OFFSET", "EXPIRED_PREVIEW"}) {
                state.set(failure);
                UUID failedId = UUID.randomUUID();
                request.put("requestId",failedId.toString()).put("conversationId", conversation);
                mvc.perform(post(BASE + "/jobs").session(owner).header("X-Workshop-Action", "prepare-report-preview")
                        .contentType(MediaType.APPLICATION_JSON).content(request.toString())).andExpect(status().isAccepted());
                if ("BAD_OFFSET".equals(failure)) {
                    waitFor(() -> "PREVIEW_READY".equals(jdbc.queryForObject("SELECT status FROM report_skill_job WHERE id=?", String.class, failedId)));
                    mvc.perform(post(BASE + "/jobs/" + failedId + "/export").session(owner).header("X-Workshop-Action", "export-report"))
                            .andExpect(status().isAccepted());
                }
                if ("EXPIRED_PREVIEW".equals(failure)) {
                    waitFor(() -> "PREVIEW_READY".equals(jdbc.queryForObject("SELECT status FROM report_skill_job WHERE id=?", String.class, failedId)));
                    jdbc.update("UPDATE report_skill_job SET preview_expires_at=now()-interval '1 second' WHERE id=?", failedId);
                    mvc.perform(post(BASE + "/jobs/" + failedId + "/export").session(owner).header("X-Workshop-Action", "export-report"))
                            .andExpect(status().isConflict());
                    mvc.perform(get(BASE + "/jobs/" + failedId).session(owner)).andExpect(status().isOk());
                }
                waitFor(() -> "FAILED".equals(jdbc.queryForObject("SELECT status FROM report_skill_job WHERE id=?",String.class,failedId)));
                String retryDraft = BASE + "/jobs/" + failedId + "/retry-draft";
                mvc.perform(get(retryDraft).session(owner)).andExpect(status().isOk())
                        .andExpect(jsonPath("$.experimentCode").value("GOOD"))
                        .andExpect(jsonPath("$.templateId").value(""))
                        .andExpect(jsonPath("$.contamination").doesNotExist());
                mvc.perform(get(retryDraft).session(colleague)).andExpect(status().isNotFound());
                if ("UNSUPPORTED".equals(failure)) {
                    jdbc.update("UPDATE report_skill_job SET retry_parameters=NULL WHERE id=?", failedId);
                    mvc.perform(get(retryDraft).session(owner)).andExpect(status().isOk())
                            .andExpect(jsonPath("$.experimentCode").value("GOOD"))
                            .andExpect(jsonPath("$.contamination").doesNotExist());
                }
                String expected = switch (failure) { case "TIMEOUT" -> "超时"; case "UNSUPPORTED" -> "未发出工具调用"; case "BAD_OFFSET" -> "未返回有效结果"; case "EXPIRED_PREVIEW" -> "过期"; default -> "不允许"; };
                mvc.perform(get(BASE + "/jobs/" + failedId).session(owner)).andExpect(jsonPath("$.status").value("FAILED"))
                        .andExpect(jsonPath("$.traceId").isNotEmpty())
                        .andExpect(jsonPath("$.reason").value(org.hamcrest.Matchers.containsString(expected)));
            }
            assertThat(renders.get()).isEqualTo(2);
            for (String proseCase : new String[] {"SLOW_PREPARE", "BAD_PROSE_ONCE", "BAD_PROSE", "PLACEHOLDER_TEXT", "BAD_PLACEHOLDER_TEXT"}) {
                state.set(proseCase);
                UUID reportId = UUID.randomUUID();
                request.put("requestId",reportId.toString());
                mvc.perform(post(BASE + "/jobs").session(owner).header("X-Workshop-Action", "prepare-report-preview")
                        .contentType(MediaType.APPLICATION_JSON).content(request.toString())).andExpect(status().isAccepted());
                waitFor(() -> "PREVIEW_READY".equals(jdbc.queryForObject("SELECT status FROM report_skill_job WHERE id=?", String.class, reportId)));
                mvc.perform(post(BASE + "/jobs/" + reportId + "/export").session(owner).header("X-Workshop-Action", "export-report"))
                        .andExpect(status().isAccepted());
                waitFor(() -> "COMPLETED".equals(jdbc.queryForObject("SELECT status FROM report_skill_job WHERE id=?", String.class, reportId)));
                mvc.perform(get(BASE + "/jobs/" + reportId + "/download").session(owner)).andExpect(content().bytes(word));
            }
            state.set("REVIEW");
            var reviewTools = (com.fasterxml.jackson.databind.node.ArrayNode) JSON.readTree(workflow);
            ReportMcpClient.REVIEW_TOOLS.forEach(reviewTools::add);
            var approval = JSON.createObjectNode();
            approval.putArray("tools");
            approval.set("workflowTools", reviewTools);
            mvc.perform(put(WORKSHOP + mcpId + "/mcp/tools").session(publisher).header("X-Workshop-Action", "save-mcp-tools")
                    .contentType(MediaType.APPLICATION_JSON).content(approval.toString())).andExpect(status().isNoContent());
            UUID reviewedId = UUID.randomUUID();
            request.put("requestId", reviewedId.toString());
            String reviewed = BASE + "/jobs/" + reviewedId;
            mvc.perform(post(BASE + "/jobs").session(owner).header("X-Workshop-Action", "prepare-report-preview")
                    .contentType(MediaType.APPLICATION_JSON).content(request.toString())).andExpect(status().isAccepted());
            waitFor(() -> jdbc.queryForObject("SELECT preview_revision FROM report_skill_job WHERE id=?", Long.class, reviewedId) == 1);
            mvc.perform(get(reviewed + "/report-preview").session(refreshed)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.sections[0].status").value("ready"))
                    .andExpect(jsonPath("$.sections[0].editable_text").doesNotExist()).andExpect(jsonPath("$.sections[1]").doesNotExist());
            mvc.perform(post(reviewed + "/export").session(owner).param("revision", "1").header("X-Workshop-Action", "export-report"))
                    .andExpect(status().isConflict());
            reviewRevision.set(2);
            waitFor(() -> "PREVIEW_READY".equals(jdbc.queryForObject("SELECT status FROM report_skill_job WHERE id=?", String.class, reviewedId)));
            mvc.perform(get(reviewed + "/report-preview").session(refreshed)).andExpect(jsonPath("$.exportReady").value(false));
            mvc.perform(post(reviewed + "/export").session(owner).param("revision", "2").header("X-Workshop-Action", "export-report"))
                    .andExpect(status().isConflict());
            var textEdit = JSON.createObjectNode().put("revision", 2).put("sectionId", "overview").put("text", "概述已修订");
            mvc.perform(post(reviewed + "/report-preview").session(colleague).header("X-Workshop-Action", "update-report-preview")
                    .contentType(MediaType.APPLICATION_JSON).content(textEdit.toString())).andExpect(status().isNotFound());
            mvc.perform(post(reviewed + "/report-preview").session(owner).header("X-Workshop-Action", "update-report-preview")
                    .contentType(MediaType.APPLICATION_JSON).content(textEdit.toString())).andExpect(status().isBadRequest());
            textEdit.put("sectionId", "vacuum").put("text", "真空度说明已修订");
            mvc.perform(post(reviewed + "/report-preview").session(owner).header("X-Workshop-Action", "update-report-preview")
                    .contentType(MediaType.APPLICATION_JSON).content(textEdit.toString()))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.previewRevision").value(3));
            var anomalyEdit = JSON.createObjectNode().put("revision", 3).put("sectionId", "vacuum").put("anomalyId", "event-1")
                    .put("explanation", "压力读数复核").put("actualValue", "1e-3").put("basis", "有效测点运行记录");
            mvc.perform(post(reviewed + "/report-preview").session(owner).header("X-Workshop-Action", "update-report-preview")
                    .contentType(MediaType.APPLICATION_JSON).content(anomalyEdit.toString()))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.previewRevision").value(4));
            mvc.perform(get(reviewed + "/report-preview").session(refreshed)).andExpect(jsonPath("$.exportReady").value(true))
                    .andExpect(jsonPath("$.narrative.overview").value("试验概述"))
                    .andExpect(jsonPath("$.narrative.device_summaries.vacuum").value("真空度说明已修订"))
                    .andExpect(jsonPath("$.charts.vacuum.png").isNotEmpty())
                    .andExpect(jsonPath("$.compliance[0].符合性").value("符合"));
            mvc.perform(post(reviewed + "/export").session(owner).param("revision", "3").header("X-Workshop-Action", "export-report"))
                    .andExpect(status().isConflict());
            mvc.perform(post(reviewed + "/export").session(owner).param("revision", "4").header("X-Workshop-Action", "export-report"))
                    .andExpect(status().isAccepted());
            waitFor(() -> "COMPLETED".equals(jdbc.queryForObject("SELECT status FROM report_skill_job WHERE id=?", String.class, reviewedId)));
            mvc.perform(get(reviewed + "/download").session(refreshed)).andExpect(content().bytes(word));
            state.set("PUBLISHED");
            reviewTools.removeAll();
            JSON.readTree(workflow).forEach(reviewTools::add);
            mvc.perform(put(WORKSHOP + mcpId + "/mcp/tools").session(publisher).header("X-Workshop-Action", "save-mcp-tools")
                    .contentType(MediaType.APPLICATION_JSON).content(approval.toString())).andExpect(status().isNoContent());
            UUID publishedId = UUID.randomUUID();
            request.put("requestId", publishedId.toString());
            String published = BASE + "/jobs/" + publishedId;
            mvc.perform(post(BASE + "/jobs").session(owner).header("X-Workshop-Action", "prepare-report-preview")
                    .contentType(MediaType.APPLICATION_JSON).content(request.toString())).andExpect(status().isAccepted());
            waitFor(() -> "NEEDS_REVIEW".equals(jdbc.queryForObject("SELECT status FROM report_skill_job WHERE id=?", String.class, publishedId)));
            mvc.perform(get(published + "/report-preview").session(refreshed)).andExpect(jsonPath("$.issues[0].issue_id").value("vacuum"))
                    .andExpect(jsonPath("$.sections[0].editable_text").doesNotExist())
                    .andExpect(jsonPath("$.sections[6].editable_text").doesNotExist())
                    .andExpect(jsonPath("$.narrative.conclusion").value("试验总结"))
                    .andExpect(jsonPath("$.stages[0][3]").value("2026年10月16日2：15"));
            mvc.perform(post(published + "/export").session(owner).param("revision", "1").header("X-Workshop-Action", "export-report"))
                    .andExpect(status().isConflict());
            assertThat(preparationReads.get()).isEqualTo(1);
            var note = JSON.createObjectNode().put("revision", 1).put("sectionId", "overview").put("text", "人工备注");
            for (String sectionId : new String[] {"overview", "conclusion", "summary"}) {
                mvc.perform(post(published + "/report-preview").session(owner).header("X-Workshop-Action", "update-report-preview")
                        .contentType(MediaType.APPLICATION_JSON).content(note.put("sectionId", sectionId).toString()))
                        .andExpect(status().isBadRequest());
            }
            note.put("sectionId", "cryo");
            mvc.perform(post(published + "/report-preview").session(owner).header("X-Workshop-Action", "update-report-preview")
                    .contentType(MediaType.APPLICATION_JSON).content(note.toString()))
                    .andExpect(jsonPath("$.status").value("NEEDS_REVIEW")).andExpect(jsonPath("$.previewRevision").value(2));
            var issue = JSON.createObjectNode().put("revision", 2).put("sectionId", "issues").put("issueId", "vacuum")
                    .put("problem", "真空度超限").put("cause", "待核实").put("countermeasure", "已检查真空管路");
            mvc.perform(post(published + "/report-preview").session(owner).header("X-Workshop-Action", "update-report-preview")
                    .contentType(MediaType.APPLICATION_JSON).content(issue.toString()))
                    .andExpect(jsonPath("$.status").value("PREVIEW_READY")).andExpect(jsonPath("$.previewRevision").value(3));
            mvc.perform(get(published + "/report-preview").session(refreshed)).andExpect(jsonPath("$.exportReady").value(true))
                    .andExpect(jsonPath("$.narrative.device_summaries.vacuum").value("更新后的真空度说明"))
                    .andExpect(jsonPath("$.sections[1].editable_field").value("text"))
                    .andExpect(jsonPath("$.sections[1].editable_text").value("更新后的真空度说明"))
                    .andExpect(jsonPath("$.issues[0].values.countermeasure").value("已检查真空管路"));
            var rewrite = JSON.createObjectNode().put("revision", 3).put("sectionId", "vacuum").put("text", "人工改写的真空度正文。");
            mvc.perform(post(published + "/report-preview").session(owner).header("X-Workshop-Action", "update-report-preview")
                    .contentType(MediaType.APPLICATION_JSON).content(rewrite.toString()))
                    .andExpect(jsonPath("$.status").value("PREVIEW_READY")).andExpect(jsonPath("$.previewRevision").value(4));
            mvc.perform(get(published + "/report-preview").session(refreshed))
                    .andExpect(jsonPath("$.narrative.device_summaries.vacuum").value("人工改写的真空度正文。"))
                    .andExpect(jsonPath("$.compliance[0].符合性").value("不符合"));
            mvc.perform(post(published + "/export").session(owner).param("revision", "3").header("X-Workshop-Action", "export-report"))
                    .andExpect(status().isConflict());
            mvc.perform(post(published + "/export").session(owner).param("revision", "4").header("X-Workshop-Action", "export-report"))
                    .andExpect(status().isAccepted());
            waitFor(() -> "COMPLETED".equals(jdbc.queryForObject("SELECT status FROM report_skill_job WHERE id=?", String.class, publishedId)));
            mvc.perform(get(published + "/download").session(refreshed)).andExpect(content().bytes(word));
            UUID legacy = UUID.randomUUID();
            jdbc.update("""
                    INSERT INTO report_skill_job(id,user_id,conversation_id,resource_id,version,title,experiment_code,status,upstream_id)
                    VALUES (?,2,?,?,'1.0.0','旧报告','GOOD','COMPLETED',?)
                    """, legacy, UUID.fromString(conversation), UUID.fromString(skillId), UPSTREAM);
            mvc.perform(get(BASE + "/jobs/" + legacy).session(owner)).andExpect(jsonPath("$.status").value("COMPLETED"));
            mvc.perform(get(BASE + "/jobs/" + legacy + "/download").session(owner)).andExpect(status().isServiceUnavailable());
            var legacyMvc = MockMvcBuilders.standaloneSetup(new ReportSkillController(jdbc,
                    new TransactionTemplate(new DataSourceTransactionManager(source)), new ReportServiceClient(origin + "/compat", JSON), JSON, registry, executor))
                    .setControllerAdvice(new ReportSkillErrors()).build();
            jdbc.update("UPDATE conversation SET report_experiment_name='历史试验' WHERE id=?", UUID.fromString(conversation));
            legacyMvc.perform(get(BASE + "/jobs/" + legacy + "/download").session(owner)).andExpect(status().isOk()).andExpect(content().bytes(word))
                    .andExpect(result -> assertThat(org.springframework.http.ContentDisposition
                            .parse(result.getResponse().getHeader("Content-Disposition")).getFilename())
                            .isEqualTo("历史试验试验运行报告.docx"));
            legacyMvc.perform(get(BASE + "/jobs/" + legacy + "/download").session(colleague)).andExpect(status().isNotFound());
            assertThat(oldDownloads.get()).isEqualTo(1);
            mvc.perform(put(WORKSHOP + mcpId + "/mcp/tools").session(publisher).header("X-Workshop-Action", "save-mcp-tools")
                    .contentType(MediaType.APPLICATION_JSON).content("{\"tools\":[]}")).andExpect(status().isNoContent());
            mvc.perform(get(BASE + "/skills").session(owner)).andExpect(content().json("[]"));
            assertThat(services.directTargets(2, UUID.fromString(mcpId))).isEmpty();
            mvc.perform(get(skill + "/experiments").session(owner).param("version", "1.0.0")).andExpect(status().isNotFound());
            mvc.perform(get(job + "/download").session(refreshed)).andExpect(status().isOk());
        } finally {
            allowRender.countDown();
            if (executor != null) executor.close();
            mock.stop(0);
            mockWorkers.shutdownNow();
            adminDb.execute("DROP SCHEMA " + schema + " CASCADE");
        }
    }

    private static ObjectNode preparationState(int version) {
        var data = JSON.createObjectNode().put("task_id", ARTIFACT).put("snapshot_id", SNAPSHOT).put("version", version)
                .put("status", version >= 3 ? "ready" : "needs_review").put("export_ready", version >= 3);
        var sections = data.putArray("sections");
        sections.addObject().put("section_id", "overview").put("status", "ready").put("text", "试验概述")
                .putArray("editable_fields").add("notes");
        sections.addObject().put("section_id", "vacuum").put("status", version >= 3 ? "ready" : "needs_review")
                .put("text", version >= 4 ? "人工改写的真空度正文。" : version == 3 ? "更新后的真空度说明" : "真空度说明")
                .putArray("editable_fields").add("text");
        sections.addObject().put("section_id", "compliance").put("status", "ready").putArray("rows")
                .addObject().put("符合性", "不符合");
        sections.addObject().put("section_id", "contamination").put("status", "ready").putObject("details")
                .put("provider", "product").put("conclusion", "产品测试方总结");
        var item = sections.addObject().put("section_id", "issues").put("status", version >= 3 ? "ready" : "needs_review")
                .putArray("entries").addObject().put("issue_id", "vacuum").put("title", "真空度");
        var pending = data.putArray("review_requests");
        if (version >= 3) item.putObject("values").put("countermeasure", "已检查真空管路");
        else pending.addObject().put("issue_id", "vacuum");
        sections.addObject().put("section_id", "cryo").put("status", "ready")
                .put("notes", version >= 2 ? "人工备注" : "").putArray("editable_fields").add("notes");
        sections.addObject().put("section_id", "summary").put("status", "ready").put("text", "试验总结")
                .putArray("editable_fields").add("text");
        sections.addObject().put("section_id", "procedure").put("status", "ready").putArray("rows")
                .addObject().put("name", "开始抽真空").put("started_at", "2026年10月16日")
                .put("ended_at", "2026年10月18日").put("display_time", "2026年10月16日2：15");
        return data;
    }

    private static ObjectNode reviewState(int revision) {
        var data = JSON.createObjectNode().put("experiment_code", "GOOD").put("snapshot_id", SNAPSHOT)
                .put("snapshot_version", revision).put("expires_in", 1800)
                .put("status", revision == 1 ? "running" : "review").put("export_ready", revision == 4);
        var preview = data.putObject("preview").put("title", "完整试验");
        preview.putObject("narrative").put("overview", "试验概述")
                .putObject("device_summaries").put("vacuum", revision >= 3 ? "真空度说明已修订" : "真空度说明");
        var sections = data.putArray("sections");
        sections.addObject().put("section_id", "overview").put("status", "ready").put("editable_text", "试验概述");
        var anomalies = data.putArray("anomalies");
        if (revision > 1) {
            for (String id : new String[] {"stages", "vacuum", "cryo", "turntable", "collimator", "contamination", "compliance", "conclusion"}) {
                String status = id.equals("vacuum") && revision < 4 ? "needs_review" : "ready";
                var section = sections.addObject().put("section_id", id).put("status", status);
                if ("vacuum".equals(id)) section.put("editable_text", "真空度说明");
            }
            anomalies.addObject().put("anomaly_id", "event-1").put("section_id", "vacuum")
                    .put("status", revision == 4 ? "resolved" : "pending").put("blocks_export", true)
                    .put("metric_label", "判定时段的最大压力").put("unit", "Pa");
            preview.putObject("charts").putObject("vacuum").put("png",
                    "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+/l8sAAAAASUVORK5CYII=");
            preview.putArray("compliance").addObject().put("符合性", revision == 4 ? "符合" : "待核实");
            preview.putObject("contamination").put("provider", "product").put("conclusion", "产品测试方提供的总结");
        }
        return data;
    }

    private static void waitFor(java.util.function.BooleanSupplier condition) throws InterruptedException {
        for (int i = 0; i < 120; i++) {
            if (condition.getAsBoolean()) return;
            Thread.sleep(50);
        }
        assertThat(condition.getAsBoolean()).isTrue();
    }

    private static void send(HttpExchange exchange, int status, String json) throws IOException {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, body.length);
        try (var output = exchange.getResponseBody()) { output.write(body); }
    }

    private static MockHttpSession session(long id) {
        var session = new MockHttpSession();
        session.setAttribute(UserSession.USER_ID_KEY, id);
        return session;
    }

    private static byte[] word() throws IOException {
        var output = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(output)) {
            byte[] padding = new byte[140000];
            new java.util.Random(42).nextBytes(padding);
            zip.putNextEntry(new ZipEntry("word/media/test.bin"));
            zip.write(padding);
            zip.closeEntry();
            entry(zip, "[Content_Types].xml", """
                    <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                      <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                      <Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
                    </Types>
                    """);
            entry(zip, "_rels/.rels", """
                    <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                      <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>
                    </Relationships>
                    """);
            entry(zip, "word/document.xml", """
                    <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                      <w:body><w:p><w:r><w:t>Mock 试验报告</w:t></w:r></w:p></w:body>
                    </w:document>
                    """);
        }
        return output.toByteArray();
    }

    private static void entry(ZipOutputStream zip, String name, String content) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(content.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }
}
