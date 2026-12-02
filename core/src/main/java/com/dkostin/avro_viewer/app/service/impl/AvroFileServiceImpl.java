package com.dkostin.avro_viewer.app.service.impl;

import com.dkostin.avro_viewer.app.config.FilterPredicateFactory;
import com.dkostin.avro_viewer.app.domain.model.Page;
import com.dkostin.avro_viewer.app.domain.model.SearchControl;
import com.dkostin.avro_viewer.app.domain.model.SearchProgress;
import com.dkostin.avro_viewer.app.domain.model.SearchResult;
import com.dkostin.avro_viewer.app.domain.model.StopReason;
import com.dkostin.avro_viewer.app.domain.model.fileinfo.AvroFileInfo;
import com.dkostin.avro_viewer.app.domain.model.filter.FilterGroup;
import com.dkostin.avro_viewer.app.service.api.AvroFileService;
import com.dkostin.avro_viewer.app.util.AvroNormalizer;
import lombok.RequiredArgsConstructor;
import org.apache.avro.Schema;
import org.apache.avro.file.DataFileConstants;
import org.apache.avro.file.DataFileReader;
import org.apache.avro.file.SeekableFileInput;
import org.apache.avro.generic.GenericDatumReader;
import org.apache.avro.generic.GenericRecord;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Concurrency-safe Avro reader service supporting:
 * - Sequential paging with LRU page cache and block-index seek optimization
 * - Progressive batch streaming for instant UI feedback on large files
 * - Single-flight block counting without cross-file cache corruption or UI thread lock contention
 */
@RequiredArgsConstructor
public class AvroFileServiceImpl implements AvroFileService {

    private static final int DEFAULT_PAGE_CACHE_SIZE = 6;
    private static final int DEFAULT_BLOCK_CACHE_SIZE = 8;

    private static final int FIRST_BATCH_SIZE = 15;
    private static final long FIRST_BATCH_NANOS = 15_000_000L;
    private static final int NEXT_BATCH_SIZE = 50;
    private static final long NEXT_BATCH_NANOS = 35_000_000L;

    private final FilterPredicateFactory predicateFactory;

    private final Object lock = new Object();
    private final Object blockCacheLock = new Object();

    private final LruCache<PageKey, Page> pageCache = new LruCache<>(DEFAULT_PAGE_CACHE_SIZE);
    private final LruCache<FileIdentity, BlockIndex> blockIndexCache = new LruCache<>(DEFAULT_BLOCK_CACHE_SIZE);
    private final ConcurrentHashMap<Path, Long> knownCountsByPath = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<FileIdentity, CompletableFuture<BlockIndex>> inFlightScans = new ConcurrentHashMap<>();

    private Session session;
    private FileIdentity currentIdentity;

    @Override
    public Page readPage(Path file, int pageIndex, int pageSize) throws IOException {
        Objects.requireNonNull(file, "file");
        if (pageIndex < 0) throw new IllegalArgumentException("pageIndex must be >= 0");
        if (pageSize <= 0) throw new IllegalArgumentException("pageSize must be > 0");

        FileIdentity id = FileIdentity.of(file);
        PageKey key = new PageKey(id, pageIndex, pageSize);

        synchronized (lock) {
            if (!id.equals(currentIdentity)) {
                pageCache.clear();
                closeSessionUnsafe();
                currentIdentity = id;
            }

            Page cached = pageCache.get(key);
            if (cached != null) {
                return cached;
            }

            ensureSession(id, pageSize);

            if (session.nextPageIndex == pageIndex) {
                Page page = readNextPageFromSession(pageIndex, pageSize);
                pageCache.put(key, page);
                return page;
            }

            repositionSessionToPage(id, pageIndex, pageSize);
            Page page = readNextPageFromSession(pageIndex, pageSize);
            pageCache.put(key, page);
            return page;
        }
    }

