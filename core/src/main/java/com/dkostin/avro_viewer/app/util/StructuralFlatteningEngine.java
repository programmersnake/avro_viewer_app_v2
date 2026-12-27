package com.dkostin.avro_viewer.app.util;

import com.dkostin.avro_viewer.app.config.FlatteningConfig;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Pure, stateless engine that traverses JSON or normalized Java structures to convert
 * hierarchical values into flat key-value pairs suitable for CSV columns.
 */
@Slf4j
public final class StructuralFlatteningEngine {

    private StructuralFlatteningEngine() {
        // Stateless utility class
    }

    /**
     * Entry point to flatten a {@link JsonNode} according to the provided config.
     */
    public static Map<String, String> flatten(JsonNode node, FlatteningConfig config) {
        Map<String, String> flatRow = new LinkedHashMap<>();
        if (node == null || node.isMissingNode() || node.isNull()) {
            return flatRow;
        }

        if (!config.deepFlattening()) {
            if (node.isObject()) {
                for (Map.Entry<String, JsonNode> entry : node.properties()) {
                    String key = entry.getKey();
                    JsonNode val = entry.getValue();
                    if (val.isNull()) {
                        putWithCollision(flatRow, key, "");
                    } else if (val.isValueNode()) {
                        putWithCollision(flatRow, key, valueNodeToString(val));
                    } else {
                        putWithCollision(flatRow, key, val.toString());
                    }
                }
            } else {
                putWithCollision(flatRow, "value", node.toString());
            }
        } else {
            flattenDeep("", node, flatRow, config.indexBasedSuffixing());
        }

        return flatRow;
    }

    /**
     * Direct flattening entry point for already-normalized Java {@link Map} rows,
     * eliminating intermediate JSON serialization and {@link JsonNode} reparsing.
     */
    public static Map<String, String> flattenMap(Map<String, Object> root, FlatteningConfig config) {
        Map<String, String> flatRow = new LinkedHashMap<>();
        if (root == null || root.isEmpty()) {
            return flatRow;
        }

        if (!config.deepFlattening()) {
            for (Map.Entry<String, Object> entry : root.entrySet()) {
                String key = entry.getKey();
                Object val = entry.getValue();
                if (val == null) {
                    putWithCollision(flatRow, key, "");
                } else if (val instanceof Map<?, ?> || val instanceof Collection<?>) {
                    putWithCollision(flatRow, key, JsonSerializer.toCompactJson(val));
                } else {
                    putWithCollision(flatRow, key, scalarToString(val));
                }
            }
        } else {
            flattenMapDeep("", root, flatRow, config.indexBasedSuffixing());
        }

        return flatRow;
    }

    private static void flattenDeep(String currentPath, JsonNode node, Map<String, String> flatRow, boolean indexBasedSuffixing) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            if (!currentPath.isEmpty()) {
                putWithCollision(flatRow, currentPath, "");
            }
            return;
        }

        if (node.isObject()) {
            for (Map.Entry<String, JsonNode> entry : node.properties()) {
                String nextPath = currentPath.isEmpty() ? entry.getKey() : currentPath + "." + entry.getKey();
                flattenDeep(nextPath, entry.getValue(), flatRow, indexBasedSuffixing);
            }
        } else if (node.isArray()) {
            if (indexBasedSuffixing) {
                for (int i = 0; i < node.size(); i++) {
                    String nextPath = currentPath.isEmpty() ? String.valueOf(i) : currentPath + "." + i;
                    flattenDeep(nextPath, node.get(i), flatRow, indexBasedSuffixing);
                }
            } else {
                putWithCollision(flatRow, currentPath, node.toString());
            }
        } else if (node.isValueNode()) {
            putWithCollision(flatRow, currentPath, valueNodeToString(node));
        }
    }

    private static void flattenMapDeep(String currentPath, Object node, Map<String, String> flatRow, boolean indexBasedSuffixing) {
        if (node == null) {
            if (!currentPath.isEmpty()) {
                putWithCollision(flatRow, currentPath, "");
            }
            return;
        }

        if (node instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                String key = String.valueOf(entry.getKey());
                String nextPath = currentPath.isEmpty() ? key : currentPath + "." + key;
                flattenMapDeep(nextPath, entry.getValue(), flatRow, indexBasedSuffixing);
            }
        } else if (node instanceof Collection<?> coll) {
            if (indexBasedSuffixing) {
                int i = 0;
                for (Object item : coll) {
                    String nextPath = currentPath.isEmpty() ? String.valueOf(i) : currentPath + "." + i;
                    flattenMapDeep(nextPath, item, flatRow, indexBasedSuffixing);
                    i++;
                }
            } else {
                putWithCollision(flatRow, currentPath, JsonSerializer.toCompactJson(coll));
            }
        } else {
            putWithCollision(flatRow, currentPath, scalarToString(node));
        }
    }

    private static String valueNodeToString(JsonNode node) {
        if (node.isBigDecimal()) {
            return node.decimalValue().stripTrailingZeros().toPlainString();
        }
        if (node.isString()) {
            return node.stringValue();
        }
        return node.toString();
    }

    private static String scalarToString(Object val) {
        if (val instanceof BigDecimal bd) {
            return bd.stripTrailingZeros().toPlainString();
        }
        if (val instanceof Double d) {
            return Double.isFinite(d) ? BigDecimal.valueOf(d).stripTrailingZeros().toPlainString() : Double.toString(d);
        }
        if (val instanceof Float f) {
            return Float.isFinite(f) ? new BigDecimal(Float.toString(f)).stripTrailingZeros().toPlainString() : Float.toString(f);
        }
        if (val instanceof String s) {
            return s;
        }
        return String.valueOf(val);
    }

    private static void putWithCollision(Map<String, String> flatRow, String baseKey, String value) {
        if (!flatRow.containsKey(baseKey)) {
            flatRow.put(baseKey, value);
        } else {
            int index = 1;
            String resolvedKey;
            do {
                resolvedKey = baseKey + "_" + index;
                index++;
            } while (flatRow.containsKey(resolvedKey));
            log.warn("Column name collision detected: path '{}' resolved to '{}'", baseKey, resolvedKey);
            flatRow.put(resolvedKey, value);
        }
    }
}
