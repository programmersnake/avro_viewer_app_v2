package com.dkostin.avro_viewer.app.util;

import lombok.experimental.UtilityClass;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Projects normalized record maps onto a selected ordered list of dot-notation field paths.
 */
@UtilityClass
public final class FieldProjector {

    public static Map<String, Object> project(Map<String, Object> normalizedRow, List<String> dotPaths) {
        if (normalizedRow == null) {
            return Map.of();
        }
        if (dotPaths == null || dotPaths.isEmpty()) {
            return normalizedRow;
        }
        Map<String, Object> out = LinkedHashMap.newLinkedHashMap(dotPaths.size());
        for (String path : dotPaths) {
            if (path == null || path.isBlank()) continue;
            String trimmed = path.trim();
            AvroPathResolver.ResolvedNode resolved = AvroPathResolver.resolve(normalizedRow, null, trimmed);
            out.put(trimmed, resolved.value());
        }
        return out;
    }
}
