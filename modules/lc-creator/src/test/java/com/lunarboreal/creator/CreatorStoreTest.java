package com.lunarboreal.creator;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.concurrent.CompletionException;

import static com.lunarboreal.creator.CreatorApplication.Status.APPROVED;
import static com.lunarboreal.creator.CreatorApplication.Status.REJECTED;
import static org.junit.jupiter.api.Assertions.*;

class CreatorStoreTest {
    @TempDir Path directory;

    @Test
    void persistsApplicationsAndRejectsStaleReviews() {
        Path file = directory.resolve("applications.yml");
        var pending = CreatorApplicationTest.application();
        try (var store = new CreatorStore(file)) {
            store.load("[Creator]").join();
            store.update(pending.playerId(), previous -> pending).join();
            var approved = store.update(pending.playerId(),
                    previous -> previous.review(pending.revision(), APPROVED, "Approved", "owner", 2)).join();
            assertEquals("conflict", assertThrows(CompletionException.class, () -> store.update(pending.playerId(),
                    previous -> previous.review(pending.revision(), REJECTED, "", "owner", 3)).join())
                    .getCause().getMessage());
            assertEquals(approved, store.snapshot().applications().get(pending.playerId()));
            assertEquals("[认证]", store.savePrefix(" [认证] ").join());
        }
        try (var store = new CreatorStore(file)) {
            store.load("[Creator]").join();
            var snapshot = store.snapshot();
            assertEquals("[认证]", snapshot.prefix());
            var approved = snapshot.applications().get(pending.playerId());
            assertEquals(APPROVED, approved.status());
            assertEquals(pending.homepage(), approved.homepage());
            assertEquals("Approved", approved.reviewNote());
            assertEquals("owner", approved.reviewer());
            assertTrue(approved.needsNotice());
            assertEquals("", approved.prefix());
            assertEquals("[认证]", approved.effectivePrefix(snapshot.prefix()));
            store.update(pending.playerId(), current -> current.withPrefix(current.revision(), "producerP")).join();
        }
        try (var store = new CreatorStore(file)) {
            store.load("[Creator]").join();
            var snapshot = store.snapshot();
            var approved = snapshot.applications().get(pending.playerId());
            assertEquals(APPROVED, approved.status());
            assertEquals("producerP", approved.prefix());
            assertEquals("producerP", approved.effectivePrefix(snapshot.prefix()));
            assertEquals("Approved", approved.reviewNote());
        }
    }
}
