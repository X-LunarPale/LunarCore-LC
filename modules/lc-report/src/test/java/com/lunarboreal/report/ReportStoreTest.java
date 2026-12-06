package com.lunarboreal.report;

import com.lunarboreal.report.PlayerReport.Category;
import com.lunarboreal.report.PlayerReport.ReplayStatus;
import com.lunarboreal.report.ReportStore.Submission;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.nio.file.Files;
import java.util.List;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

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

    @Test
    void closeIsSerializedAndKeepsItsConclusionAcrossReplayUpdatesAndReload() {
        var report = report(REPORTER, TARGET, Category.GRIEFING, 1);
        try (var store = new ReportStore(records, LOGGER)) {
            store.load().join();
            store.submit(report).join();
            var first = store.closeReport(report.id(), "web:Admin", " Replaced the damaged blocks. ", 100);
            var duplicate = store.closeReport(report.id(), "OtherAdmin", "Different result", 200);
            assertEquals(ReportStore.CloseStatus.CLOSED, first.join().status());
            assertEquals(ReportStore.CloseStatus.ALREADY_CLOSED, duplicate.join().status());
            store.finish(report.id(), ReplayStatus.READY).join();
            assertFalse(store.get(report.id()).reporterNotified());
        }
        try (var store = new ReportStore(records, LOGGER)) {
            store.load().join();
            PlayerReport closed = store.get(report.id());
            assertEquals(PlayerReport.Status.CLOSED, closed.status());
            assertEquals("web:Admin", closed.closedBy());
            assertEquals("Replaced the damaged blocks.", closed.conclusion());
            assertEquals(100, closed.closedAt());
            assertEquals(ReplayStatus.READY, closed.replayStatus());
            assertFalse(closed.reporterNotified());
            store.markReporterNotified(report.id()).join();
        }
        try (var store = new ReportStore(records, LOGGER)) {
            store.load().join();
            assertTrue(store.get(report.id()).reporterNotified());
            assertEquals(ReportStore.CloseStatus.ALREADY_CLOSED,
                    store.closeReport(report.id(), "Admin", "Another conclusion", 300).join().status());
            assertTrue(store.get(report.id()).reporterNotified());
        }
    }

    @Test
    void legacyYamlLoadsAsOpenAndCanBeClosed() throws Exception {
        var report = report(REPORTER, TARGET, Category.OTHER, 1);
        var yaml = new org.bukkit.configuration.file.YamlConfiguration();
        yaml.set("reporter-id", REPORTER.toString());
        yaml.set("reporter-name", "Reporter");
        yaml.set("target-id", TARGET.toString());
        yaml.set("target-name", "Target");
        yaml.set("category", "OTHER");
        yaml.set("created-at", 1);
        yaml.set("replay-status", "UNAVAILABLE");
        yaml.save(records.resolve(report.id() + ".yml").toFile());
        try (var store = new ReportStore(records, LOGGER)) {
            store.load().join();
            assertEquals(report.withReplayStatus(ReplayStatus.UNAVAILABLE), store.get(report.id()));
            assertEquals(ReportStore.CloseStatus.CLOSED,
                    store.closeReport(report.id(), "Admin", "Reviewed", 100).join().status());
        }
    }

    @Test
    void missingAndInvalidClosuresDoNotChangeTheRecord() {
        var report = report(REPORTER, TARGET, Category.CHEATING, 1);
        try (var store = new ReportStore(records, LOGGER)) {
            store.load().join();
            store.submit(report).join();
            assertEquals(ReportStore.CloseStatus.NOT_FOUND,
                    store.closeReport(UUID.randomUUID(), "Admin", "Reviewed", 100).join().status());
            for (String conclusion : List.of("", "   ", "x".repeat(1001)))
                assertThrows(IllegalArgumentException.class,
                        () -> store.closeReport(report.id(), "Admin", conclusion, 100));
            assertThrows(IllegalArgumentException.class,
                    () -> store.closeReport(report.id(), "Admin", null, 100));
            store.markReporterNotified(report.id()).join();
            assertEquals(report, store.get(report.id()));
        }
    }

    @Test
    void aFailedClosureWriteKeepsTheReportOpenForRetry() throws Exception {
        var report = report(REPORTER, TARGET, Category.CHEATING, 1);
        try (var store = new ReportStore(records, LOGGER)) {
            store.load().join();
            store.submit(report).join();
            Path file = records.resolve(report.id() + ".yml");
            Files.delete(file);
            Files.createDirectory(file);
            assertThrows(java.util.concurrent.CompletionException.class,
                    () -> store.closeReport(report.id(), "Admin", "Reviewed", 100).join());
            assertEquals(report, store.get(report.id()));
            Files.delete(file);
            assertEquals(ReportStore.CloseStatus.CLOSED,
                    store.closeReport(report.id(), "Admin", "Reviewed", 100).join().status());
        }
    }

    private static PlayerReport report(UUID reporter, UUID target, Category category, long time) {
        return new PlayerReport(UUID.randomUUID(), reporter, "Reporter", target, "Target",
                category, time, ReplayStatus.RECORDING);
    }
}
