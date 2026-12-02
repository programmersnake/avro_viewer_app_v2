package com.dkostin.avro_viewer.app.cli;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.encoder.PatternLayoutEncoder;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.ConsoleAppender;
import com.dkostin.avro_viewer.app.cli.command.*;
import com.dkostin.avro_viewer.app.cli.util.CliArgs;
import com.dkostin.avro_viewer.app.config.FilterPredicateFactory;
import com.dkostin.avro_viewer.app.domain.model.InvalidFilterException;
import com.dkostin.avro_viewer.app.service.api.AnalyticsService;
import com.dkostin.avro_viewer.app.service.api.AvroFileService;
import com.dkostin.avro_viewer.app.service.impl.AnalyticsServiceImpl;
import com.dkostin.avro_viewer.app.service.impl.AvroFileServiceImpl;
import com.dkostin.avro_viewer.app.util.AppVersion;
import org.slf4j.LoggerFactory;

import java.io.PrintStream;
import java.util.Arrays;
import java.util.Locale;

/**
 * Headless CLI entry point for Avro inspection, filtering, analytics, and AI agent workflows.
 * Guarantees all structured data is emitted exclusively to {@code stdout}, while errors and
 * diagnostics go strictly to {@code stderr}.
 */
public final class CliMain {

    public static final int EXIT_OK = 0;
    public static final int EXIT_RUNTIME_ERROR = 1;
    public static final int EXIT_USAGE_ERROR = 2;

    private CliMain() {}

    public static void main(String[] args) {
        System.exit(execute(args));
    }

    public static int execute(String[] args) {
        System.setProperty("slf4j.internal.verbosity", "WARN");
        configureCliLogging();
        return run(args, System.out, System.err);
    }

    public static int run(String[] args, PrintStream out, PrintStream err) {
        String[] normalized = CliLaunchDetector.normalizeArgs(args);
        if (normalized.length == 0 || isHelpFlag(normalized[0])) {
            printUsage(out);
            return EXIT_OK;
        }
        if (isVersionFlag(normalized[0])) {
            out.println("avroviewer " + AppVersion.get());
            return EXIT_OK;
        }

        String command = normalized[0].toLowerCase(Locale.ROOT);
        if (normalized.length > 1 && Arrays.stream(normalized, 1, normalized.length).anyMatch(CliMain::isHelpFlag)) {
            printCommandHelp(command, out);
            return EXIT_OK;
        }

        FilterPredicateFactory predicateFactory = new FilterPredicateFactory();
        AvroFileService fileService = new AvroFileServiceImpl(predicateFactory);
        AnalyticsService analyticsService = new AnalyticsServiceImpl(fileService, predicateFactory);

        try {
            return switch (command) {
                case "guide" -> GuideCommand.execute(normalized, out);
                case "info" -> InfoCommand.execute(normalized, fileService, out);
                case "schema" -> SchemaCommand.execute(normalized, fileService, out);
                case "query" -> QueryCommand.execute(normalized, fileService, out, err);
                case "sample" -> SampleCommand.execute(normalized, fileService, analyticsService, out, err);
                case "stats" -> StatsCommand.execute(normalized, fileService, analyticsService, out, err);
                case "distinct" -> DistinctCommand.execute(normalized, fileService, analyticsService, out, err);
                case "diff" -> DiffCommand.execute(normalized, analyticsService, out);
                default -> {
                    err.println("Unknown command: " + normalized[0]);
                    err.println("Run 'avroviewer --help' or 'avroviewer guide' for available commands.");
                    yield EXIT_USAGE_ERROR;
                }
            };
        } catch (CliArgs.CliUsageException | InvalidFilterException e) {
            err.println("Error: " + e.getMessage());
            return EXIT_USAGE_ERROR;
        } catch (IllegalArgumentException e) {
            err.println("Error: " + e.getMessage());
            return EXIT_USAGE_ERROR;
        } catch (Exception e) {
            err.println("Error: " + (e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName()));
            return EXIT_RUNTIME_ERROR;
        }
    }

    private static boolean isHelpFlag(String arg) {
        return "--help".equals(arg) || "-h".equals(arg);
    }

    private static boolean isVersionFlag(String arg) {
        return "--version".equals(arg) || "-V".equals(arg);
    }

    private static void printUsage(PrintStream out) {
        out.println("""
                avroviewer %s — Fast, streaming Avro inspection CLI & GUI

                Usage:
                  avroviewer <command> [options] [args]
                  avroviewer [file.avro]                  Launch JavaFX GUI

                Commands:
                  guide      AI-agent playbook, filter grammar, and examples
                  info       File size, codec, record count, schema summary
                  schema     Inspect schema paths, JSON (.avsc), or tree
                  query      Filter and project records sequentially across files
                  sample     Head or seeded random reservoir sample
                  stats      Per-field null counts, cardinality, min/max
                  distinct   Top value frequencies for a field
                  diff       Compare schemas and record counts of two files

                Global options:
                  -h, --help      Show help
                  -V, --version   Show version
                  --ai-help       Alias for 'guide'

                Exit codes: 0 = ok, 1 = runtime/IO error, 2 = invalid usage or schema field
                """.formatted(AppVersion.get()).stripTrailing());
    }

    private static void printCommandHelp(String command, PrintStream out) {
        String text = switch (command) {
            case "guide" -> "Usage: avroviewer guide [--format markdown|json]";
            case "info" -> "Usage: avroviewer info <file> [--format json|text] [--no-count]";
            case "schema" -> "Usage: avroviewer schema <file> [--format paths|json|tree] [--filter <substr>] [--raw]";
            case "query" -> "Usage: avroviewer query <file...> [--where <expr>] [--filter <field:op:val>] [--select <f1,f2>] [--limit <N>] [--offset <N>] [--count-only] [--format jsonl|json|csv|table] [--delimiter <c>] [--output <path>]";
            case "sample" -> "Usage: avroviewer sample <file> [-n <count>] [--random] [--seed <N>] [--select <f1,f2>] [--format jsonl|json|table]";
            case "stats" -> "Usage: avroviewer stats <file> [--fields <f1,f2>] [--limit-scan <N>] [--format json|table]";
            case "distinct" -> "Usage: avroviewer distinct <file> --field <path> [--where <expr>] [--filter <field:op:val>] [--top <N>] [--format json|table]";
            case "diff" -> "Usage: avroviewer diff <fileA> <fileB> [--format json|text]";
            default -> "Unknown command: " + command + ". Run 'avroviewer --help'.";
        };
        out.println(text);
    }

    private static void configureCliLogging() {
        try {
            if (LoggerFactory.getILoggerFactory() instanceof LoggerContext ctx) {
                Logger root = ctx.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
                root.detachAndStopAllAppenders();
                root.setLevel(Level.ERROR);

                Logger appLogger = ctx.getLogger("com.dkostin.avro_viewer");
                appLogger.setLevel(Level.ERROR);

                ConsoleAppender<ILoggingEvent> stderrAppender = new ConsoleAppender<>();
                stderrAppender.setContext(ctx);
                stderrAppender.setTarget("System.err");

                PatternLayoutEncoder encoder = new PatternLayoutEncoder();
                encoder.setContext(ctx);
                encoder.setPattern("%-5level %logger{24} - %msg%n");
                encoder.start();

                stderrAppender.setEncoder(encoder);
                stderrAppender.start();
                root.addAppender(stderrAppender);
            }
        } catch (RuntimeException ignored) {
            // Best-effort stderr logback redirect; CLI works even without Logback runtime configuration
        }
    }
}
