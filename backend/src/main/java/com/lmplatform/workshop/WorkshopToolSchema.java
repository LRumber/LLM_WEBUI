package com.lmplatform.workshop;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Set;

/** Deliberately accepts an inline JSON Schema subset; never resolves remote references. */
final class WorkshopToolSchema {
    private static final Set<String> TYPES = Set.of("object", "array", "string", "integer", "number", "boolean", "null");
    private static final Set<String> KEYS = Set.of("type", "properties", "required", "additionalProperties", "items",
            "enum", "const", "description", "title", "default", "examples", "anyOf", "minLength", "maxLength",
            "minItems", "maxItems", "minimum", "maximum", "$schema");
    private WorkshopToolSchema() {}

    static boolean supported(JsonNode node) {
        return "object".equals(node.path("type").asText()) && schema(node, 0);
    }

    private static boolean schema(JsonNode node, int depth) {
        if (depth > 8 || !node.isObject()) return false;
        var names = node.fieldNames();
        while (names.hasNext()) if (!KEYS.contains(names.next())) return false;
        if (node.has("additionalProperties") && !node.path("additionalProperties").isBoolean()) return false;
        if (node.has("properties")) {
            if (!node.path("properties").isObject() || node.path("properties").size() > 50) return false;
            for (var child : node.path("properties")) if (!schema(child, depth + 1)) return false;
        }
        if (node.has("items") && !schema(node.path("items"), depth + 1)) return false;
        if (node.has("type") && !TYPES.contains(node.path("type").asText())) return false;
        if (node.has("required")) {
            if (!node.path("required").isArray()) return false;
            for (var key : node.path("required")) if (!key.isTextual() || !node.path("properties").has(key.asText())) return false;
        }
        if (node.has("enum") && !node.path("enum").isArray()) return false;
        if (node.has("anyOf")) {
            if (!node.path("anyOf").isArray() || node.path("anyOf").isEmpty() || node.path("anyOf").size() > 8) return false;
            for (var option : node.path("anyOf")) if (!schema(option, depth + 1)) return false;
        }
        for (String key : Set.of("minLength", "maxLength", "minItems", "maxItems"))
            if (node.has(key) && (!node.path(key).isIntegralNumber() || !node.path(key).canConvertToInt() || node.path(key).asInt() < 0)) return false;
        return (!node.has("minimum") || node.path("minimum").isNumber()) && (!node.has("maximum") || node.path("maximum").isNumber());
    }

    static boolean accepts(JsonNode s, JsonNode value, int depth) {
        if (depth > 10) return false;
        boolean matching = switch (s.path("type").asText()) {
            case "object" -> value.isObject(); case "array" -> value.isArray(); case "string" -> value.isTextual();
            case "integer" -> value.isIntegralNumber(); case "number" -> value.isNumber();
            case "boolean" -> value.isBoolean(); case "null" -> value.isNull(); default -> true;
        };
        if (!matching || (s.has("const") && !s.get("const").equals(value))) return false;
        if (s.has("enum")) {
            boolean found = false;
            for (var choice : s.path("enum")) if (choice.equals(value)) found = true;
            if (!found) return false;
        }
        if (s.has("anyOf")) {
            boolean found = false;
            for (var option : s.path("anyOf")) if (accepts(option, value, depth + 1)) found = true;
            if (!found) return false;
        }
        if (value.isObject() && (s.has("properties") || "object".equals(s.path("type").asText()))) {
            for (var key : s.path("required")) if (!value.has(key.asText())) return false;
            var fields = value.fields();
            while (fields.hasNext()) {
                var field = fields.next();
                var property = s.path("properties").path(field.getKey());
                if (property.isMissingNode() || !accepts(property, field.getValue(), depth + 1)) return false;
            }
        }
        if (value.isArray()) {
            if (!size(s, value.size(), "Items", 100)) return false;
            if (s.has("items")) for (var item : value) if (!accepts(s.get("items"), item, depth + 1)) return false;
        }
        if (value.isTextual() && !size(s, value.asText().codePointCount(0, value.asText().length()), "Length", 8000)) return false;
        if (value.isNumber()) {
            var number = value.decimalValue();
            if (s.has("minimum") && number.compareTo(s.get("minimum").decimalValue()) < 0) return false;
            if (s.has("maximum") && number.compareTo(s.get("maximum").decimalValue()) > 0) return false;
        }
        return true;
    }

    private static boolean size(JsonNode s, int n, String suffix, int limit) {
        return n >= s.path("min" + suffix).asInt(0) && n <= Math.min(limit, s.path("max" + suffix).asInt(limit));
    }
}
