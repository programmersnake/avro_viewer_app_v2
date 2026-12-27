package com.dkostin.avro_viewer.app.util;

import lombok.experimental.UtilityClass;
import org.apache.avro.Schema;
import org.apache.avro.generic.IndexedRecord;
import org.apache.avro.util.Utf8;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * Resolves dot-notation paths against native Avro structures ({@link IndexedRecord},
 * {@code Map<Utf8, V>}, {@code GenericArray}) as well as normalized Java maps and lists.
 */
@UtilityClass
public final class AvroPathResolver {

    public record ResolvedNode(Object value, Schema schema) {}

    public static ResolvedNode resolve(Object root, Schema rootSchema, String dotPath) {
        if (root == null || dotPath == null || dotPath.isBlank()) {
            return new ResolvedNode(root, rootSchema);
        }
        String[] segments = dotPath.split("\\.");
        return resolveSegments(root, rootSchema, segments, 0);
    }

    public static ResolvedNode resolveSegments(Object node, Schema schema, String[] path, int index) {
        if (node == null || index >= path.length) {
            return new ResolvedNode(node, schema);
        }
        String segment = path[index];
        Schema unwrappedSchema = AvroUnions.resolveBranch(schema, node);

        if (node instanceof IndexedRecord rec) {
            Schema recSchema = unwrappedSchema != null ? unwrappedSchema : rec.getSchema();
            Schema.Field f = recSchema.getField(segment);
            if (f == null) {
                return new ResolvedNode(null, null);
            }
            return resolveSegments(rec.get(f.pos()), f.schema(), path, index + 1);
        }

        if (node instanceof Map<?, ?> map) {
            Schema valSchema = unwrappedSchema != null && unwrappedSchema.getType() == Schema.Type.MAP
                    ? unwrappedSchema.getValueType()
                    : null;
            Object next = lookupMapValue(map, segment);
            return resolveSegments(next, valSchema, path, index + 1);
        }

        if (node instanceof List<?> list && isNonNegativeInteger(segment)) {
            int idx;
            try {
                idx = Integer.parseInt(segment);
            } catch (NumberFormatException ignored) {
                return new ResolvedNode(null, null);
            }
            if (idx < 0 || idx >= list.size()) {
                return new ResolvedNode(null, null);
            }
            Schema elemSchema = unwrappedSchema != null && unwrappedSchema.getType() == Schema.Type.ARRAY
                    ? unwrappedSchema.getElementType()
                    : null;
            return resolveSegments(list.get(idx), elemSchema, path, index + 1);
        }

        if (node instanceof Collection<?> coll) {
            Schema elemSchema = unwrappedSchema != null && unwrappedSchema.getType() == Schema.Type.ARRAY
                    ? unwrappedSchema.getElementType()
                    : null;
            List<Object> results = new ArrayList<>();
            Schema resolvedLeafSchema = null;
            for (Object item : coll) {
                ResolvedNode res = resolveSegments(item, elemSchema, path, index);
                if (res.value() != null) {
                    if (res.value() instanceof Collection<?> subColl) {
                        results.addAll(subColl);
                        if (resolvedLeafSchema == null && res.schema() != null) {
                            Schema subSchema = AvroUnions.resolveBranch(res.schema(), subColl);
                            resolvedLeafSchema = (subSchema != null && subSchema.getType() == Schema.Type.ARRAY)
                                    ? subSchema.getElementType()
                                    : res.schema();
                        }
                    } else {
                        results.add(res.value());
                        if (resolvedLeafSchema == null && res.schema() != null) {
                            resolvedLeafSchema = res.schema();
                        }
                    }
                }
            }
            Schema arrayResultSchema = resolvedLeafSchema != null ? Schema.createArray(resolvedLeafSchema) : null;
            return new ResolvedNode(results.isEmpty() ? null : results, arrayResultSchema);
        }

        return new ResolvedNode(null, null);
    }

    private static boolean isNonNegativeInteger(String s) {
        if (s == null || s.isEmpty()) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return true;
    }

    /**
     * Looks up a String key in a Map that may hold either String keys or Avro Utf8 keys.
     */
    public static Object lookupMapValue(Map<?, ?> map, String key) {
        if (map == null || key == null) {
            return null;
        }
        Object direct = map.get(key);
        if (direct != null || map.containsKey(key)) {
            return direct;
        }
        Utf8 utf8Key = new Utf8(key);
        Object utf8Val = map.get(utf8Key);
        if (utf8Val != null || map.containsKey(utf8Key)) {
            return utf8Val;
        }
        return null;
    }
}
