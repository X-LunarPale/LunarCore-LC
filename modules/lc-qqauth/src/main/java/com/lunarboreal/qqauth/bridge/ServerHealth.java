package com.lunarboreal.qqauth.bridge;

import com.google.gson.JsonArray;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;

import java.lang.management.ManagementFactory;
import java.time.Clock;
import java.util.List;
import java.util.Locale;

import static com.lunarboreal.qqauth.bridge.GroupReply.template;

/** Main-thread samples are immutable; HTTP readers never wait for a server tick. */
public final class ServerHealth {
    public record WorldState(String name, String uuid, String environment, int players) {}
    public record Sample(long at, int online, int maximum, Double tps, Double mspt, String version, List<WorldState> worlds) {
        public Sample { worlds = List.copyOf(worlds); }
    }
    private final Clock clock;
    private final long startedAt;
    private final long staleMillis;
    private volatile Sample sample;

    public ServerHealth(long staleMillis) {
        this(Clock.systemUTC(), ManagementFactory.getRuntimeMXBean().getStartTime(), staleMillis);
    }
    public ServerHealth(Clock clock, long startedAt, long staleMillis) {
        if (staleMillis < 1000) throw new IllegalArgumentException("Invalid stale interval");
        this.clock = clock;
        this.startedAt = startedAt;
        this.staleMillis = staleMillis;
    }
    public void sample(Sample next) { sample = next; }

    public JsonObject snapshot() {
        Sample value = sample;
        long now = clock.millis();
        long age = value == null ? -1 : Math.max(0, now - value.at());
        boolean fresh = value != null && age <= staleMillis;
        JsonObject result = new JsonObject();
        result.addProperty("ok", true);
        result.addProperty("instance_id", Long.toString(startedAt));
        result.addProperty("started_at", startedAt);
        result.addProperty("observed_at", now);
        result.addProperty("sampled_at", value == null ? 0 : value.at());
        result.addProperty("heartbeat_age_ms", age);
        result.addProperty("available", fresh);
        result.addProperty("uptime_ms", Math.max(0, now - startedAt));
        result.add("online", fresh ? new com.google.gson.JsonPrimitive(value.online()) : JsonNull.INSTANCE);
        result.add("maximum", fresh ? new com.google.gson.JsonPrimitive(value.maximum()) : JsonNull.INSTANCE);
        result.add("tps", fresh && finite(value.tps()) ? new com.google.gson.JsonPrimitive(value.tps()) : JsonNull.INSTANCE);
        result.add("mspt", fresh && finite(value.mspt()) ? new com.google.gson.JsonPrimitive(value.mspt()) : JsonNull.INSTANCE);
        result.addProperty("version", value == null ? "" : value.version());
        JsonArray worlds = new JsonArray();
        if (fresh) for (WorldState world : value.worlds()) {
            JsonObject item = new JsonObject();
            item.addProperty("name", world.name()); item.addProperty("uuid", world.uuid());
            item.addProperty("environment", world.environment()); item.addProperty("players", world.players());
            item.addProperty("state", "loaded"); worlds.add(item);
        }
        result.add("worlds", worlds);
        return result;
    }

    public String describe() {
        return details().fallback();
    }

    public GroupReply.Template groupReply(String serverName) {
        var details = details();
        return template("status_server", GroupReply.heading(serverName, "服务器状态") + details.fallback(),
                "server_name", serverName, "details", details);
    }

    private GroupReply.Template details() {
        Sample value = sample;
        if (value == null || clock.millis() - value.at() > staleMillis)
            return template("status_server_stale", "📋 **状态**：⚠ 暂不可用\n主线程心跳尚未更新，请稍后查询。");
        var tps = finite(value.tps()) ? template("status_server_tps_value", number(value.tps()), "value", number(value.tps()))
                : unavailable();
        var mspt = finite(value.mspt()) ? template("status_server_mspt_value", number(value.mspt()) + " ms", "value", number(value.mspt()))
                : unavailable();
        var uptime = GroupReply.durationTemplate(clock.millis() - startedAt);
        var version = value.version().isBlank() ? unavailable()
                : template("status_server_version_value", GroupReply.code(value.version()), "version", value.version());
        return template("status_server_online", "📋 **状态**：🟢 在线\n👥 **玩家**：" + value.online() + " / " + value.maximum()
                + "\n⚡ **TPS**：" + tps.fallback() + "\n⏱ **MSPT**：" + mspt.fallback()
                + "\n🕒 **运行时长**：" + uptime.fallback() + "\n⚙ **版本**：" + version.fallback(),
                "online", value.online(), "maximum", value.maximum(), "tps", tps, "mspt", mspt,
                "uptime", uptime, "version", version);
    }

    private static GroupReply.Template unavailable() { return template("status_value_unavailable", "暂不可用"); }
    private static boolean finite(Double value) { return value != null && Double.isFinite(value); }
    private static String number(Double value) { return String.format(Locale.ROOT, "%.2f", value); }
}
