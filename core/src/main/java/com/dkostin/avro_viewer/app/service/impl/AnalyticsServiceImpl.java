package com.dkostin.avro_viewer.app.service.impl;

import com.dkostin.avro_viewer.app.config.FilterPathValidator;
import com.dkostin.avro_viewer.app.config.FilterPredicateFactory;
import com.dkostin.avro_viewer.app.domain.model.InvalidFilterException;
import com.dkostin.avro_viewer.app.domain.model.fileinfo.AvroFileInfo;
import com.dkostin.avro_viewer.app.domain.model.fileinfo.NodeKind;
import com.dkostin.avro_viewer.app.domain.model.fileinfo.SchemaNode;
import com.dkostin.avro_viewer.app.domain.model.filter.FilterGroup;
import com.dkostin.avro_viewer.app.domain.model.filter.MatchOperation;
import com.dkostin.avro_viewer.app.service.api.AnalyticsService;
import com.dkostin.avro_viewer.app.service.api.AvroFileService;
import com.dkostin.avro_viewer.app.util.AvroNormalizer;
import com.dkostin.avro_viewer.app.util.AvroPathResolver;
import com.dkostin.avro_viewer.app.util.FieldProjector;
import com.dkostin.avro_viewer.app.util.PresentationFormatter;
import com.dkostin.avro_viewer.app.util.schema.SchemaCatalog;
import lombok.RequiredArgsConstructor;
import org.apache.avro.Schema;
import org.apache.avro.file.DataFileReader;
import org.apache.avro.file.SeekableFileInput;
import org.apache.avro.generic.GenericDatumReader;
import org.apache.avro.generic.GenericRecord;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.*;
import java.util.function.Predicate;

@RequiredArgsConstructor
public class AnalyticsServiceImpl implements AnalyticsService {

    private static final int MAX_DISTINCT_CAP = 10_000;
    private static final int MAX_DISTINCT_TRACKED = 100_000;

    private final AvroFileService fileService;
    private final FilterPredicateFactory predicateFactory;

    @Override
    public SampleReport sample(Path file, int count, boolean random, Long seed, List<String> selectPaths) throws Exception {
        Objects.requireNonNull(file, "file");
        if (count <= 0) throw new IllegalArgumentException("count must be > 0");

        try (DataFileReader<GenericRecord> reader = open(file)) {
            Schema schema = reader.getSchema();
            validateSelectedPaths(schema, selectPaths);

            long scanned = 0;
            List<Map<String, Object>> result;

            if (!random) {
                result = new ArrayList<>(Math.min(count, 256));
                GenericRecord rec = null;
                while (reader.hasNext() && result.size() < count) {
                    rec = reader.next(rec);
                    scanned++;
                    result.add(normalizeAndProject(rec, schema, selectPaths));
                }
            } else {
                Random rng = seed != null ? new Random(seed) : new Random();
                List<Map<String, Object>> reservoir = new ArrayList<>(Math.min(count, 1024));
                GenericRecord rec = null;
                while (reader.hasNext()) {
                    rec = reader.next(rec);
                    scanned++;
                    if (reservoir.size() < count) {
                        reservoir.add(normalizeAndProject(rec, schema, selectPaths));
                    } else {
                        long pick = rng.nextLong(scanned);
                        if (pick < count) {
                            reservoir.set((int) pick, normalizeAndProject(rec, schema, selectPaths));
                        }
                    }
                }
                result = reservoir;
            }

            return new SampleReport(file, schema, random, seed, scanned, List.copyOf(result));
        }
    }

