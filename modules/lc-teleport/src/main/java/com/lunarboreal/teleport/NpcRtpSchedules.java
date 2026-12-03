package com.lunarboreal.teleport;

import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.Player;

import java.time.Clock;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/** NPC status hooks are reconciled on startup, reload, transitions and failed delivery. */
public final class NpcRtpSchedules {
    private final TeleportModule module;
    private final Clock clock;
    private final Map<String, Boolean> delivered = new HashMap<>();
    private final Map<String, Retry> retries = new HashMap<>();
    private record Retry(boolean open, long after) {}

    public NpcRtpSchedules(TeleportModule module) { this(module, Clock.systemUTC()); }

    NpcRtpSchedules(TeleportModule module, Clock clock) {
        this.module = module;
        this.clock = clock;
    }

    public boolean open(String world) {
        if (!module.config().getBoolean("rtp.worlds." + world + ".npc-schedule.enabled", false)) return true;
        try { return NpcRtpSchedule.read(module.config(), world).open(clock.instant()); }
        catch (IllegalArgumentException error) { return false; }
    }

    public boolean allow(Player player, World world) {
        if (open(world.getName())) return true;
        String summary;
        String zone;
        try {
            NpcRtpSchedule schedule = NpcRtpSchedule.read(module.config(), world.getName());
            summary = schedule.summary();
            zone = schedule.zone().getId();
        } catch (IllegalArgumentException error) {
            summary = module.raw("rtp.schedule-unavailable");
            zone = "";
        }
        module.msg(player, "rtp.npc-closed", "world", world.getName(), "periods", summary, "timezone", zone);
        return false;
    }

    public void reload() {
        delivered.clear();
        retries.clear();
        tick();
    }

    public void tick() {
        Set<String> worlds = new LinkedHashSet<>();
        Bukkit.getWorlds().forEach(world -> worlds.add(world.getName()));
        var configured = module.config().getConfigurationSection("rtp.worlds");
        if (configured != null) worlds.addAll(configured.getKeys(false));
        for (String world : worlds) {
            boolean open = open(world);
            Retry retry = retries.get(world);
            if (retry == null && Boolean.valueOf(open).equals(delivered.get(world))) continue;
            if (retry != null && retry.open() == open && retry.after() > clock.millis()) continue;
            String base = "rtp.worlds." + world + ".npc-schedule.";
            boolean success = true;
            for (String raw : module.config().getStringList(base + (open ? "on-open" : "on-close"))) {
                String command = raw.replace("{world}", world).replace("{state}", open ? "open" : "closed").trim();
                if (command.startsWith("/")) command = command.substring(1);
                if (command.isEmpty()) continue;
                try {
                    if (!Bukkit.dispatchCommand(Bukkit.getConsoleSender(), command)) success = false;
                } catch (RuntimeException error) {
                    success = false;
                    module.logger().warning("NPC 开放状态同步失败 " + world + ": " + error.getClass().getSimpleName());
                }
            }
            if (success) {
                delivered.put(world, open);
                retries.remove(world);
            } else {
                delivered.remove(world);
                retries.put(world, new Retry(open, clock.millis() + 30_000L));
                module.logger().warning("NPC 开放状态尚未同步 " + world + "，30 秒后重试");
            }
        }
        delivered.keySet().retainAll(worlds);
        retries.keySet().retainAll(worlds);
    }
}
