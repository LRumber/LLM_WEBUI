package com.lmplatform.workshop;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.HashSet;
import java.util.Set;

final class ReportReview {
    private static final Set<String> SECTIONS = Set.of("overview", "stages", "vacuum", "cryo",
            "turntable", "collimator", "contamination", "compliance", "conclusion");
    private static final Set<String> SECTION_STATES = Set.of("pending", "running", "ready", "needs_review", "skipped");
    private static final Set<String> EDITABLE_PROSE = Set.of("vacuum", "cryo", "turntable", "collimator");

    record State(ObjectNode content, long revision, boolean reviewing, int finished) {}

    static boolean isReadOnlyProse(String sectionId) {
        return "overview".equals(sectionId) || "conclusion".equals(sectionId) || "summary".equals(sectionId);
    }

    static ObjectNode preparationContent(JsonNode data, ObjectMapper mapper) {
        if (!data.path("sections").isArray() || data.path("sections").size() > 10) throw ReportMcpClient.invalid();
        var content = mapper.createObjectNode();
        var sections = content.putArray("sections");
        var anomalies = content.putArray("anomalies");
        var charts = content.putObject("charts");
        var narrative = content.putObject("narrative");
        var summaries = narrative.putObject("device_summaries");
        var seen = new HashSet<String>();
        for (var item : data.path("sections")) {
            String original = item.path("section_id").asText();
            String key = switch (original) { case "procedure" -> "stages"; case "summary" -> "conclusion"; default -> original; };
            if ((!SECTIONS.contains(key) && !"issues".equals(key)) || !seen.add(key)) throw ReportMcpClient.invalid();
            String status = item.path("status").asText();
            if ("not_applicable".equals(status)) status = "skipped";
            if (!SECTION_STATES.contains(status)) throw ReportMcpClient.invalid();
            var entry = sections.addObject().put("section_id", key).put("status", status);
            for (var field : item.path("editable_fields")) {
                if ("text".equals(field.asText()) && Set.of("ready", "needs_review").contains(status)
                        && EDITABLE_PROSE.contains(key)
                        && item.path("text").isTextual()) {
                    var editable = item.path("editable_text");
                    entry.put("editable_field", "text").put("editable_text",
                            editable.isTextual() ? editable.asText() : item.path("text").asText());
                    break;
                }
                if ("notes".equals(field.asText()) && EDITABLE_PROSE.contains(key))
                    entry.put("editable_text", item.path("notes").asText());
            }
            if (Set.of("pending", "skipped").contains(status)) continue;
            switch (key) {
                case "overview", "conclusion" -> narrative.put(key, item.path("text").asText());
                case "stages" -> {
                    var rows = content.putArray("stages");
                    for (var row : item.path("rows")) {
                        var values = rows.addArray().add(row.path("name").asText())
                                .add(row.path("started_at").asText()).add(row.path("ended_at").asText());
                        if (row.path("display_time").isTextual()) values.add(row.path("display_time").asText());
                    }
                }
                case "compliance" -> content.set("compliance", item.path("rows"));
                case "contamination" -> content.set("contamination", item.path("details"));
                case "issues" -> content.set("issues", item.path("entries"));
                default -> {
                    summaries.put(key, item.path("text").asText());
                    var chart = item.path("chart");
                    var view = charts.putObject(key);
                    if ("image/png".equals(chart.path("media_type").asText())) view.put("png", chart.path("content_base64").asText());
                    else if (chart.path("message").isTextual()) view.set("message", chart.path("message"));
                    for (var anomaly : item.path("anomalies")) {
                        String id = anomaly.path("anomaly_id").asText();
                        if (!id.matches("[A-Za-z0-9_-]{1,100}")) throw ReportMcpClient.invalid();
                        var row = anomalies.addObject().put("anomaly_id", id).put("section_id", key)
                                .put("status", "pending_review".equals(anomaly.path("status").asText()) ? "pending" : "resolved")
                                .put("blocks_export", anomaly.path("affects_compliance").asBoolean())
                                .put("metric_label", "有效判定时段最大压力").put("unit", "Pa");
                        for (String field : Set.of("point", "started_at", "ended_at", "ratio"))
                            if (!anomaly.path(field).isMissingNode()) row.put(field, anomaly.path(field).asText());
                        row.put("before_value", anomaly.path("before").asText(""))
                                .put("after_value", anomaly.path("after").asText(""));
                        var review = anomaly.path("review");
                        if (review.isObject()) row.put("explanation", review.path("explanation").asText())
                                .put("actual_value", review.path("actual_value_pa").asText()).put("basis", review.path("basis").asText());
                    }
                }
            }
        }
        boolean pending = !data.path("review_requests").isEmpty();
        for (var item : anomalies)
            if ("pending".equals(item.path("status").asText()) && item.path("blocks_export").asBoolean()) pending = true;
        content.put("exportReady", data.path("export_ready").asBoolean() && "ready".equals(data.path("status").asText()) && !pending);
        content.put("publishedReview", true);
        return content;
    }

