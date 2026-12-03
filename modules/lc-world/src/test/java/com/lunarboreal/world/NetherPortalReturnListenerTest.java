package com.lunarboreal.world;

import com.lunarboreal.api.LC;
import com.lunarboreal.api.LunarBorealAPI;
import com.lunarboreal.api.message.MessageService;
import com.lunarboreal.api.module.ModuleDescription;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerPortalEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.persistence.PersistentDataContainer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class NetherPortalReturnListenerTest {
    @TempDir Path temp;
    private final WorldModule module = new WorldModule();
    private final Map<UUID, World> worlds = new LinkedHashMap<>();
    private final Map<NamespacedKey, Object> data = new LinkedHashMap<>();
    private final List<String> messages = new ArrayList<>();
    private final World primary = world("world", World.Environment.NORMAL);
    private final World extreme = world("extreme", World.Environment.NORMAL);
    private final World creative = world("creative", World.Environment.NORMAL);
    private final World nether = world("world_nether", World.Environment.NETHER);
    private final World otherNether = world("private_nether", World.Environment.NETHER);
    private World currentWorld = extreme;
    private Server previousServer;
    private LunarBorealAPI previousApi;
    private NetherPortalReturnListener listener;
    private final PersistentDataContainer pdc = proxy(PersistentDataContainer.class, (name, args) -> switch (name) {
        case "get" -> data.get(args[0]);
        case "set" -> { data.put((NamespacedKey) args[0], args[2]); yield null; }
        case "remove" -> { data.remove(args[0]); yield null; }
        default -> null;
    });
    private final Player player = proxy(Player.class, (name, args) -> switch (name) {
        case "getUniqueId" -> UUID.fromString("00000000-0000-0000-0000-000000000001");
        case "getPersistentDataContainer" -> pdc;
        case "getWorld" -> currentWorld;
        default -> null;
    });

    @BeforeEach void setup() throws Exception {
        previousServer = Bukkit.getServer();
        previousApi = LC.isLoaded() ? LC.get() : null;
        for (World world : List.of(primary, extreme, creative, nether, otherNether)) worlds.put(world.getUID(), world);
        set(Bukkit.class, null, "server", proxy(Server.class, (name, args) -> switch (name) {
            case "getWorld" -> worlds.get(args[0]);
            case "getWorlds" -> List.copyOf(worlds.values());
            default -> null;
        }));
        var messageService = proxy(MessageService.class, (name, args) -> {
            if (name.equals("send")) messages.add((String) args[1]);
            return null;
        });
        LC.setInstance(proxy(LunarBorealAPI.class, (name, args) -> name.equals("messages") ? messageService : null));
        module.init(new ModuleDescription("world", "World", "test", "", "", List.of(), List.of(), List.of()),
                temp.toFile(), getClass().getClassLoader(), Logger.getAnonymousLogger());
        listener = new NetherPortalReturnListener(module);
    }

    @AfterEach void cleanup() throws Exception {
        set(Bukkit.class, null, "server", previousServer);
        LC.setInstance(previousApi);
    }

    @Test void successfulEntryPersistsSourceAndNewListenerRestoresCorrectWorld() {
        enter(extreme, nether);
        listener = new NetherPortalReturnListener(module);
        var exit = portal(nether, primary, 800, 70, -400);
        listener.route(exit);
        assertFalse(exit.isCancelled());
        assertSame(extreme, exit.getTo().getWorld());
        assertEquals(800, exit.getTo().getX());
        assertEquals(70, exit.getTo().getY());
        assertEquals(-400, exit.getTo().getZ());
    }

    @Test void mostRecentNormalWorldEntryIsUsedForSharedNether() {
        enter(extreme, nether);
        enter(creative, nether);
        var exit = portal(nether, primary, 12, 80, 30);
        listener.route(exit);
        assertSame(creative, exit.getTo().getWorld());
    }

    @Test void cancelledAndFailedEntriesNeverReplacePersistedOrigin() {
        enter(extreme, nether);
        byte[] original = (byte[]) data.get(NetherPortalReturnListener.ORIGIN_KEY);
        var cancelled = portal(creative, nether, 0, 70, 0);
        cancelled.setCancelled(true);
        listener.rememberPortal(cancelled);
        assertArrayEquals(original, (byte[]) data.get(NetherPortalReturnListener.ORIGIN_KEY));
        listener.rememberPortal(portal(creative, nether, 0, 70, 0));
        assertArrayEquals(original, (byte[]) data.get(NetherPortalReturnListener.ORIGIN_KEY),
                "The origin may only commit after PlayerChangedWorldEvent");
    }

    @Test void explicitNonPrimaryPortalDestinationIsPreserved() {
        enter(extreme, nether);
        var explicit = portal(nether, creative, 12, 80, 30);
        listener.route(explicit);
        assertSame(creative, explicit.getTo().getWorld());
    }

    @Test void unrelatedNetherAndOrdinaryCommandTeleportsArePreserved() {
        enter(extreme, nether);
        var unrelated = portal(otherNether, primary, 12, 80, 30);
        listener.route(unrelated);
        assertSame(primary, unrelated.getTo().getWorld());
        var command = new PlayerPortalEvent(player, new Location(nether, 0, 70, 0),
                new Location(primary, 0, 70, 0), PlayerTeleportEvent.TeleportCause.COMMAND);
        listener.route(command);
        assertSame(primary, command.getTo().getWorld());
    }

    @Test void unloadedOriginCancelsInsteadOfReturningToDefaultWorld() {
        enter(extreme, nether);
        worlds.remove(extreme.getUID());
        var exit = portal(nether, primary, 12, 80, 30);
        listener.route(exit);
        assertTrue(exit.isCancelled());
        assertEquals(List.of("world.portal.origin-unavailable"), messages);
    }

    @Test void primaryWorldRoundTripAndMissingRecordsKeepVanillaBehavior() {
        var missing = portal(nether, primary, 0, 80, 0);
        listener.route(missing);
        assertSame(primary, missing.getTo().getWorld());
        enter(primary, nether);
        var normal = portal(nether, primary, 0, 80, 0);
        listener.route(normal);
        assertSame(primary, normal.getTo().getWorld());
        assertFalse(normal.isCancelled());
    }

    @Test void switchCanDisableSourceRestoration() {
        enter(extreme, nether);
        module.config().set("nether-portals.restore-source-world", false);
        var exit = portal(nether, primary, 0, 80, 0);
        listener.route(exit);
        assertSame(primary, exit.getTo().getWorld());
    }

    @Test void commandReentryDoesNotReuseAnOlderPortalOrigin() {
        enter(extreme, nether);
        var command = new PlayerTeleportEvent(player, new Location(creative, 0, 70, 0),
                new Location(nether, 0, 70, 0), PlayerTeleportEvent.TeleportCause.COMMAND);
        listener.remember(command);
        currentWorld = nether;
        listener.changedWorld(new PlayerChangedWorldEvent(player, creative));
        assertFalse(data.containsKey(NetherPortalReturnListener.ORIGIN_KEY));
        var exit = portal(nether, primary, 0, 80, 0);
        listener.route(exit);
        assertSame(primary, exit.getTo().getWorld());
    }

    private void enter(World from, World destination) {
        listener.rememberPortal(portal(from, destination, 1, 70, 2));
        currentWorld = destination;
        listener.changedWorld(new PlayerChangedWorldEvent(player, from));
    }

    private PlayerPortalEvent portal(World from, World destination, double x, double y, double z) {
        return new PlayerPortalEvent(player, new Location(from, 100, 70, 200),
                new Location(destination, x, y, z), PlayerTeleportEvent.TeleportCause.NETHER_PORTAL);
    }

    private static World world(String name, World.Environment environment) {
        UUID uuid = UUID.nameUUIDFromBytes(name.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return proxy(World.class, (method, args) -> switch (method) {
            case "getName" -> name;
            case "getUID" -> uuid;
            case "getEnvironment" -> environment;
            default -> null;
        });
    }

    private static void set(Class<?> owner, Object target, String name, Object value) throws Exception {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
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
