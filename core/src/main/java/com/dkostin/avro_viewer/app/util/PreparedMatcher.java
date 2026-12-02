package com.dkostin.avro_viewer.app.util;

import com.dkostin.avro_viewer.app.domain.model.filter.MatchOperation;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

public final class PreparedMatcher {
    private final MatchOperation op;
    private final String expectedStr;
    private final BigDecimal expectedBigDecimal;
    private final List<String> inValues;
    private final List<BigDecimal> inDecimals;

    public PreparedMatcher(MatchOperation op, Object expectedRaw) {
        this.op = op;
        this.expectedStr = MatchOperation.normalize(expectedRaw);
        BigDecimal parsed = null;
        if (expectedRaw != null) {
            try {
                parsed = new BigDecimal(expectedStr.trim());
            } catch (NumberFormatException ignored) {
            }
        }
        this.expectedBigDecimal = parsed;
        if (op == MatchOperation.IN && expectedStr != null) {
            this.inValues = splitInValues(expectedStr);
            this.inDecimals = inValues.stream()
                    .map(s -> {
                        try {
                            return new BigDecimal(s);
                        } catch (NumberFormatException e) {
                            return null;
                        }
                    })
                    .filter(Objects::nonNull)
                    .toList();
        } else {
            this.inValues = List.of();
            this.inDecimals = List.of();
        }
    }

    public boolean isSizeOperation() {
        return op == MatchOperation.SIZE_EQUALS
                || op == MatchOperation.SIZE_GREATER_THAN
                || op == MatchOperation.SIZE_LESS_THAN;
    }

    public boolean matches(Object actual) {
        if (op == MatchOperation.IS_NULL) return actual == null;
        if (op == MatchOperation.NOT_NULL) return actual != null;
        if (isSizeOperation()) {
            return op.matches(actual, expectedStr);
        }
        if (actual == null) return false;

        if (op == MatchOperation.IN) {
            if (actual instanceof Number n && !inDecimals.isEmpty()) {
                BigDecimal bd = MatchOperation.toBigDecimal(n);
                return inDecimals.stream().anyMatch(d -> d.compareTo(bd) == 0);
            }
            return inValues.contains(MatchOperation.normalize(actual));
        }

        return switch (op) {
            case EQUALS -> matchesEquals(actual);
            case NOT_EQUALS -> !matchesEquals(actual);
            case CONTAINS -> MatchOperation.normalize(actual).contains(expectedStr);
            case STARTS_WITH -> MatchOperation.normalize(actual).startsWith(expectedStr);
            case ENDS_WITH -> MatchOperation.normalize(actual).endsWith(expectedStr);
            case GREATER_THAN -> compareActual(actual) > 0;
            case LESS_THAN -> compareActual(actual) < 0;
            default -> false;
        };
    }

    private boolean matchesEquals(Object actual) {
        if (actual instanceof Number actualNum && expectedBigDecimal != null) {
            return MatchOperation.toBigDecimal(actualNum).compareTo(expectedBigDecimal) == 0;
        }
        return MatchOperation.normalize(actual).equals(expectedStr);
    }

    private int compareActual(Object actual) {
        if (actual instanceof Number actualNum && expectedBigDecimal != null) {
            return MatchOperation.toBigDecimal(actualNum).compareTo(expectedBigDecimal);
        }
        return MatchOperation.normalize(actual).compareTo(expectedStr);
    }

    private static List<String> splitInValues(String input) {
        List<String> result = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (c == '\\' && i + 1 < input.length() && input.charAt(i + 1) == ',') {
                current.append(',');
                i++;
            } else if (c == ',') {
                String val = current.toString().trim();
                if (!val.isEmpty()) result.add(val);
                current.setLength(0);
            } else {
                current.append(c);
            }
        }
        String last = current.toString().trim();
        if (!last.isEmpty()) result.add(last);
        return List.copyOf(result);
    }
}
