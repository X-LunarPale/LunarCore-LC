package com.lunarboreal.qqauth;

import com.destroystokyo.paper.profile.PlayerProfile;
import com.google.gson.JsonParser;
import com.lunarboreal.api.LC;
import com.lunarboreal.api.LunarBorealAPI;
import com.lunarboreal.api.audit.AuditLog;
import com.lunarboreal.api.database.*;
import com.lunarboreal.api.module.ModuleDescription;
import com.lunarboreal.api.service.BanService;
import com.lunarboreal.qqauth.auth.AuthService;
import com.lunarboreal.qqauth.auth.SqlAccountRepository;
import com.lunarboreal.qqauth.binding.*;
import com.lunarboreal.qqauth.bridge.GroupProtocol;
import com.lunarboreal.qqauth.bridge.ServerHealth;
import com.lunarboreal.qqauth.safety.AccountSafety;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.player.*;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Isolated;

import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.sql.*;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import java.util.concurrent.*;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

@Isolated("Temporarily replaces the Bukkit and LC global entry points")
class OptionalVerificationTest {
    @TempDir Path directory;
    private final UUID uuid = UUID.randomUUID();
    private final List<String> replies = new ArrayList<>();
    private final Player player = proxy(Player.class, (method, args) -> switch (method) {
        case "getUniqueId" -> uuid;
        case "getName" -> "Player";
        case "getAddress" -> new InetSocketAddress(InetAddress.getLoopbackAddress(), 25565);
        case "isOnline" -> true;
        case "sendMessage" -> {
            if (args[0] instanceof Component component)
                replies.add(PlainTextComponentSerializer.plainText().serialize(component));
            yield null;
        }
        default -> null;
    });
    private QQAuthModule module;
    private AuthListener listener;
    private TestDatabase database;
    private Server previousServer;
    private LunarBorealAPI previousApi;
    private BanService banService;
    private int auditCalls;
    private ThreadPoolExecutor immediateWorkers;

    @BeforeEach void setup() throws Exception {
        previousServer = Bukkit.getServer();
        previousApi = LC.isLoaded() ? LC.get() : null;
        database = new TestDatabase(directory.resolve("accounts.db"));
        module = new QQAuthModule();
        module.init(new ModuleDescription("qqauth", "QQAuth", "test", "", "", List.of(), List.of(), List.of()),
                directory.resolve("config").toFile(), getClass().getClassLoader(), Logger.getAnonymousLogger());
        module.config().set("binding.required", false);
        module.config().set("auth.bcrypt-cost", 4);
        module.config().set("auth.max-attempts", 100);
        module.config().set("auth.sessions.enabled", true);
        SqlAccountRepository accounts = new SqlAccountRepository(database);
        accounts.initialize();
        module.auth = new AuthService(accounts, module.policy());
        BindingRepository bindings = new BindingRepository(database);
        bindings.initialize();
        module.bindings = new BindingService(bindings, module::bindingSettings,
                (name, generation, prepared) -> module.auth.setPassword(name, generation, prepared) == AuthService.Result.SUCCESS);
        module.safety = new AccountSafety(database, module.bindings, java.time.Duration.ofMinutes(5), 5);
        module.safety.initialize();
        module.ready = true;
        listener = new AuthListener(module);
    }

    @AfterEach void cleanup() throws Exception {
        if (immediateWorkers != null) immediateWorkers.shutdownNow();
        LC.setInstance(previousApi);
        setField(Bukkit.class, null, "server", previousServer);
    }

    private void authenticate() throws Exception {
        assertEquals(AuthService.Result.SUCCESS, module.auth.register(uuid, "Player", module.ip(player), "valid-password"));
        module.granted.put(uuid, player);
        module.connections.put(uuid, player);
    }

    @Test void optionalQqAllowsJoiningAndGameplayOnlyAfterPasswordLogin() throws Exception {
        var prelogin = prelogin("Player");
        listener.prelogin(prelogin);
        assertEquals(AsyncPlayerPreLoginEvent.Result.ALLOWED, prelogin.getLoginResult());
        var login = login();
        listener.login(login);
        assertEquals(PlayerLoginEvent.Result.ALLOWED, login.getResult());
        assertFalse(module.authenticated(player));
        var before = new BlockBreakEvent(proxy(Block.class, (m, a) -> null), player);
        listener.breakBlock(before);
        assertTrue(before.isCancelled());
        authenticate();
        assertTrue(module.authenticated(player));
        var after = new BlockBreakEvent(proxy(Block.class, (m, a) -> null), player);
        listener.breakBlock(after);
        assertFalse(after.isCancelled());
        module.auth.logout(uuid);
        assertFalse(module.authenticated(player));
    }

    @Test void requiredQqStillRejectsUnboundConnections() throws Exception {
        module.config().set("binding.required", true);
        var before = prelogin("Player");
        listener.prelogin(before);
        assertEquals(AsyncPlayerPreLoginEvent.Result.KICK_OTHER, before.getLoginResult());
        assertTrue(PlainTextComponentSerializer.plainText().serialize(before.kickMessage()).contains("/验证"));
        var login = login();
        listener.login(login);
        assertEquals(PlayerLoginEvent.Result.KICK_OTHER, login.getResult());
        module.bindings.repository().bind(new Binding(uuid, "Player", "qq", "group", 1), 1);
        module.bound.add(uuid);
        var after = prelogin("Player");
        listener.prelogin(after);
        assertEquals(AsyncPlayerPreLoginEvent.Result.ALLOWED, after.getLoginResult());
        authenticate();
        assertTrue(module.authenticated(player));
    }

    @Test void optionalQqDoesNotBypassLockedOrConflictingAccounts() throws Exception {
        authenticate();
        assertEquals(AuthService.Result.SUCCESS, module.auth.setLocked("Player", true));
        var locked = login();
        listener.login(locked);
        assertEquals(PlayerLoginEvent.Result.KICK_OTHER, locked.getResult());
        assertFalse(module.authenticated(player));
    }

    @Test void optionalUnboundStableUuidRenameKeepsItsAccount() throws Exception {
        authenticate();
        var rename = prelogin("Renamed");
        listener.prelogin(rename);
        assertEquals(AsyncPlayerPreLoginEvent.Result.ALLOWED, rename.getLoginResult());
        assertEquals("Renamed", module.auth.account(uuid).orElseThrow().name());
        assertFalse(module.auth.isAuthenticated(uuid));
    }

    @Test void optionalUnboundRememberedSessionCanResumeOnJoin() throws Exception {
        authenticate();
        module.auth.disconnect(uuid);
        module.granted.clear();
        listener.join(new PlayerJoinEvent(player, Component.empty()));
        assertTrue(module.authenticated(player));
        assertTrue(replies.stream().anyMatch(text -> text.contains("登录状态已恢复")));
    }

