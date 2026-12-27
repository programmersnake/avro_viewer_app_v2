package com.dkostin.avro_viewer.app.service.api;

import com.dkostin.avro_viewer.app.config.FlatteningConfig;

import java.io.Closeable;
import java.io.IOException;
import java.util.Map;

/**
 * Generic record iterator interface that decouples the flattening UI
 * and exporter from format-specific APIs (like Avro, Parquet, or Protobuf).
 */
public interface RecordProvider extends Closeable {
    /**
     * @return true if there are more records to read, false otherwise.
     */
    boolean hasNext();

    /**
     * Reads the next record and converts it to a standard compact JSON string representation.
     * @return String JSON record representation.
     * @throws IOException if reading the record fails.
     */
    String nextJsonRecord() throws IOException;

    /**
     * Optional fast path returning the next record directly as a normalized Java Map.
     * Returns {@code null} if this provider only supports JSON strings.
     */
    default Map<String, Object> nextRecordMap() throws IOException {
        return null;
    }

    /**
     * Optional fast path returning the next record already flattened for CSV export,
     * skipping intermediate JSON serialization/parsing. Returns {@code null} to fall back
     * to {@link #nextJsonRecord()}.
     */
    default Map<String, String> nextFlattenedRecord(FlatteningConfig config) throws IOException {
        return null;
    }
}
