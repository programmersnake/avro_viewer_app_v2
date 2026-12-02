package com.dkostin.avro_viewer.app.util;

import lombok.experimental.UtilityClass;

import java.io.InputStream;
import java.util.Properties;

@UtilityClass
public final class AppVersion {

    static final String FALLBACK_VERSION = "Unknown";
    private static final String CACHED = resolveFromClasspath();

    public static String get() {
        return CACHED;
    }

    private static String resolveFromClasspath() {
        try (InputStream is = AppVersion.class.getResourceAsStream("/avro-viewer-version.properties")) {
            Package pkg = AppVersion.class.getPackage();
            String impl = pkg != null ? pkg.getImplementationVersion() : null;
            return resolve(is, impl);
        } catch (Exception ignored) {
            return FALLBACK_VERSION;
        }
    }

    static String resolve(InputStream propsStream, String implementationVersion) {
        if (propsStream != null) {
            try {
                Properties props = new Properties();
                props.load(propsStream);
                String v = props.getProperty("app.version");
                if (v != null && !v.isBlank() && !v.startsWith("${")) {
                    return v.trim();
                }
            } catch (Exception ignored) {
            }
        }
        if (implementationVersion != null && !implementationVersion.isBlank()
                && !FALLBACK_VERSION.equalsIgnoreCase(implementationVersion.trim())) {
            return implementationVersion.trim();
        }
        return FALLBACK_VERSION;
    }
}
