package com.lunarboreal.qqauth;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.lunarboreal.api.LC;
import com.lunarboreal.api.LunarBorealAPI;
import com.lunarboreal.api.database.*;
import com.lunarboreal.api.module.ModuleDescription;
import com.lunarboreal.api.service.BanService;
import com.lunarboreal.api.service.ServiceRegistry;
import com.lunarboreal.api.web.*;
import com.lunarboreal.qqauth.auth.*;
import com.lunarboreal.qqauth.binding.*;
import com.lunarboreal.qqauth.safety.AccountSafety;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Isolated;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.sql.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

@Isolated("Temporarily replaces the LC global entry point")
class QQAuthWebTest {
    @TempDir Path directory;
    private final QQAuthModule module = new QQAuthModule();
    private final Map<String, WebHandler> routes = new HashMap<>();
    private final Map<String, String> permissions = new HashMap<>();
    private LunarBorealAPI previousApi;
    private WebPanel panel;
    private Object response;
    private BanService banService;

    @BeforeEach @SuppressWarnings("unchecked") void setup() throws Exception {
        previousApi = LC.isLoaded() ? LC.get() : null;
        WebRouter[] router = new WebRouter[1];
        router[0] = proxy(WebRouter.class, (method, args) -> {
            String key = method.toUpperCase(Locale.ROOT) + " " + args[0];
            routes.put(key, (WebHandler) args[2]);
            permissions.put(key, (String) args[1]);
            return router[0];
        });
        WebRegistry web = proxy(WebRegistry.class, (method, args) -> {
            if (method.equals("routes")) ((Consumer<WebRouter>) args[2]).accept(router[0]);
            if (method.equals("registerPanel")) panel = (WebPanel) args[1];
            return null;
        });
        banService = proxy(BanService.class, (method, args) -> method.equals("history") ? List.of() : Optional.empty());
        ServiceRegistry services = proxy(ServiceRegistry.class, (method, args) -> Optional.ofNullable(banService));
        LC.setInstance(proxy(LunarBorealAPI.class, (method, args) -> switch (method) {
            case "web" -> web;
            case "services" -> services;
            default -> null;
        }));
        module.init(new ModuleDescription("qqauth", "QQAuth", "test", "", "", List.of(), List.of(), List.of()),
                directory.resolve("config").toFile(), getClass().getClassLoader(), Logger.getAnonymousLogger());
        module.config().set("auth.bcrypt-cost", 4);
        module.applyMessages(module.config());
        Database database = new TestDatabase(directory.resolve("accounts.db"));
        var accounts = new SqlAccountRepository(database);
        accounts.initialize();
        module.auth = new AuthService(accounts, module.policy());
        var bindings = new BindingRepository(database);
        bindings.initialize();
        module.bindings = new BindingService(bindings, module::bindingSettings, (name, generation, prepared) -> false);
        module.safety = new AccountSafety(database, module.bindings, Duration.ofMinutes(5), 5);
        module.safety.initialize();
        module.ready = true;
        QQAuthWeb.register(module);
    }

    @AfterEach void cleanup() { LC.setInstance(previousApi); }

