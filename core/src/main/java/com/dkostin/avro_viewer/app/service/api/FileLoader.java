package com.dkostin.avro_viewer.app.service.api;

import com.dkostin.avro_viewer.app.domain.model.Page;
import com.dkostin.avro_viewer.app.domain.model.fileinfo.AvroFileInfo;
import org.apache.avro.Schema;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

public interface FileLoader {

    Page openFile(Path filePath) throws Exception;

    default Page openFileStreaming(Path filePath,
                                   Consumer<Schema> onSchema,
                                   Consumer<List<Map<String, Object>>> onBatch,
                                   BooleanSupplier cancelSignal) throws Exception {
        return openFile(filePath);
    }

    Page reloadFile() throws Exception;

    default Page reloadFileStreaming(Consumer<Schema> onSchema,
                                     Consumer<List<Map<String, Object>>> onBatch,
                                     BooleanSupplier cancelSignal) throws Exception {
        return reloadFile();
    }

    boolean isFileOpen();

    Path getCurrentFile();

    AvroFileInfo getFileInfo() throws Exception;

    long countRecords(Path filePath) throws Exception;
}
