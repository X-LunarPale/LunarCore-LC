package com.lunarboreal.ban;

import com.lunarboreal.api.LC;
import com.lunarboreal.api.LunarBorealAPI;
import com.lunarboreal.api.audit.AuditLog;
import com.lunarboreal.api.database.Database;
import com.lunarboreal.api.database.RowMapper;
import com.lunarboreal.api.message.MessageService;
import com.lunarboreal.api.module.ModuleDescription;
import com.lunarboreal.api.service.AdminNotificationService;
import com.lunarboreal.api.service.BanService;
import com.lunarboreal.api.service.ServiceRegistry;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.entity.Player;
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
import java.util.concurrent.CompletionException;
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
    private final List<String> notices = new ArrayList<>();
    private final List<Map<String, Object>> warningNotices = new ArrayList<>();

    @BeforeEach
    void setup() throws Exception {
        previousApi = LC.isLoaded() ? LC.get() : null;
        previousServer = Bukkit.getServer();
        setServer((Server) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{Server.class},
                (proxy, method, args) -> method.getName().equals("isPrimaryThread") ? false : null));
        Logger logger = Logger.getAnonymousLogger();
        logger.setLevel(Level.OFF);
        module = new BanModule();
        module.init(new ModuleDescription("ban", "Ban", "test", "", "", List.of(), List.of(), List.of()),
                directory.toFile(), getClass().getClassLoader(), logger);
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
        var messages = (MessageService) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{MessageService.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "raw" -> args[0];
                    case "send" -> {
                        if (args[0] instanceof Player) {
                            notices.add((String) args[1]);
                            if ("ban.notify.warned".equals(args[1]))
                                warningNotices.add(MessageService.toMap((Object[]) args[2]));
                        }
                        yield null;
                    }
                    default -> null;
                });
        var audit = (AuditLog) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{AuditLog.class},
                (proxy, method, args) -> null);
        LC.setInstance((LunarBorealAPI) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{LunarBorealAPI.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "services" -> registry;
                    case "messages" -> messages;
                    case "audit" -> audit;
                    case "web" -> null;
                    default -> throw new AssertionError(method.getName());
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
        UUID warningTarget = UUID.randomUUID();
        assertThrows(CompletionException.class, () -> store.create(BanService.Type.WARN, warningTarget,
                "Player", null, "Reason", "QQ:staff", null, true));
        assertEquals(0, store.warnCount(warningTarget));
        store.create(BanService.Type.BAN, UUID.randomUUID(), "Player", null, "Reason", "Admin", null);
        store.close();
        assertTrue(events.isEmpty());
        assertThrows(IllegalStateException.class, () -> store.asService().history(UUID.randomUUID()));
    }

    @Test
    void bridgeWarningPersistsAndNotifiesPlayerWithoutActivatingConfiguredLadder() throws Exception {
        UUID target = UUID.randomUUID();
        var player = (Player) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> target;
                    case "kick" -> fail("A warning must never kick the target");
                    default -> null;
                });
        setServer((Server) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{Server.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "isPrimaryThread" -> true;
                    case "getPlayer" -> player;
                    case "getOnlinePlayers" -> List.of(player);
                    default -> null;
                }));
        var store = new PunishmentStore(module, database);
        store.init();
        store.loadedFuture().join();
        var storeField = BanModule.class.getDeclaredField("store");
        storeField.setAccessible(true);
        storeField.set(module, store);
        module.config().set("warn.expire", "1d");
        module.config().set("warn.actions.1", "mute Game warning threshold");
        module.config().set("warn.reset-after-action", true);
        try {
            database.update("INSERT INTO test_ban_punishments (id,type,uuid,created,active) VALUES (0,'WARN',?,1,0)",
                    target.toString());
            var warning = store.asService().punish(BanService.Type.WARN, target, "Player", null, "Reason", "QQ:staff", null);

            assertEquals(warning.createdAt() + 86_400_000L, warning.expiresAt());
            assertEquals(warning, store.asService().history(target).getFirst());
            assertEquals(1, store.warnCount(target));
            assertTrue(store.activeBan(target).isEmpty());
            assertTrue(store.activeMute(target).isEmpty());
            assertEquals(List.of("ban.notify.warned"), notices);
            assertEquals(2L, warningNotices.getFirst().get("count"));
            assertEquals("Reason", warningNotices.getFirst().get("reason"));
            assertEquals(List.of("WARN"), events.stream().map(event -> event.get("action")).toList());

            module.execute(BanService.Type.WARN, new BanModule.Target(target, "Player", null, player),
                    "Game warning", "GameAdmin", null, true);
            assertTrue(store.activeMute(target).isPresent(), "The first game warning reaches the configured threshold");
            assertEquals(List.of(warning), store.activeWarns(target), "The ladder reset only clears game warnings");
        } finally {
            store.close();
        }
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
