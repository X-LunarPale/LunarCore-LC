package com.lunarboreal.creator;

import org.bukkit.configuration.file.YamlConfiguration;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.UnaryOperator;

final class CreatorStore implements AutoCloseable {
    record Snapshot(String prefix, Map<UUID, CreatorApplication> applications) {}

    private final Path file;
    private final ExecutorService writer = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "LC-creator-storage");
        thread.setDaemon(true);
        return thread;
    });
    private volatile Snapshot snapshot;

    CreatorStore(Path file) { this.file = file; }

    CompletableFuture<Void> load(String defaultPrefix) {
        return submit(() -> {
            snapshot = read(defaultPrefix);
            return null;
        });
    }

    Snapshot snapshot() {
        Snapshot current = snapshot;
        if (current == null) throw new IllegalStateException("loading");
        return current;
    }

    CompletableFuture<CreatorApplication> update(UUID playerId, UnaryOperator<CreatorApplication> change) {
        return write(current -> {
            var previous = current.applications().get(playerId);
            var changed = change.apply(previous);
            if (changed == previous) return current;
            var applications = new HashMap<>(current.applications());
            applications.put(playerId, changed);
            return new Snapshot(current.prefix(), Map.copyOf(applications));
        }, current -> current.applications().get(playerId));
    }

    CompletableFuture<String> savePrefix(String prefix) {
        return write(current -> new Snapshot(CreatorApplication.prefix(prefix), current.applications()), Snapshot::prefix);
    }

    private <T> CompletableFuture<T> write(UnaryOperator<Snapshot> change, Function<Snapshot, T> result) {
        return submit(() -> {
            Snapshot current = snapshot();
            Snapshot next = change.apply(current);
            if (next != current) {
                save(next);
                snapshot = next;
            }
            return result.apply(next);
        });
    }

    @FunctionalInterface
    private interface Operation<T> { T run() throws Exception; }

    private <T> CompletableFuture<T> submit(Operation<T> operation) {
        var future = new CompletableFuture<T>();
        try {
            writer.execute(() -> {
                try {
                    future.complete(operation.run());
                } catch (Exception failure) {
                    future.completeExceptionally(failure);
                }
            });
        } catch (RejectedExecutionException closed) {
            future.completeExceptionally(closed);
        }
        return future;
    }

    private Snapshot read(String defaultPrefix) throws Exception {
        if (Files.notExists(file)) return new Snapshot(defaultPrefix, Map.of());
        var yaml = new YamlConfiguration();
        yaml.load(file.toFile());
        String prefix = CreatorApplication.prefix(yaml.getString("prefix", defaultPrefix));
        var applications = new HashMap<UUID, CreatorApplication>();
        var entries = yaml.getConfigurationSection("applications");
        if (entries != null) {
            for (String key : entries.getKeys(false)) {
                UUID id = UUID.fromString(key);
                var entry = entries.getConfigurationSection(key);
                if (entry == null) throw new IOException("Invalid creator application: " + key);
                var platform = CreatorPlatform.byId(entry.getString("platform"));
                applications.put(id, new CreatorApplication(id, entry.getString("player", key), platform,
                        CreatorApplication.text(entry.getString("account-name"), 1, CreatorApplication.MAX_ACCOUNT_NAME_LENGTH, "account"),
                        CreatorApplication.text(entry.getString("account-id"), 1, CreatorApplication.MAX_ACCOUNT_ID_LENGTH, "identifier"),
                        platform.homepage(entry.getString("homepage")),
                        CreatorApplication.personalPrefix(entry.getString("prefix")),
                        CreatorApplication.Status.valueOf(entry.getString("status", "")),
                        entry.getLong("revision"), entry.getLong("updated-at"), entry.getString("review-note", ""),
                        entry.getString("reviewer", ""), entry.getBoolean("needs-notice")));
            }
        }
        return new Snapshot(prefix, Map.copyOf(applications));
    }

    private void save(Snapshot value) throws IOException {
        var yaml = new YamlConfiguration();
        yaml.set("prefix", value.prefix());
        var entries = yaml.createSection("applications");
        for (var application : value.applications().values()) {
            var entry = entries.createSection(application.playerId().toString());
            entry.set("player", application.playerName());
            entry.set("platform", application.platform().id());
            entry.set("account-name", application.accountName());
            entry.set("account-id", application.accountId());
            entry.set("homepage", application.homepage());
            if (!application.prefix().isEmpty()) entry.set("prefix", application.prefix());
            entry.set("status", application.status().name());
            entry.set("revision", application.revision());
            entry.set("updated-at", application.updatedAt());
            entry.set("review-note", application.reviewNote());
            entry.set("reviewer", application.reviewer());
            entry.set("needs-notice", application.needsNotice());
        }
        Files.createDirectories(file.getParent());
        Path temporary = Files.createTempFile(file.getParent(), "creator-", ".yml");
        try {
            Files.writeString(temporary, yaml.saveToString(), StandardCharsets.UTF_8);
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    @Override public void close() {
        writer.shutdown();
        try {
            if (!writer.awaitTermination(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Creator storage did not stop");
            }
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while closing creator storage", failure);
        }
    }
}
