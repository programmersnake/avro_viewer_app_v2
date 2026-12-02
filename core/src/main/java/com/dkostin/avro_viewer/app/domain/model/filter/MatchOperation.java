package com.dkostin.avro_viewer.app.domain.model.filter;

import lombok.RequiredArgsConstructor;

import java.math.BigDecimal;

@RequiredArgsConstructor
public enum MatchOperation {
    EQUALS("equals") {
        @Override
        public boolean matches(Object actual, Object expected) {
            if (actual == null) return false;
            if (actual instanceof Number actualNum && expected != null) {
                try {
                    return toBigDecimal(actualNum).compareTo(new BigDecimal(normalize(expected).trim())) == 0;
                } catch (NumberFormatException ignored) {
                }
            }
            return normalize(actual).equals(normalize(expected));
        }
    },
    NOT_EQUALS("not equals") {
        @Override
        public boolean matches(Object actual, Object expected) {
            if (actual == null) return false;
            return !EQUALS.matches(actual, expected);
        }
    },
    CONTAINS("contains") {
        @Override
        public boolean matches(Object actual, Object expected) {
            return actual != null && normalize(actual).contains(normalize(expected));
        }
    },
    STARTS_WITH("starts with") {
        @Override
        public boolean matches(Object actual, Object expected) {
            return actual != null && normalize(actual).startsWith(normalize(expected));
        }
    },
    ENDS_WITH("ends with") {
        @Override
        public boolean matches(Object actual, Object expected) {
            return actual != null && normalize(actual).endsWith(normalize(expected));
        }
    },
    GREATER_THAN(">") {
        @Override
        public boolean matches(Object actual, Object expected) {
            return compareValues(actual, expected) > 0;
        }
    },
    LESS_THAN("<") {
        @Override
        public boolean matches(Object actual, Object expected) {
            return compareValues(actual, expected) < 0;
        }
    },
    IN("in") {
        @Override
        public boolean matches(Object actual, Object expected) {
            // Multi-value matching is handled by PreparedMatcher.
            return EQUALS.matches(actual, expected);
        }
    },
    IS_NULL("is null") {
        @Override
        public boolean matches(Object actual, Object expected) {
            return actual == null;
        }
    },
    NOT_NULL("not null") {
        @Override
        public boolean matches(Object actual, Object expected) {
            return actual != null;
        }
    },
    SIZE_EQUALS("size equals") {
        @Override
        public boolean matches(Object actual, Object expected) {
            int size = collectionSize(actual);
            return size >= 0 && size == parseIntSafe(normalize(expected));
        }
    },
    SIZE_GREATER_THAN("size >") {
        @Override
        public boolean matches(Object actual, Object expected) {
            int size = collectionSize(actual);
            return size >= 0 && size > parseIntSafe(normalize(expected));
        }
    },
    SIZE_LESS_THAN("size <") {
        @Override
        public boolean matches(Object actual, Object expected) {
            int size = collectionSize(actual);
            return size >= 0 && size < parseIntSafe(normalize(expected));
        }
    };

    private final String label;

    /**
     * Tests whether the actual field value satisfies this operation against the expected value.
     */
    public abstract boolean matches(Object actual, Object expected);

    @Override
    public String toString() {
        return label;
    }

    private static int compareValues(Object actual, Object expected) {
        if (actual == null || expected == null) {
            return 0;
        }
        String expStr = normalize(expected).trim();
        if (actual instanceof Number actualNum) {
            try {
                return toBigDecimal(actualNum).compareTo(new BigDecimal(expStr));
            } catch (NumberFormatException ignored) {
            }
        }
        return normalize(actual).compareTo(expStr);
    }

    public static String normalize(Object value) {
        if (value == null) return "";
        if (value instanceof BigDecimal bd) return bd.stripTrailingZeros().toPlainString();
        if (value instanceof CharSequence cs) return cs.toString();
        if (value instanceof Enum<?> e) return e.name();
        return String.valueOf(value);
    }

    public static BigDecimal toBigDecimal(Number n) {
        if (n instanceof BigDecimal bd) return bd;
        if (n instanceof Long l) return BigDecimal.valueOf(l);
        if (n instanceof Integer i) return BigDecimal.valueOf(i);
        if (n instanceof Double d) return BigDecimal.valueOf(d);
        if (n instanceof Float f) return BigDecimal.valueOf(f.doubleValue());
        return new BigDecimal(n.toString());
    }

    private static int collectionSize(Object val) {
        if (val instanceof java.util.Collection<?> c) return c.size();
        if (val instanceof java.util.Map<?, ?> m) return m.size();
        if (val == null) return 0;
        return -1;
    }

    private static int parseIntSafe(String s) {
        try {
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}
