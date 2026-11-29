package com.lunarboreal.report;

import com.lunarboreal.report.PlayerReport.Category;
import com.lunarboreal.report.PlayerReport.ReplayStatus;
import com.lunarboreal.report.ReportStore.Submission;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ReportStoreTest {
    private static final Logger LOGGER = Logger.getLogger("LC-report-test");
    private static final UUID REPORTER = UUID.randomUUID();
    private static final UUID TARGET = UUID.randomUUID();
    private static final UUID OTHER_TARGET = UUID.randomUUID();

    @TempDir
    Path records;

    @Test
    void exclusionsArePerReporterAndSurviveReload() {
        var first = report(REPORTER, TARGET, Category.CHEATING, 1);
        try (var store = new ReportStore(records, LOGGER)) {
            store.load().join();
            assertEquals(Submission.SAVED, store.submit(first).join());
            assertEquals(Submission.DUPLICATE, store.submit(report(REPORTER, TARGET, Category.GRIEFING, 2)).join());
            assertEquals(Submission.COOLDOWN, store.submit(report(REPORTER, OTHER_TARGET, Category.SCAM, 2)).join());
            assertEquals(Submission.SAVED, store.submit(report(UUID.randomUUID(), TARGET, Category.OTHER, 2)).join());
            store.finish(first.id(), ReplayStatus.READY).join();
        }
        try (var store = new ReportStore(records, LOGGER)) {
            store.load().join();
            assertEquals(first.withReplayStatus(ReplayStatus.READY), store.get(first.id()));
            assertEquals(Submission.DUPLICATE, store.submit(report(REPORTER, TARGET, Category.CHEATING, 250_000)).join());
            assertEquals(Submission.SAVED, store.submit(report(REPORTER, OTHER_TARGET, Category.CHEATING, 250_000)).join());
            assertEquals(Submission.SAVED, store.submit(report(REPORTER, TARGET, Category.CHEATING, 300_001)).join());
            assertEquals(4, store.entries().size());
        }
    }

    private static PlayerReport report(UUID reporter, UUID target, Category category, long time) {
        return new PlayerReport(UUID.randomUUID(), reporter, "Reporter", target, "Target",
                category, time, ReplayStatus.RECORDING);
    }
}