    @Override
    public StatsReport stats(Path file, List<String> targetFields, long limitScan) throws Exception {
        Objects.requireNonNull(file, "file");
        if (limitScan < 0) throw new IllegalArgumentException("limitScan must be >= 0");

        try (DataFileReader<GenericRecord> reader = open(file)) {
            Schema schema = reader.getSchema();
            List<SchemaNode> catalogNodes = SchemaCatalog.paths(schema);
            Map<String, SchemaNode> nodeByPath = LinkedHashMap.newLinkedHashMap(catalogNodes.size());
            for (SchemaNode n : catalogNodes) {
                nodeByPath.put(n.path(), n);
            }

            List<String> fieldsToAnalyze;
            if (targetFields == null || targetFields.isEmpty()) {
                fieldsToAnalyze = catalogNodes.stream()
                        .filter(n -> n.children().isEmpty())
                        .map(SchemaNode::path)
                        .toList();
            } else {
                validateSelectedPaths(schema, targetFields);
                fieldsToAnalyze = targetFields.stream().map(String::trim).filter(s -> !s.isEmpty()).toList();
            }

            Map<String, FieldAccumulator> accumulators = LinkedHashMap.newLinkedHashMap(fieldsToAnalyze.size());
            for (String path : fieldsToAnalyze) {
                SchemaNode node = nodeByPath.get(path);
                String type = node != null ? node.typeDisplay() : "";
                boolean isExplicitArray = isExplicitNonFanOutArray(path, nodeByPath);
                accumulators.put(path, new FieldAccumulator(path, type, isExplicitArray));
            }

            long scanned = 0;
            GenericRecord rec = null;
            while (reader.hasNext()) {
                if (Thread.currentThread().isInterrupted()) {
                    throw new InterruptedIOException("Stats scan interrupted");
                }
                if (limitScan > 0 && scanned >= limitScan) {
                    break;
                }
                rec = reader.next(rec);
                scanned++;
                for (FieldAccumulator acc : accumulators.values()) {
                    AvroPathResolver.ResolvedNode resolved = AvroPathResolver.resolveSegments(rec, schema, acc.segments, 0);
                    Object normalized = AvroNormalizer.normalize(resolved.value(), resolved.schema());
                    acc.record(normalized);
                }
            }

            List<FieldStats> stats = new ArrayList<>(accumulators.size());
            for (FieldAccumulator acc : accumulators.values()) {
                stats.add(acc.toStats());
            }

            return new StatsReport(file, schema, scanned, List.copyOf(stats));
        }
    }

    @Override
    public DistinctReport distinct(Path file, String fieldPath, List<FilterGroup> groups, int topN) throws Exception {
        return distinct(file, fieldPath, groups, topN, MAX_DISTINCT_TRACKED);
    }

    DistinctReport distinct(Path file, String fieldPath, List<FilterGroup> groups, int topN, int maxDistinctTracked) throws Exception {
        Objects.requireNonNull(file, "file");
        if (fieldPath == null || fieldPath.isBlank()) {
            throw new IllegalArgumentException("fieldPath cannot be blank");
        }
        if (topN <= 0) {
            throw new IllegalArgumentException("topN must be > 0");
        }

        String trimmedPath = fieldPath.trim();
        String[] segments = trimmedPath.split("\\.");

        try (DataFileReader<GenericRecord> reader = open(file)) {
            Schema schema = reader.getSchema();
            if (!FilterPathValidator.isValidPath(schema, trimmedPath)) {
                throw new InvalidFilterException(List.of(trimmedPath));
            }
            if (groups != null && !groups.isEmpty()) {
                FilterPathValidator.validate(schema, groups);
            }

            Predicate<GenericRecord> predicate = predicateFactory.compile(groups);
            Map<Object, Long> counts = new LinkedHashMap<>();
            Map<String, SchemaNode> nodesByPath = mapPaths(schema);
            boolean isExplicitArray = isExplicitNonFanOutArray(trimmedPath, nodesByPath);

            long scanned = 0;
            long matched = 0;
            long nonNullValues = 0;
            boolean distinctCapped = false;

            GenericRecord rec = null;
            while (reader.hasNext()) {
                if (Thread.currentThread().isInterrupted()) {
                    throw new InterruptedIOException("Distinct scan interrupted");
                }
                rec = reader.next(rec);
                scanned++;
                if (!predicate.test(rec)) {
                    continue;
                }
                matched++;

                AvroPathResolver.ResolvedNode resolved = AvroPathResolver.resolveSegments(rec, schema, segments, 0);
                Object normalized = AvroNormalizer.normalize(resolved.value(), resolved.schema());
                if (normalized == null) {
                    distinctCapped |= recordDistinctCount(counts, NullSentinel.INSTANCE, maxDistinctTracked);
                } else if (normalized instanceof Collection<?> coll && !isExplicitArray) {
                    if (coll.isEmpty()) {
                        distinctCapped |= recordDistinctCount(counts, NullSentinel.INSTANCE, maxDistinctTracked);
                    } else {
                        for (Object item : coll) {
                            if (item == null) {
                                distinctCapped |= recordDistinctCount(counts, NullSentinel.INSTANCE, maxDistinctTracked);
                            } else {
                                nonNullValues++;
                                distinctCapped |= recordDistinctCount(counts, canonicalKey(item), maxDistinctTracked);
                            }
                        }
                    }
                } else {
                    nonNullValues++;
                    distinctCapped |= recordDistinctCount(counts, canonicalKey(normalized), maxDistinctTracked);
                }
            }

            final long totalMatched = matched;
            List<DistinctValue> sorted = counts.entrySet().stream()
                    .sorted(Map.Entry.<Object, Long>comparingByValue().reversed())
                    .limit(topN)
                    .map(e -> {
                        Object val = e.getKey() == NullSentinel.INSTANCE ? null : e.getKey();
                        long c = e.getValue();
                        double pct = totalMatched > 0 ? (c * 100.0) / totalMatched : 0.0;
                        return new DistinctValue(val, c, Math.round(pct * 100.0) / 100.0);
                    })
                    .toList();

            return new DistinctReport(
                    file,
                    trimmedPath,
                    scanned,
                    matched,
                    nonNullValues,
                    counts.size(),
                    distinctCapped,
                    sorted
            );
        }
    }