    @Override
    public Page streamPage(Path file,
                           int pageIndex,
                           int pageSize,
                           Consumer<Schema> onSchema,
                           Consumer<List<Map<String, Object>>> onBatch,
                           BooleanSupplier cancelSignal) throws IOException {
        Objects.requireNonNull(file, "file");
        if (pageIndex < 0) throw new IllegalArgumentException("pageIndex must be >= 0");
        if (pageSize <= 0) throw new IllegalArgumentException("pageSize must be > 0");

        BooleanSupplier cancelled = cancelSignal != null ? cancelSignal : () -> false;
        Consumer<Schema> schemaConsumer = onSchema != null ? onSchema : _ -> {};
        Consumer<List<Map<String, Object>>> batchConsumer = onBatch != null ? onBatch : _ -> {};

        FileIdentity id = FileIdentity.of(file);
        PageKey key = new PageKey(id, pageIndex, pageSize);

        Page cached;
        synchronized (lock) {
            cached = pageCache.get(key);
        }
        if (cached != null) {
            if (cancelled.getAsBoolean()) {
                throw new InterruptedIOException("Page load cancelled");
            }
            schemaConsumer.accept(cached.schema());
            if (!cached.records().isEmpty()) {
                List<Map<String, Object>> rows = new ArrayList<>(cached.records().size());
                for (GenericRecord rec : cached.records()) {
                    if (cancelled.getAsBoolean()) {
                        throw new InterruptedIOException("Page load cancelled");
                    }
                    rows.add(normalizeRecord(rec, cached.schema()));
                }
                batchConsumer.accept(List.copyOf(rows));
            }
            return cached;
        }

        BlockIndex index = getCachedBlockIndex(id);
        long startRecord = (long) pageIndex * pageSize;

        try (DataFileReader<GenericRecord> reader = open(id.path())) {
            Schema schema = reader.getSchema();
            schemaConsumer.accept(schema);

            if (startRecord > 0) {
                if (index != null && index.totalRecords() >= 0 && startRecord >= index.totalRecords()) {
                    if (Thread.currentThread().isInterrupted() || cancelled.getAsBoolean()) {
                        throw new InterruptedIOException("Page load cancelled");
                    }
                    return new Page(schema, List.of(), false);
                }
                if (index != null && index.totalRecords() > 0 && startRecord < index.totalRecords()) {
                    int blockIdx = index.blockContaining(startRecord);
                    reader.seek(index.blockOffsets()[blockIdx]);
                    long toSkip = startRecord - index.firstRecordIndex()[blockIdx];
                    skipRecords(reader, toSkip, cancelled);
                } else {
                    skipRecords(reader, startRecord, cancelled);
                }
            }

            List<GenericRecord> rawRecords = new ArrayList<>(Math.min(pageSize, 512));
            List<Map<String, Object>> batch = new ArrayList<>(FIRST_BATCH_SIZE);
            boolean firstBatchSent = false;
            long lastFlushNanos = System.nanoTime();

            while (rawRecords.size() < pageSize && reader.hasNext()) {
                if (Thread.currentThread().isInterrupted() || cancelled.getAsBoolean()) {
                    throw new InterruptedIOException("Page load cancelled");
                }
                GenericRecord rec = reader.next();
                rawRecords.add(rec);
                batch.add(normalizeRecord(rec, schema));

                long now = System.nanoTime();
                int thresholdCount = firstBatchSent ? NEXT_BATCH_SIZE : FIRST_BATCH_SIZE;
                long thresholdNanos = firstBatchSent ? NEXT_BATCH_NANOS : FIRST_BATCH_NANOS;

                if (batch.size() >= thresholdCount || (now - lastFlushNanos) >= thresholdNanos) {
                    batchConsumer.accept(List.copyOf(batch));
                    batch.clear();
                    firstBatchSent = true;
                    lastFlushNanos = now;
                }
            }

            if (!batch.isEmpty() && !cancelled.getAsBoolean()) {
                batchConsumer.accept(List.copyOf(batch));
            }

            if (Thread.currentThread().isInterrupted() || cancelled.getAsBoolean()) {
                throw new InterruptedIOException("Page load cancelled");
            }

            boolean hasNext = reader.hasNext();
            Page page = new Page(schema, List.copyOf(rawRecords), hasNext);

            synchronized (lock) {
                if (currentIdentity == null || id.equals(currentIdentity)) {
                    currentIdentity = id;
                    pageCache.put(key, page);
                }
            }
            return page;
        } catch (java.nio.channels.ClosedByInterruptException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Page load cancelled");
        }
    }

