package com.dkostin.avro_viewer.app.util;

import lombok.experimental.UtilityClass;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonGenerator;
import tools.jackson.core.StreamWriteFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.ValueSerializer;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.module.SimpleModule;

import java.io.IOException;
import java.io.Writer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

@Slf4j
@UtilityClass
public final class JsonSerializer {

    private static final ObjectMapper MAPPER;
    private static final ObjectMapper COMPACT_MAPPER;

    static {
        SimpleModule module = new SimpleModule();
        module.addSerializer(java.math.BigDecimal.class, new ValueSerializer<>() {
            @Override
            public void serialize(java.math.BigDecimal value, JsonGenerator gen, SerializationContext serializers) {
                gen.writeNumber(PresentationFormatter.formatBigDecimal(value));
            }
        });

        MAPPER = JsonMapper.builder()
                .findAndAddModules()
                .enable(StreamWriteFeature.WRITE_BIGDECIMAL_AS_PLAIN)
                .enable(SerializationFeature.INDENT_OUTPUT)
                .addModule(module)
                .build();

        COMPACT_MAPPER = JsonMapper.builder()
                .findAndAddModules()
                .enable(StreamWriteFeature.WRITE_BIGDECIMAL_AS_PLAIN)
                .addModule(module)
                .build();
    }

    public static String toCompactJson(Object object) {
        try {
            return COMPACT_MAPPER.writeValueAsString(toSerializable(object));
        } catch (JacksonException e) {
            throw new IllegalStateException("Failed to serialize object to JSON", e);
        }
    }

    public static String toJsonSafe(Object object) {
        try {
            return MAPPER.writeValueAsString(toSerializable(object));
        } catch (JacksonException e) {
            throw new IllegalStateException("Failed to serialize object to JSON", e);
        }
    }

    public static void writeJsonSafe(Writer writer, Object object) {
        try {
            MAPPER.writeValue(writer, toSerializable(object));
        } catch (JacksonException e) {
            throw new IllegalStateException("Failed to serialize object to JSON", e);
        }
    }

    public static void writeCompactJson(Writer writer, Object object) {
        try {
            COMPACT_MAPPER.writeValue(writer, toSerializable(object));
        } catch (JacksonException e) {
            throw new IllegalStateException("Failed to serialize object to JSON", e);
        }
    }

    /**
     * Opens a streaming JSON array writer backed by {@link Writer} so large exports
     * emit records in O(1) memory without buffering the entire result list.
     */
    public static JsonArrayStreamWriter openJsonArrayWriter(Writer writer, boolean pretty) throws IOException {
        return new JsonArrayStreamWriter(writer, pretty);
    }

    public static final class JsonArrayStreamWriter implements AutoCloseable {
        private final Writer writer;
        private final ObjectMapper mapper;
        private final boolean pretty;
        private boolean started = false;
        private boolean hasItems = false;
        private boolean closed = false;

        private JsonArrayStreamWriter(Writer writer, boolean pretty) {
            this.writer = writer;
            this.mapper = pretty ? MAPPER : COMPACT_MAPPER;
            this.pretty = pretty;
        }

        public void writeElement(Object item) throws IOException {
            if (!started) {
                writer.write('[');
                if (pretty) {
                    writer.write('\n');
                }
                started = true;
            }
            if (hasItems) {
                writer.write(pretty ? ",\n" : ",");
            }
            try {
                writer.write(mapper.writeValueAsString(toSerializable(item)));
            } catch (JacksonException e) {
                throw new IllegalStateException("Failed to serialize element to JSON", e);
            }
            hasItems = true;
        }

        @Override
        public void close() throws IOException {
            if (closed) {
                return;
            }
            closed = true;
            if (!started) {
                writer.write("[]");
            } else {
                if (pretty) {
                    writer.write('\n');
                }
                writer.write(']');
            }
        }
    }

    /**
     * Converts container types (e.g. JavaFX ObservableList, custom Map impls, Java records)
     * to standard Java collections that Jackson can serialize without module-system reflection
     * issues. Fast-paths already-clean JDK trees with zero allocation.
     */
    private static Object toSerializable(Object object) {
        if (object == null || isDirectlySerializable(object)) {
            return object;
        }

        if (object instanceof Map<?, ?> map) {
            Map<String, Object> out = LinkedHashMap.newLinkedHashMap(map.size());
            for (var e : map.entrySet()) {
                out.put(String.valueOf(e.getKey()), toSerializable(e.getValue()));
            }
            return out;
        }

        if (object instanceof Collection<?> coll) {
            var list = new ArrayList<>(coll.size());
            for (Object item : coll) {
                list.add(toSerializable(item));
            }
            return list;
        }

        // Convert Java records cleanly into maps to avoid JPMS reflection issues
        if (object.getClass().isRecord()) {
            var components = object.getClass().getRecordComponents();
            Map<String, Object> out = LinkedHashMap.newLinkedHashMap(components.length);
            for (var c : components) {
                try {
                    out.put(c.getName(), toSerializable(c.getAccessor().invoke(object)));
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException("Failed to read record component " + c.getName(), e);
                }
            }
            return out;
        }

        // Defensive fallback: stringify any non-standard types that Jackson can't handle natively
        log.debug("toSerializable: converting unknown type {} to String via valueOf()", object.getClass().getName());
        return String.valueOf(object);
    }

    private static boolean isDirectlySerializable(Object object) {
        if (object == null || object instanceof String || object instanceof Number
                || object instanceof Boolean || object instanceof JsonNode) {
            return true;
        }
        Class<?> cls = object.getClass();
        if (cls == LinkedHashMap.class || cls == HashMap.class) {
            for (Map.Entry<?, ?> entry : ((Map<?, ?>) object).entrySet()) {
                if (!(entry.getKey() instanceof String) || !isDirectlySerializable(entry.getValue())) {
                    return false;
                }
            }
            return true;
        }
        if (cls == ArrayList.class) {
            for (Object item : (Collection<?>) object) {
                if (!isDirectlySerializable(item)) {
                    return false;
                }
            }
            return true;
        }
        if (object instanceof Map<?, ?> map && "java.util".equals(cls.getPackageName())) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (!(entry.getKey() instanceof String) || !isDirectlySerializable(entry.getValue())) {
                    return false;
                }
            }
            return true;
        }
        if (object instanceof Collection<?> coll && "java.util".equals(cls.getPackageName())) {
            for (Object item : coll) {
                if (!isDirectlySerializable(item)) {
                    return false;
                }
            }
            return true;
        }
        return false;
    }
}
