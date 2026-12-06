package com.lunarboreal.report;

import java.util.ArrayList;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

final class ReportNotifications {
    private final ReportStore store;
    private final Set<UUID> inFlight = ConcurrentHashMap.newKeySet();
    private final Set<UUID> delivered = ConcurrentHashMap.newKeySet();

    ReportNotifications(ReportStore store) {
        this.store = store;
    }

    CompletableFuture<Void> deliver(UUID reporter, Consumer<PlayerReport> send) {
        var pending = new ArrayList<CompletableFuture<Void>>();
        for (PlayerReport report : store.entries()) {
            if (!report.reporterId().equals(reporter) || report.status() != PlayerReport.Status.CLOSED
                    || report.reporterNotified() || !inFlight.add(report.id())) continue;
            PlayerReport current = store.get(report.id());
            if (current == null || current.reporterNotified()) {
                inFlight.remove(report.id());
                continue;
            }
            try {
                // Retry a failed marker write without sending the same chat message again.
                if (delivered.add(report.id())) send.accept(current);
            } catch (RuntimeException failure) {
                delivered.remove(report.id());
                inFlight.remove(report.id());
                pending.add(CompletableFuture.failedFuture(failure));
                continue;
            }
            pending.add(store.markReporterNotified(report.id()).whenComplete((ignored, failure) -> {
                if (failure == null) delivered.remove(report.id());
                inFlight.remove(report.id());
            }));
        }
        return CompletableFuture.allOf(pending.toArray(CompletableFuture[]::new));
    }
}