    @Test void nameIdentityAllowsBoundAccountToEnterWithoutRestoringThePreviousUuidSession() throws Exception {
        useNameBasedIdentity();
        module.config().set("binding.required", true);
        UUID previous = registerBoundAccount();
        module.auth.disconnect(previous);
        var account = module.auth.account("Player").orElseThrow();
        var binding = module.bindings.find(previous).orElseThrow();

        var prelogin = prelogin("Player");
        listener.prelogin(prelogin);
        assertEquals(AsyncPlayerPreLoginEvent.Result.ALLOWED, prelogin.getLoginResult());
        var login = login();
        listener.login(login);
        assertEquals(PlayerLoginEvent.Result.ALLOWED, login.getResult());
        listener.join(new PlayerJoinEvent(player, Component.empty()));

        assertFalse(module.authenticated(player));
        assertFalse(module.auth.isAuthenticated(uuid));
        assertFalse(module.granted.containsKey(uuid));
        assertFalse(module.bound.contains(uuid));
        assertEquals(account, module.auth.account("Player").orElseThrow());
        assertEquals(binding, module.bindings.find(previous).orElseThrow());
        assertFalse(replies.stream().anyMatch(text -> text.contains("会话已恢复")));
        var block = new BlockBreakEvent(proxy(Block.class, (method, args) -> null), player);
        listener.breakBlock(block);
        assertTrue(block.isCancelled());
    }

    @Test void wrongPasswordDoesNotMoveTheAccountOrQqBindingToTheNewUuid() throws Exception {
        useNameBasedIdentity();
        module.config().set("binding.required", true);
        UUID previous = registerBoundAccount();
        var account = module.auth.account("Player").orElseThrow();
        var binding = module.bindings.find(previous).orElseThrow();
        enableImmediateTasks();
        listener.join(new PlayerJoinEvent(player, Component.empty()));

        AuthCommands.execute(module, player, "login", new String[]{"wrong-password"});

        assertEquals(account, module.auth.account("Player").orElseThrow());
        assertEquals(binding, module.bindings.find(previous).orElseThrow());
        assertTrue(module.auth.account(uuid).isEmpty());
        assertTrue(module.bindings.find(uuid).isEmpty());
        assertEquals(Set.of(previous), module.bound);
        assertFalse(module.auth.isAuthenticated(uuid));
        assertFalse(module.authenticated(player));
        assertFalse(module.busy.contains(uuid));
    }

    @Test void passwordLoginMovesTheAccountAndBindingAndRevokesPreviousUuidCredentials() throws Exception {
        useNameBasedIdentity();
        module.config().set("binding.required", true);
        UUID previous = registerBoundAccount();
        var account = module.auth.account("Player").orElseThrow();
        var binding = module.bindings.find(previous).orElseThrow();
        var oldUnbind = module.bindings.issueUnbind(previous);
        var oldReset = module.bindings.issueReset(previous,
                module.auth.preparePassword("unused-password"), account.generation());
        enableImmediateTasks();
        listener.join(new PlayerJoinEvent(player, Component.empty()));

        AuthCommands.execute(module, player, "login", new String[]{"valid-password"});

        var migrated = module.auth.account("Player").orElseThrow();
        assertEquals(uuid, migrated.uuid());
        assertEquals(account.name(), migrated.name());
        assertEquals(account.createdAt(), migrated.createdAt());
        assertNotEquals(account.generation(), migrated.generation());
        assertEquals(new Binding(uuid, binding.playerName(), binding.qq(), binding.group(), binding.boundAt()),
                module.bindings.find(uuid).orElseThrow());
        assertTrue(module.auth.account(previous).isEmpty());
        assertTrue(module.bindings.find(previous).isEmpty());
        assertEquals(Set.of(uuid), module.bound);
        assertTrue(module.authenticated(player));
        assertFalse(module.auth.isAuthenticated(previous));
        assertNotEquals(AuthService.Result.SUCCESS,
                module.auth.resumeSession(previous, "Player", module.ip(player)));
        assertEquals(BindingService.Status.INVALID_CODE,
                module.bindings.redeemUnbind(oldUnbind.code(), "group", "qq").status());
        assertEquals(BindingService.Status.INVALID_CODE,
                module.bindings.redeemReset(oldReset.code(), "group", "qq").status());

        AuthCommands.execute(module, player, "logout", new String[0]);
        AuthCommands.execute(module, player, "login", new String[]{"valid-password"});
        assertTrue(module.authenticated(player));
        AuthCommands.execute(module, player, "changepassword", new String[]{"valid-password", "replacement-password"});
        assertFalse(module.authenticated(player));
        AuthCommands.execute(module, player, "login", new String[]{"replacement-password"});
        assertTrue(module.authenticated(player));
        AuthCommands.execute(module, player, "unbind", new String[0]);
        var code = java.util.regex.Pattern.compile("/解绑 ([0-9]{6,8})").matcher(replies.getLast());
        assertTrue(code.find(), replies.getLast());
        assertEquals(BindingService.Status.SUCCESS,
                module.bindings.redeemUnbind(code.group(1), "group", "qq").status());
        assertTrue(module.bindings.find(uuid).isEmpty());
    }

    @Test void uuidIdentityStillRejectsANameOwnedByAnotherUuid() throws Exception {
        module.config().set("binding.required", true);
        UUID previous = registerBoundAccount();
        var account = module.auth.account("Player").orElseThrow();
        var binding = module.bindings.find(previous).orElseThrow();

        var prelogin = prelogin("Player");
        listener.prelogin(prelogin);
        assertEquals(AsyncPlayerPreLoginEvent.Result.KICK_OTHER, prelogin.getLoginResult());
        var login = login();
        listener.login(login);
        assertEquals(PlayerLoginEvent.Result.KICK_OTHER, login.getResult());
        assertEquals(account, module.auth.account("Player").orElseThrow());
        assertEquals(binding, module.bindings.find(previous).orElseThrow());
        assertFalse(module.authenticated(player));
    }

    @Test void nameIdentityCannotTakeOverABindingWithoutAnExistingPassword() throws Exception {
        useNameBasedIdentity();
        UUID previous = UUID.randomUUID();
        var binding = new Binding(previous, "Player", "qq", "group", 1);
        module.bindings.repository().bind(binding, 1);
        module.bound.add(previous);

        for (boolean required : List.of(false, true)) {
            module.config().set("binding.required", required);
            var prelogin = prelogin("Player");
            listener.prelogin(prelogin);
            assertEquals(AsyncPlayerPreLoginEvent.Result.KICK_OTHER, prelogin.getLoginResult());
            String message = PlainTextComponentSerializer.plainText().serialize(prelogin.kickMessage());
            assertTrue(message.matches("(?s).*/验证 [0-9]{6,8}.*"), message);
            assertTrue(message.contains("QQ"), message);
        }
        assertTrue(module.auth.account("Player").isEmpty());
        assertEquals(binding, module.bindings.find(previous).orElseThrow());
        assertTrue(module.bindings.find(uuid).isEmpty());
    }

