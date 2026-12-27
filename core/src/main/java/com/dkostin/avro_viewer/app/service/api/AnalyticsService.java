package com.dkostin.avro_viewer.app.service.api;

import com.dkostin.avro_viewer.app.domain.model.fileinfo.AvroFileInfo;
import com.dkostin.avro_viewer.app.domain.model.filter.FilterGroup;
import org.apache.avro.Schema;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

public interface AnalyticsService {

    record SampleReport(
            Path file,
            Schema schema,
            boolean random,
            Long seed,
            long scannedRecords,
            List<Map<String, Object>> records
    ) {}

    record FieldStats(
            String path,
            String type,
            long nonNullCount,
            long nullCount,
            long distinctCount,
            boolean distinctCapped,
            String min,
            String max
    ) {}

    record StatsReport(
            Path file,
            Schema schema,
            long scannedRecords,
            List<FieldStats> fields
    ) {}

    record DistinctValue(
            Object value,
            long count,
            double percentage
    ) {}

    record DistinctReport(
            Path file,
            String fieldPath,
            long scannedRecords,
            long matchedRecords,
            long nonNullValues,
            int distinctTotal,
            boolean distinctCapped,
            List<DistinctValue> topValues
    ) {}

    record FieldDiff(
            String path,
            String changeKind,
            String leftType,
            String rightType,
            Boolean leftNullable,
            Boolean rightNullable
    ) {}

    record DiffReport(
            AvroFileInfo leftInfo,
            long leftRecordCount,
            AvroFileInfo rightInfo,
            long rightRecordCount,
            List<FieldDiff> schemaDiffs
    ) {}

    SampleReport sample(Path file, int count, boolean random, Long seed, List<String> selectPaths) throws Exception;

    StatsReport stats(Path file, List<String> targetFields, long limitScan) throws Exception;

    DistinctReport distinct(Path file, String fieldPath, List<FilterGroup> groups, int topN) throws Exception;

    DiffReport diff(Path fileA, Path fileB) throws Exception;
}