    @Test void accountApiReflectsPersistentSafetyStateAndKeepsAdministratorLock() throws Exception {
        UUID uuid = UUID.randomUUID();
        assertEquals(AuthService.Result.SUCCESS, module.auth.register(uuid, "Player", "127.0.0.1", "valid-password"));
        Binding binding = new Binding(uuid, "Player", "qq", "group", 1);
        module.bindings.repository().bind(binding, 1);
        var normal = account();
        assertEquals(uuid.toString(), normal.get("uuid"));
        assertEquals(true, normal.get("authenticated"));
        assertEquals(false, normal.get("frozen"));
        assertEquals(false, normal.get("recoveryPending"));
        assertEquals(0L, normal.get("frozenAt"));
        assertEquals(true, normal.get("banStatusKnown"));
        assertEquals(false, normal.get("banned"));
        assertEquals(true, normal.get("muteStatusKnown"));
        assertEquals(false, normal.get("muted"));

        var frozen = module.safety.freeze(binding, "QQ:qq");
        var blocked = account();
        assertEquals(true, blocked.get("frozen"));
        assertEquals(false, blocked.get("recoveryPending"));
        assertEquals(false, blocked.get("authenticated"), "A stale auth session must not appear signed in");
        assertEquals(frozen.frozenAt(), blocked.get("frozenAt"));
        assertTrue(frozen.frozenAt() > 0);

        module.safety.beginRecovery(binding, "QQ:qq");
        module.auth.setLocked("Player", true);
        var recovering = account();
        assertEquals(true, recovering.get("recoveryPending"));
        assertEquals(true, recovering.get("locked"));
        assertEquals(false, recovering.get("authenticated"));
        assertEquals(frozen.frozenAt(), recovering.get("frozenAt"));

        var code = module.safety.issueCode(uuid, "Player").orElseThrow();
        assertEquals(AccountSafety.Recovery.SUCCESS, module.safety.recover("group", "qq", code.value()));
        var restored = account();
        assertEquals(false, restored.get("frozen"));
        assertEquals(false, restored.get("recoveryPending"));
        assertEquals(0L, restored.get("frozenAt"));
        assertEquals(true, restored.get("locked"));
        assertEquals(false, restored.get("authenticated"));
    }

    @Test void banDetailsDistinguishActiveExpiredAndUnavailableStatus() throws Exception {
        UUID uuid = UUID.randomUUID();
        assertEquals(AuthService.Result.SUCCESS, module.auth.register(uuid, "Player", "127.0.0.1", "valid-password"));
        long expiresAt = System.currentTimeMillis() + 60_000;
        banService = proxy(BanService.class, (method, args) -> Optional.of(new BanService.Punishment(
                1, BanService.Type.BAN, uuid, "Player", "", "<red>Rule violation</red>",
                "admin", 1, expiresAt, true, null)));
        var banned = account();
        assertEquals(true, banned.get("banStatusKnown"));
        assertEquals(true, banned.get("banned"));
        assertEquals("Rule violation", banned.get("banReason"));
        assertEquals(expiresAt, banned.get("banExpiresAt"));
        assertEquals("admin", banned.get("banOperator"));
        assertEquals(1L, banned.get("banCreatedAt"));
        assertEquals(false, banned.get("authenticated"));

        banService = proxy(BanService.class, (method, args) -> Optional.of(new BanService.Punishment(
                1, BanService.Type.BAN, uuid, "Player", "", "Expired", "admin", 1, 1L, true, null)));
        assertEquals(false, account().get("banned"));
        assertEquals("", account().get("banReason"));

        banService = proxy(BanService.class, (method, args) -> { throw new IllegalStateException("Service stopped"); });
        var unavailable = account();
        assertEquals(false, unavailable.get("banStatusKnown"));
        assertNull(unavailable.get("banned"));
        assertEquals("", unavailable.get("banReason"));
        assertEquals(0L, unavailable.get("banExpiresAt"));
        banService = null;
        assertEquals(false, account().get("banStatusKnown"));
        assertNull(account().get("banned"));
    }

