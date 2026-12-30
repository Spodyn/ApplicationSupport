package com.unifiedsupportinbox.audit;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** Lists the fields that differ between two states, so the history says from what to what (DEC-LOG-VIEWS-001). */
final class AuditChanges {
    private static final int MAX_LENGTH = 500;
    /** Bookkeeping of a row, not something a person changed. */
    private static final java.util.Set<String> IGNORED = java.util.Set.of("id", "version", "createdAt", "updatedAt", "updatedBy",
            "previous", "presence", "lastLoginAt", "activeAssignedCases", "lastMessageAt", "lastTestAt", "lastTestOutcome",
            "lastTestErrorCode", "lastAssignedUserId", "health", "lastEventAt", "metadataJson", "configJson");
    /** The history says only that these changed. */
    private static final Pattern SECRET = Pattern.compile("password|secret|token|cipher|credential|apikey|privatekey|configref");

    private AuditChanges() {
    }

    static List<Map<String, Object>> between(ObjectMapper mapper, Object before, Object after) {
        List<Map<String, Object>> changes = new ArrayList<>();
        JsonNode left = mapper.valueToTree(before);
        JsonNode right = mapper.valueToTree(after);
        if (left.isObject() && right.isObject()) compare("", (ObjectNode) left, (ObjectNode) right, changes);
        return changes;
    }

    private static void compare(String prefix, ObjectNode before, ObjectNode after, List<Map<String, Object>> changes) {
        for (String field : after.propertyNames()) {
            if (IGNORED.contains(field)) continue;
            JsonNode left = before.path(field);
            JsonNode right = after.path(field);
            if (left.isObject() && right.isObject()) {
                compare(prefix + field + ".", (ObjectNode) left, (ObjectNode) right, changes);
            } else if (!same(left, right)) {
                Map<String, Object> change = new LinkedHashMap<>();
                change.put("field", prefix + field);
                if (SECRET.matcher(field.toLowerCase(Locale.ROOT)).find() && !right.isBoolean()) {
                    change.put("hidden", true);
                } else {
                    change.put("before", text(left));
                    change.put("after", text(right));
                }
                changes.add(change);
            }
        }
    }

    /** Lists read from the database without an order are equal when they hold the same values. */
    private static boolean same(JsonNode left, JsonNode right) {
        if (empty(left) && empty(right)) return true;
        if (left.isArray() && right.isArray() && left.size() == right.size()) return sorted(left).equals(sorted(right));
        return left.equals(right);
    }

    private static boolean empty(JsonNode value) {
        return value.isMissingNode() || value.isNull() || value.isString() && value.asString().isEmpty() || value.isArray() && value.isEmpty();
    }

    private static List<String> sorted(JsonNode array) {
        List<String> values = new ArrayList<>();
        array.forEach(value -> values.add(value.toString()));
        values.sort(null);
        return values;
    }

    private static String text(JsonNode value) {
        if (empty(value)) return "";
        String text;
        if (value.isArray()) {
            List<String> parts = new ArrayList<>();
            ((ArrayNode) value).forEach(item -> parts.add(item.isObject() ? row(item) : item.asString()));
            text = String.join(", ", parts);
        } else {
            text = value.isObject() ? row(value) : value.asString();
        }
        return text.length() <= MAX_LENGTH ? text : text.substring(0, MAX_LENGTH) + "…";
    }

    private static String row(JsonNode object) {
        List<String> parts = new ArrayList<>();
        for (String field : object.propertyNames()) {
            JsonNode value = object.get(field);
            if (!IGNORED.contains(field) && !empty(value) && !SECRET.matcher(field.toLowerCase(Locale.ROOT)).find()) parts.add(text(value));
        }
        return String.join(" ", parts);
    }
}
