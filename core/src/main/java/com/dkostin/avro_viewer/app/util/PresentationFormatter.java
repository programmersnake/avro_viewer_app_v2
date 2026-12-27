package com.dkostin.avro_viewer.app.util;

import lombok.experimental.UtilityClass;
import org.apache.avro.LogicalType;
import org.apache.avro.Schema;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Collection;
import java.util.Map;

@UtilityClass
public final class PresentationFormatter {

    private static final DateTimeFormatter DATE_TIME_FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
                    .withZone(ZoneId.systemDefault());

    public static String formatBigDecimal(BigDecimal bd) {
        if (bd == null) return null;
        return bd.stripTrailingZeros().toPlainString();
    }

    public static String formatFileSize(long bytes) {
        if (bytes < 0) {
            return "0 B";
        }
        if (bytes < 1024) {
            return bytes + " B";
        }
        int exp = (int) (Math.log(bytes) / Math.log(1024));
        String[] units = {"B", "KB", "MB", "GB", "TB", "PB"};
        exp = Math.min(exp, units.length - 1);
        double value = bytes / Math.pow(1024, exp);
        String formattedBytes = java.text.NumberFormat.getInstance(java.util.Locale.US).format(bytes);
        return String.format(java.util.Locale.ROOT, "%.1f %s (%s bytes)", value, units[exp], formattedBytes);
    }

    public static String formatCount(long count) {
        if (count < 0) {
            return "Unknown";
        }
        return java.text.NumberFormat.getInstance(java.util.Locale.US).format(count);
    }

    public static String formatDateTime(Instant instant) {
        if (instant == null) return "—";
        return DATE_TIME_FORMATTER.format(instant);
    }

    public static String formatValue(Object value) {
        return switch (value) {
            case null -> "";
            case Map<?, ?> map -> formatMap(map);
            case Collection<?> coll -> formatCollection(coll);
            case BigDecimal bd -> formatBigDecimal(bd);
            case CharSequence cs -> cs.toString();
            case Enum<?> e -> e.name();
            default -> value.toString();
        };
    }

    /**
     * Formats a value into a single-line preview bounded to {@code maxChars},
     * stopping recursive traversal as soon as the limit is exceeded so huge nested
     * arrays or blobs never allocate megabytes during TableView rendering.
     */
    public static String formatPreview(Object value, int maxChars) {
        if (value == null || maxChars <= 0) {
            return "";
        }
        StringBuilder sb = new StringBuilder(Math.min(Math.max(maxChars + 16, 32), 512));
        appendPreview(value, sb, maxChars);
        if (sb.length() > maxChars) {
            return sb.substring(0, maxChars - 1) + "…";
        }
        return sb.toString();
    }

    /**
     * Formats Avro temporal logical types ({@code timestamp-millis}, {@code timestamp-micros},
     * {@code date}, {@code time-millis}, {@code time-micros}) as ISO-8601 strings for tooltips,
     * returning {@code null} for non-temporal schemas or invalid values.
     */
    public static String formatLogicalTemporal(Object rawValue, Schema fieldSchema) {
        if (!(rawValue instanceof Number num) || fieldSchema == null) {
            return null;
        }
        Schema effective = AvroUnions.firstNonNull(fieldSchema);
        if (effective == null) {
            return null;
        }
        LogicalType logical = effective.getLogicalType();
        if (logical == null) {
            return null;
        }
        try {
            return switch (logical.getName()) {
                case "timestamp-millis" ->
                        Instant.ofEpochMilli(num.longValue()).toString();
                case "timestamp-micros" -> {
                    long micros = num.longValue();
                    yield Instant.ofEpochSecond(
                            Math.floorDiv(micros, 1_000_000L),
                            Math.floorMod(micros, 1_000_000L) * 1_000L
                    ).toString();
                }
                case "local-timestamp-millis" -> {
                    long millis = num.longValue();
                    yield LocalDateTime.ofEpochSecond(
                            Math.floorDiv(millis, 1_000L),
                            (int) (Math.floorMod(millis, 1_000L) * 1_000_000L),
                            ZoneOffset.UTC
                    ).toString();
                }
                case "local-timestamp-micros" -> {
                    long micros = num.longValue();
                    yield LocalDateTime.ofEpochSecond(
                            Math.floorDiv(micros, 1_000_000L),
                            (int) (Math.floorMod(micros, 1_000_000L) * 1_000L),
                            ZoneOffset.UTC
                    ).toString();
                }
                case "date" -> LocalDate.ofEpochDay(num.longValue()).toString();
                case "time-millis" -> LocalTime.ofNanoOfDay(num.longValue() * 1_000_000L).toString();
                case "time-micros" -> LocalTime.ofNanoOfDay(num.longValue() * 1_000L).toString();
                default -> null;
            };
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static void appendPreview(Object value, StringBuilder sb, int maxChars) {
        if (sb.length() > maxChars || value == null) {
            return;
        }
        if (value instanceof Map<?, ?> map) {
            sb.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> e : map.entrySet()) {
                if (sb.length() > maxChars) return;
                if (!first) sb.append(", ");
                appendSingleLine(String.valueOf(e.getKey()), sb, maxChars);
                if (sb.length() > maxChars) return;
                sb.append('=');
                appendPreview(e.getValue(), sb, maxChars);
                first = false;
            }
            if (sb.length() <= maxChars) sb.append('}');
        } else if (value instanceof Collection<?> coll) {
            sb.append('[');
            boolean first = true;
            for (Object item : coll) {
                if (sb.length() > maxChars) return;
                if (!first) sb.append(", ");
                appendPreview(item, sb, maxChars);
                first = false;
            }
            if (sb.length() <= maxChars) sb.append(']');
        } else if (value instanceof BigDecimal bd) {
            appendSingleLine(formatBigDecimal(bd), sb, maxChars);
        } else if (value instanceof CharSequence cs) {
            appendSingleLine(cs, sb, maxChars);
        } else if (value instanceof Enum<?> e) {
            appendSingleLine(e.name(), sb, maxChars);
        } else {
            appendSingleLine(value.toString(), sb, maxChars);
        }
    }

    private static void appendSingleLine(CharSequence cs, StringBuilder sb, int maxChars) {
        int len = cs.length();
        for (int i = 0; i < len && sb.length() <= maxChars; i++) {
            char c = cs.charAt(i);
            if (c == '\r') {
                if (i + 1 < len && cs.charAt(i + 1) == '\n') {
                    i++;
                }
                sb.append(" ↵ ");
            } else if (c == '\n') {
                sb.append(" ↵ ");
            } else {
                sb.append(c);
            }
        }
    }

    private static String formatMap(Map<?, ?> map) {
        StringBuilder sb = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<?, ?> e : map.entrySet()) {
            if (!first) sb.append(", ");
            sb.append(e.getKey()).append("=").append(formatValue(e.getValue()));
            first = false;
        }
        sb.append("}");
        return sb.toString();
    }

    private static String formatCollection(Collection<?> coll) {
        StringBuilder sb = new StringBuilder("[");
        boolean first = true;
        for (Object item : coll) {
            if (!first) sb.append(", ");
            sb.append(formatValue(item));
            first = false;
        }
        sb.append("]");
        return sb.toString();
    }
}
