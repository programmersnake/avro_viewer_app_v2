package com.dkostin.avro_viewer.app.util;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class FieldProjectorTest {

    @Test
    void projectsRootNestedArrayAndMissingPathsInOrder() {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", "node-7");
        row.put("meta", Map.of("region", "eu-central", "zone", "z1"));
        row.put("sensors", List.of(
                Map.of("code", "S1", "reading", 12.5),
                Map.of("code", "S2", "reading", 14.0)
        ));
        row.put("ignored", "secret");

        Map<String, Object> projected = FieldProjector.project(
                row,
                List.of("meta.region", "id", "sensors.0.code", "sensors.reading", "missing.field")
        );

        assertEquals(
                List.of("meta.region", "id", "sensors.0.code", "sensors.reading", "missing.field"),
                List.copyOf(projected.keySet())
        );
        assertEquals("eu-central", projected.get("meta.region"));
        assertEquals("node-7", projected.get("id"));
        assertEquals("S1", projected.get("sensors.0.code"));
        assertEquals(List.of(12.5, 14.0), projected.get("sensors.reading"));
        assertNull(projected.get("missing.field"));
        assertFalse(projected.containsKey("ignored"));
    }
}
