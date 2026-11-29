package com.lunarboreal.report;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FlashbackReplayTest {
    @TempDir
    Path replays;

    @Test
    void publishesShortReportsAndKeepsEmptyOrIncompleteFilesPrivate() throws Exception {
        Path staging = replays.resolve("capture.part");
        Path archive = replays.resolve("report.zip");
        write(staging, 0, true);
        assertFalse(FlashbackReplay.publish(staging, staging, archive));
        assertFalse(Files.exists(archive));

        write(staging, 4, false);
        assertThrows(IOException.class, () -> FlashbackReplay.publish(staging, staging, archive));
        assertFalse(Files.exists(archive));

        write(staging, 4, true);
        assertTrue(FlashbackReplay.publish(staging, staging, archive));
        assertTrue(Files.isRegularFile(archive));
        assertFalse(Files.exists(staging));
    }

    private static void write(Path path, int ticks, boolean hasChunk) throws IOException {
        try (var zip = new ZipOutputStream(Files.newOutputStream(path))) {
            zip.putNextEntry(new ZipEntry("metadata.json"));
            String meta = """
                    {"total_ticks": %d, "chunks":{"c0.flashback":{"duration":%d}}}
                    """.formatted(ticks, ticks);
            zip.write(meta.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            if (hasChunk) {
                zip.putNextEntry(new ZipEntry("c0.flashback"));
                zip.write(new byte[]{1});
                zip.closeEntry();
            }
        }
    }
}
