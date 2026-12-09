package com.lunarboreal.report;

import org.bukkit.Material;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

record PlayerReport(UUID id, UUID reporterId, String reporterName, UUID targetId, String targetName,
                    Category category, long createdAt, ReplayStatus replayStatus,
                    Status status, String closedBy, String conclusion, long closedAt, boolean reporterNotified) {
    PlayerReport(UUID id, UUID reporterId, String reporterName, UUID targetId, String targetName,
                 Category category, long createdAt, ReplayStatus replayStatus) {
        this(id, reporterId, reporterName, targetId, targetName, category, createdAt, replayStatus,
                Status.OPEN, "", "", 0, false);
    }

    enum Status { OPEN, CLOSED }

    enum Category {
        CHEATING("作弊", Material.IRON_SWORD),
        HARASSMENT("骚扰或辱骂", Material.WRITABLE_BOOK),
        GRIEFING("恶意破坏", Material.TNT),
        SCAM("欺诈", Material.EMERALD),
        OTHER("其他", Material.PAPER);

        final String label;
        final Material icon;

        Category(String label, Material icon) {
            this.label = label;
            this.icon = icon;
        }

        String messageKey() {
            return "category." + name().toLowerCase(Locale.ROOT);
        }

        static Map<String, String> labels() {
            var result = new LinkedHashMap<String, String>();
            for (Category category : values()) result.put(category.name(), category.label);
            return result;
        }
    }

    enum ReplayStatus {
        RECORDING, READY, UNAVAILABLE, FAILED
    }

    PlayerReport withReplayStatus(ReplayStatus status) {
        return new PlayerReport(id, reporterId, reporterName, targetId, targetName, category, createdAt, status,
                this.status, closedBy, conclusion, closedAt, reporterNotified);
    }

    PlayerReport closed(String operator, String result, long time) {
        return new PlayerReport(id, reporterId, reporterName, targetId, targetName, category, createdAt, replayStatus,
                Status.CLOSED, operator, result, time, false);
    }

    PlayerReport withReporterNotified() {
        return new PlayerReport(id, reporterId, reporterName, targetId, targetName, category, createdAt, replayStatus,
                status, closedBy, conclusion, closedAt, true);
    }

    String replayFilename() {
        return "report-" + id + ".zip";
    }

    String searchable() {
        return String.join(" ", id.toString(), reporterName, reporterId.toString(), targetName, targetId.toString(),
                category.name(), category.label, status.name(), closedBy, conclusion).toLowerCase(Locale.ROOT);
    }
}