    @Test void muteDetailsAndServiceFailuresRemainIndependentOfBanAndAuthentication() throws Exception {
        UUID uuid = UUID.randomUUID();
        assertEquals(AuthService.Result.SUCCESS, module.auth.register(uuid, "Player", "127.0.0.1", "valid-password"));
        long expires = System.currentTimeMillis() + 60_000;
        var mute = new BanService.Punishment(3, BanService.Type.MUTE, uuid, "Player", "",
                "<yellow>Repeated spam</yellow>", "<green>moderator</green>", 123, expires, true, null);
        int[] historyReads = {0};
        banService = proxy(BanService.class, (method, args) -> switch (method) {
            case "activeMute" -> Optional.of(mute);
            case "history" -> { historyReads[0]++; yield List.of(mute); }
            default -> Optional.empty();
        });
        var muted = account();
        assertEquals(true, muted.get("muteStatusKnown"));
        assertEquals(true, muted.get("muted"));
        assertEquals("Repeated spam", muted.get("muteReason"));
        assertEquals("moderator", muted.get("muteOperator"));
        assertEquals(123L, muted.get("muteCreatedAt"));
        assertEquals(expires, muted.get("muteExpiresAt"));
        assertEquals(true, muted.get("authenticated"), "A mute does not prevent signing in");
        assertEquals(false, muted.get("banned"));
        assertEquals(0, historyReads[0], "List refreshes must not query per-account history");

        banService = proxy(BanService.class, (method, args) -> {
            if (method.equals("activeBan")) throw new IllegalStateException("Ban cache unavailable");
            return Optional.of(mute);
        });
        assertEquals(false, account().get("banStatusKnown"));
        assertEquals(true, account().get("muted"));
        banService = proxy(BanService.class, (method, args) -> {
            if (method.equals("activeMute")) throw new IllegalStateException("Mute cache unavailable");
            return Optional.empty();
        });
        var unavailable = account();
        assertEquals(true, unavailable.get("banStatusKnown"));
        assertEquals(false, unavailable.get("banned"));
        assertEquals(false, unavailable.get("muteStatusKnown"));
        assertNull(unavailable.get("muted"));
        assertEquals("", unavailable.get("muteReason"));
        assertEquals("", unavailable.get("muteOperator"));
        assertEquals(0L, unavailable.get("muteCreatedAt"));
        assertEquals(0L, unavailable.get("muteExpiresAt"));

        banService = proxy(BanService.class, (method, args) -> Optional.of(new BanService.Punishment(
                3, BanService.Type.MUTE, uuid, "Player", "", "Expired", "mod", 123, 1L, true, null)));
        assertEquals(false, account().get("muted"));
        banService = null;
        assertEquals(false, account().get("muteStatusKnown"));
        assertNull(account().get("muted"));
    }

    @Test @SuppressWarnings("unchecked") void punishmentHistoryIsBoundedOrderedAndContainsNoAccountIdentifiersOrIp() throws Exception {
        UUID uuid = UUID.randomUUID();
        assertEquals(AuthService.Result.SUCCESS, module.auth.register(uuid, "Player", "127.0.0.1", "valid-password"));
        List<BanService.Punishment> records = new ArrayList<>();
        long future = System.currentTimeMillis() + 60_000;
        for (int id = 1; id <= 25; id++) {
            BanService.Type type = id == 25 ? BanService.Type.KICK : id == 24 ? BanService.Type.MUTE
                    : id == 22 ? BanService.Type.WARN : BanService.Type.BAN;
            Long expiresAt = id == 24 ? Long.valueOf(future) : id == 22 ? Long.valueOf(1) : null;
            records.add(new BanService.Punishment(id, type, uuid, "Player", "192.0.2.5",
                    id == 25 ? "<red>Executed kick</red>" : null, "<green>admin</green>", id * 100L,
                    expiresAt, id != 23 && id != 21,
                    id == 23 ? "<yellow>reviewer</yellow>" : null));
        }
        banService = proxy(BanService.class, (method, args) -> records);
        var result = history("Player");
        assertEquals(true, result.get("available"));
        assertEquals(25, result.get("total"));
        assertEquals(20, result.get("limit"));
        var items = (List<Map<String, Object>>) result.get("items");
        assertEquals(20, items.size());
        assertEquals(25L, items.getFirst().get("id"));
        assertEquals(6L, items.getLast().get("id"));
        assertEquals("executed", items.getFirst().get("status"));
        assertEquals(false, items.getFirst().get("active"));
        assertEquals("Executed kick", items.getFirst().get("reason"));
        assertEquals("admin", items.getFirst().get("operator"));
        assertEquals("active", items.get(1).get("status"));
        assertEquals(future, items.get(1).get("expiresAt"));
        assertEquals("revoked", items.get(2).get("status"));
        assertEquals("reviewer", items.get(2).get("revokedBy"));
        assertEquals("expired", items.get(3).get("status"));
        assertEquals(true, items.get(3).get("expired"));
        assertEquals("inactive", items.get(4).get("status"));
        assertEquals("", items.get(4).get("reason"));
        assertTrue(items.stream().noneMatch(row -> row.containsKey("uuid") || row.containsKey("target") || row.containsKey("ip")));
    }