    @Test void originalQqCanRecoverABindingAndThenRegisterAfterReconnect() throws Exception {
        useNameBasedIdentity();
        module.config().set("binding.required", true);
        module.config().set("integration.group-id", "group");
        UUID previous = UUID.randomUUID();
        var binding = new Binding(previous, "Player", "qq", "group", 1234);
        module.bindings.repository().bind(binding, 1);
        module.bound.add(previous);
        enableImmediateTasks();

        var before = prelogin("Player");
        listener.prelogin(before);
        assertEquals(AsyncPlayerPreLoginEvent.Result.KICK_OTHER, before.getLoginResult());
        String message = PlainTextComponentSerializer.plainText().serialize(before.kickMessage());
        var code = java.util.regex.Pattern.compile("/验证 ([0-9]{6,8})").matcher(message);
        assertTrue(code.find(), message);
        assertTrue(module.auth.account("Player").isEmpty());
        assertEquals(binding, module.bindings.find(previous).orElseThrow());

        var groupMessage = QQAuthModule.class.getDeclaredMethod("groupMessage", String.class, String.class, String.class);
        groupMessage.setAccessible(true);
        groupMessage.invoke(module, "group", "qq", "/验证 " + code.group(1));

        assertEquals(new Binding(uuid, "Player", "qq", "group", 1234), module.bindings.find(uuid).orElseThrow());
        assertTrue(module.bindings.find(previous).isEmpty());
        assertEquals(Set.of(uuid), module.bound);
        assertTrue(module.auth.account("Player").isEmpty());
        var after = prelogin("Player");
        listener.prelogin(after);
        assertEquals(AsyncPlayerPreLoginEvent.Result.ALLOWED, after.getLoginResult());
        var login = login();
        listener.login(login);
        assertEquals(PlayerLoginEvent.Result.ALLOWED, login.getResult());
        listener.join(new PlayerJoinEvent(player, Component.empty()));
        assertFalse(module.authenticated(player));
        AuthCommands.execute(module, player, "register", new String[]{"valid-password", "valid-password"});
        assertTrue(module.authenticated(player));
        assertEquals(uuid, module.auth.account("Player").orElseThrow().uuid());
    }

    @Test void uuidIdentityDoesNotIssueRecoveryCodesForAnUnregisteredOldBinding() throws Exception {
        UUID previous = UUID.randomUUID();
        var binding = new Binding(previous, "Player", "qq", "group", 1);
        module.bindings.repository().bind(binding, 1);
        module.bound.add(previous);

        var prelogin = prelogin("Player");
        listener.prelogin(prelogin);
        assertEquals(AsyncPlayerPreLoginEvent.Result.KICK_OTHER, prelogin.getLoginResult());
        String message = PlainTextComponentSerializer.plainText().serialize(prelogin.kickMessage());
        assertFalse(message.contains("/验证"), message);
        assertEquals(binding, module.bindings.find(previous).orElseThrow());
        assertTrue(module.bindings.find(uuid).isEmpty());
        assertTrue(module.auth.account("Player").isEmpty());
    }

    @Test void unboundAccountCannotMigrateToAnotherPlayersBoundUuid() throws Exception {
        useNameBasedIdentity();
        UUID previous = UUID.randomUUID();
        assertEquals(AuthService.Result.SUCCESS,
                module.auth.register(previous, "Player", module.ip(player), "valid-password"));
        var account = module.auth.account("Player").orElseThrow();
        var binding = new Binding(uuid, "OtherPlayer", "qq", "group", 1);
        module.bindings.repository().bind(binding, 1);

        assertEquals(AuthService.Result.IDENTITY_MISMATCH,
                module.bindings.login(module.auth, uuid, "Player", module.ip(player), "valid-password"));
        assertEquals(account, module.auth.account("Player").orElseThrow());
        assertEquals(binding, module.bindings.find(uuid).orElseThrow());
        assertFalse(module.auth.isAuthenticated(uuid));
    }

    @Test void unboundPlayersCannotChangeResetDeleteOrUnbindTheirAccount() throws Exception {
        authenticate();
        for (String command : List.of("changepassword", "changepass", "qqauthreset", "unregister", "unbind")) {
            AuthCommands.execute(module, player, command, switch (command) {
                case "qqauthreset" -> new String[]{"password", "replacement-password"};
                case "unregister" -> new String[]{"valid-password"};
                case "unbind" -> new String[0];
                default -> new String[]{"valid-password", "replacement-password"};
            });
            assertTrue(replies.getLast().contains("请先完成 QQ 验证"), command);
        }
        assertEquals(AuthService.Result.SUCCESS, module.auth.login(uuid, "Player", "127.0.0.1", "valid-password"));
        assertTrue(module.auth.account(uuid).isPresent());
    }

    @Test void qqBindRequiresPasswordLoginAndNeedsNoAdministratorPermission() throws Exception {
        AuthCommands.execute(module, player, "qqauth", new String[]{"bind"});
        assertEquals("[认证] 请先使用 /login 登录。", replies.getLast());
        authenticate();
        module.bound.add(uuid);
        AuthCommands.execute(module, player, "qqauth", new String[]{"bind"});
        assertEquals("[认证] 你已经完成 QQ 验证。", replies.getLast());
    }

    @Test void loggedInUnboundPlayerReceivesARedeemableQqBindCode() throws Exception {
        authenticate();
        enableImmediateTasks();
        module.config().set("integration.group-id", "12345678");
        AuthCommands.execute(module, player, "qqauth", new String[]{"bind"});
        assertEquals(1, replies.size());
        String message = replies.getFirst();
        assertTrue(message.contains("QQ群：12345678"));
        var code = java.util.regex.Pattern.compile("/验证 ([0-9]{6,8})").matcher(message);
        assertTrue(code.find(), message);
        assertEquals(BindingService.Status.SUCCESS, module.bindings.redeemBind(code.group(1), "12345678", "qq").status());
        assertTrue(module.authenticated(player));
        assertFalse(module.busy.contains(uuid));
    }

