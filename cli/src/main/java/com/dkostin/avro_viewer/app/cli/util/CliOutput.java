package com.dkostin.avro_viewer.app.cli.util;

import com.dkostin.avro_viewer.app.config.FilterExpressionParser;
import com.dkostin.avro_viewer.app.domain.model.InvalidFilterException;
import com.dkostin.avro_viewer.app.domain.model.fileinfo.SchemaNode;
import com.dkostin.avro_viewer.app.domain.model.filter.FilterCriterion;
import com.dkostin.avro_viewer.app.domain.model.filter.FilterGroup;
import com.dkostin.avro_viewer.app.util.PresentationFormatter;
import com.dkostin.avro_viewer.app.util.schema.FieldSuggestionMatcher;
import com.dkostin.avro_viewer.app.util.schema.SchemaCatalog;
import org.apache.avro.Schema;

import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Shared CLI helpers for filter assembly, field suggestions, path checks, and ASCII table formatting.
 */
public final class CliOutput {

    private CliOutput() {}

    public static Path requireExistingFile(String rawPath) {
        Path path = Path.of(rawPath).toAbsolutePath().normalize();
        if (!Files.exists(path)) {
            throw new IllegalArgumentException("File not found: " + rawPath);
        }
        if (Files.isDirectory(path)) {
            throw new IllegalArgumentException("Expected file, got directory: " + rawPath);
        }
        return path;
    }

    public static List<FilterGroup> buildFilterGroups(String whereExpr, List<String> compactSpecs) {
        List<FilterGroup> whereGroups = whereExpr != null && !whereExpr.isBlank()
                ? FilterExpressionParser.parse(whereExpr)
                : List.of();

        List<FilterCriterion> extraCriteria = new ArrayList<>();
        if (compactSpecs != null) {
            for (String spec : compactSpecs) {
                extraCriteria.add(FilterExpressionParser.parseCompactCriterion(spec));
            }
        }

        if (whereGroups.isEmpty() && extraCriteria.isEmpty()) {
            return List.of();
        }
        if (whereGroups.isEmpty()) {
            return List.of(new FilterGroup(extraCriteria));
        }
        if (extraCriteria.isEmpty()) {
            return whereGroups;
        }

        List<FilterGroup> merged = new ArrayList<>(whereGroups.size());
        for (FilterGroup g : whereGroups) {
            List<FilterCriterion> combined = new ArrayList<>(g.criteria().size() + extraCriteria.size());
            combined.addAll(g.criteria());
            combined.addAll(extraCriteria);
            merged.add(new FilterGroup(combined));
        }
        return List.copyOf(merged);
    }

    public static void printInvalidFilter(InvalidFilterException ex, Schema schema, PrintStream err) {
        err.println("Error: " + ex.getMessage());
        if (schema != null) {
            List<SchemaNode> allNodes = SchemaCatalog.paths(schema);
            for (String bad : ex.getInvalidPaths()) {
                String leaf = bad.contains(".") ? bad.substring(bad.lastIndexOf('.') + 1) : bad;
                List<String> suggestions = allNodes.stream()
                        .map(SchemaNode::path)
                        .filter(p -> FieldSuggestionMatcher.matches(leaf, p, false))
                        .limit(5)
                        .toList();
                if (!suggestions.isEmpty()) {
                    err.println("  Did you mean (for '" + bad + "'): " + String.join(", ", suggestions));
                }
            }
        }
    }

    public static void printTable(List<String> headers, List<List<String>> rows, PrintStream out) {
        if (headers.isEmpty()) {
            out.println("(no columns)");
            return;
        }
        int cols = headers.size();
        int[] widths = new int[cols];
        for (int c = 0; c < cols; c++) {
            widths[c] = headers.get(c).length();
        }
        for (List<String> row : rows) {
            for (int c = 0; c < cols && c < row.size(); c++) {
                String cell = sanitizeCell(row.get(c));
                if (cell.length() > widths[c]) {
                    widths[c] = Math.min(cell.length(), 60);
                }
            }
        }

        printSeparator(widths, out);
        printRow(headers, widths, out);
        printSeparator(widths, out);
        for (List<String> row : rows) {
            printRow(row, widths, out);
        }
        printSeparator(widths, out);
    }

    public static void printMapRowsAsTable(List<Map<String, Object>> rows, List<String> preferredHeaders, PrintStream out) {
        if (rows.isEmpty()) {
            out.println("(0 rows)");
            return;
        }
        List<String> headers = new ArrayList<>();
        if (preferredHeaders != null && !preferredHeaders.isEmpty()) {
            headers.addAll(preferredHeaders);
        } else {
            for (Map<String, Object> row : rows) {
                for (String key : row.keySet()) {
                    if (!headers.contains(key)) {
                        headers.add(key);
                    }
                }
            }
        }

        List<List<String>> tableRows = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) {
            List<String> cells = new ArrayList<>(headers.size());
            for (String h : headers) {
                cells.add(PresentationFormatter.formatValue(row.get(h)));
            }
            tableRows.add(cells);
        }
        printTable(headers, tableRows, out);
    }

    private static void printSeparator(int[] widths, PrintStream out) {
        StringBuilder sb = new StringBuilder("+");
        for (int w : widths) {
            sb.append("-".repeat(w + 2)).append("+");
        }
        out.println(sb);
    }

    private static void printRow(List<String> values, int[] widths, PrintStream out) {
        StringBuilder sb = new StringBuilder("|");
        for (int c = 0; c < widths.length; c++) {
            String raw = c < values.size() ? sanitizeCell(values.get(c)) : "";
            if (raw.length() > 60) {
                raw = raw.substring(0, 57) + "...";
            }
            sb.append(' ').append(raw);
            int pad = widths[c] - raw.length();
            if (pad > 0) {
                sb.append(" ".repeat(pad));
            }
            sb.append(" |");
        }
        out.println(sb);
    }

    private static String sanitizeCell(String s) {
        if (s == null) return "";
        return s.replace('\n', ' ').replace('\r', ' ');
    }
}
