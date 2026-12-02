package com.lmplatform.workshop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lmplatform.admin.config.AdminAuthenticationInterceptor;
import com.lmplatform.admin.web.AdminSession;
import com.lmplatform.auth.config.UserAuthenticationInterceptor;
import com.lmplatform.auth.web.UserSession;
import com.lmplatform.chat.config.AiServiceProperties;
import com.lmplatform.chat.repository.ConversationRepository;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.mock.web.*;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;

@EnabledIfEnvironmentVariable(named="CREDIT_TEST_DB_URL",matches=".+")
class WorkshopGeneralChatIntegrationTest {
    @TempDir Path secrets;

    @Test void approvesOneToolAndRunsPublishedSkillInChat() throws Exception {
        var json = new ObjectMapper();
        var calls = new AtomicInteger();
        var mode = new AtomicReference<>("valid");
        var expectedKey = new AtomicReference<>("fixture-key");
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        String origin = "http://127.0.0.1:" + server.getAddress().getPort();
        server.createContext("/mcp", exchange -> {
            if (!("Bearer " + expectedKey.get()).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                exchange.sendResponseHeaders(401, -1);
                exchange.close();
                return;
            }
            var rpc = json.readTree(exchange.getRequestBody());
            var out = json.createObjectNode().put("jsonrpc","2.0").put("id",rpc.path("id").asInt()).putObject("result");
            var result = switch (rpc.path("method").asText()) {
                case "initialize" -> "{\"protocolVersion\":\"2025-06-18\",\"capabilities\":{\"tools\":{}}}";
                case "notifications/initialized" -> null;
                case "tools/list" -> """
                    {"tools":[{"name":"lookup_asset","description":"查台账","inputSchema":{"type":"object","properties":{"code":{"type":"string"}},"required":["code"]}},
                    {"name":"other_tool","inputSchema":{"type":"object"}}]}
                    """;
                case "tools/call" -> {
                    assertThat(rpc.path("params").path("name").asText()).isEqualTo("lookup_asset");
                    assertThat(rpc.path("params").path("arguments").path("code").asText()).isEqualTo("A-123");
                    calls.incrementAndGet();
                    yield "{\"structuredContent\":{\"location\":\"实验室甲\"}}";
                }
                default -> throw new AssertionError();
            };
            if (result == null) { exchange.sendResponseHeaders(202,-1); exchange.close(); return; }
            out.setAll((com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(result));
            var envelope = json.createObjectNode().put("jsonrpc","2.0").put("id",rpc.path("id").asInt()).set("result",out);
            write(exchange,envelope.toString());
        });
        server.createContext("/v1/chat/completions", exchange -> {
            var request = json.readTree(exchange.getRequestBody());
            assertThat(request.path("tools").size()).isEqualTo(1);
            boolean automatic = mode.get().startsWith("auto");
            if (!automatic) assertThat(request.path("messages").path(1).path("content").asText()).contains("请用台账工具");
            else assertThat(request.path("messages").toString()).doesNotContain("以下是用户选中的 Skill");
            var root = json.createObjectNode();
            var message = root.putArray("choices").addObject().putObject("message");
            boolean hasTool = false;
            for (var item : request.path("messages")) if ("tool".equals(item.path("role").asText())) {
                hasTool = true;
                assertThat(item.path("content").asText()).contains("实验室甲");
            }
            if ("followup".equals(mode.get())) {
                assertThat(request.path("messages").path(2).path("content").asText()).contains("A-123");
                assertThat(request.path("messages").path(3).path("content").asText()).contains("实验室甲");
            }
            if ("auto-direct".equals(mode.get())) message.put("content","你好。");
            else if (hasTool && (!"budget".equals(mode.get()) || "none".equals(request.path("tool_choice").asText())))
                message.put("content","设备在实验室甲。");
            else if ("oversized".equals(mode.get()) && "none".equals(request.path("tool_choice").asText()))
                message.put("content","本轮没有足够的查询额度。");
            else {
                String name = "forbidden".equals(mode.get()) ? "other_tool" : "lookup_asset";
                String arguments = "invalid".equals(mode.get()) ? "{\"code\":123}" : "{\"code\":\"A-123\"}";
                var outCalls = message.putArray("tool_calls");
                for (int i=0; i<("oversized".equals(mode.get()) ? 9 : 1); i++)
                    outCalls.addObject().put("id","call_" + calls.get() + "_" + i).put("type","function").putObject("function")
                        .put("name",name).put("arguments",arguments);
            }
            write(exchange,root.toString());
        });

        String db = System.getenv("CREDIT_TEST_DB_URL"), user = System.getenv("CREDIT_TEST_DB_USER"), pass = System.getenv("CREDIT_TEST_DB_PASSWORD");
        var cleanup = new JdbcTemplate(new DriverManagerDataSource(db,user,pass));
        String schema = "ws_general_" + UUID.randomUUID().toString().replace("-","");
        cleanup.execute("CREATE SCHEMA " + schema);
        server.start();
        try {
            var ds = new DriverManagerDataSource(db + (db.contains("?") ? "&" : "?") + "currentSchema=" + schema,user,pass);
            var jdbc = new JdbcTemplate(ds);
            jdbc.execute("CREATE TABLE app_user(id bigint PRIMARY KEY, display_name text, tenant_id bigint,status int)");
            jdbc.execute("""
                CREATE TABLE conversation(id uuid PRIMARY KEY,user_id bigint,model_key text,title text,title_source text,
                title_updated_at timestamptz,updated_at timestamptz DEFAULT now(),deleted_at timestamptz,prompt_template_id uuid,prompt_template_name text,message_count int DEFAULT 0)
                """);
            new ResourceDatabasePopulator(new ClassPathResource("db/migration/V2__conversation_messages.sql"),
                new ClassPathResource("db/migration/V33__workshop_resources.sql"), new ClassPathResource("db/migration/V34__report_skill.sql"), new ClassPathResource("db/migration/V37__approve_workshop_report_mcp.sql"), new ClassPathResource("db/migration/V38__workshop_chat_mcp.sql"), new ClassPathResource("db/migration/V39__workshop_skill_tool_calls.sql"), new ClassPathResource("db/migration/V40__unify_mcp_approval.sql"), new ClassPathResource("db/migration/V41__generic_mcp_tool_scopes.sql"), new ClassPathResource("db/migration/V42__workshop_mcp_connections.sql"), new ClassPathResource("db/migration/V13__teams_and_team_administrators.sql"), new ClassPathResource("db/migration/V43__workshop_mcp_sharing_and_operations.sql")).execute(ds);
            jdbc.execute("ALTER TABLE conversation_message ADD version_group_id uuid, ADD version_index int, ADD active_version boolean, ADD superseded_at timestamptz");
            jdbc.execute("INSERT INTO app_user VALUES (1,'作者',7,1),(2,'同事',7,1),(3,'外组织',8,1)");
            String endpoint = origin + "/mcp";
            Path keyFile = secrets.resolve("master.key");
            var store = new WorkshopMcpConnectionStore(jdbc, keyFile.toString());
            var operations = new WorkshopMcpOperations(jdbc);
            var registry = new WorkshopMcpRegistry(json, "", null, store, operations);
            var services = new WorkshopChatMcpService(jdbc,json,registry);
            var mvc = MockMvcBuilders.standaloneSetup(new WorkshopController(jdbc, store),new WorkshopMcpCheckController(services),
                    new WorkshopMcpOperationsController(operations),
                    new WorkshopSkillChatController(services,json,new ConversationRepository(jdbc),jdbc,
                        new TransactionTemplate(new DataSourceTransactionManager(ds)),new AiServiceProperties(origin,30,"",10)))
                    .setControllerAdvice(new ReportSkillErrors())
                    .addMappedInterceptors(new String[]{"/api/report-skill/**","/api/workshop","/api/workshop/**"},new UserAuthenticationInterceptor())
                    .addMappedInterceptors(new String[]{"/api/admin/**"},new AdminAuthenticationInterceptor()).build();
            var owner = session(1);
            var colleague = session(2);
            var outside = session(3);
            var admin = new MockHttpSession(); admin.setAttribute(AdminSession.PRINCIPAL_KEY,"admin");
            String mcp = json.readTree(mvc.perform(multipart("/api/workshop").session(owner).header("X-Workshop-Action","publish")
                .param("kind","mcp").param("title","设备台账 MCP").param("description","组织台账").param("version","1").param("mcpUrl",endpoint)
                .param("authMode","bearer").param("key",expectedKey.get()))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsByteArray()).path("id").asText();
            String adminApi = "/api/admin/workshop/mcp-operations";
            String editUrl = "/api/workshop/" + mcp + "/mcp";
            String checkUrl = editUrl + "/check";
            String toolsUrl = editUrl + "/tools";
            UUID resourceId = UUID.fromString(mcp);
            mvc.perform(get("/api/workshop").session(colleague)).andExpect(content().json("[]"));
            mvc.perform(post(checkUrl).session(owner).header("X-Workshop-Action","check-mcp")).andExpect(status().isConflict());
            mvc.perform(put(adminApi+"/networks").session(colleague).header("X-Workshop-Action","save-mcp-networks")
                    .contentType("application/json").content("[\"127.0.0.0/24\"]")).andExpect(status().isUnauthorized());
            mvc.perform(put(adminApi+"/networks").session(admin).header("X-Workshop-Action","save-mcp-networks")
                    .contentType("application/json").content("[\"127.0.0.0/24\"]")).andExpect(status().isNoContent());
            mvc.perform(get(adminApi+"/networks").session(admin)).andExpect(jsonPath("$[0]").value("127.0.0.0/24"));
            assertThat(operations.permits(resourceId, endpoint + "/wrong", false)).isFalse();
            mvc.perform(post(checkUrl).session(owner).header("X-Workshop-Action","check-mcp"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.tools[0].name").value("lookup_asset"));
            var edit = json.createObjectNode().put("title","设备台账 MCP").put("description","团队台账")
                    .put("version","2").put("mcpUrl",endpoint).put("authMode","bearer");
            mvc.perform(put(editUrl).session(colleague).header("X-Workshop-Action","edit-mcp")
                    .contentType("application/json").content(edit.toString())).andExpect(status().isNotFound());
            var ownerListing = mvc.perform(get("/api/workshop").session(owner)).andExpect(status().isOk())
                    .andExpect(jsonPath("$[0].authMode").value("bearer")).andExpect(jsonPath("$[0].scope").value("private"))
                    .andReturn().getResponse().getContentAsString();
            assertThat(ownerListing).doesNotContain(expectedKey.get());
            var reopened = new WorkshopMcpConnectionStore(jdbc, keyFile.toString());
            var stored = reopened.find(resourceId, endpoint).orElseThrow();
            assertThat(new String(stored.encryptedKey(), StandardCharsets.ISO_8859_1)).doesNotContain(expectedKey.get());
            assertThat(reopened.bearer(resourceId, endpoint, stored)).isEqualTo(expectedKey.get());
            expectedKey.set("publisher-rotated-key");
            mvc.perform(post(checkUrl).session(owner).header("X-Workshop-Action","check-mcp")).andExpect(status().isBadGateway());
            mvc.perform(put(editUrl).session(owner).header("X-Workshop-Action","edit-mcp")
                    .contentType("application/json").content(edit.put("key",expectedKey.get()).toString())).andExpect(status().isNoContent());
            edit.remove("key");
            mvc.perform(put(toolsUrl).session(colleague).header("X-Workshop-Action","save-mcp-tools")
                .contentType("application/json").content("{\"tools\":[\"lookup_asset\"]}")).andExpect(status().isNotFound());
            mvc.perform(put(toolsUrl).session(owner).header("X-Workshop-Action","save-mcp-tools")
                .contentType("application/json").content("{\"tools\":[\"lookup_asset\"]}")).andExpect(status().isNoContent());
            assertThat(services.directTargets(1, null)).hasSize(1);
            assertThat(services.directTargets(2, null)).isEmpty();
            edit.put("scope","everyone");
            mvc.perform(put(editUrl).session(owner).header("X-Workshop-Action","edit-mcp")
                    .contentType("application/json").content(edit.toString())).andExpect(status().isNoContent());
            assertThat(services.directTargets(3, null)).hasSize(1);
            UUID team = UUID.randomUUID();
            jdbc.update("INSERT INTO team_space(id,name,owner_user_id) VALUES (?,'设备组',1)", team);
            jdbc.update("INSERT INTO team_member(team_id,user_id,member_role,added_by_user_id) VALUES (?,1,'owner',1),(?,2,'member',1)", team, team);
            edit.put("scope","teams").putArray("teamIds").add(team.toString());
            mvc.perform(put(editUrl).session(owner).header("X-Workshop-Action","edit-mcp")
                    .contentType("application/json").content(edit.toString())).andExpect(status().isNoContent());
            edit.remove("scope"); edit.remove("teamIds");
            assertThat(services.directTargets(2, null)).hasSize(1);
            assertThat(services.directTargets(3, null)).isEmpty();
            jdbc.update("DELETE FROM team_member WHERE team_id=? AND user_id=2", team);
            assertThat(services.directTargets(2, null)).isEmpty();
            jdbc.update("INSERT INTO team_member(team_id,user_id,member_role,added_by_user_id) VALUES (?,2,'member',1)", team);
            mvc.perform(put(adminApi+"/"+mcp+"/pause").session(admin).header("X-Workshop-Action","set-mcp-pause")
                    .contentType("application/json").content("{\"paused\":true,\"reason\":\"维护\"}")).andExpect(status().isNoContent());
            assertThat(services.directTargets(2, null)).isEmpty();
            mvc.perform(get(adminApi).session(admin)).andExpect(jsonPath("$[0].reason").value("维护"))
                    .andExpect(jsonPath("$[0].failures").value(1));
            mvc.perform(put(adminApi+"/"+mcp+"/pause").session(admin).header("X-Workshop-Action","set-mcp-pause")
                    .contentType("application/json").content("{\"paused\":false}")).andExpect(status().isNoContent());
            mvc.perform(get("/api/workshop").session(colleague)).andExpect(jsonPath("$[0].version").value("2"));
            String autoUrl="/api/report-skill/general/auto-chat";
            var autoBody = json.createObjectNode().put("model","tool-model").put("content","设备 A-123 在哪里？");
            mode.set("auto-tool");
            mvc.perform(post(autoUrl).session(colleague).header("X-Workshop-Action","run-mcp-chat")
                    .contentType("application/json").content(autoBody.toString())).andExpect(status().isOk())
                    .andExpect(jsonPath("$.content").value("设备在实验室甲。"));
            assertThat(calls.get()).isEqualTo(1);
            mode.set("auto-direct");
            mvc.perform(post(autoUrl).session(colleague).header("X-Workshop-Action","run-mcp-chat")
                    .contentType("application/json").content(autoBody.put("content","你好").toString())).andExpect(status().isOk())
                    .andExpect(jsonPath("$.content").value("你好。"));
            assertThat(calls.get()).isEqualTo(1);
            mvc.perform(post(autoUrl).session(outside).header("X-Workshop-Action","run-mcp-chat")
                    .contentType("application/json").content(autoBody.toString())).andExpect(status().isNoContent());
            calls.set(0);
            mode.set("valid");
            String skill;
            var zipBytes = new java.io.ByteArrayOutputStream();
            try (var zip = new java.util.zip.ZipOutputStream(zipBytes)) {
                zip.putNextEntry(new java.util.zip.ZipEntry("asset-lookup/SKILL.md"));
                zip.write("---\nname: asset-lookup\ndescription: Look up assets.\n---\n请用台账工具。\n".getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
            skill = json.readTree(mvc.perform(multipart("/api/workshop").file(new MockMultipartFile("file","asset.zip","application/zip",zipBytes.toByteArray()))
                .session(colleague).header("X-Workshop-Action","publish").param("kind","skill").param("title","设备台账查询")
                .param("description","查设备位置").param("version","2").param("requiredMcpId",mcp))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsByteArray()).path("id").asText();
            String base = "/api/report-skill/general";
            mvc.perform(get(base+"/skills").session(colleague)).andExpect(jsonPath("$[0].id").value(skill));
            mvc.perform(get(base+"/skills").session(colleague)).andExpect(jsonPath("$[0].maxToolCalls").value(12));
            String settings = "/api/workshop/" + skill + "/settings";
            mvc.perform(patch(settings).session(owner).header("X-Workshop-Action","update-skill-settings")
                .contentType("application/json").content("{\"maxToolCalls\":8}")).andExpect(status().isNotFound());
            mvc.perform(patch(settings).session(colleague).header("X-Workshop-Action","update-skill-settings")
                .contentType("application/json").content("{\"maxToolCalls\":31}")).andExpect(status().isBadRequest());
            mvc.perform(patch(settings).session(colleague).header("X-Workshop-Action","update-skill-settings")
                .contentType("application/json").content("{\"maxToolCalls\":8}")).andExpect(status().isNoContent());
            mvc.perform(get(base+"/skills").session(colleague)).andExpect(jsonPath("$[0].maxToolCalls").value(8));

            mvc.perform(get(base+"/skills").session(outside)).andExpect(content().json("[]"));
            var body = json.createObjectNode().put("skillId",skill).put("version","2").put("model","tool-model").put("content","A-123 在哪里？");
            for (String invalid : new String[]{"forbidden","invalid"}) {
                mode.set(invalid);
                mvc.perform(post(base+"/chat").session(colleague).header("X-Workshop-Action","run-skill")
                    .contentType("application/json").content(body.toString())).andExpect(status().isBadGateway());
            }
            assertThat(calls.get()).isZero();
            mode.set("valid");
            String conversation = json.readTree(mvc.perform(post(base+"/chat").session(colleague).header("X-Workshop-Action","run-skill")
                .contentType("application/json").content(body.toString())).andExpect(status().isOk())
                .andExpect(jsonPath("$.content").value("设备在实验室甲。")).andReturn().getResponse().getContentAsByteArray()).path("conversationId").asText();
            assertThat(jdbc.queryForObject("SELECT message_count FROM conversation WHERE id=?",Integer.class,UUID.fromString(conversation))).isEqualTo(2);
            body.put("conversationId",conversation);
            mvc.perform(post(base+"/chat").session(owner).header("X-Workshop-Action","run-skill")
                .contentType("application/json").content(body.toString())).andExpect(status().isNotFound());
            assertThat(calls.get()).isEqualTo(1);
            mode.set("followup");
            mvc.perform(post(base+"/chat").session(colleague).header("X-Workshop-Action","run-skill")
                .contentType("application/json").content(body.put("content","再告诉我一次。").toString())).andExpect(status().isOk())
                .andExpect(jsonPath("$.conversationId").value(conversation));
            assertThat(calls.get()).isEqualTo(2);
            assertThat(jdbc.queryForObject("SELECT message_count FROM conversation WHERE id=?",Integer.class,UUID.fromString(conversation))).isEqualTo(4);
            mode.set("budget");
            mvc.perform(post(base+"/chat").session(colleague).header("X-Workshop-Action","run-skill")
                .contentType("application/json").content(body.toString())).andExpect(status().isOk())
                .andExpect(jsonPath("$.content").value("设备在实验室甲。"));
            assertThat(calls.get()).isEqualTo(10); // two earlier calls plus exactly eight for this turn
            mode.set("oversized");
            mvc.perform(post(base+"/chat").session(colleague).header("X-Workshop-Action","run-skill")
                .contentType("application/json").content(body.toString())).andExpect(status().isOk())
                .andExpect(jsonPath("$.content").value("本轮没有足够的查询额度。"));
            assertThat(calls.get()).isEqualTo(10); // an over-budget batch is not executed

            String newEndpoint = origin + "/other-mcp";
            mvc.perform(put(editUrl).session(owner).header("X-Workshop-Action","edit-mcp")
                    .contentType("application/json").content(edit.put("mcpUrl",newEndpoint).toString())).andExpect(status().isBadRequest());
            assertThat(services.directTargets(2, null)).hasSize(1);
            mvc.perform(put(editUrl).session(owner).header("X-Workshop-Action","edit-mcp")
                    .contentType("application/json").content(edit.put("authMode","none").toString())).andExpect(status().isNoContent());
            assertThat(reopened.find(resourceId, newEndpoint).orElseThrow().hasKey()).isFalse();
            assertThat(services.directTargets(2, null)).isEmpty();
            mvc.perform(post(checkUrl).session(owner).header("X-Workshop-Action","check-mcp")).andExpect(status().isBadGateway());
            mvc.perform(put(editUrl).session(owner).header("X-Workshop-Action","edit-mcp")
                    .contentType("application/json").content(edit.put("mcpUrl",endpoint).toString())).andExpect(status().isNoContent());
            assertThat(reopened.find(resourceId, endpoint).orElseThrow().hasKey()).isFalse();
            mvc.perform(get(base+"/skills").session(colleague)).andExpect(content().json("[]"));
        } finally {
            server.stop(0);
            cleanup.execute("DROP SCHEMA " + schema + " CASCADE");
        }
    }
    private static void write(com.sun.net.httpserver.HttpExchange ex,String json) throws java.io.IOException {
        var bytes = json.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type","application/json");
        ex.sendResponseHeaders(200,bytes.length);
        try(var body=ex.getResponseBody()){body.write(bytes);}
    }
    private static MockHttpSession session(long user) {
        var session = new MockHttpSession(); session.setAttribute(UserSession.USER_ID_KEY,user); return session;
    }
}