    @Override
    public DiffReport diff(Path fileA, Path fileB) throws Exception {
        Objects.requireNonNull(fileA, "fileA");
        Objects.requireNonNull(fileB, "fileB");

        AvroFileInfo leftInfo = fileService.readFileInfo(fileA);
        AvroFileInfo rightInfo = fileService.readFileInfo(fileB);
        long leftCount = fileService.countRecords(fileA);
        long rightCount = fileService.countRecords(fileB);

        Map<String, SchemaNode> leftNodes = mapPaths(leftInfo.schema());
        Map<String, SchemaNode> rightNodes = mapPaths(rightInfo.schema());

        Set<String> allPaths = new LinkedHashSet<>(leftNodes.keySet());
        allPaths.addAll(rightNodes.keySet());

        List<FieldDiff> diffs = new ArrayList<>();
        for (String path : allPaths) {
            SchemaNode left = leftNodes.get(path);
            SchemaNode right = rightNodes.get(path);
            if (left == null) {
                diffs.add(new FieldDiff(path, "ADDED", null, right.typeDisplay(), null, right.nullable()));
            } else if (right == null) {
                diffs.add(new FieldDiff(path, "REMOVED", left.typeDisplay(), null, left.nullable(), null));
            } else if (!Objects.equals(left.typeDisplay(), right.typeDisplay()) || left.nullable() != right.nullable()) {
                diffs.add(new FieldDiff(path, "CHANGED", left.typeDisplay(), right.typeDisplay(), left.nullable(), right.nullable()));
            }
        }

        return new DiffReport(leftInfo, leftCount, rightInfo, rightCount, List.copyOf(diffs));
    }

    // ---------------- Helpers ----------------

    @SuppressWarnings("unchecked")
    private static Map<String, Object> normalizeAndProject(GenericRecord rec, Schema schema, List<String> selectPaths) {
        Map<String, Object> normalized = (Map<String, Object>) AvroNormalizer.normalize(rec, schema);
        return FieldProjector.project(normalized, selectPaths);
    }

    private static void validateSelectedPaths(Schema schema, List<String> paths) {
        if (paths == null || paths.isEmpty()) return;
        List<String> invalid = new ArrayList<>();
        for (String p : paths) {
            if (p == null || p.isBlank()) continue;
            if (!FilterPathValidator.isValidPath(schema, p.trim())) {
                invalid.add(p.trim());
            }
        }
        if (!invalid.isEmpty()) {
            throw new InvalidFilterException(invalid);
        }
    }

