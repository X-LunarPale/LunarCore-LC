package com.lunarboreal.report;

import org.bukkit.configuration.file.YamlConfiguration;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

final class ReportStore implements AutoCloseable {
    private static final long COOLDOWN = Duration.ofSeconds(30).toMillis();
    private static final long DUPLICATE_WINDOW = Duration.ofMinutes(5).toMillis();

    enum Submission { SAVED, COOLDOWN, DUPLICATE }
    enum CloseStatus { CLOSED, ALREADY_CLOSED, NOT_FOUND }
    record CloseResult(CloseStatus status, PlayerReport report) {}
    private record Pair(UUID reporter, UUID target) {}

    private final Path directory;
    private final Logger logger;
    private final Map<UUID, PlayerReport> entries = new ConcurrentHashMap<>();
    private final Map<UUID, Long> recentReporters = new HashMap<>();
    private final Map<Pair, Long> recentPairs = new HashMap<>();
    private final ExecutorService writer = Executors.newSingleThreadExecutor(action -> {
        Thread thread = new Thread(action, "LC-report-storage");
        thread.setDaemon(true);
        return thread;
    });
    private volatile boolean ready;

    ReportStore(Path directory, Logger logger) {
        this.directory = directory;
        this.logger = logger;
    }

    CompletableFuture<Void> load() {
        return queue(() -> {
            Files.createDirectories(directory);
            try (DirectoryStream<Path> files = Files.newDirectoryStream(directory, "*.yml")) {
                for (Path file : files) {
                    try {
                        PlayerReport report = read(file);
                        entries.put(report.id(), report);
                        remember(report);
                    } catch (Exception invalid) {
                        logger.log(Level.WARNING, "Invalid player report: " + file.getFileName(), invalid);
                    }
                }
            }
            ready = true;
            return null;
        });
    }

    boolean ready() {
        return ready;
    }

    List<PlayerReport> entries() {
        return List.copyOf(entries.values());
    }

    PlayerReport get(UUID id) {
        return entries.get(id);
    }

    CompletableFuture<Submission> submit(PlayerReport report) {
        return queue(() -> {
            if (!ready) throw new IllegalStateException("Reports are loading");
            if (recent(report.createdAt(), recentPairs.get(pair(report)), DUPLICATE_WINDOW)) return Submission.DUPLICATE;
            if (recent(report.createdAt(), recentReporters.get(report.reporterId()), COOLDOWN)) return Submission.COOLDOWN;
            write(report);
            entries.put(report.id(), report);
            remember(report);
            return Submission.SAVED;
        });
    }

    CompletableFuture<Void> finish(UUID id, PlayerReport.ReplayStatus status) {
        return queue(() -> {
            PlayerReport previous = entries.get(id);
            if (previous != null && previous.replayStatus() == PlayerReport.ReplayStatus.RECORDING) {
                PlayerReport updated = previous.withReplayStatus(status);
                write(updated);
                entries.put(id, updated);
            }
            return null;
        });
    }

    CompletableFuture<CloseResult> closeReport(UUID id, String operator, String conclusion, long closedAt) {
        if (conclusion == null || conclusion.isBlank() || conclusion.strip().length() > 1000)
            throw new IllegalArgumentException("处理结论须为 1 至 1000 字");
        String result = conclusion.strip();
        return queue(() -> {
            if (!ready) throw new IllegalStateException("Reports are loading");
            PlayerReport previous = entries.get(id);
            if (previous == null) return new CloseResult(CloseStatus.NOT_FOUND, null);
            if (previous.status() == PlayerReport.Status.CLOSED)
                return new CloseResult(CloseStatus.ALREADY_CLOSED, previous);
            PlayerReport updated = previous.closed(operator, result, closedAt);
            write(updated);
            entries.put(id, updated);
            return new CloseResult(CloseStatus.CLOSED, updated);
        });
    }

    CompletableFuture<Void> markReporterNotified(UUID id) {
        return queue(() -> {
            PlayerReport previous = entries.get(id);
            if (previous != null && previous.status() == PlayerReport.Status.CLOSED && !previous.reporterNotified()) {
                PlayerReport updated = previous.withReporterNotified();
                write(updated);
                entries.put(id, updated);
            }
            return null;
        });
    }

    private static boolean recent(long now, Long previous, long window) {
        return previous != null && now - previous < window;
    }

    private static Pair pair(PlayerReport report) {
        return new Pair(report.reporterId(), report.targetId());
    }

    private void remember(PlayerReport report) {
        recentReporters.merge(report.reporterId(), report.createdAt(), Math::max);
        recentPairs.merge(pair(report), report.createdAt(), Math::max);
    }

    private PlayerReport read(Path file) throws Exception {
        var yaml = new YamlConfiguration();
        yaml.load(file.toFile());
        String filename = file.getFileName().toString();
        UUID id = UUID.fromString(filename.substring(0, filename.length() - ".yml".length()));
        String reporter = yaml.getString("reporter-name");
        String target = yaml.getString("target-name");
        if (reporter == null || target == null) throw new IOException("Missing report player names");
        return new PlayerReport(id, UUID.fromString(yaml.getString("reporter-id")), reporter,
                UUID.fromString(yaml.getString("target-id")), target,
                PlayerReport.Category.valueOf(yaml.getString("category")), yaml.getLong("created-at"),
                PlayerReport.ReplayStatus.valueOf(yaml.getString("replay-status")),
                PlayerReport.Status.valueOf(yaml.getString("status", "OPEN")),
                yaml.getString("closed-by", ""), yaml.getString("conclusion", ""),
                yaml.getLong("closed-at", 0), yaml.getBoolean("reporter-notified", false));
    }

    private void write(PlayerReport report) throws IOException {
        var yaml = new YamlConfiguration();
        yaml.set("reporter-id", report.reporterId().toString());
        yaml.set("reporter-name", report.reporterName());
        yaml.set("target-id", report.targetId().toString());
        yaml.set("target-name", report.targetName());
        yaml.set("category", report.category().name());
        yaml.set("created-at", report.createdAt());
        yaml.set("replay-status", report.replayStatus().name());
        yaml.set("status", report.status().name());
        yaml.set("closed-by", report.closedBy());
        yaml.set("conclusion", report.conclusion());
        yaml.set("closed-at", report.closedAt());
        yaml.set("reporter-notified", report.reporterNotified());
        Path temporary = Files.createTempFile(directory, "report-", ".tmp");
        try {
            Files.writeString(temporary, yaml.saveToString(), StandardCharsets.UTF_8);
            Files.move(temporary, directory.resolve(report.id() + ".yml"),
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private <T> CompletableFuture<T> queue(Operation<T> action) {
        var result = new CompletableFuture<T>();
        try {
            writer.execute(() -> {
                try {
                    result.complete(action.run());
                } catch (Exception error) {
                    result.completeExceptionally(error);
                }
            });
        } catch (RejectedExecutionException closed) {
            result.completeExceptionally(closed);
        }
        return result;
    }

    @Override
    public void close() {
        writer.shutdown();
        try {
            if (!writer.awaitTermination(3, TimeUnit.SECONDS)) {
                logger.warning("Timed out waiting for player reports to finish saving");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    @FunctionalInterface
    private interface Operation<T> {
        T run() throws Exception;
    }
}
