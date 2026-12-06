package com.lunarboreal.qqauth.bridge;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ServerHealthTest {
    @Test void staleHeartbeatNeverPresentsOldMetricsOrWorldsAsLive() {
        Clock clock = Clock.fixed(Instant.ofEpochMilli(100_000), ZoneOffset.UTC);
        ServerHealth health = new ServerHealth(clock, 10_000, 15_000);
        health.sample(new ServerHealth.Sample(80_000, 5, 20, 20.0, 5.0, "Paper",
                List.of(new ServerHealth.WorldState("extreme", "uuid", "NORMAL", 5))));
        var snapshot = health.snapshot();
        assertFalse(snapshot.get("available").getAsBoolean());
        assertEquals(20_000, snapshot.get("heartbeat_age_ms").getAsLong());
        for (String field : List.of("tps", "mspt", "online", "maximum")) assertTrue(snapshot.get(field).isJsonNull());
        assertTrue(snapshot.getAsJsonArray("worlds").isEmpty());
        String reply = health.describe();
        assertTrue(reply.contains("📋 **状态**：⚠ 暂不可用"));
        assertFalse(reply.contains("extreme"));
        assertFalse(reply.contains("20.00"));
    }

    @Test void validSamplesExposeRuntimeAndLoadedWorldsWithoutNeedingTheMainThread() {
        Clock clock = Clock.fixed(Instant.ofEpochMilli(100_000), ZoneOffset.UTC);
        ServerHealth health = new ServerHealth(clock, 10_000, 15_000);
        health.sample(new ServerHealth.Sample(99_000, 5, 20, 19.5, 40.0, "Paper",
                List.of(new ServerHealth.WorldState("extreme", "uuid", "NORMAL", 5))));
        var snapshot = health.snapshot();
        assertTrue(snapshot.get("available").getAsBoolean());
        assertEquals(90_000, snapshot.get("uptime_ms").getAsLong());
        assertEquals("10000", snapshot.get("instance_id").getAsString());
        assertEquals("extreme", snapshot.getAsJsonArray("worlds").get(0).getAsJsonObject().get("name").getAsString());
        String reply = health.describe();
        assertTrue(reply.contains("📋 **状态**：🟢 在线"));
        assertTrue(reply.contains("👥 **玩家**：5 / 20"));
        assertTrue(reply.contains("⚡ **TPS**：19.50"));
        assertTrue(reply.contains("⏱ **MSPT**：40.00 ms"));
        assertTrue(reply.contains("🕒 **运行时长**：1 分钟 30 秒"));
        assertFalse(reply.contains("世界"));
        assertFalse(reply.contains("extreme"));
    }

    @Test void missingOrNonFiniteMetricsAreUnavailable() {
        Clock clock = Clock.fixed(Instant.ofEpochMilli(100_000), ZoneOffset.UTC);
        ServerHealth health = new ServerHealth(clock, 10_000, 15_000);
        assertFalse(health.snapshot().get("available").getAsBoolean());
        health.sample(new ServerHealth.Sample(99_000, 0, 20, Double.NaN, null, "Paper", List.of()));
        assertTrue(health.snapshot().get("tps").isJsonNull());
        assertTrue(health.snapshot().get("mspt").isJsonNull());
        assertTrue(health.describe().contains("暂不可用"));
    }
}