    private static Map<String, SchemaNode> mapPaths(Schema schema) {
        List<SchemaNode> nodes = SchemaCatalog.paths(schema);
        Map<String, SchemaNode> map = LinkedHashMap.newLinkedHashMap(nodes.size());
        for (SchemaNode n : nodes) {
            map.put(n.path(), n);
        }
        return map;
    }

    private static boolean isExplicitNonFanOutArray(String path, Map<String, SchemaNode> nodeByPath) {
        SchemaNode node = nodeByPath.get(path);
        if (node == null || node.kind() != NodeKind.ARRAY) {
            return false;
        }
        int dot = path.indexOf('.');
        while (dot > 0) {
            SchemaNode ancestor = nodeByPath.get(path.substring(0, dot));
            if (ancestor != null && ancestor.kind() == NodeKind.ARRAY) {
                return false;
            }
            dot = path.indexOf('.', dot + 1);
        }
        return true;
    }

    private static Object canonicalKey(Object value) {
        if (value instanceof BigDecimal bd) {
            return bd.stripTrailingZeros();
        }
        return value;
    }

    private static DataFileReader<GenericRecord> open(Path file) throws IOException {
        SeekableFileInput input = new SeekableFileInput(file.toFile());
        try {
            return new DataFileReader<>(input, new GenericDatumReader<>());
        } catch (IOException e) {
            input.close();
            throw e;
        }
    }

    private enum NullSentinel {
        INSTANCE
    }

    private static boolean recordDistinctCount(Map<Object, Long> counts, Object key, int maxTracked) {
        Long existing = counts.get(key);
        if (existing != null) {
            counts.put(key, existing + 1L);
            return false;
        }
        if (counts.size() < maxTracked) {
            counts.put(key, 1L);
            return false;
        }
        return true;
    }

    private static final class FieldAccumulator {
        final String path;
        final String type;
        final String[] segments;
        final boolean isExplicitArray;
        long nonNull = 0;
        long nulls = 0;
        final Set<Object> distinct = new HashSet<>();
        boolean distinctCapped = false;
        Object minVal = null;
        Object maxVal = null;

        FieldAccumulator(String path, String type, boolean isExplicitArray) {
            this.path = path;
            this.type = type;
            this.segments = path.split("\\.");
            this.isExplicitArray = isExplicitArray;
        }

        void record(Object val) {
            if (val == null) {
                nulls++;
                return;
            }
            if (val instanceof Collection<?> coll && !isExplicitArray) {
                if (coll.isEmpty()) {
                    nulls++;
                    return;
                }
                for (Object item : coll) {
                    recordItem(item);
                }
                return;
            }
            recordItem(val);
        }

        private void recordItem(Object val) {
            if (val == null) {
                nulls++;
                return;
            }
            nonNull++;

            if (!distinctCapped) {
                distinct.add(canonicalKey(val));
                if (distinct.size() >= MAX_DISTINCT_CAP) {
                    distinctCapped = true;
                }
            }

            if (!(val instanceof Map<?, ?>) && !(val instanceof Collection<?>)) {
                if (minVal == null || compareScalar(val, minVal) < 0) {
                    minVal = val;
                }
                if (maxVal == null || compareScalar(val, maxVal) > 0) {
                    maxVal = val;
                }
            }
        }

        FieldStats toStats() {
            return new FieldStats(
                    path,
                    type,
                    nonNull,
                    nulls,
                    distinct.size(),
                    distinctCapped,
                    minVal == null ? null : PresentationFormatter.formatValue(minVal),
                    maxVal == null ? null : PresentationFormatter.formatValue(maxVal)
            );
        }

        private static int compareScalar(Object a, Object b) {
            if (a instanceof Number na && b instanceof Number nb) {
                return MatchOperation.toBigDecimal(na).compareTo(MatchOperation.toBigDecimal(nb));
            }
            if (a instanceof Boolean ba && b instanceof Boolean bb) {
                return Boolean.compare(ba, bb);
            }
            return MatchOperation.normalize(a).compareTo(MatchOperation.normalize(b));
        }
    }
}
