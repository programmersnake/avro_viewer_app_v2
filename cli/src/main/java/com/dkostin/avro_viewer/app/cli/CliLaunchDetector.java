package com.dkostin.avro_viewer.app.cli;

import java.util.Arrays;
import java.util.Set;

/**
 * Determines whether application arguments target headless CLI execution or the JavaFX GUI.
 */
public final class CliLaunchDetector {

    private static final Set<String> CLI_TRIGGERS = Set.of(
            "guide", "info", "schema", "query", "sample", "stats", "distinct", "diff",
            "--cli", "--help", "-h", "--version", "-V", "--ai-help"
    );

    private CliLaunchDetector() {}

    public static boolean isCliInvocation(String[] args) {
        if (args == null || args.length == 0 || args[0] == null) {
            return false;
        }
        return CLI_TRIGGERS.contains(args[0].trim());
    }

    public static String[] normalizeArgs(String[] args) {
        if (args == null || args.length == 0) {
            return new String[0];
        }
        if ("--cli".equals(args[0])) {
            return Arrays.copyOfRange(args, 1, args.length);
        }
        if ("--ai-help".equals(args[0])) {
            String[] mapped = Arrays.copyOf(args, args.length);
            mapped[0] = "guide";
            return mapped;
        }
        return args;
    }
}
