package com.dkostin.avro_viewer.app.config;

import com.dkostin.avro_viewer.app.domain.model.filter.FilterCriterion;
import com.dkostin.avro_viewer.app.domain.model.filter.FilterGroup;
import com.dkostin.avro_viewer.app.domain.model.filter.MatchOperation;

import java.util.ArrayList;
import java.util.List;

/**
 * Formats {@code List<FilterGroup>} back into human- and CLI-readable expression strings.
 */
public final class FilterExpressionFormatter {

    private FilterExpressionFormatter() {}

    public static String format(List<FilterGroup> groups) {
        if (groups == null || groups.isEmpty()) {
            return "";
        }
        List<String> groupStrings = new ArrayList<>();
        for (FilterGroup group : groups) {
            if (group == null || group.isEmpty()) continue;
            List<String> parts = new ArrayList<>();
            for (FilterCriterion c : group.criteria()) {
                parts.add(formatCriterion(c));
            }
            String joined = String.join(" AND ", parts);
            if (groups.size() > 1 && parts.size() > 1) {
                joined = "(" + joined + ")";
            }
            groupStrings.add(joined);
        }
        return String.join(" OR ", groupStrings);
    }

    public static String formatCriterion(FilterCriterion c) {
        String field = c.isWildcard() ? "*" : (c.fieldName() == null ? "*" : c.fieldName());
        MatchOperation op = c.op();
        String val = c.value() == null ? "" : String.valueOf(c.value());

        return switch (op) {
            case EQUALS -> field + " = " + quote(val);
            case NOT_EQUALS -> field + " != " + quote(val);
            case CONTAINS -> field + " contains " + quote(val);
            case STARTS_WITH -> field + " starts_with " + quote(val);
            case ENDS_WITH -> field + " ends_with " + quote(val);
            case GREATER_THAN -> field + " > " + quote(val);
            case LESS_THAN -> field + " < " + quote(val);
            case IN -> field + " in (" + val + ")";
            case IS_NULL -> field + " is null";
            case NOT_NULL -> field + " is not null";
            case SIZE_EQUALS -> field + " size = " + val;
            case SIZE_GREATER_THAN -> field + " size > " + val;
            case SIZE_LESS_THAN -> field + " size < " + val;
        };
    }

    private static String quote(String val) {
        if (val.matches("[A-Za-z0-9._-]+")) {
            return val;
        }
        return "\"" + val.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }
}