    @Test void punishmentHistoryDistinguishesUnavailableFromEmptyAndUnknownAccounts() throws Exception {
        UUID uuid = UUID.randomUUID();
        assertEquals(AuthService.Result.SUCCESS, module.auth.register(uuid, "Player", "127.0.0.1", "valid-password"));
        assertEquals(true, history("Player").get("available"));
        assertEquals(List.of(), history("Player").get("items"));
        banService = null;
        assertEquals(false, history("Player").get("available"));
        banService = proxy(BanService.class, (method, args) -> { throw new IllegalStateException("Database unavailable"); });
        assertEquals(false, history("Player").get("available"));
        assertEquals(0, history("Player").get("total"));
        assertEquals(List.of(), history("Player").get("items"));
        assertEquals("账号不存在。", history("Missing").get("error"));
    }

    @Test void panelDeclaresLocalizedSafetyColumnsWithoutAVisibleUuidOrNewActions() {
        JsonObject json = new Gson().toJsonTree(panel).getAsJsonObject();
        var table = json.getAsJsonArray("sections").asList().stream().map(value -> value.getAsJsonObject())
                .filter(value -> value.get("type").getAsString().equals("table")).findFirst().orElseThrow();
        assertEquals("uuid", table.get("rowKey").getAsString());
        Map<String, String> labels = new HashMap<>();
        table.getAsJsonArray("columns").forEach(value -> {
            var column = value.getAsJsonObject();
            labels.put(column.get("key").getAsString(), column.get("label").getAsString());
        });
        assertFalse(labels.containsKey("uuid"));
        assertEquals("紧急冻结", labels.get("frozen"));
        assertEquals("等待恢复验证", labels.get("recoveryPending"));
        assertEquals("冻结时间", labels.get("frozenAt"));
        assertEquals("管理员锁定", labels.get("locked"));
        assertEquals("已登录", labels.get("authenticated"));
        assertEquals("已封禁", labels.get("banned"));
        assertEquals("封禁状态可用", labels.get("banStatusKnown"));
        assertEquals("封禁原因", labels.get("banReason"));
        assertEquals("封禁到期", labels.get("banExpiresAt"));
        assertEquals("封禁操作者", labels.get("banOperator"));
        assertEquals("封禁时间", labels.get("banCreatedAt"));
        assertEquals("禁言状态可用", labels.get("muteStatusKnown"));
        assertEquals("已禁言", labels.get("muted"));
        assertEquals("禁言原因", labels.get("muteReason"));
        assertEquals("禁言操作者", labels.get("muteOperator"));
        assertEquals("禁言时间", labels.get("muteCreatedAt"));
        assertEquals("禁言到期", labels.get("muteExpiresAt"));
        assertEquals("qqauth.view", panel.permission());
        assertEquals("qqauth.view", permissions.get("GET /accounts"));
        assertEquals("qqauth.view", permissions.get("GET /accounts/{name}/punishments"));
        assertEquals("qqauth.manage", permissions.get("POST /accounts/{name}/{action}"));
        assertEquals(List.of("lock", "unlock", "delete", "forceunbind", "reset"),
                table.getAsJsonArray("rowActions").asList().stream()
                        .map(value -> value.getAsJsonObject().get("id").getAsString()).toList());
    }

    @SuppressWarnings("unchecked") private Map<String, Object> history(String name) throws Exception {
        routes.get("GET /accounts/{name}/punishments").handle(proxy(WebContext.class, (method, args) -> switch (method) {
            case "pathParam" -> name;
            case "json" -> { response = args[0]; yield null; }
            default -> null;
        }));
        return (Map<String, Object>) response;
    }

