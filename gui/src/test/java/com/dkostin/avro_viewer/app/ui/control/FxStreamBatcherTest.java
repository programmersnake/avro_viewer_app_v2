package com.dkostin.avro_viewer.app.ui.control;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class FxStreamBatcherTest {

    @Test
    void coalescesBatchesAndFlushesInOrderBeforeCompletion() {
        List<Runnable> uiQueue = new ArrayList<>();
        List<List<Map<String, Object>>> deliveredBatches = new ArrayList<>();
        AtomicBoolean completed = new AtomicBoolean(false);

        FxStreamBatcher batcher = new FxStreamBatcher(
                uiQueue::add,
                () -> true,
                deliveredBatches::add
        );

        batcher.enqueue(List.of(Map.of("id", 1)));
        batcher.enqueue(List.of(Map.of("id", 2), Map.of("id", 3)));

        // Coalesced into a single scheduled UI drain task
        assertEquals(1, uiQueue.size());

        batcher.complete(() -> completed.set(true));
        assertEquals(2, uiQueue.size());

        // Execute queued UI tasks sequentially
        for (Runnable r : uiQueue) {
            r.run();
        }

        assertEquals(1, deliveredBatches.size());
        assertEquals(3, deliveredBatches.getFirst().size());
        assertTrue(completed.get());
    }

    @Test
    void dropsStaleBatchesWhenOperationSuperseded() {
        List<Runnable> uiQueue = new ArrayList<>();
        AtomicBoolean active = new AtomicBoolean(true);
        AtomicInteger deliveredCount = new AtomicInteger(0);
        AtomicBoolean completed = new AtomicBoolean(false);

        FxStreamBatcher batcher = new FxStreamBatcher(
                uiQueue::add,
                active::get,
                batch -> deliveredCount.addAndGet(batch.size())
        );

        batcher.enqueue(List.of(Map.of("id", 1), Map.of("id", 2)));
        batcher.complete(() -> completed.set(true));

        // Simulate user opening another file before FX pulse runs
        active.set(false);
        for (Runnable r : uiQueue) {
            r.run();
        }

        assertEquals(0, deliveredCount.get());
        assertFalse(completed.get());
    }
}
