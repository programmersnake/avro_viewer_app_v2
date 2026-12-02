package com.dkostin.avro_viewer.app.ui.config;

import lombok.extern.slf4j.Slf4j;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.prefs.Preferences;

/**
 * Lightweight user preferences wrapper backed by {@link Preferences} or an isolated
 * in-memory store for tests. Stores non-sensitive UI settings only.
 */
@Slf4j
public final class AppPreferences {

    private static final String KEY_DARK_THEME = "ui.darkTheme";
    private static final String KEY_PAGE_SIZE = "ui.pageSize";
    private static final String KEY_CSV_DEEP_FLATTENING = "export.csv.deepFlattening";
    private static final String KEY_CSV_INDEX_SUFFIXING = "export.csv.indexBasedSuffixing";
    private static final String KEY_CSV_DELIMITER = "export.csv.delimiter";

    private interface Store {
        String get(String key, String defaultValue);
        void put(String key, String value);
        void remove(String key);
    }

    private final Store store;

    private AppPreferences(Store store) {
        this.store = Objects.requireNonNull(store, "store");
    }

    /** Returns the persistent per-user preferences store. */
    public static AppPreferences system() {
        return new AppPreferences(new PrefsStore(Preferences.userNodeForPackage(AppPreferences.class)));
    }

    /** Returns an isolated in-memory preferences store suitable for tests. */
    public static AppPreferences inMemory() {
        return new AppPreferences(new InMemoryStore());
    }

    /** Wraps an arbitrary {@link Preferences} node (useful for isolated preference tests). */
    public static AppPreferences ofNode(Preferences node) {
        return new AppPreferences(new PrefsStore(Objects.requireNonNull(node, "node")));
    }

    public boolean isDarkTheme() {
        return Boolean.parseBoolean(store.get(KEY_DARK_THEME, "true"));
    }

    public void setDarkTheme(boolean dark) {
        store.put(KEY_DARK_THEME, Boolean.toString(dark));
    }

    public int getPageSize() {
        String raw = store.get(KEY_PAGE_SIZE, "50");
        try {
            int parsed = Integer.parseInt(raw.trim());
            return parsed > 0 ? parsed : 50;
        } catch (NumberFormatException ignored) {
            return 50;
        }
    }

    public void setPageSize(int pageSize) {
        if (pageSize > 0) {
            store.put(KEY_PAGE_SIZE, Integer.toString(pageSize));
        }
    }

    public boolean isCsvDeepFlattening() {
        return Boolean.parseBoolean(store.get(KEY_CSV_DEEP_FLATTENING, "true"));
    }

    public void setCsvDeepFlattening(boolean deep) {
        store.put(KEY_CSV_DEEP_FLATTENING, Boolean.toString(deep));
    }

    public boolean isCsvIndexBasedSuffixing() {
        return Boolean.parseBoolean(store.get(KEY_CSV_INDEX_SUFFIXING, "true"));
    }

    public void setCsvIndexBasedSuffixing(boolean indexBased) {
        store.put(KEY_CSV_INDEX_SUFFIXING, Boolean.toString(indexBased));
    }

    public String getCsvDelimiterLabel() {
        String label = store.get(KEY_CSV_DELIMITER, "Comma (,)");
        return label == null || label.isBlank() ? "Comma (,)" : label;
    }

    public void setCsvDelimiterLabel(String label) {
        if (label != null && !label.isBlank()) {
            store.put(KEY_CSV_DELIMITER, label);
        }
    }

    private static final class PrefsStore implements Store {
        private final Preferences prefs;

        PrefsStore(Preferences prefs) {
            this.prefs = prefs;
        }

        @Override
        public String get(String key, String defaultValue) {
            try {
                return prefs.get(key, defaultValue);
            } catch (Exception ex) {
                log.debug("Failed reading preference '{}': {}", key, ex.getMessage());
                return defaultValue;
            }
        }

        @Override
        public void put(String key, String value) {
            try {
                prefs.put(key, value);
            } catch (Exception ex) {
                log.debug("Failed saving preference '{}': {}", key, ex.getMessage());
            }
        }

        @Override
        public void remove(String key) {
            try {
                prefs.remove(key);
            } catch (Exception ex) {
                log.debug("Failed removing preference '{}': {}", key, ex.getMessage());
            }
        }
    }

    private static final class InMemoryStore implements Store {
        private final Map<String, String> map = new ConcurrentHashMap<>();

        @Override
        public String get(String key, String defaultValue) {
            return map.getOrDefault(key, defaultValue);
        }

        @Override
        public void put(String key, String value) {
            map.put(key, value);
        }

        @Override
        public void remove(String key) {
            map.remove(key);
        }
    }
}
