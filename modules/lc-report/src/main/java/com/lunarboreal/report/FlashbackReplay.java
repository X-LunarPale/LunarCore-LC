package com.lunarboreal.report;

import com.google.gson.JsonParser;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.io.IOException;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.concurrent.CompletableFuture;
import java.util.zip.ZipFile;

record FlashbackReplay(Plugin plugin, Object service, Method startMethod, Method stopMethod) {
    private static final String SERVICE = "dev.zeffut.flashbackserver.api.RecordingService";

    static FlashbackReplay find() throws ReflectiveOperationException {
        Plugin plugin = Bukkit.getPluginManager().getPlugin("FlashbackServer");
        if (plugin == null || !plugin.isEnabled()) return null;
        // Use the provider's class identity without bundling FlashbackServer into LunarCore.
        Class<?> type = Class.forName(SERVICE, false, plugin.getClass().getClassLoader());
        Object service = Bukkit.getServicesManager().load(type);
        if (service == null) return null;
        return new FlashbackReplay(plugin, service, type.getMethod("start", Player.class),
                type.getMethod("stop", Player.class, Path.class));
    }

    boolean start(Player player) throws ReflectiveOperationException {
        return Boolean.TRUE.equals(startMethod.invoke(service, player));
    }

    CompletableFuture<Path> stop(Player player, Path output) throws ReflectiveOperationException {
        if (!plugin.isEnabled()) return CompletableFuture.completedFuture(null);
        return ((CompletableFuture<?>) stopMethod.invoke(service, player, output)).thenApply(Path.class::cast);
    }

    static boolean publish(Path produced, Path staging, Path archive) throws IOException {
        if (produced == null) return false;
        if (!staging.equals(produced.toAbsolutePath().normalize())) throw new IOException("Unexpected replay output path");
        try (var zip = new ZipFile(staging.toFile())) {
            var entry = zip.getEntry("metadata.json");
            if (entry == null) throw new IOException("Missing Flashback metadata");
            try (var reader = new InputStreamReader(zip.getInputStream(entry), StandardCharsets.UTF_8)) {
                var metadata = JsonParser.parseReader(reader).getAsJsonObject();
                if (metadata.get("total_ticks").getAsInt() <= 0) return false;
                var chunks = metadata.getAsJsonObject("chunks");
                if (chunks.isEmpty()) throw new IOException("Missing Flashback chunks");
                for (String chunk : chunks.keySet()) {
                    if (zip.getEntry(chunk) == null) throw new IOException("Missing Flashback chunk: " + chunk);
                }
            }
        }
        Files.move(staging, archive, StandardCopyOption.ATOMIC_MOVE);
        return true;
    }
}
