package com.dkostin.avro_viewer.app.cli.util;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Lightweight deterministic CLI argument parser supporting short/long flags,
 * repeatable flags (e.g. {@code --filter}), {@code --key=value} syntax, and positional args.
 */
public final class CliArgs {

    private final List<String> positionals = new ArrayList<>();
    private final Map<String, List<String>> options = new LinkedHashMap<>();

    private CliArgs() {}

    public static CliArgs parse(String[] args, int startIndex) {
        CliArgs parsed = new CliArgs();
        for (int i = startIndex; i < args.length; i++) {
            String arg = args[i];
            if (arg == null) continue;

            if (arg.startsWith("--") && arg.length() > 2) {
                int eq = arg.indexOf('=');
                if (eq > 2) {
                    String key = arg.substring(0, eq);
                    String val = arg.substring(eq + 1);
                    parsed.options.computeIfAbsent(key, _ -> new ArrayList<>()).add(val);
                } else if (isBooleanFlag(arg)) {
                    parsed.options.computeIfAbsent(arg, _ -> new ArrayList<>()).add("true");
                } else {
                    if (i + 1 >= args.length) {
                        throw new CliUsageException("Option " + arg + " requires a value");
                    }
                    parsed.options.computeIfAbsent(arg, _ -> new ArrayList<>()).add(args[++i]);
                }
            } else if (arg.startsWith("-") && arg.length() == 2 && !arg.equals("-")) {
                if (isBooleanFlag(arg)) {
                    parsed.options.computeIfAbsent(arg, _ -> new ArrayList<>()).add("true");
                } else {
                    if (i + 1 >= args.length) {
                        throw new CliUsageException("Option " + arg + " requires a value");
                    }
                    parsed.options.computeIfAbsent(arg, _ -> new ArrayList<>()).add(args[++i]);
                }
            } else {
                parsed.positionals.add(arg);
            }
        }
        return parsed;
    }

    private static boolean isBooleanFlag(String flag) {
        return switch (flag) {
            case "--help", "-h", "--version", "-V", "--no-count", "--count-only",
                 "--random", "--raw", "--ai-help" -> true;
            default -> false;
        };
    }

    public List<String> positionals() {
        return positionals;
    }

    public String positional(int index, String label) {
        if (index >= positionals.size()) {
            throw new CliUsageException("Missing required argument: " + label);
        }
        return positionals.get(index);
    }

    public boolean hasFlag(String... names) {
        for (String name : names) {
            if (options.containsKey(name)) return true;
        }
        return false;
    }

    public String get(String... names) {
        for (String name : names) {
            List<String> vals = options.get(name);
            if (vals != null && !vals.isEmpty()) {
                return vals.getLast();
            }
        }
        return null;
    }

    public String getOrDefault(String defaultVal, String... names) {
        String v = get(names);
        return v != null ? v : defaultVal;
    }

    public List<String> getAll(String... names) {
        List<String> all = new ArrayList<>();
        for (String name : names) {
            List<String> vals = options.get(name);
            if (vals != null) {
                all.addAll(vals);
            }
        }
        return all;
    }

    public int getInt(String name, int defaultValue) {
        String raw = get(name);
        if (raw == null) return defaultValue;
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            throw new CliUsageException("Invalid integer for " + name + ": " + raw);
        }
    }

    public int getInt(String primary, String alias, int defaultValue) {
        String raw = get(primary, alias);
        if (raw == null) return defaultValue;
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            throw new CliUsageException("Invalid integer for " + primary + ": " + raw);
        }
    }

    public long getLong(String name, long defaultValue) {
        String raw = get(name);
        if (raw == null) return defaultValue;
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            throw new CliUsageException("Invalid integer for " + name + ": " + raw);
        }
    }

    public Long getNullableLong(String name) {
        String raw = get(name);
        if (raw == null) return null;
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            throw new CliUsageException("Invalid integer for " + name + ": " + raw);
        }
    }

    public List<String> getCsvList(String... names) {
        List<String> out = new ArrayList<>();
        for (String raw : getAll(names)) {
            for (String part : raw.split(",")) {
                String trimmed = part.trim();
                if (!trimmed.isEmpty()) {
                    out.add(trimmed);
                }
            }
        }
        return out;
    }

    public void requireNoUnknownFlags(String... allowed) {
        List<String> allowedList = List.of(allowed);
        for (String key : options.keySet()) {
            if (!allowedList.contains(key)) {
                throw new CliUsageException("Unknown option: " + key);
            }
        }
    }

    public static final class CliUsageException extends IllegalArgumentException {
        public CliUsageException(String message) {
            super(message);
        }
    }
}
