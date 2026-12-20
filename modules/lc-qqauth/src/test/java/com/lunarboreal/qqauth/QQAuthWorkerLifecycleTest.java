package com.lunarboreal.qqauth;

import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertTrue;

class QQAuthWorkerLifecycleTest {
    @Test
    void stoppingWorkersDoesNotWaitForInFlightAuthentication() throws Exception {
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var executor = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
                new java.util.concurrent.LinkedBlockingQueue<>(), task -> {
                    Thread thread = new Thread(task, "QQAuth-Test-Worker");
                    thread.setDaemon(true);
                    return thread;
                });
        executor.execute(() -> {
            started.countDown();
            boolean finished = false;
            while (!finished) {
                try {
                    release.await();
                    finished = true;
                } catch (InterruptedException ignored) {
                    // Model a JDBC or BCrypt operation that cannot stop immediately.
                }
            }
        });

        try {
            assertTrue(started.await(1, TimeUnit.SECONDS));
            long start = System.nanoTime();
            QQAuthModule.stopWorkers(executor);
            long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            assertTrue(elapsedMillis < 250, "worker shutdown blocked for " + elapsedMillis + "ms");
            assertTrue(!executor.isTerminated(), "the test task should still be in flight");
        } finally {
            release.countDown();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(1, TimeUnit.SECONDS));
        }
    }
}