    @Override
    public AvroFileInfo readFileInfo(Path file) throws IOException {
        Objects.requireNonNull(file, "file");
        Path absPath = file.toAbsolutePath().normalize();
        BasicFileAttributes attrs = Files.readAttributes(absPath, BasicFileAttributes.class);

        SeekableFileInput input = new SeekableFileInput(absPath.toFile());
        try (DataFileReader<GenericRecord> reader = new DataFileReader<>(input, new GenericDatumReader<>())) {
            Schema schema = reader.getSchema();
            String codec = reader.getMetaString(DataFileConstants.CODEC);
            if (codec == null || codec.isBlank()) {
                codec = DataFileConstants.NULL_CODEC;
            }

            Map<String, String> metadata = new LinkedHashMap<>();
            for (String key : reader.getMetaKeys()) {
                byte[] raw = reader.getMeta(key);
                metadata.put(key, formatMetaValue(raw));
            }

            return new AvroFileInfo(
                    absPath,
                    attrs.size(),
                    attrs.lastModifiedTime(),
                    codec,
                    schema,
                    Collections.unmodifiableMap(metadata)
            );
        }
    }

    @Override
    public long countRecords(Path file) throws IOException {
        Objects.requireNonNull(file, "file");
        FileIdentity id = FileIdentity.of(file);

        BlockIndex cached = getCachedBlockIndex(id);
        if (cached != null) {
            knownCountsByPath.put(id.path(), cached.totalRecords());
            return cached.totalRecords();
        }

        CompletableFuture<BlockIndex> ownFuture = new CompletableFuture<>();
        CompletableFuture<BlockIndex> existing = inFlightScans.putIfAbsent(id, ownFuture);
        if (existing != null) {
            try {
                BlockIndex idx = existing.get();
                knownCountsByPath.put(id.path(), idx.totalRecords());
                return idx.totalRecords();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException("Block scanning interrupted");
            } catch (ExecutionException e) {
                Throwable cause = e.getCause();
                if (cause instanceof IOException ioEx) throw ioEx;
                if (cause instanceof RuntimeException rtEx) throw rtEx;
                throw new IOException("Block scanning failed", cause);
            }
        }

        try {
            BlockIndex index = AvroBlockScanner.scan(id.path());
            synchronized (blockCacheLock) {
                blockIndexCache.put(id, index);
            }
            knownCountsByPath.put(id.path(), index.totalRecords());
            ownFuture.complete(index);
            return index.totalRecords();
        } catch (Throwable t) {
            ownFuture.completeExceptionally(t);
            throw t;
        } finally {
            inFlightScans.remove(id, ownFuture);
        }
    }

    @Override
    public OptionalLong knownRecordCount(Path file) {
        if (file == null) {
            return OptionalLong.empty();
        }
        Long known = knownCountsByPath.get(file.toAbsolutePath().normalize());
        return known != null ? OptionalLong.of(known) : OptionalLong.empty();
    }

    @Override
    public void invalidate() {
        synchronized (lock) {
            pageCache.clear();
            closeSessionUnsafe();
            currentIdentity = null;
        }
        synchronized (blockCacheLock) {
            blockIndexCache.clear();
        }
        knownCountsByPath.clear();
        inFlightScans.clear();
    }