    @SuppressWarnings("unchecked") private Map<String, Object> account() throws Exception {
        routes.get("GET /accounts").handle(proxy(WebContext.class, (method, args) -> switch (method) {
            case "query", "queryInt" -> args[1];
            case "page" -> { response = args[1]; yield null; }
            default -> null;
        }));
        var rows = (List<Map<String, Object>>) response;
        assertEquals(1, rows.size());
        return rows.getFirst();
    }

    private interface Answer { Object value(String method, Object[] args) throws Exception; }
    @SuppressWarnings("unchecked") private static <T> T proxy(Class<T> type, Answer answer) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (object, method, args) -> {
            if (method.getName().equals("equals")) return object == args[0];
            if (method.getName().equals("hashCode")) return System.identityHashCode(object);
            return answer.value(method.getName(), args);
        });
    }

    private static final class TestDatabase implements Database {
        private final String url;
        private final ThreadLocal<Connection> current = new ThreadLocal<>();
        TestDatabase(Path path) { url = "jdbc:sqlite:" + path; }
        public Type type() { return Type.SQLITE; }
        public String table(String name) { return "test_" + name; }
        public String autoIncrementPk() { return "INTEGER PRIMARY KEY AUTOINCREMENT"; }
        public String upsert(String table, List<String> keys, List<String> columns) {
            return "INSERT INTO " + table + " (" + String.join(",", columns) + ") VALUES ("
                    + String.join(",", Collections.nCopies(columns.size(), "?")) + ") ON CONFLICT("
                    + String.join(",", keys) + ") DO NOTHING";
        }
        public Connection connection() throws SQLException { return DriverManager.getConnection(url); }
        public int update(String sql, Object... params) throws SQLException {
            return execute(connection -> {
                try (var statement = connection.prepareStatement(sql)) {
                    bind(statement, params);
                    return statement.executeUpdate();
                }
            });
        }
        public long insert(String sql, Object... params) throws SQLException { return update(sql, params); }
        public <T> List<T> query(String sql, RowMapper<T> mapper, Object... params) throws SQLException {
            return execute(connection -> {
                try (var statement = connection.prepareStatement(sql)) {
                    bind(statement, params);
                    try (var rows = statement.executeQuery()) {
                        List<T> result = new ArrayList<>();
                        while (rows.next()) result.add(mapper.map(rows));
                        return result;
                    }
                }
            });
        }
        public <T> Optional<T> queryOne(String sql, RowMapper<T> mapper, Object... params) throws SQLException {
            return query(sql, mapper, params).stream().findFirst();
        }
        public <T> T transaction(SqlFunction<Connection, T> work) throws SQLException {
            try (var connection = connection()) {
                connection.setAutoCommit(false);
                current.set(connection);
                try { T result = work.apply(connection); connection.commit(); return result; }
                catch (SQLException | RuntimeException failure) { connection.rollback(); throw failure; }
                finally { current.remove(); }
            }
        }
        private <T> T execute(SqlFunction<Connection, T> work) throws SQLException {
            if (current.get() != null) return work.apply(current.get());
            try (var connection = connection()) { return work.apply(connection); }
        }
        private static void bind(PreparedStatement statement, Object[] params) throws SQLException {
            for (int index = 0; index < params.length; index++) statement.setObject(index + 1, params[index]);
        }
        public <T> CompletableFuture<T> async(SqlFunction<Database, T> work) {
            try { return CompletableFuture.completedFuture(work.apply(this)); }
            catch (SQLException failure) { return CompletableFuture.failedFuture(failure); }
        }
        public CompletableFuture<Integer> updateAsync(String sql, Object... params) { return async(db -> db.update(sql, params)); }
        public <T> CompletableFuture<List<T>> queryAsync(String sql, RowMapper<T> mapper, Object... params) {
            return async(db -> db.query(sql, mapper, params));
        }
    }
}
