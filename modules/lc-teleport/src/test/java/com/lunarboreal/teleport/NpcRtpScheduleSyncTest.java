package com.lunarboreal.teleport;

import com.lunarboreal.api.module.ModuleDescription;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.command.ConsoleCommandSender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class NpcRtpScheduleSyncTest {
    @TempDir Path temp;
    private final TeleportModule module = new TeleportModule();
    private final List<String> commands = new ArrayList<>();
    private final MutableClock clock = new MutableClock();
    private Server previousServer;
    private boolean succeed = true;
    private NpcRtpSchedules schedules;

    @BeforeEach void setup() throws Exception {
        previousServer = Bukkit.getServer();
        World world = proxy(World.class, (name, args) -> name.equals("getName") ? "survival" : null);
        ConsoleCommandSender console = proxy(ConsoleCommandSender.class, (name, args) -> null);
        setServer(proxy(Server.class, (name, args) -> switch (name) {
            case "getWorlds" -> List.of(world);
            case "getConsoleSender" -> console;
            case "dispatchCommand" -> { commands.add((String) args[1]); yield succeed; }
            default -> null;
        }));
        module.init(new ModuleDescription("teleport", "Teleport", "test", "", "", List.of(), List.of(), List.of()),
                temp.toFile(), getClass().getClassLoader(), Logger.getAnonymousLogger());
        String base = "rtp.worlds.survival.npc-schedule.";
        module.config().set(base + "enabled", true);
        module.config().set(base + "timezone", "UTC");
        module.config().set(base + "periods", List.of("08:00-12:00"));
        module.config().set(base + "on-open", List.of("npc-state {world} {state}"));
        module.config().set(base + "on-close", List.of("npc-state {world} {state}"));
        schedules = new NpcRtpSchedules(module, clock);
    }

    @AfterEach void cleanup() throws Exception { setServer(previousServer); }

    @Test void startupReloadAndMissedBoundariesReconcileCurrentState() {
        schedules.reload();
        assertEquals(List.of("npc-state survival open"), commands);
        schedules.tick();
        assertEquals(1, commands.size());
        clock.now = Instant.parse("2026-12-01T18:00:00Z");
        schedules.tick();
        assertEquals("npc-state survival closed", commands.getLast());
        schedules.reload();
        assertEquals(3, commands.size(), "Reload must reapply an NPC's current state");
    }

    @Test void failureRetriesAfterCooldownAndTransitionsDoNotWaitForStaleRetry() {
        succeed = false;
        schedules.tick();
        assertEquals(1, commands.size());
        schedules.tick();
        assertEquals(1, commands.size());
        clock.now = clock.now.plusSeconds(31);
        schedules.tick();
        assertEquals(2, commands.size());
        clock.now = Instant.parse("2026-12-01T12:00:00Z");
        succeed = true;
        schedules.tick();
        assertEquals("npc-state survival closed", commands.getLast());
        int count = commands.size();
        schedules.tick();
        assertEquals(count, commands.size());
    }

    private static void setServer(Server value) throws Exception {
        Field field = Bukkit.class.getDeclaredField("server");
        field.setAccessible(true);
        field.set(null, value);
    }

    private static final class MutableClock extends Clock {
        Instant now = Instant.parse("2026-12-01T08:30:00Z");
        @Override public ZoneId getZone() { return ZoneId.of("UTC"); }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    @FunctionalInterface private interface Answer { Object answer(String method, Object[] args); }
    @SuppressWarnings("unchecked") private static <T> T proxy(Class<T> type, Answer answer) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (object, method, args) -> {
            if (method.getName().equals("equals")) return object == args[0];
            if (method.getName().equals("hashCode")) return System.identityHashCode(object);
            Object result = answer.answer(method.getName(), args);
            if (result != null || !method.getReturnType().isPrimitive()) return result;
            if (method.getReturnType() == boolean.class) return false;
            if (method.getReturnType() == void.class) return null;
            if (method.getReturnType() == long.class) return 0L;
            if (method.getReturnType() == double.class) return 0d;
            if (method.getReturnType() == float.class) return 0f;
            return 0;
        });
    }
}