    @Override
    public SearchResult search(Path file, List<FilterGroup> groups, int maxResults, SearchControl control) throws Exception {
        return streamSearch(file, groups, maxResults, null, null, control);
    }

    @Override
    public SearchResult streamSearch(Path file,
                                     List<FilterGroup> groups,
                                     int maxResults,
                                     Consumer<Schema> onSchema,
                                     Consumer<List<Map<String, Object>>> onBatch,
                                     SearchControl control) throws Exception {
        if (file == null) throw new IllegalArgumentException("file is null");
        if (maxResults <= 0) throw new IllegalArgumentException("maxResults must be > 0");
        SearchControl ctrl = control != null ? control : SearchControl.noop();
        Consumer<Schema> schemaConsumer = onSchema != null ? onSchema : _ -> {};
        Consumer<List<Map<String, Object>>> batchConsumer = onBatch != null ? onBatch : _ -> {};

        Predicate<GenericRecord> predicate = predicateFactory.compile(groups);

        List<Map<String, Object>> out = new ArrayList<>(Math.min(maxResults, 1024));
        List<Map<String, Object>> batch = new ArrayList<>(FIRST_BATCH_SIZE);
        boolean firstBatchSent = false;
        long lastFlushNanos = System.nanoTime();

        long scanned = 0;
        StopReason stopReason = StopReason.COMPLETED;

        long fileSize = 0;
        try {
            fileSize = Files.size(file);
        } catch (Exception ignored) {
        }

        try (DataFileReader<GenericRecord> reader = open(file)) {
            Schema schema = reader.getSchema();
            schemaConsumer.accept(schema);

            GenericRecord rec = null;
            long lastReported = 0;
            double fraction = 0.0;

            while (reader.hasNext()) {
                if (Thread.currentThread().isInterrupted()) {
                    throw new InterruptedIOException("Search cancelled by user");
                }
                if (ctrl.isStopRequested()) {
                    stopReason = StopReason.USER_STOPPED;
                    break;
                }

                rec = reader.next(rec);
                scanned++;

                if (predicate.test(rec)) {
                    Map<String, Object> normalized = normalizeRecord(rec, schema);
                    out.add(normalized);
                    batch.add(normalized);

                    long now = System.nanoTime();
                    int thresholdCount = firstBatchSent ? NEXT_BATCH_SIZE : FIRST_BATCH_SIZE;
                    long thresholdNanos = firstBatchSent ? NEXT_BATCH_NANOS : FIRST_BATCH_NANOS;
                    if (batch.size() >= thresholdCount || (now - lastFlushNanos) >= thresholdNanos) {
                        batchConsumer.accept(List.copyOf(batch));
                        batch.clear();
                        firstBatchSent = true;
                        lastFlushNanos = now;
                    }

                    if (out.size() >= maxResults) {
                        stopReason = StopReason.MAX_RESULTS;
                        break;
                    }
                }

                if (scanned - lastReported >= 1000) {
                    if (fileSize > 0) {
                        try {
                            fraction = Math.min(1.0, Math.max(0.0, (double) reader.tell() / fileSize));
                        } catch (Exception ignored) {
                        }
                    }
                    ctrl.reportProgress(new SearchProgress(scanned, out.size(), fraction));
                    lastReported = scanned;
                }
            }

            if (!batch.isEmpty()) {
                batchConsumer.accept(List.copyOf(batch));
                batch.clear();
            }

            if (stopReason == StopReason.COMPLETED) {
                fraction = 1.0;
            } else if (fileSize > 0) {
                try {
                    fraction = Math.min(1.0, Math.max(0.0, (double) reader.tell() / fileSize));
                } catch (Exception ignored) {
                }
            }
            ctrl.reportProgress(new SearchProgress(scanned, out.size(), fraction));

            if (Thread.currentThread().isInterrupted()) {
                throw new InterruptedIOException("Search cancelled by user");
            }

            return new SearchResult(schema, out, stopReason, scanned, fraction);
        } catch (java.nio.channels.ClosedByInterruptException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Search cancelled by user");
        }
    }

