package com.dkostin.avro_viewer.app.ui.control;

import javafx.application.Platform;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Coalesces progressive worker-thread record batches onto the UI thread,
 * ensuring at most one drain runnable is queued at a time and stale
 * operations (checked via {@code isCurrentOp}) are dropped immediately.
 */
public final class FxStreamBatcher {

    private final Executor uiExecutor;
    private final BooleanSupplier isCurrentOp;
    private final Consumer<List<Map<String, Object>>> onUiBatch;

    private final Object queueLock = new Object();
    private final List<Map<String, Object>> pending = new ArrayList<>();
    private boolean drainScheduled = false;

    public FxStreamBatcher(BooleanSupplier isCurrentOp, Consumer<List<Map<String, Object>>> onUiBatch) {
        this(Platform::runLater, isCurrentOp, onUiBatch);
    }

    public FxStreamBatcher(Executor uiExecutor,
                           BooleanSupplier isCurrentOp,
                           Consumer<List<Map<String, Object>>> onUiBatch) {
        this.uiExecutor = Objects.requireNonNull(uiExecutor, "uiExecutor");
        this.isCurrentOp = Objects.requireNonNull(isCurrentOp, "isCurrentOp");
        this.onUiBatch = Objects.requireNonNull(onUiBatch, "onUiBatch");
    }

    public void enqueue(List<Map<String, Object>> batch) {
        if (batch == null || batch.isEmpty() || !isCurrentOp.getAsBoolean()) {
            return;
        }
        boolean schedule = false;
        synchronized (queueLock) {
            if (!isCurrentOp.getAsBoolean()) {
                pending.clear();
                return;
            }
            pending.addAll(batch);
            if (!drainScheduled) {
                drainScheduled = true;
                schedule = true;
            }
        }
        if (schedule) {
            uiExecutor.execute(this::drain);
        }
    }

    public void complete(Runnable onComplete) {
        uiExecutor.execute(() -> {
            drain();
            if (isCurrentOp.getAsBoolean() && onComplete != null) {
                onComplete.run();
            }
        });
    }

    public void fail(Runnable onFail) {
        uiExecutor.execute(() -> {
            synchronized (queueLock) {
                pending.clear();
                drainScheduled = false;
            }
            if (isCurrentOp.getAsBoolean() && onFail != null) {
                onFail.run();
            }
        });
    }

    private void drain() {
        List<Map<String, Object>> chunk;
        synchronized (queueLock) {
            drainScheduled = false;
            if (!isCurrentOp.getAsBoolean()) {
                pending.clear();
                return;
            }
            if (pending.isEmpty()) {
                return;
            }
            chunk = new ArrayList<>(pending);
            pending.clear();
        }
        if (isCurrentOp.getAsBoolean()) {
            onUiBatch.accept(chunk);
        }
    }
}
