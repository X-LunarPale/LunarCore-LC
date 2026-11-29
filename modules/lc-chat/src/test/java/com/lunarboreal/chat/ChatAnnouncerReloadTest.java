package com.lunarboreal.chat;

import com.lunarboreal.api.LC;
import com.lunarboreal.api.LunarBorealAPI;
import com.lunarboreal.api.database.Database;
import com.lunarboreal.api.module.ModuleDescription;
import com.lunarboreal.api.service.ServiceRegistry;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class ChatAnnouncerReloadTest {
    @TempDir Path directory;

    @Test
    void intervalAndRepeatedReloadsReplaceThePreviousAnnouncer() throws Exception {
        try (Fixture fixture = new Fixture(directory)) {
            fixture.save(true, 30);
            fixture.module.onReload();
            Task first = fixture.announcer();
            assertNotNull(first);
            assertEquals(600, first.delay);
            assertEquals(600, first.period);

            fixture.save(true, 60);
            fixture.module.onReload();
            Task second = fixture.announcer();
            assertNotSame(first, second);
            assertTrue(first.isCancelled());
            assertEquals(1200, second.delay);
            assertEquals(1200, second.period);
            assertEquals(1, fixture.activeAnnouncers());

            fixture.module.onReload();
            assertTrue(second.isCancelled());
            assertNotSame(second, fixture.announcer());
            assertEquals(1, fixture.activeAnnouncers());
            assertEquals(2, fixture.activeTasks(), "Only the announcer and title refresh should remain");
        }
    }

    @Test
    void disablingAndReenablingAnnouncementsAppliesWithoutUnloadingTheModule() throws Exception {
        try (Fixture fixture = new Fixture(directory)) {
            fixture.save(true, 30);
            fixture.module.onReload();
            Task original = fixture.announcer();

            fixture.save(false, 30);
            fixture.module.onReload();
            assertTrue(original.isCancelled());
            assertNull(fixture.announcer());
            assertEquals(0, fixture.activeAnnouncers());
            assertEquals(1, fixture.activeTasks(), "Disabling announcements must preserve the title refresh");

            fixture.save(true, 90);
            fixture.module.onReload();
            assertNotNull(fixture.announcer());
            assertEquals(1800, fixture.announcer().period);
            assertEquals(1, fixture.activeAnnouncers());
        }
    }

    @Test
    void moduleDisableCancelsTheAnnouncerAndOtherDisplayTasks() throws Exception {
        try (Fixture fixture = new Fixture(directory)) {
            fixture.save(true, 30);
            fixture.module.onReload();
            Task announcer = fixture.announcer();
            assertEquals(2, fixture.activeTasks());

            fixture.module.onDisable();
            assertTrue(announcer.isCancelled());
            assertNull(fixture.announcer());
            assertEquals(0, fixture.activeTasks());
            assertDoesNotThrow(fixture.module::onDisable);
            assertEquals(1, announcer.cancellations);
        }
    }

    @Test
    void tabUpdatesOnTheNextTickAfterPlayersJoinChangeWorldAndQuit() throws Exception {
        try (Fixture fixture = new Fixture(directory)) {
            fixture.saveTab();
            TestPlayer alex = fixture.connect("Alex", "town");
            fixture.module.onReload();
            assertEquals("Online 1", ChatFormatter.plain(alex.header));

            TestPlayer steve = fixture.connect("Steve", "town");
            fixture.module.onJoin(new PlayerJoinEvent(steve.player, Component.empty()));
            World previousWorld = steve.world;
            steve.world = world("survival");
            fixture.module.onWorldChange(new PlayerChangedWorldEvent(steve.player, previousWorld));

            assertEquals(1, fixture.async.size());
            assertEquals(1, fixture.nextTick.size());
            assertNull(steve.listName);
            fixture.nextTick.removeFirst().run();
            assertEquals("[Survival] Steve", ChatFormatter.plain(steve.listName));
            assertEquals("[Town] Alex", ChatFormatter.plain(alex.listName));
            assertEquals("Online 2", ChatFormatter.plain(alex.header));

            fixture.module.onQuit(new PlayerQuitEvent(steve.player, Component.empty(), PlayerQuitEvent.QuitReason.DISCONNECTED));
            fixture.online.remove(steve.player);
            assertEquals("Online 2", ChatFormatter.plain(alex.header));
            assertEquals(1, fixture.nextTick.size());
            fixture.nextTick.removeFirst().run();
            assertEquals("Online 1", ChatFormatter.plain(alex.header));
        }
    }

    private static final class Fixture implements AutoCloseable {
        final ChatModule module = new ChatModule();
        final List<Player> online = new ArrayList<>();
        final List<Runnable> nextTick = new ArrayList<>();
        final List<Runnable> async = new ArrayList<>();
        private final Path config;
        private final List<Task> tasks = new ArrayList<>();
        private final Field serverField;
        private final Server previousServer;
        private final LunarBorealAPI previousApi;
        private final Plugin plugin;

        Fixture(Path directory) throws Exception {
            config = directory.resolve("config.yml");
            serverField = Bukkit.class.getDeclaredField("server");
            serverField.setAccessible(true);
            previousServer = (Server) serverField.get(null);
            previousApi = LC.isLoaded() ? LC.get() : null;
            plugin = proxy(Plugin.class, (name, args) -> switch (name) {
                case "getName" -> "LunarCore-Test";
                case "isEnabled" -> true;
                default -> throw new AssertionError("Unexpected plugin call: " + name);
            });
            BukkitScheduler scheduler = proxy(BukkitScheduler.class, (name, args) -> {
                Task task;
                switch (name) {
                    case "runTaskTimer" -> task = new Task(tasks.size() + 1, plugin,
                            ((Number) args[2]).longValue(), ((Number) args[3]).longValue());
                    case "runTask", "runTaskLater" -> {
                        if (args.length == 3) assertEquals(1, ((Number) args[2]).longValue());
                        nextTick.add((Runnable) args[1]);
                        task = new Task(tasks.size() + 1, plugin, 1, 0);
                    }
                    case "runTaskAsynchronously" -> {
                        async.add((Runnable) args[1]);
                        task = new Task(tasks.size() + 1, plugin, 0, 0);
                    }
                    default -> throw new AssertionError("Unexpected scheduler call: " + name);
                }
                tasks.add(task);
                return task;
            });
            PluginManager pluginManager = proxy(PluginManager.class, (name, args) -> {
                if (name.equals("isPluginEnabled")) return false;
                throw new AssertionError("Unexpected plugin manager call: " + name);
            });
            ServiceRegistry services = proxy(ServiceRegistry.class, (name, args) -> {
                if (name.equals("get")) return Optional.empty();
                throw new AssertionError("Unexpected services call: " + name);
            });
            serverField.set(null, proxy(Server.class, (name, args) -> switch (name) {
                case "getScheduler" -> scheduler;
                case "getOnlinePlayers" -> online;
                case "getPluginManager" -> pluginManager;
                case "getTPS" -> new double[]{20};
                case "getAverageTickTime" -> 0d;
                case "getMaxPlayers" -> 20;
                default -> throw new AssertionError("Unexpected server call: " + name);
            }));
            LC.setInstance(proxy(LunarBorealAPI.class, (name, args) -> switch (name) {
                case "plugin" -> plugin;
                case "services" -> services;
                default -> throw new AssertionError("Unexpected API call: " + name);
            }));
            module.init(new ModuleDescription("chat", "Chat", "test", ChatModule.class.getName(),
                            "", List.of(), List.of(), List.of()), directory.toFile(),
                    new ClassLoader(null) {}, Logger.getLogger(getClass().getName()));
        }

        void save(boolean enabled, long interval) throws Exception {
            YamlConfiguration configuration = new YamlConfiguration();
            configuration.set("announcer.enabled", enabled);
            configuration.set("announcer.interval-seconds", interval);
            configuration.set("announcer.messages", List.of("Announcement"));
            configuration.set("tablist.enabled", false);
            configuration.set("nameplate.enabled", false);
            configuration.save(config.toFile());
        }

        void saveTab() throws Exception {
            YamlConfiguration configuration = new YamlConfiguration();
            configuration.set("tablist.enabled", true);
            configuration.set("tablist.show-current-title", false);
            configuration.set("tablist.refresh-seconds", 3600);
            configuration.set("tablist.header", List.of("Online {online}"));
            configuration.set("format.title.enabled", false);
            configuration.set("format.worlds.brackets", true);
            configuration.set("format.worlds.aliases", List.of(
                    Map.of("world", "town", "name", "Town"),
                    Map.of("world", "survival", "name", "Survival")));
            configuration.set("join-quit.enabled", false);
            configuration.set("motd.enabled", false);
            configuration.save(config.toFile());
            module.store = new ChatStore(proxy(Database.class, (name, args) -> {
                if (name.equals("table")) return args[0];
                throw new AssertionError("Unexpected database call: " + name);
            }), Logger.getLogger(getClass().getName()));
        }

        TestPlayer connect(String name, String worldName) {
            TestPlayer player = new TestPlayer(name, world(worldName));
            online.add(player.player);
            return player;
        }

        Task announcer() throws Exception {
            Field field = ChatModule.class.getDeclaredField("announcerTask");
            field.setAccessible(true);
            return (Task) field.get(module);
        }

        long activeAnnouncers() {
            return tasks.stream().filter(task -> !task.isCancelled() && task.period != 20).count();
        }

        long activeTasks() {
            return tasks.stream().filter(task -> !task.isCancelled()).count();
        }

        @Override public void close() throws Exception {
            try {
                module.onDisable();
                module.cleanupInternal();
            } finally {
                LC.setInstance(previousApi);
                serverField.set(null, previousServer);
            }
        }
    }

    private static World world(String name) {
        return proxy(World.class, (method, args) -> switch (method) {
            case "getName" -> name;
            case "getKey" -> NamespacedKey.minecraft(name);
            default -> throw new AssertionError("Unexpected world call: " + method);
        });
    }

    private static final class TestPlayer {
        final Player player;
        World world;
        Component listName, header, footer;

        TestPlayer(String name, World world) {
            this.world = world;
            UUID id = UUID.randomUUID();
            player = proxy(Player.class, (method, args) -> switch (method) {
                case "getUniqueId" -> id;
                case "getName" -> name;
                case "getWorld" -> this.world;
                case "getPing" -> 42;
                case "hasPermission" -> false;
                case "isOnline" -> true;
                case "displayName" -> Component.text(name);
                case "playerListName" -> {
                    if (args == null) yield listName == null ? Component.text(name) : listName;
                    listName = (Component) args[0];
                    yield null;
                }
                case "playerListHeader" -> header;
                case "playerListFooter" -> footer;
                case "sendPlayerListHeaderAndFooter" -> {
                    header = (Component) args[0];
                    footer = (Component) args[1];
                    yield null;
                }
                default -> throw new AssertionError("Unexpected player call: " + method);
            });
        }
    }

    private static final class Task implements BukkitTask {
        final long delay;
        final long period;
        private final int id;
        private final Plugin plugin;
        private int cancellations;

        Task(int id, Plugin plugin, long delay, long period) {
            this.id = id;
            this.plugin = plugin;
            this.delay = delay;
            this.period = period;
        }

        @Override public int getTaskId() { return id; }
        @Override public Plugin getOwner() { return plugin; }
        @Override public boolean isSync() { return true; }
        @Override public boolean isCancelled() { return cancellations > 0; }
        @Override public void cancel() { cancellations++; }
    }

    @FunctionalInterface
    private interface Invocation {
        Object call(String method, Object[] arguments) throws Throwable;
    }

    private static <T> T proxy(Class<T> type, Invocation invocation) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (object, method, args) -> {
                    return switch (method.getName()) {
                        case "equals" -> object == args[0];
                        case "hashCode" -> System.identityHashCode(object);
                        case "toString" -> type.getSimpleName() + " test fixture";
                        default -> invocation.call(method.getName(), args);
                    };
                }));
    }
}