    @Override
    public void streamQuery(Path file,
                            List<FilterGroup> groups,
                            long offset,
                            long limit,
                            Consumer<Schema> onSchema,
                            Consumer<Map<String, Object>> onMatch,
                            SearchControl control) throws Exception {
        Objects.requireNonNull(file, "file");
        if (offset < 0) throw new IllegalArgumentException("offset must be >= 0");
        if (limit < 0) throw new IllegalArgumentException("limit must be >= 0");

        SearchControl ctrl = control != null ? control : SearchControl.noop();
        Consumer<Schema> schemaConsumer = onSchema != null ? onSchema : _ -> {};
        Consumer<Map<String, Object>> matchConsumer = onMatch != null ? onMatch : _ -> {};

        Predicate<GenericRecord> predicate = predicateFactory.compile(groups);

        try (DataFileReader<GenericRecord> reader = open(file)) {
            Schema schema = reader.getSchema();
            schemaConsumer.accept(schema);

            GenericRecord rec = null;
            long matchedIndex = 0;
            long emitted = 0;

            while (reader.hasNext()) {
                if (Thread.currentThread().isInterrupted()) {
                    throw new InterruptedIOException("Query cancelled");
                }
                if (ctrl.isStopRequested()) {
                    break;
                }
                if (limit > 0 && emitted >= limit) {
                    break;
                }

                rec = reader.next(rec);
                if (predicate.test(rec)) {
                    if (matchedIndex >= offset) {
                        matchConsumer.accept(normalizeRecord(rec, schema));
                        emitted++;
                        if (limit > 0 && emitted >= limit) {
                            break;
                        }
                    }
                    matchedIndex++;
                }
            }
        } catch (java.nio.channels.ClosedByInterruptException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Query cancelled");
        }
    }

    // -------------------- internals --------------------

    private BlockIndex getCachedBlockIndex(FileIdentity id) {
        synchronized (blockCacheLock) {
            return blockIndexCache.get(id);
        }
    }