    static State read(JsonNode data, ObjectMapper mapper) {
        var version = data.path("snapshot_version");
        var sections = data.path("sections");
        var anomalies = data.path("anomalies");
        String state = data.path("status").asText();
        if (!version.isIntegralNumber() || !version.canConvertToLong() || version.longValue() <= 0
                || version.longValue() > 9_007_199_254_740_991L
                || !Set.of("running", "review").contains(state) || !data.path("preview").isObject()
                || !sections.isArray() || !anomalies.isArray() || anomalies.size() > 100
                || !data.path("export_ready").isBoolean()) throw ReportMcpClient.invalid();
        var seen = new HashSet<String>();
        int finished = 0;
        boolean pending = false;
        for (var section : sections) {
            String id = section.path("section_id").asText();
            String status = section.path("status").asText();
            if (!SECTIONS.contains(id) || !seen.add(id) || !SECTION_STATES.contains(status)
                    || (section.has("editable_text") && (!section.path("editable_text").isTextual()
                    || section.path("editable_text").asText().length() > 4000))) throw ReportMcpClient.invalid();
            if (Set.of("ready", "needs_review", "skipped").contains(status)) finished++;
            if ("needs_review".equals(status)) pending = true;
        }
        var anomalyIds = new HashSet<String>();
        for (var anomaly : anomalies) {
            var id = anomaly.path("anomaly_id").asText();
            if (!id.matches("[A-Za-z0-9_-]{1,100}") || !anomalyIds.add(id)
                    || !seen.contains(anomaly.path("section_id").asText())
                    || !Set.of("pending", "resolved").contains(anomaly.path("status").asText())
                    || !anomaly.path("blocks_export").isBoolean()) throw ReportMcpClient.invalid();
            if ("pending".equals(anomaly.path("status").asText()) && anomaly.path("blocks_export").asBoolean()) {
                if (!anomaly.path("metric_label").isTextual() || !anomaly.path("unit").isTextual()) throw ReportMcpClient.invalid();
                pending = true;
            }
        }
        boolean reviewing = "review".equals(state);
        if (reviewing && (!seen.equals(SECTIONS) || finished != SECTIONS.size())) throw ReportMcpClient.invalid();
        boolean ready = reviewing && !pending && data.path("export_ready").asBoolean();
        var out = mapper.createObjectNode();
        var preview = data.path("preview");
        for (String field : Set.of("title", "narrative", "stages", "charts", "compliance", "contamination")) {
            if (preview.has(field)) out.set(field, preview.get(field));
        }
        out.set("sections", sections);
        out.set("anomalies", anomalies);
        out.put("exportReady", ready);
        return new State(out, version.longValue(), reviewing, finished);
    }

    private ReportReview() {}
}
