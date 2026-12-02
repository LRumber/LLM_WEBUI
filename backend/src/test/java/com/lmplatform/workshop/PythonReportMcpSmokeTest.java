package com.lmplatform.workshop;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Base64;
import java.util.zip.ZipInputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** Optional protocol smoke test against python -m mcp_server.server in APP_MODE=mock. */
@EnabledIfEnvironmentVariable(named = "TEST_PYTHON_REPORT_MCP_URL", matches = ".+")
class PythonReportMcpSmokeTest {
    @Test
    void readsActualFastMcpTemplatesSnapshotAndWord() throws Exception {
        var json = new ObjectMapper();
        var client = new ReportMcpClient(System.getenv("TEST_PYTHON_REPORT_MCP_URL"),
                System.getenv().getOrDefault("TEST_PYTHON_REPORT_MCP_TOKEN", ""), 30, json);
        client.verifyTools();
        try (var session = client.open()) {
            var experiments = session.call("list_experiments", json.createObjectNode()).path("data");
            assertThat(experiments.isArray()).isTrue();
            String code = experiments.get(0).path("code").asText();
            var context = session.call("get_experiment_context", json.createObjectNode().put("experiment_code", code));
            assertThat(context.path("data").path("stage_readiness").path("ready").asBoolean()).isTrue();
            var templates = session.call("list_report_templates", json.createObjectNode()).path("data");
            assertThat(templates.get(0).path("id").asText("missing")).isEmpty();
            var confirmed = json.createObjectNode().put("experiment_code", code).put("template_id", "").put("include_preview", true);
            confirmed.putObject("contamination").put("enabled", false);
            var prepared = session.call("prepare_report", confirmed);
            assertThat(prepared.path("ok").asBoolean()).isTrue();
            String overview = prepared.path("data").path("preview").path("narrative").path("overview").asText();
            assertThat(overview).isNotBlank();
            String trace = prepared.path("trace_id").asText();
            var render = json.createObjectNode().put("snapshot_id", prepared.path("data").path("snapshot_id").asText())
                    .put("overview", "依据试验记录整理。");
            var summaries = render.putObject("device_summaries");
            for (String kind : new String[] {"vacuum","cryo","turntable","collimator"}) summaries.put(kind, "设备数据见相应统计表。");
            var response = session.call("render_report_document", render);
            assertThat(response.path("ok").asBoolean()).isTrue();
            assertThat(response.path("trace_id").asText()).isEqualTo(trace);
            var artifact = response.path("data");
            var output = new ByteArrayOutputStream();
            int offset = 0;
            for (int i = 0; i < 256; i++) {
                var read = session.call("read_report_artifact", json.createObjectNode().put("artifact_id", artifact.path("artifact_id").asText()).put("offset", offset));
                assertThat(read.path("ok").asBoolean()).isTrue();
                var part = read.path("data");
                assertThat(part.path("offset").asInt(-1)).isEqualTo(offset);
                output.writeBytes(Base64.getDecoder().decode(part.path("content_base64").asText()));
                if (part.path("next_offset").isNull()) break;
                offset = part.path("next_offset").asInt();
            }
            assertThat(output.size()).isEqualTo(artifact.path("size_bytes").asInt());
            try (var word = new ZipInputStream(new ByteArrayInputStream(output.toByteArray()))) {
                boolean documentFound = false;
                for (var entry = word.getNextEntry(); entry != null; entry = word.getNextEntry()) {
                    if (entry.getName().equals("word/document.xml")) {
                        String document = new String(word.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
                        assertThat(document).contains(overview).doesNotContain("依据试验记录整理");
                        documentFound = true;
                    }
                }
                assertThat(documentFound).isTrue();
            }
        }
    }
}