    private static void skipRecords(DataFileReader<GenericRecord> reader, long count, BooleanSupplier cancelSignal) throws IOException {
        GenericRecord reuse = null;
        for (long i = 0; i < count && reader.hasNext(); i++) {
            if ((i & 15) == 0 && (Thread.currentThread().isInterrupted() || cancelSignal.getAsBoolean())) {
                throw new InterruptedIOException("Page load cancelled");
            }
            reuse = reader.next(reuse);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> normalizeRecord(GenericRecord rec, Schema schema) {
        return (Map<String, Object>) AvroNormalizer.normalize(rec, schema);
    }

    private void ensureSession(FileIdentity id, int pageSize) throws IOException {
        if (session == null) {
            session = Session.open(id, pageSize);
            return;
        }
        if (!session.isCompatible(id, pageSize)) {
            closeSessionUnsafe();
            session = Session.open(id, pageSize);
        }
    }

    private void repositionSessionToPage(FileIdentity id, int targetPageIndex, int pageSize) throws IOException {
        closeSessionUnsafe();
        session = Session.open(id, pageSize);

        long startRecord = (long) targetPageIndex * pageSize;
        try {
            BlockIndex index = getCachedBlockIndex(id);
            if (index != null && index.totalRecords() > 0 && startRecord < index.totalRecords()) {
                int blockIdx = index.blockContaining(startRecord);
                long blockOffset = index.blockOffsets()[blockIdx];
                long blockStartRecord = index.firstRecordIndex()[blockIdx];

                session.reader.seek(blockOffset);
                long toSkip = startRecord - blockStartRecord;
                GenericRecord reuse = null;
                for (long i = 0; i < toSkip && session.reader.hasNext(); i++) {
                    reuse = session.reader.next(reuse);
                }
            } else {
                long skipped = 0;
                GenericRecord reuse = null;
                while (skipped < startRecord && session.reader.hasNext()) {
                    reuse = session.reader.next(reuse);
                    skipped++;
                }
            }
            session.nextPageIndex = targetPageIndex;
        } catch (Exception e) {
            closeSessionUnsafe();
            throw e;
        }
    }

    private Page readNextPageFromSession(int pageIndex, int pageSize) {
        List<GenericRecord> out = new ArrayList<>(pageSize);
        int read = 0;
        while (read < pageSize && session.reader.hasNext()) {
            out.add(session.reader.next());
            read++;
        }
        boolean hasNext = session.reader.hasNext();

        session.nextPageIndex = pageIndex + 1;
        session.hasNext = hasNext;

        return new Page(session.schema, out, hasNext);
    }

    private void closeSessionUnsafe() {
        if (session != null) {
            try {
                session.reader.close();
            } catch (Exception ignored) {
            }
            session = null;
        }
    }

    private DataFileReader<GenericRecord> open(Path file) throws IOException {
        SeekableFileInput input = new SeekableFileInput(file.toFile());
        try {
            return new DataFileReader<>(input, new GenericDatumReader<>());
        } catch (IOException e) {
            input.close();
            throw e;
        }
    }

    static String formatMetaValue(byte[] raw) {
        if (raw == null || raw.length == 0) {
            return "";
        }
        try {
            CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT);
            CharBuffer chars = decoder.decode(ByteBuffer.wrap(raw));
            String str = chars.toString();
            for (int i = 0; i < str.length(); i++) {
                char c = str.charAt(i);
                if (Character.isISOControl(c) && c != '\n' && c != '\r' && c != '\t') {
                    return "<" + raw.length + " bytes, binary>";
                }
            }
            return str;
        } catch (CharacterCodingException e) {
            return "<" + raw.length + " bytes, binary>";
        }
    }

    record FileIdentity(Path path, Object fileKey, long size, FileTime lastModified) {
        static FileIdentity of(Path file) throws IOException {
            Path abs = file.toAbsolutePath().normalize();
            BasicFileAttributes a = Files.readAttributes(abs, BasicFileAttributes.class);
            return new FileIdentity(abs, a.fileKey(), a.size(), a.lastModifiedTime());
        }
    }

    private record PageKey(FileIdentity identity, int pageIndex, int pageSize) {}

    private static final class Session {
        final FileIdentity identity;
        final int pageSize;
        final DataFileReader<GenericRecord> reader;
        final Schema schema;

        int nextPageIndex;
        boolean hasNext;

        private Session(FileIdentity identity,
                        int pageSize,
                        DataFileReader<GenericRecord> reader,
                        Schema schema) {
            this.identity = identity;
            this.pageSize = pageSize;
            this.reader = reader;
            this.schema = schema;
            this.nextPageIndex = 0;
            this.hasNext = true;
        }

        static Session open(FileIdentity id, int pageSize) throws IOException {
            SeekableFileInput input = new SeekableFileInput(id.path().toFile());
            DataFileReader<GenericRecord> r;
            try {
                r = new DataFileReader<>(input, new GenericDatumReader<>());
            } catch (IOException e) {
                input.close();
                throw e;
            }
            return new Session(id, pageSize, r, r.getSchema());
        }

        boolean isCompatible(FileIdentity id, int pageSize) {
            return this.identity.equals(id) && this.pageSize == pageSize;
        }
    }

    private static final class LruCache<K, V> extends LinkedHashMap<K, V> {
        private final int maxSize;

        LruCache(int maxSize) {
            super(16, 0.75f, true);
            this.maxSize = Math.max(1, maxSize);
        }

        @Override
        protected boolean removeEldestEntry(Map.Entry<K, V> eldest) {
            return size() > maxSize;
        }
    }
}
