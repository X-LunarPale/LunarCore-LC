package com.lunarboreal.report;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class ReportNotificationsTest {
    @TempDir Path records;
    private static final Logger LOGGER = Logger.getLogger("ReportNotificationsTest");

    @Test
    void offlineClosureIsDeliveredToItsReporterAfterReloadOnlyOnce() {
        PlayerReport report = report();
        try (var store = new ReportStore(records, LOGGER)) {
            store.load().join();
            store.submit(report).join();
            store.closeReport(report.id(), "Admin", "Reviewed", 2).join();
        }
        AtomicInteger messages = new AtomicInteger();
        try (var store = new ReportStore(records, LOGGER)) {
            store.load().join();
            var notifications = new ReportNotifications(store);
            notifications.deliver(UUID.randomUUID(), ignored -> fail("Wrong reporter")).join();
            assertFalse(store.get(report.id()).reporterNotified());
            notifications.deliver(report.reporterId(), closed -> {
                assertEquals("Reviewed", closed.conclusion());
                messages.incrementAndGet();
            }).join();
            notifications.deliver(report.reporterId(), ignored -> messages.incrementAndGet()).join();
            assertEquals(1, messages.get());
        }
        try (var store = new ReportStore(records, LOGGER)) {
            store.load().join();
            new ReportNotifications(store).deliver(report.reporterId(), ignored -> messages.incrementAndGet()).join();
            assertEquals(1, messages.get());
            assertTrue(store.get(report.id()).reporterNotified());
        }
    }

    @Test
    void aFailedChatDeliveryRemainsPendingAndCanBeRetried() {
        PlayerReport report = report();
        try (var store = new ReportStore(records, LOGGER)) {
            store.load().join();
            store.submit(report).join();
            store.closeReport(report.id(), "Admin", "Reviewed", 2).join();
            var notifications = new ReportNotifications(store);
            assertThrows(CompletionException.class,
                    () -> notifications.deliver(report.reporterId(), ignored -> {
                        throw new IllegalStateException("Player disconnected");
                    }).join());
            assertFalse(store.get(report.id()).reporterNotified());
            AtomicInteger messages = new AtomicInteger();
            notifications.deliver(report.reporterId(), ignored -> messages.incrementAndGet()).join();
            assertEquals(1, messages.get());
            assertTrue(store.get(report.id()).reporterNotified());
        }
    }

    @Test
    void aFailedMarkerWriteRetriesPersistenceWithoutRepeatingChat() throws Exception {
        PlayerReport report = report();
        try (var store = new ReportStore(records, LOGGER)) {
            store.load().join();
            store.submit(report).join();
            store.closeReport(report.id(), "Admin", "Reviewed", 2).join();
            Path file = records.resolve(report.id() + ".yml");
            byte[] original = Files.readAllBytes(file);
            Files.delete(file);
            Files.createDirectory(file);
            var notifications = new ReportNotifications(store);
            AtomicInteger messages = new AtomicInteger();
            assertThrows(CompletionException.class, () -> notifications
                    .deliver(report.reporterId(), ignored -> messages.incrementAndGet()).join());
            Files.delete(file);
            Files.write(file, original);
            notifications.deliver(report.reporterId(), ignored -> messages.incrementAndGet()).join();
            assertEquals(1, messages.get());
            assertTrue(store.get(report.id()).reporterNotified());
        }
    }

    private static PlayerReport report() {
        return new PlayerReport(UUID.randomUUID(), UUID.randomUUID(), "Reporter",
                UUID.randomUUID(), "Target", PlayerReport.Category.HARASSMENT, 1,
                PlayerReport.ReplayStatus.UNAVAILABLE);
    }
}
