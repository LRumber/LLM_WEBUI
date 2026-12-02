package com.lmplatform.workshop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lmplatform.auth.config.UserAuthenticationInterceptor;
import com.lmplatform.auth.web.UserSession;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

@EnabledIfEnvironmentVariable(named = "CREDIT_TEST_DB_URL", matches = ".+")
class WorkshopIntegrationTest {
    @Test
    void sharesPublishedSkillAndMcpWithSecondAccountInSameOrganization() throws Exception {
        String url = System.getenv("CREDIT_TEST_DB_URL");
        String username = System.getenv("CREDIT_TEST_DB_USER");
        String password = System.getenv("CREDIT_TEST_DB_PASSWORD");
        var admin = new JdbcTemplate(new DriverManagerDataSource(url, username, password));
        String schema = "workshop_test_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("CREATE SCHEMA " + schema);
        try {
            var source = new DriverManagerDataSource(url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema, username, password);
            var jdbc = new JdbcTemplate(source);
            jdbc.execute("CREATE TABLE app_user (id bigint PRIMARY KEY, display_name text, tenant_id bigint, status int DEFAULT 1)");
            jdbc.execute("CREATE TABLE conversation (id uuid PRIMARY KEY)");
            new ResourceDatabasePopulator(new ClassPathResource("db/migration/V33__workshop_resources.sql"),
                    new ClassPathResource("db/migration/V34__report_skill.sql"),
                    new ClassPathResource("db/migration/V37__approve_workshop_report_mcp.sql"),
                    new ClassPathResource("db/migration/V38__workshop_chat_mcp.sql"),
                    new ClassPathResource("db/migration/V39__workshop_skill_tool_calls.sql"),
                    new ClassPathResource("db/migration/V40__unify_mcp_approval.sql"),
                    new ClassPathResource("db/migration/V41__generic_mcp_tool_scopes.sql"),
                    new ClassPathResource("db/migration/V42__workshop_mcp_connections.sql"), new ClassPathResource("db/migration/V13__teams_and_team_administrators.sql"), new ClassPathResource("db/migration/V43__workshop_mcp_sharing_and_operations.sql")).execute(source);
            jdbc.update("INSERT INTO app_user(id, display_name, tenant_id) VALUES (1, 'Alice', 7), (2, 'Bob', 7), (3, 'Charlie', 8)");
            var mvc = MockMvcBuilders.standaloneSetup(new WorkshopController(jdbc, null))
                    .addInterceptors(new UserAuthenticationInterceptor()).build();
            String base = "/api/workshop";
            var publisher = session(1);
            var colleague = session(2);
            var outsider = session(3);
            var mapper = new ObjectMapper();
            mvc.perform(get(base)).andExpect(status().isUnauthorized());
            String endpoint = "https://report.intra/mcp";
            String service = mapper.readTree(mvc.perform(multipart(base).session(publisher)
                            .header("X-Workshop-Action", "publish").param("kind", "mcp")
                            .param("title", "Report tools").param("description", "Connect to report tools")
                            .param("version", "1").param("mcpUrl", endpoint))
                    .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString()).path("id").asText();

            jdbc.update("UPDATE workshop_resource SET mcp_scope=NULL WHERE id=?", UUID.fromString(service));
            byte[] sample = Files.readAllBytes(Path.of("../examples/workshop/thermal-report.zip"));
            String skill = mapper.readTree(mvc.perform(multipart(base).file(new MockMultipartFile("file", "thermal-report.zip", "application/zip", sample))
                            .session(publisher).header("X-Workshop-Action", "publish").param("kind", "skill")
                            .param("title", "Report skill").param("description", "Draft a report")
                            .param("version", "1").param("requiredMcpId", service))
                    .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString()).path("id").asText();

            mvc.perform(get(base).session(colleague)).andExpect(status().isOk())
                    .andExpect(jsonPath("$[?(@.id=='" + service + "')].mcpUrl").value(endpoint))
                    .andExpect(jsonPath("$[?(@.id=='" + skill + "')].requiredMcpId").value(service));
            mvc.perform(get(base).session(outsider)).andExpect(content().json("[]"));
            String download = base + "/" + skill + "/download";
            var response = mvc.perform(get(download).session(colleague)).andExpect(status().isOk())
                    .andExpect(header().string("Content-Disposition", "attachment; filename=\"thermal-report.zip\""))
                    .andReturn().getResponse();
            assertThat(SkillArchive.read(response.getContentAsByteArray()).name()).isEqualTo("thermal-report");
            mvc.perform(get(download).session(outsider)).andExpect(status().isNotFound());
            mvc.perform(delete(base + "/" + skill).session(colleague).header("X-Workshop-Action", "withdraw"))
                    .andExpect(status().isNotFound());
            mvc.perform(delete(base + "/" + skill).session(publisher).header("X-Workshop-Action", "withdraw"))
                    .andExpect(status().isNoContent());
            mvc.perform(get(download).session(colleague)).andExpect(status().isNotFound());
        } finally {
            admin.execute("DROP SCHEMA " + schema + " CASCADE");
        }
    }

    private static MockHttpSession session(long id) {
        var session = new MockHttpSession();
        session.setAttribute(UserSession.USER_ID_KEY, id);
        return session;
    }
}
