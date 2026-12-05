package com.lunarboreal.ban;

import com.lunarboreal.api.LC;
import com.lunarboreal.api.LunarBorealAPI;
import com.lunarboreal.api.database.Database;
import com.lunarboreal.api.database.RowMapper;
import com.lunarboreal.api.service.AdminNotificationService;
import com.lunarboreal.api.service.BanService;
import com.lunarboreal.api.service.ServiceRegistry;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Isolated;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Level;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

@Isolated("Temporarily replaces the LC API and Bukkit server")
class PunishmentNotificationsTest {
    @TempDir Path directory;
    private LunarBorealAPI previousApi;
    private Server previousServer;
    private BanModule module;
    private Database database;
    private final List<Map<String, Object>> events = new CopyOnWriteArrayList<>();

    @BeforeEach
    void setup() throws Exception {
        previousApi = LC.isLoaded() ? LC.get() : null;
        previousServer = Bukkit.getServer();
        setServer((Server) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{Server.class},
                (proxy, method, args) -> method.getName().equals("isPrimaryThread") ? false : null));
        Logger logger = Logger.getAnonymousLogger();
        logger.setLevel(Level.OFF);
        module = new BanModule();
        module.init(null, directory.toFile(), getClass().getClassLoader(), logger);
        AdminNotificationService notifications = (type, data) -> {
            assertEquals("punishment", type);
            events.add(Map.copyOf(data));
        };
        ServiceRegistry registry = (ServiceRegistry) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{ServiceRegistry.class}, (proxy, method, args) -> {
                    if (method.getName().equals("get"))
                        return args[0] == AdminNotificationService.class ? Optional.of(notifications) : Optional.empty();
                    return null;
                });
        LC.setInstance((LunarBorealAPI) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{LunarBorealAPI.class}, (proxy, method, args) -> {
                    if (method.getName().equals("services")) return registry;
                    throw new AssertionError(method.getName());
                }));
        database = database(directory.resolve("punishments.db"));
    }

    @AfterEach
    void cleanup() throws Exception {
        LC.setInstance(previousApi);
        setServer(previousServer);
    }

    @Test
    void allPunishmentsAndRevocationsPublishOnceAfterPersistence() {
        UUID target = UUID.randomUUID();
        var store = new PunishmentStore(module, database);
        store.init();
        store.loadedFuture().join();
        var actions = new ArrayList<String>();
        for (BanService.Type type : BanService.Type.values()) {
            var punishment = store.create(type, target, "Player", "127.0.0.1", "Rule violation", "Admin", null);
            actions.add(type.name());
            if (type != BanService.Type.KICK) {
                assertTrue(store.revoke(punishment.id(), "Reviewer"));
                assertFalse(store.revoke(punishment.id(), "Duplicate"));
                actions.add(switch (type) {
                    case BAN, IPBAN -> "UNBAN";
                    case MUTE -> "UNMUTE";
                    case WARN -> "UNWARN";
                    case KICK -> throw new AssertionError();
                });
            }
        }
        store.close();
        assertEquals(actions, events.stream().map(event -> event.get("action")).toList());
        for (Map<String, Object> event : events) {
            assertInstanceOf(String.class, event.get("id"));
            assertEquals("Player", event.get("player"));
            assertEquals(target.toString(), event.get("target"));
            assertEquals("Rule violation", event.get("reason"));
            assertEquals(0L, event.get("expires_at"));
            assertInstanceOf(Long.class, event.get("created_at"));
        }
    }

    @Test
    void insertionCollisionAndImmediateRevokeUseTheSamePersistedId() throws Exception {
        var store = new PunishmentStore(module, database);
        store.init();
        store.loadedFuture().join();
        database.update("INSERT INTO test_ban_punishments (id,type,created,active) VALUES (1,'KICK',1,0)");
        var punishment = store.create(BanService.Type.MUTE, UUID.randomUUID(), "Player", null, "Spam", "Admin", 60_000L);
        assertEquals(1, punishment.id());
        assertTrue(store.revoke(punishment.id(), "Reviewer"));
        store.close();
        assertEquals(List.of("MUTE", "UNMUTE"), events.stream().map(event -> event.get("action")).toList());
        assertEquals("2", events.get(0).get("id"));
        assertEquals("2", events.get(1).get("id"));
        assertEquals(punishment.expiresAt(), events.get(0).get("expires_at"));
    }

    @Test
    void expirationIsPublishedOnceAndReloadOrRemoteSyncDoesNotRepublish() {
        UUID target = UUID.randomUUID();
        var store = new PunishmentStore(module, database);
        store.init();
        store.loadedFuture().join();
        store.create(BanService.Type.MUTE, target, "Player", null, "Spam", "Admin", -1L);
        assertTrue(store.activeMute(target).isEmpty());
        store.sweepExpired();
        store.close();
        assertEquals(List.of("MUTE", "UNMUTE"), events.stream().map(event -> event.get("action")).toList());
        assertEquals("System", events.get(1).get("operator"));
        var reloaded = new PunishmentStore(module, database);
        reloaded.init();
        reloaded.loadedFuture().join();
        reloaded.syncRemote();
        reloaded.close();
        assertEquals(2, events.size());
    }

    @Test
    void failedWritesDoNotPublishAndHistoryErrorsRemainDistinguishable() throws Exception {
        var store = new PunishmentStore(module, database);
        store.init();
        store.loadedFuture().join();
        database.update("DROP TABLE test_ban_punishments");
        store.create(BanService.Type.BAN, UUID.randomUUID(), "Player", null, "Reason", "Admin", null);
        store.close();
        assertTrue(events.isEmpty());
        assertThrows(IllegalStateException.class, () -> store.asService().history(UUID.randomUUID()));
    }

    private Database database(Path file) {
        return (Database) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{Database.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("table")) return "test_" + args[0];
                    if (method.getName().equals("type")) return Database.Type.SQLITE;
                    if (!List.of("update", "query", "queryOne").contains(method.getName()))
                        throw new UnsupportedOperationException(method.getName());
                    try (var connection = DriverManager.getConnection("jdbc:sqlite:" + file);
                         var statement = connection.prepareStatement((String) args[0])) {
                        Object[] values = (Object[]) args[method.getName().equals("update") ? 1 : 2];
                        for (int i = 0; i < values.length; i++) statement.setObject(i + 1, values[i]);
                        if (method.getName().equals("update")) return statement.executeUpdate();
                        RowMapper<?> mapper = (RowMapper<?>) args[1];
                        var result = new ArrayList<>();
                        try (var rows = statement.executeQuery()) {
                            while (rows.next()) result.add(mapper.map(rows));
                        }
                        return method.getName().equals("queryOne") ? result.stream().findFirst() : result;
                    }
                });
    }

    private static void setServer(Server server) throws Exception {
        var field = Bukkit.class.getDeclaredField("server");
        field.setAccessible(true);
        field.set(null, server);
    }
}