    @Test void boundPlayersCanChangePasswordThroughThePlayerCommand() throws Exception {
        authenticate();
        module.bound.add(uuid);
        module.bindings.repository().bind(new Binding(uuid, "Player", "qq", "group", 1), 1);
        var audit = proxy(AuditLog.class, (method, args) -> null);
        LC.setInstance(proxy(LunarBorealAPI.class, (method, args) -> method.equals("audit") ? audit : null));
        var workers = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(10));
        var field = QQAuthModule.class.getDeclaredField("workers");
        field.setAccessible(true);
        field.set(module, workers);
        try {
            AuthCommands.execute(module, player, "changepassword", new String[]{"valid-password", "replacement-password"});
            workers.shutdown();
            assertTrue(workers.awaitTermination(10, TimeUnit.SECONDS));
            assertEquals(AuthService.Result.SUCCESS, module.auth.login(uuid, "Player", "127.0.0.1", "replacement-password"));
        } finally { workers.shutdownNow(); }
    }

    @Test void remindersOnlyApplyToAuthenticatedOptionalUnboundPlayers() throws Exception {
        assertFalse(module.needsBindingReminder(player));
        authenticate();
        assertTrue(module.needsBindingReminder(player));
        module.config().set("binding.reminder.enabled", false);
        assertFalse(module.needsBindingReminder(player));
        module.config().set("binding.reminder.enabled", true);
        module.bound.add(uuid);
        assertFalse(module.needsBindingReminder(player));
        module.bound.clear();
        module.config().set("binding.required", true);
        assertFalse(module.needsBindingReminder(player));
    }

    @Test void reminderDatesSurviveReconnectsAndNewRepositoryInstances() throws Exception {
        DailyBindingReminders first = new DailyBindingReminders(database);
        first.initialize();
        LocalDate today = LocalDate.of(2026, 11, 7);
        assertTrue(first.claim(uuid, today));
        assertFalse(first.claim(uuid, today));
        DailyBindingReminders restarted = new DailyBindingReminders(new TestDatabase(directory.resolve("accounts.db")));
        restarted.initialize();
        assertFalse(restarted.claim(uuid, today));
        assertTrue(restarted.claim(uuid, today.plusDays(1)));
        assertFalse(first.claim(uuid, today.plusDays(1)));
        assertTrue(first.claim(UUID.randomUUID(), today));
    }

    @Test void remindersSendOncePerDayAndRemainQuietAcrossReconnectAndRestart() throws Exception {
        authenticate();
        enableImmediateTasks();
        module.config().set("integration.group-id", "12345678");
        module.remindBinding(player);
        assertEquals(1, replies.size());
        assertTrue(replies.getFirst().contains("无法改密、注销或解绑"));
        assertTrue(replies.getFirst().contains("群 12345678"));
        assertTrue(replies.getFirst().matches("(?s).*/验证 [0-9]{6,8}.*"));
        module.remindBinding(player);
        assertEquals(1, replies.size());

        module.reminderDays.clear();
        module.remindBinding(player);
        assertEquals(1, replies.size(), "A reconnect must reuse the saved reminder date");
        DailyBindingReminders restarted = new DailyBindingReminders(new TestDatabase(directory.resolve("accounts.db")));
        restarted.initialize();
        setField(QQAuthModule.class, module, "reminders", restarted);
        module.reminderDays.clear();
        module.remindBinding(player);
        assertEquals(1, replies.size(), "A new module instance must reuse the saved reminder date");

        LocalDate today = LocalDate.now(module.reminderZone());
        assertTrue(restarted.claim(uuid, today.minusDays(1)));
        module.reminderDays.put(uuid, today.minusDays(1));
        module.remindBinding(player);
        assertEquals(2, replies.size(), "An online player must be reminded on the next natural day");
        module.bound.add(uuid);
        module.reminderDays.clear();
        module.remindBinding(player);
        assertEquals(2, replies.size(), "Verified players no longer receive binding reminders");
    }

    @Test void reminderTimezoneMayFollowServerOrAnExplicitZone() {
        assertEquals(ZoneId.systemDefault(), module.reminderZone());
        module.config().set("binding.reminder.timezone", "Asia/Hong_Kong");
        assertEquals(ZoneId.of("Asia/Hong_Kong"), module.reminderZone());
    }

    @Test void groupFreezeAndRecoveryCheckBindingAndNeverEchoTheRecoveryCode() throws Exception {
        authenticate();
        enableImmediateTasks();
        module.config().set("integration.group-id", "group");
        module.bindings.repository().bind(new Binding(uuid, "Player", "qq", "group", 1), 1);
        module.bound.add(uuid);
        assertFalse(module.groupMessage("other-group", "qq", "/紧急冻结").handled());
        assertTrue(module.groupMessage("group", "stranger", "/紧急冻结").reply().contains("没有绑定"));
        assertFalse(module.safetyBlocked(uuid, "Player"));
        assertTrue(module.groupMessage("group", "qq", "/紧急冻结 Other").reply().contains("格式"));
        assertFalse(module.safetyBlocked(uuid, "Player"));

        assertTrue(module.groupMessage("group", "qq", "/紧急冻结").reply().contains("已紧急冻结"));
        assertFalse(module.authenticated(player));
        assertFalse(module.auth.isAuthenticated(uuid));
        assertFalse(module.granted.containsKey(uuid));
        var frozen = prelogin("Player");
        listener.prelogin(frozen);
        assertEquals(AsyncPlayerPreLoginEvent.Result.KICK_OTHER, frozen.getLoginResult());
        assertTrue(PlainTextComponentSerializer.plainText().serialize(frozen.kickMessage()).contains("冻结"));

        assertTrue(module.groupMessage("group", "qq", "/解除冻结").reply().contains("恢复申请"));
        assertTrue(module.safetyBlocked(uuid, "Player"));
        var waiting = prelogin("Player");
        listener.prelogin(waiting);
        String prompt = PlainTextComponentSerializer.plainText().serialize(waiting.kickMessage());
        var match = java.util.regex.Pattern.compile("/恢复 ([0-9]{8})").matcher(prompt);
        assertTrue(match.find());
        String code = match.group(1);
        assertTrue(module.groupMessage("group", "stranger", "/恢复 " + code).reply().contains("没有绑定"));
        var restored = GroupProtocol.reply(module.groupMessage("group", "qq", "/恢复 " + code));
        var restoredJson = JsonParser.parseString(restored).getAsJsonObject();
        assertTrue(restoredJson.get("reply").getAsString().contains("恢复验证完成"));
        assertEquals("auth_recovery_success", restoredJson.get("message_key").getAsString());
        assertTrue(restoredJson.getAsJsonObject("message_args").isEmpty());
        assertFalse(restored.contains(code));
        assertFalse(module.safetyBlocked(uuid, "Player"));
        assertFalse(module.authenticated(player));
        assertTrue(module.groupMessage("group", "qq", "/恢复 " + code).reply().contains("无效"));
        var rejoin = prelogin("Player");
        listener.prelogin(rejoin);
        assertEquals(AsyncPlayerPreLoginEvent.Result.ALLOWED, rejoin.getLoginResult());
    }

    @Test void groupAccountStatusOnlyShowsOwnedAccountsAndAdminLocksSurviveRecovery() throws Exception {
        authenticate();
        enableImmediateTasks();
        useBanService(null);
        module.config().set("integration.group-id", "group");
        Binding binding = new Binding(uuid, "Player", "qq", "group", 1);
        module.bindings.repository().bind(binding, 1);
        var health = new ServerHealth(15_000);
        health.sample(new ServerHealth.Sample(System.currentTimeMillis(), 1, 20, 20.0, 5.0, "Paper", List.of()));
        setField(QQAuthModule.class, module, "health", health);
        String status = module.groupMessage("group", "qq", "/账号状态").reply();
        assertTrue(status.startsWith("🌙 **LunaAzure · 琉月·冰澜**\n\n**账号状态**"));
        assertTrue(status.contains("👤 **账号**：`Player`"));
        assertTrue(status.contains("📋 **状态**：🟢 在线 · 已登录"));
        assertFalse(status.contains(uuid.toString()));
        assertFalse(status.contains("UUID"));
        assertFalse(status.contains("封禁"));
        assertFalse(status.contains("冻结"));
        assertFalse(status.contains("管理员锁定"));
        assertFalse(module.groupMessage("group", "other", "/账号状态").reply().contains("Player"));
        assertTrue(module.groupMessage("group", "qq", "/账号状态 Other").reply().contains("格式"));
        module.auth.setLocked("Player", true);
        module.safety.freeze(binding, "QQ:qq");
        module.safety.beginRecovery(binding, "QQ:qq");
        String code = module.safety.issueCode(uuid, "Player").orElseThrow().value();
        assertTrue(module.groupMessage("group", "qq", "/恢复 " + code).reply().contains("恢复验证完成"));
        assertTrue(module.auth.account("Player").orElseThrow().locked());
        assertEquals(PlayerLoginEvent.Result.KICK_OTHER, checkedLogin().getResult());
    }

    @Test void accountStatusCombinesFrozenBanAndLockWithoutExposingMarkdownOrUuid() throws Exception {
        authenticate();
        enableImmediateTasks();
        module.config().set("integration.group-id", "group");
        Binding binding = new Binding(uuid, "Player", "qq", "group", 1);
        module.bindings.repository().bind(binding, 1);
        useBanService(new BanService.Punishment(1, BanService.Type.BAN, uuid, "Player", "",
                "*违规* [详情](https://example.com)\n# 提示", "admin", 0, null, true, null));
        module.auth.setLocked("Player", true);
        module.safety.freeze(binding, "QQ:qq");
        setField(QQAuthModule.class, module, "health", new ServerHealth(15_000));

        var result = module.groupMessage("group", "qq", "/账号状态");
        String status = result.reply();

        assertTrue(status.contains("📋 **状态**：🔒 已冻结 · ⛔ 已封禁"));
        assertTrue(status.contains("🔐 管理员锁定"));
        assertTrue(status.contains("原因：\\*违规\\* \\[详情\\]\\(https://example\\.com\\) \\# 提示"));
        assertTrue(status.contains("剩余：永久"));
        assertTrue(status.contains("⚠ 在线状态暂不可用"));
        assertFalse(status.contains(uuid.toString()));
        assertFalse(status.contains("\n封禁："));
        assertFalse(status.contains("\n冻结："));
        assertFalse(status.contains("[详情](https://example.com)"));

        String payload = GroupProtocol.reply(result);
        var json = JsonParser.parseString(payload).getAsJsonObject();
        assertEquals("status_account", json.get("message_key").getAsString());
        var row = json.getAsJsonObject("message_args").getAsJsonObject("accounts")
                .getAsJsonArray("items").get(0).getAsJsonObject();
        assertEquals("status_account_row", row.get("message_key").getAsString());
        var args = row.getAsJsonObject("message_args");
        assertEquals("Player", args.get("player").getAsString());
        var ban = args.getAsJsonObject("states").getAsJsonArray("items").get(1).getAsJsonObject();
        assertEquals("status_account_banned", ban.get("message_key").getAsString());
        assertEquals("*违规* [详情](https://example.com) # 提示", ban.getAsJsonObject("message_args").get("reason").getAsString());
        assertEquals("status_permanent", ban.getAsJsonObject("message_args").getAsJsonObject("remaining")
                .get("message_key").getAsString());
        assertFalse(payload.contains(uuid.toString()));
    }

    @Test void accountStatusRetainsTimedBanAndRecoveryPendingDetails() throws Exception {
        enableImmediateTasks();
        module.config().set("integration.group-id", "group");
        Binding binding = new Binding(uuid, "Player_Name", "qq", "group", 1);
        module.bindings.repository().bind(binding, 1);
        module.safety.freeze(binding, "QQ:qq");
        module.safety.beginRecovery(binding, "QQ:qq");
        useBanService(new BanService.Punishment(1, BanService.Type.BAN, uuid, "Player_Name", "",
                "测试封禁", "admin", 0, System.currentTimeMillis() + 3_600_000, true, null));
        var health = new ServerHealth(15_000);
        health.sample(new ServerHealth.Sample(System.currentTimeMillis(), 0, 20, 20.0, 5.0, "Paper", List.of()));
        setField(QQAuthModule.class, module, "health", health);

        String status = module.groupMessage("group", "qq", "/账号状态").reply();

        assertTrue(status.contains("👤 **账号**：`Player_Name`"));
        assertTrue(status.contains("🔑 等待恢复验证"));
        assertTrue(status.contains("⛔ 已封禁（原因：测试封禁，剩余："));
        assertFalse(status.contains("剩余：永久"));
        assertTrue(status.contains("⚪ 离线"));
        assertFalse(status.contains(uuid.toString()));
    }

    @Test void serverQueryUsesConfiguredHeadingAndDoesNotExposeWorldUuid() throws Exception {
        enableImmediateTasks();
        module.config().set("integration.group-id", "group");
        module.config().set("messages.group.server-name", "Test_Server [联动]");
        module.applyMessages(module.config());
        var health = new ServerHealth(15_000);
        health.sample(new ServerHealth.Sample(System.currentTimeMillis(), 1, 20, 19.5, 40.0, "Paper 26.3",
                List.of(new ServerHealth.WorldState("extreme_world", "private-world-uuid", "NORMAL", 1))));
        setField(QQAuthModule.class, module, "health", health);

        var result = module.groupMessage("group", "qq", "/查询");
        String status = result.reply();

        assertTrue(status.startsWith("🌙 **Test\\_Server \\[联动\\]**\n\n**服务器状态**"));
        assertTrue(status.contains("👥 **玩家**：1 / 20"));
        assertTrue(status.contains("⚡ **TPS**：19.50"));
        assertTrue(status.contains("⏱ **MSPT**：40.00 ms"));
        assertFalse(status.contains("extreme_world"));
        assertFalse(status.contains("已加载"));
        assertTrue(status.contains("⚙ **版本**：`Paper 26.3`"));
        assertFalse(status.contains("private-world-uuid"));

        String payload = GroupProtocol.reply(result);
        var json = JsonParser.parseString(payload).getAsJsonObject();
        assertEquals("status_server", json.get("message_key").getAsString());
        var args = json.getAsJsonObject("message_args");
        assertEquals("Test_Server [联动]", args.get("server_name").getAsString());
        var details = args.getAsJsonObject("details");
        assertEquals("status_server_online", details.get("message_key").getAsString());
        var metrics = details.getAsJsonObject("message_args");
        assertEquals("19.50", metrics.getAsJsonObject("tps").getAsJsonObject("message_args").get("value").getAsString());
        assertEquals("status_duration", metrics.getAsJsonObject("uptime").get("message_key").getAsString());
        assertFalse(payload.contains("private-world-uuid"));
    }

    private void useBanService(BanService.Punishment punishment) {
        banService = proxy(BanService.class, (method, args) -> method.equals("activeBan") ? Optional.ofNullable(punishment) : null);
    }

    @Test void moderationRequiresAttestedAdministratorAndRejectsTextClaims() throws Exception {
        enableImmediateTasks();
        var service = new QQAuthModeration(module);
        var request = moderationRequest("mute", false, "denied");
        request.addProperty("target", "admin");
        request.addProperty("role", "owner");
        assertTrue(service.handle(request).get("reply").getAsString().contains("无权操作"));
        request.addProperty("actor_admin", "true");
        assertTrue(service.handle(request).get("reply").getAsString().contains("无权操作"));
    }

    @Test void trustedGroupAdministratorCanMuteByNameAndRetryDoesNotPunishTwice() throws Exception {
        enableImmediateTasks();
        registerBoundAccount();
        var calls = new ArrayList<Object[]>();
        banService = proxy(BanService.class, (method, args) -> {
            if (!method.equals("punish")) return Optional.empty();
            calls.add(args);
            return new BanService.Punishment(42, (BanService.Type) args[0], (UUID) args[1],
                    (String) args[2], null, (String) args[4], (String) args[5],
                    100, 100 + (Long) args[6], true, null);
        });
        var service = new QQAuthModeration(module);
        var request = moderationRequest("mute", true, "same-message");
        var first = service.handle(request);
        assertTrue(first.get("reply").getAsString().contains("已在服务器禁言"));
        assertFalse(first.get("reply").getAsString().contains("已同步"));
        for (int retry = 0; retry < 20; retry++) assertEquals(first, service.handle(request));
        assertEquals(1, calls.size());
        assertEquals(BanService.Type.MUTE, calls.getFirst()[0]);
        assertEquals(2_592_000_000L, calls.getFirst()[6]);
        assertFalse(first.get("reply").getAsString().contains("UUID"));
        request.addProperty("request_id", "next-message");
        assertTrue(service.handle(request).get("reply").getAsString().contains("已在服务器禁言"));
        assertEquals(2, calls.size());
    }

    @Test void boundServerAdministratorCanQueryAcrossGroupsWithoutBotAdminRole() throws Exception {
        enableImmediateTasks();
        UUID administrator = registerBoundAccount();
        setField(QQAuthModule.class, module, "serverAdministrators", Set.of(administrator));
        banService = proxy(BanService.class, (method, args) -> Optional.empty());
        var request = moderationRequest("lookup", false, "lookup-message");
        request.addProperty("sender_id", "qq");
        var result = new QQAuthModeration(module).handle(request);
        assertTrue(result.get("reply").getAsString().contains("玩家信息"));
        assertTrue(result.get("reply").getAsString().contains("`Player`"));
        assertFalse(result.get("reply").getAsString().contains(administrator.toString()));
        assertEquals("mod_lookup", result.get("message_key").getAsString());
        var row = result.getAsJsonObject("message_args").getAsJsonObject("players")
                .getAsJsonArray("items").get(0).getAsJsonObject();
        assertEquals("mod_lookup_row", row.get("message_key").getAsString());
        assertEquals("Player", row.getAsJsonObject("message_args").get("player").getAsString());
        assertEquals("Player", result.getAsJsonObject("data").get("player").getAsString());
        assertFalse(result.toString().contains(administrator.toString()));
    }

    @Test void moderationRejectsAmbiguousQqAndOfflineKickWithoutMutation() throws Exception {
        enableImmediateTasks();
        registerBoundAccount();
        module.bindings.repository().bind(new Binding(UUID.randomUUID(), "Second", "qq", "group", 1), 2);
        var request = moderationRequest("ban", true, "ambiguous");
        request.addProperty("target_type", "qq");
        request.addProperty("target", "qq");
        request.addProperty("group_id", "group");
        var moderation = new QQAuthModeration(module);
        assertTrue(moderation.handle(request).get("reply").getAsString().contains("多个账号"));
        banService = proxy(BanService.class, (method, args) -> {
            if (method.equals("punish")) fail("Offline kick must not create a punishment");
            return Optional.empty();
        });
        assertTrue(moderation.handle(moderationRequest("kick", true, "offline")).get("reply").getAsString().contains("离线"));
    }

    @Test void typedQqBanUsesVerifiedBindingGroupsAndDefaultsToPermanent() throws Exception {
        enableImmediateTasks();
        UUID target = registerBoundAccount();
        assertTrue(module.bindings.repository().bind(new Binding(UUID.randomUUID(), "OtherApp", "qq", "other-app", 1), 2));
        var calls = new ArrayList<Object[]>();
        banService = proxy(BanService.class, (method, args) -> {
            assertEquals("punish", method);
            calls.add(args);
            return new BanService.Punishment(42, BanService.Type.BAN, (UUID) args[1], (String) args[2],
                    null, (String) args[4], (String) args[5], 100, null, true, null);
        });
        var moderation = new QQAuthModeration(module);
        var request = moderationRequest("ban", true, "ban");
        request.addProperty("target_type", "qq");
        request.addProperty("target", "qq");
        request.remove("duration");
        var bindingGroups = new com.google.gson.JsonArray();
        request.add("binding_groups", bindingGroups);
        assertFalse(moderation.handle(request).has("data"));
        assertTrue(calls.isEmpty());

        bindingGroups.add("group");
        var result = moderation.handle(request);
        assertTrue(result.get("reply").getAsString().contains("永久"));
        assertEquals(0, result.getAsJsonObject("data").get("expires_at").getAsLong());
        assertEquals(BanService.Type.BAN, calls.getFirst()[0]);
        assertEquals(target, calls.getFirst()[1]);
        assertNull(calls.getFirst()[6]);
    }

    @Test void warningUsesScopedAuthorizationAndIncludesPersistedWarningCountAndOriginalBinding() throws Exception {
        enableImmediateTasks();
        UUID target = registerBoundAccount();
        setField(QQAuthModule.class, module, "serverAdministrators", Set.of(target));
        assertTrue(module.bindings.repository().bind(new Binding(UUID.randomUUID(), "OtherApp", "qq", "other-app", 1), 2));
        var records = new ArrayList<BanService.Punishment>();
        records.add(new BanService.Punishment(1, BanService.Type.WARN, target, "Player", null, "",
                "previous", 1, 2L, false, "staff"));
        records.add(new BanService.Punishment(2, BanService.Type.BAN, target, "Player", null, "",
                "previous", 1, 2L, false, "staff"));
        banService = proxy(BanService.class, (method, args) -> switch (method) {
            case "punish" -> {
                assertEquals(BanService.Type.WARN, args[0]);
                assertEquals(target, args[1]);
                assertNull(args[6]);
                var created = new BanService.Punishment(3, BanService.Type.WARN, target, "Player",
                        null, (String) args[4], (String) args[5], 100, null, true, null);
                records.add(created);
                yield created;
            }
            case "history" -> {
                assertEquals(target, args[0]);
                yield List.copyOf(records);
            }
            default -> fail("Unexpected " + method);
        });
        var request = moderationRequest("warn", false, "warn");
        request.addProperty("target_type", "qq");
        request.addProperty("target", "qq");
        request.addProperty("sender_id", "qq");
        var scopes = new com.google.gson.JsonArray();
        scopes.add("other-app");
        request.add("binding_groups", scopes);
        var moderation = new QQAuthModeration(module);
        assertTrue(moderation.handle(request).get("reply").getAsString().contains("无权操作"));
        scopes.set(0, new com.google.gson.JsonPrimitive("group"));

        var result = moderation.handle(request);
        assertEquals("applied", result.get("status").getAsString());
        var data = result.getAsJsonObject("data");
        assertEquals(2, data.get("warning_count").getAsLong());
        var binding = data.getAsJsonArray("bindings").get(0).getAsJsonObject();
        assertEquals("qq", binding.get("qq").getAsString());
        assertEquals("group", binding.get("group").getAsString());
        assertEquals(result, moderation.handle(request));
        assertEquals(3, records.size());

        request.addProperty("target", "never-bound");
        request.addProperty("request_id", "unbound");
        assertEquals("unbound", moderation.handle(request).get("status").getAsString());
        assertEquals(3, records.size());
    }

    @Test void mutePreflightRequiresAdministratorBeforeReturningBindings() throws Exception {
        enableImmediateTasks();
        UUID administrator = registerBoundAccount();
        setField(QQAuthModule.class, module, "serverAdministrators", Set.of(administrator));
        banService = proxy(BanService.class, (method, args) -> fail("Preflight called BanService." + method));
        var moderation = new QQAuthModeration(module);
        var request = mutePreflightRequest("mute", false, "preflight");
        request.addProperty("role", "owner");
        var forbidden = moderation.handle(request);
        assertEquals("forbidden", forbidden.get("status").getAsString());
        assertTrue(forbidden.get("reply").getAsString().contains("**"));
        assertFalse(forbidden.has("data"));

        request.addProperty("actor_admin", "true");
        assertEquals("forbidden", moderation.handle(request).get("status").getAsString());

        request.addProperty("actor_admin", false);
        request.addProperty("sender_id", "qq");
        assertEquals("authorized", moderation.handle(request).get("status").getAsString());
        assertEquals(0, auditCalls);
    }

    @Test void mutePreflightReturnsAllMatchingAccountsAndDistinguishesUnboundFromMissing() throws Exception {
        enableImmediateTasks();
        registerBoundAccount();
        assertTrue(module.bindings.repository().bind(new Binding(UUID.randomUUID(), "Second", "qq", "group", 1), 2));
        assertEquals(AuthService.Result.SUCCESS,
                module.auth.register(UUID.randomUUID(), "Unbound", "127.0.0.2", "valid-password"));
        banService = proxy(BanService.class, (method, args) -> fail("Preflight called BanService." + method));
        var moderation = new QQAuthModeration(module);
        var request = mutePreflightRequest("mute", true, "preflight");
        request.addProperty("target_type", "qq");
        request.addProperty("target", "qq");
        var match = moderation.handle(request);
        assertEquals("authorized", match.get("status").getAsString());
        var data = match.getAsJsonObject("data");
        assertEquals(module.msg("group.server-name"), data.get("server_name").getAsString());
        assertEquals(2_592_000_000L, data.get("duration_ms").getAsLong());
        var players = data.getAsJsonArray("players");
        assertEquals(2, players.size());
        Set<String> names = new HashSet<>();
        for (var element : players) {
            var row = element.getAsJsonObject();
            names.add(row.get("player").getAsString());
            assertEquals("qq", row.get("qq").getAsString());
            assertEquals("group", row.get("group").getAsString());
        }
        assertEquals(Set.of("Player", "Second"), names);

        request.addProperty("target", "no-binding");
        var missing = moderation.handle(request);
        assertEquals("authorized", missing.get("status").getAsString());
        assertTrue(missing.getAsJsonObject("data").getAsJsonArray("players").isEmpty());

        request.addProperty("target_type", "name");
        request.addProperty("target", "Unbound");
        var unbound = moderation.handle(request);
        assertEquals("authorized", unbound.get("status").getAsString());
        var unboundPlayers = unbound.getAsJsonObject("data").getAsJsonArray("players");
        assertEquals(1, unboundPlayers.size());
        var row = unboundPlayers.get(0).getAsJsonObject();
        assertEquals("Unbound", row.get("player").getAsString());
        assertEquals("", row.get("qq").getAsString());
        assertEquals("", row.get("group").getAsString());
    }

    @Test void mutePreflightValidatesScopeAndDurationAndRequiresAvailablePunishmentService() throws Exception {
        enableImmediateTasks();
        registerBoundAccount();
        var moderation = new QQAuthModeration(module);
        var request = mutePreflightRequest("mute", true, "preflight");
        assertEquals("service_unavailable", moderation.handle(request).get("status").getAsString());

        banService = proxy(BanService.class, (method, args) -> fail("Preflight called BanService." + method));
        request.addProperty("mute_action", "ban");
        assertEquals("invalid_request", moderation.handle(request).get("status").getAsString());
        request.addProperty("mute_action", "mute");
        for (String duration : List.of("", "0s", "10", "99999999999999999999y")) {
            request.addProperty("duration", duration);
            assertEquals("invalid_duration", moderation.handle(request).get("status").getAsString(), duration);
        }
        request.addProperty("duration", "perm");
        var permanent = moderation.handle(request);
        assertEquals("authorized", permanent.get("status").getAsString());
        assertEquals(0, permanent.getAsJsonObject("data").get("duration_ms").getAsLong());

        request.addProperty("mute_action", "unmute");
        request.remove("duration");
        var unmute = moderation.handle(request);
        assertEquals("authorized", unmute.get("status").getAsString());
        assertEquals(0, unmute.getAsJsonObject("data").get("duration_ms").getAsLong());
    }

    @Test void mutePreflightHasSeparateRateLimitAndDoesNotConsumeMutationRequestId() throws Exception {
        enableImmediateTasks();
        UUID target = registerBoundAccount();
        var punishments = new ArrayList<Object[]>();
        banService = proxy(BanService.class, (method, args) -> {
            assertEquals("punish", method);
            punishments.add(args);
            return new BanService.Punishment(42, BanService.Type.MUTE, target, "Player", null,
                    (String) args[4], (String) args[5], 100, 100 + (Long) args[6], true, null);
        });
        var moderation = new QQAuthModeration(module);
        var preflight = mutePreflightRequest("mute", true, "same-message");
        for (int attempt = 0; attempt < 10; attempt++)
            assertEquals("authorized", moderation.handle(preflight).get("status").getAsString());
        assertEquals("rate_limited", moderation.handle(preflight).get("status").getAsString());
        assertTrue(punishments.isEmpty());
        assertEquals(0, auditCalls);

        var mutation = moderationRequest("mute", true, "same-message");
        var result = moderation.handle(mutation);
        assertEquals("42", result.getAsJsonObject("data").get("id").getAsString());
        assertEquals(result, moderation.handle(mutation));
        assertEquals(1, punishments.size());
        assertEquals(target, punishments.getFirst()[1]);
        assertEquals(1, auditCalls);
        assertEquals("rate_limited", moderation.handle(preflight).get("status").getAsString());
    }

    @Test void durationSupportsRequestedUnitsAndRejectsOverflowOrPartialMatches() {
        assertEquals(1_000L, QQAuthModeration.duration("1s"));
        assertEquals(60_000L, QQAuthModeration.duration("1m"));
        assertEquals(86_400_000L, QQAuthModeration.duration("1d"));
        assertEquals(604_800_000L, QQAuthModeration.duration("1w"));
        assertEquals(2_592_000_000L, QQAuthModeration.duration("1month"));
        assertEquals(31_536_000_000L, QQAuthModeration.duration("1y"));
        assertNull(QQAuthModeration.duration("perm"));
        for (String invalid : List.of("0s", "-1m", "1mgarbage", "10", "99999999999999999999y", "9999999999999999y"))
            assertThrows(IllegalArgumentException.class, () -> QQAuthModeration.duration(invalid));
    }

    @Test void adminNotificationsSurviveReopeningAndOnlyAcknowledgedIdsAreRemoved() throws Exception {
        var outbox = new com.lunarboreal.qqauth.bridge.AdminOutbox(database);
        outbox.initialize();
        var data = new com.google.gson.JsonObject();
        data.addProperty("player", "Player");
        String first = outbox.publish("report_created", data);
        String second = outbox.publish("report_closed", data);
        var reopened = new com.lunarboreal.qqauth.bridge.AdminOutbox(database);
        reopened.initialize();
        assertEquals(2, reopened.pending().size());
        reopened.acknowledge(List.of(first));
        assertEquals(List.of(second), reopened.pending().stream().map(row -> row.get("id").getAsString()).toList());
        reopened.acknowledge(List.of(first));
        assertEquals(1, reopened.pending().size());
        assertThrows(IllegalArgumentException.class, () -> reopened.acknowledge(List.of(second, "invalid")));
        assertEquals(1, reopened.pending().size());
    }

    @Test void monitorKeepsMuteEventsAndBindingsWhilePunishmentStateIsUnavailable() throws Exception {
        enableImmediateTasks();
        module.bindings.repository().bind(new Binding(uuid, "Player", "qq", "group", 1), 1);
        setField(QQAuthModule.class, module, "health", new ServerHealth(15_000));
        var monitor = QQAuthModule.class.getDeclaredMethod("monitorRequest", com.google.gson.JsonObject.class);
        monitor.setAccessible(true);
        var request = new com.google.gson.JsonObject();

        var outbox = new com.lunarboreal.qqauth.bridge.AdminOutbox(database);
        outbox.initialize();
        setField(QQAuthModule.class, module, "adminOutbox", outbox);
        var event = new com.google.gson.JsonObject();
        event.addProperty("action", "MUTE");
        event.addProperty("id", "42");
        event.addProperty("target", uuid.toString());
        String eventId = outbox.publish("punishment", event);

        var unavailable = com.google.gson.JsonParser.parseString((String) monitor.invoke(module, request)).getAsJsonObject();
        assertFalse(unavailable.get("mute_state_available").getAsBoolean());
        assertEquals(0, unavailable.getAsJsonArray("active_mutes").size());
        assertEquals(eventId, unavailable.getAsJsonArray("events").get(0).getAsJsonObject().get("id").getAsString());

        banService = proxy(BanService.class, (method, args) -> method.equals("activeMute") ? Optional.of(
                new BanService.Punishment(42, BanService.Type.MUTE, uuid, "Player", null,
                        "Spam", "Admin", 1, null, true, null)) : null);
        var loaded = com.google.gson.JsonParser.parseString((String) monitor.invoke(module, request)).getAsJsonObject();
        assertTrue(loaded.get("mute_state_available").getAsBoolean());
        var data = loaded.getAsJsonArray("events").get(0).getAsJsonObject().getAsJsonObject("data");
        var mute = loaded.getAsJsonArray("active_mutes").get(0).getAsJsonObject();
        assertEquals("42", mute.get("id").getAsString());
        assertEquals(mute.getAsJsonArray("bindings"), data.getAsJsonArray("bindings"));
        assertEquals("qq", mute.getAsJsonArray("bindings").get(0).getAsJsonObject().get("qq").getAsString());
        assertEquals("group", mute.getAsJsonArray("bindings").get(0).getAsJsonObject().get("group").getAsString());
        assertFalse(data.has("target"));
    }

    private static com.google.gson.JsonObject moderationRequest(String action, boolean administrator, String id) {
        var request = new com.google.gson.JsonObject();
        request.addProperty("group_id", "another-group");
        request.addProperty("sender_id", "moderator");
        request.addProperty("platform_id", "bot");
        request.addProperty("request_id", id);
        request.addProperty("actor_admin", administrator);
        request.addProperty("action", action);
        request.addProperty("target_type", "name");
        request.addProperty("target", "Player");
        request.addProperty("duration", "1month");
        request.addProperty("reason", "测试理由");
        return request;
    }

    private static com.google.gson.JsonObject mutePreflightRequest(String action, boolean administrator, String id) {
        var request = moderationRequest("resolve_mute", administrator, id);
        request.addProperty("mute_action", action);
        return request;
    }

    private PlayerLoginEvent checkedLogin() {
        PlayerLoginEvent event = login();
        listener.login(event);
        return event;
    }

    private PlayerLoginEvent login() {
        return new PlayerLoginEvent(player, "localhost", InetAddress.getLoopbackAddress());
    }

    private void useNameBasedIdentity() throws Exception {
        setField(QQAuthModule.class, module, "nameBasedIdentity", true);
        SqlAccountRepository accounts = new SqlAccountRepository(database);
        accounts.initialize();
        module.auth = new AuthService(accounts, module.policy(), true);
    }

    private UUID registerBoundAccount() throws Exception {
        UUID previous = UUID.randomUUID();
        assertEquals(AuthService.Result.SUCCESS,
                module.auth.register(previous, "Player", module.ip(player), "valid-password"));
        module.bindings.repository().bind(new Binding(previous, "Player", "qq", "group", 1), 1);
        module.bound.add(previous);
        return previous;
    }

    private AsyncPlayerPreLoginEvent prelogin(String name) {
        PlayerProfile profile = proxy(PlayerProfile.class, (method, args) -> switch (method) {
            case "getName" -> name;
            case "getId", "getUniqueId" -> uuid;
            default -> null;
        });
        return new AsyncPlayerPreLoginEvent(name, InetAddress.getLoopbackAddress(), uuid, false, profile);
    }

    private void enableImmediateTasks() throws Exception {
        var task = proxy(BukkitTask.class, (method, args) -> null);
        var scheduler = proxy(BukkitScheduler.class, (method, args) -> {
            if (method.equals("runTask")) {
                ((Runnable) args[1]).run();
                return task;
            }
            return null;
        });
        setField(Bukkit.class, null, "server", proxy(Server.class, (method, args) -> switch (method) {
            case "getScheduler" -> scheduler;
            case "getPlayer" -> uuid.equals(args[0]) ? player : null;
            case "getOnlinePlayers" -> List.of(player);
            default -> null;
        }));
        var plugin = proxy(Plugin.class, (method, args) -> null);
        var audit = proxy(AuditLog.class, (method, args) -> {
            if (method.equals("log")) auditCalls++;
            return null;
        });
        var services = proxy(com.lunarboreal.api.service.ServiceRegistry.class, (method, args) ->
                method.equals("get") ? Optional.ofNullable(args[0] == BanService.class ? banService : null) : null);
        LC.setInstance(proxy(LunarBorealAPI.class, (method, args) -> switch (method) {
            case "plugin" -> plugin;
            case "audit" -> audit;
            case "services" -> services;
            default -> null;
        }));
        immediateWorkers = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(10)) {
            @Override public void execute(Runnable work) { work.run(); }
        };
        setField(QQAuthModule.class, module, "workers", immediateWorkers);
        DailyBindingReminders reminders = new DailyBindingReminders(database);
        reminders.initialize();
        setField(QQAuthModule.class, module, "reminders", reminders);
        module.active = true;
    }

    private static void setField(Class<?> owner, Object target, String name, Object value) throws Exception {
        var field = owner.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private interface Answer { Object value(String method, Object[] args); }
    @SuppressWarnings("unchecked") private static <T> T proxy(Class<T> type, Answer answer) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (object, method, args) -> {
            if (method.getName().equals("equals")) return object == args[0];
            if (method.getName().equals("hashCode")) return System.identityHashCode(object);
            Object value = answer.value(method.getName(), args);
            if (value != null || !method.getReturnType().isPrimitive()) return value;
            if (method.getReturnType() == boolean.class) return false;
            if (method.getReturnType() == void.class) return null;
            if (method.getReturnType() == long.class) return 0L;
            if (method.getReturnType() == float.class) return 0f;
            if (method.getReturnType() == double.class) return 0d;
            return 0;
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
            if (current.get() != null) return work.apply(current.get());
            try (var connection = connection()) {
                connection.setAutoCommit(false);
                current.set(connection);
                try { T result = work.apply(connection); connection.commit(); return result; }
                catch (SQLException | RuntimeException ex) { connection.rollback(); throw ex; }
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
            catch (SQLException ex) { return CompletableFuture.failedFuture(ex); }
        }
        public CompletableFuture<Integer> updateAsync(String sql, Object... params) { return async(db -> db.update(sql, params)); }
        public <T> CompletableFuture<List<T>> queryAsync(String sql, RowMapper<T> mapper, Object... params) {
            return async(db -> db.query(sql, mapper, params));
        }
    }
}
