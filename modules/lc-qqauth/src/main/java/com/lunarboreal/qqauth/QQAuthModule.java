package com.lunarboreal.qqauth;

import com.lunarboreal.api.module.LcModule;
import com.lunarboreal.api.service.AdminNotificationService;
import com.lunarboreal.api.service.BanService;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.lunarboreal.qqauth.auth.*;
import com.lunarboreal.qqauth.binding.*;
import com.lunarboreal.qqauth.bridge.*;
import com.lunarboreal.qqauth.safety.AccountSafety;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.permissions.PermissionDefault;

import java.net.URI;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import java.util.concurrent.*;

import static com.lunarboreal.qqauth.bridge.GroupReply.template;

/** Owns lifecycle, bounded authentication workers and both QQ transports. */
public final class QQAuthModule extends LcModule {
    private volatile Messages messages = new Messages();
    String msg(String key, Object... args) { return messages.text(key, args); }
    String formattedMsg(String key, Object... args) { return messages.formatted(key, args); }
    String plainMsg(String key, Object... args) { return Messages.plain(messages.formatted(key, args)); }
    net.kyori.adventure.text.Component componentMsg(String key, Object... args) { return Messages.render(messages.formatted(key, args)); }
    void applyMessages(org.bukkit.configuration.file.YamlConfiguration configuration) { messages = new Messages(configuration); }
    String authStatus(AuthService.Result result) { return plainMsg("status.auth." + result.name()); }
    String bindingStatus(BindingService.Status status) { return plainMsg("status.binding." + status.name()); }
    net.kyori.adventure.text.Component authStatusComponent(AuthService.Result result) { return componentMsg("status.auth." + result.name()); }
    net.kyori.adventure.text.Component bindingStatusComponent(BindingService.Status status) { return componentMsg("status.binding." + status.name()); }
    volatile AuthService auth;
    volatile BindingService bindings;
    volatile AccountSafety safety;
    private volatile ServerHealth health;
    private volatile AdminOutbox adminOutbox;
    private volatile QQAuthModeration moderation;
    private volatile Set<UUID> serverAdministrators = Set.of();
    Set<UUID> serverAdministrators() { return serverAdministrators; }
    boolean admitModeration(String key) { return admitGroup("moderation:" + key); }
    private volatile DailyBindingReminders reminders;
    volatile boolean ready;
    volatile boolean active;
    private volatile boolean nameBasedIdentity;
    private ThreadPoolExecutor workers;
    private AutoCloseable transport;
    private volatile long epoch;
    private final LinkedHashMap<String, long[]> groupAttempts = new LinkedHashMap<>();
    private synchronized boolean admitGroup(String sender) {
        long now = System.currentTimeMillis();
        groupAttempts.values().removeIf(v -> v[1] <= now);
        long[] budget = groupAttempts.get(sender);
        if (budget == null) {
            if (groupAttempts.size() >= 10000) return false;
            budget = new long[]{0, now + 300000}; groupAttempts.put(sender, budget);
        }
        return ++budget[0] <= 10;
    }
    final Set<UUID> busy = ConcurrentHashMap.newKeySet();
    final Map<UUID, Long> joined = new ConcurrentHashMap<>();
    final Map<UUID, Player> granted = new ConcurrentHashMap<>();
    final Map<UUID, Player> connections = new ConcurrentHashMap<>();
    final AuthDialog dialogs = new AuthDialog(this);
    private final Map<UUID, Long> authenticationEpochs = new ConcurrentHashMap<>();
    final Set<UUID> bound = ConcurrentHashMap.newKeySet();
    final Map<UUID, LocalDate> reminderDays = new ConcurrentHashMap<>();
    private final Set<UUID> pendingReminders = ConcurrentHashMap.newKeySet();
    final MovementFreeze movement = new MovementFreeze();

    @Override public void onEnable() {
        applyMessages(config());
        if (Bukkit.getPluginManager().getPlugin("AuthMe") != null)
            throw new IllegalStateException(msg("lifecycle.authme-conflict"));
        if (!config().getBoolean("auth.enabled", true))
            throw new IllegalStateException(msg("lifecycle.auth-required"));
        validateConfig();
        health = new ServerHealth(config().getLong("monitor.stale-seconds", 15) * 1000);
        active = true;
        long current = ++epoch;
        workers = new ThreadPoolExecutor(2, 2, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(128), r -> { Thread t = new Thread(r, "QQAuth-Worker"); t.setDaemon(true); return t; },
                new ThreadPoolExecutor.AbortPolicy());
        registerPermission("qqauth.admin", PermissionDefault.OP, msg("permission.admin"));
        registerListener(new AuthListener(this));
        AuthCommands.register(this);
        QQAuthWeb.register(this);
        for (Player p : Bukkit.getOnlinePlayers()) {
            joined.put(p.getUniqueId(), System.currentTimeMillis());
            p.kick(componentMsg("kick.loading"));
        }
        submit(() -> {
            try {
                SqlAccountRepository accounts = new SqlAccountRepository(api().database());
                accounts.initialize();
                AuthService nextAuth = new AuthService(accounts, policy(), nameBasedIdentity);
                BindingRepository repo = new BindingRepository(api().database());
                repo.initialize();
                repo.all().forEach(binding -> bound.add(binding.uuid()));
                DailyBindingReminders nextReminders = new DailyBindingReminders(api().database());
                nextReminders.initialize();
                BindingService nextBindings = new BindingService(repo, this::bindingSettings,
                        (name, generation, prepared) -> nextAuth.setPassword(name, generation, prepared) == AuthService.Result.SUCCESS);
                AccountSafety nextSafety = new AccountSafety(api().database(), nextBindings,
                        Duration.ofSeconds(config().getLong("safety.recovery-ttl-seconds", 300)),
                        config().getInt("safety.recovery-max-attempts", 5));
                nextSafety.initialize();
                AdminOutbox nextOutbox = new AdminOutbox(api().database());
                nextOutbox.initialize();
                synchronized (this) {
                    if (!active || current != epoch) return;
                    auth = nextAuth;
                    bindings = nextBindings;
                    safety = nextSafety;
                    reminders = nextReminders;
                    adminOutbox = nextOutbox;
                    moderation = new QQAuthModeration(this);
                    api().services().register(AdminNotificationService.class, (type, data) -> {
                        // Publishers include main-thread commands; persistence uses the database executor.
                        JsonObject payload = new Gson().toJsonTree(data).getAsJsonObject();
                        api().database().async(database -> nextOutbox.publish(type, payload)).whenComplete((id, failure) -> {
                            if (failure != null) logger().log(java.util.logging.Level.SEVERE, "管理组通知无法保存", failure);
                        });
                    }, this);
                    startTransport();
                    ready = true;
                }
                logger().info("QQAuth 数据加载完成；QQ 验证" + (bindingRequired() ? "为必选。" : "为可选。"));
            } catch (Exception ex) {
                logger().log(java.util.logging.Level.SEVERE, "QQAuth 加载失败，保持拒绝登录，请检查配置/数据库后重新加载模块。", ex);
            }
        });
        // Reconcile worker-driven invalidations on the main thread, without retaining past connections.
        runTaskTimer(() -> {
            for (Player p : Bukkit.getOnlinePlayers()) movement.update(p, !authenticated(p));
        }, 1, 1);
        runTaskTimer(() -> {
            if (!ready) return;
            long now = System.currentTimeMillis();
            for (Player p : Bukkit.getOnlinePlayers()) {
                UUID id = p.getUniqueId();
                if (!authenticated(p)) {
                    long start = joined.computeIfAbsent(id, k -> now);
                    if (now - start > 120_000) { p.kick(componentMsg("kick.timeout")); continue; }
                    p.sendActionBar(componentMsg(auth.account(p.getName()).isPresent() ? "reminder.login" : "reminder.register", "player", p.getName()));
                } else remindBinding(p);
            }
        }, 100, 100);
        runAsyncTimer(() -> { if (ready) bindings.sweepExpired(); }, 1200, 1200);
        runTaskTimer(this::sampleHealth, 1, 20);
    }

    private void validateConfig() {
        policy(); bindingSettings();
        reminderZone();
        long recoveryTtl = config().getLong("safety.recovery-ttl-seconds", 300);
        int recoveryAttempts = config().getInt("safety.recovery-max-attempts", 5);
        if (recoveryTtl < 1 || recoveryTtl > 3600 || recoveryAttempts < 1 || recoveryAttempts > 20
                || config().getLong("monitor.stale-seconds", 15) < 1)
            throw new IllegalArgumentException("账号恢复或监控策略无效");
        String identityMode = config().getString("auth.identity-mode", "auto").toLowerCase(Locale.ROOT);
        if (!Set.of("auto", "uuid", "name").contains(identityMode)) throw new IllegalArgumentException("auth.identity-mode 无效");
        nameBasedIdentity = identityMode.equals("name") || identityMode.equals("auto") && !Bukkit.getOnlineMode();
        String mode = config().getString("integration.mode", "astrbot");
        if (!Set.of("astrbot", "onebot", "disabled").contains(mode)) throw new IllegalArgumentException("integration.mode 无效");
        if (mode.equals("astrbot")) {
            String token = config().getString("integration.astrbot.token", "");
            if (token.equals("CHANGE_THIS_LONG_RANDOM_TOKEN") || token.isBlank()) {
                byte[] secret = new byte[32]; new java.security.SecureRandom().nextBytes(secret);
                config().set("integration.astrbot.token", Base64.getUrlEncoder().withoutPadding().encodeToString(secret)); saveConfig();
                logger().info("已生成 QQAuth 桥接 token，请从模块 config.yml 配置到 AstrBot；不要公开该文件。");
            }
        }
    }

    boolean bindingRequired() { return config().getBoolean("binding.required", true); }

    boolean nameBasedIdentity() { return nameBasedIdentity; }

    boolean bindingAllowed(UUID uuid) { return !bindingRequired() || bound.contains(uuid); }

    boolean canEnter(UUID uuid, String name) {
        return !safetyBlocked(uuid, name) && (bindingAllowed(uuid) || nameBasedIdentity && auth.account(name)
                .filter(account -> !account.locked() && bound.contains(account.uuid())).isPresent());
    }

    boolean safetyBlocked(UUID uuid, String name) { return safety != null && safety.blocked(uuid, name); }
    long authenticationEpoch(UUID uuid) { return authenticationEpochs.getOrDefault(uuid, 0L); }

    net.kyori.adventure.text.Component safetyLoginMessage(UUID uuid, String name) throws Exception {
        if (safety == null) return null;
        var entry = safety.entry(uuid, name).orElse(null);
        if (entry == null) return null;
        if (entry.state() == AccountSafety.State.FROZEN) return componentMsg("login.frozen");
        var code = safety.issueCode(uuid, name);
        return code.isPresent() ? componentMsg("login.recovery-required", "code", code.get().value(),
                "ttl", Math.max(1, (code.get().expiresAt() - System.currentTimeMillis()) / 1000))
                : componentMsg("login.recovery-throttled");
    }

    private void sampleHealth() {
        if (!active) return;
        Double tps = null, mspt = null;
        try {
            double[] values = Bukkit.getServer().getTPS();
            if (values.length > 0) tps = Math.min(20, values[0]);
            mspt = Bukkit.getServer().getAverageTickTime();
        } catch (RuntimeException | LinkageError ignored) { }
        health.sample(new ServerHealth.Sample(System.currentTimeMillis(), Bukkit.getOnlinePlayers().size(),
                Bukkit.getMaxPlayers(), tps, mspt, Bukkit.getVersion(), Bukkit.getWorlds().stream()
                .map(world -> new ServerHealth.WorldState(world.getName(), world.getUID().toString(),
                        world.getEnvironment().name(), world.getPlayers().size())).toList()));
        Set<UUID> administrators = new HashSet<>();
        Bukkit.getOperators().forEach(player -> administrators.add(player.getUniqueId()));
        Bukkit.getOnlinePlayers().stream().filter(player -> player.hasPermission("qqauth.admin"))
                .forEach(player -> administrators.add(player.getUniqueId()));
        serverAdministrators = Set.copyOf(administrators);
    }

    ZoneId reminderZone() {
        String timezone = config().getString("binding.reminder.timezone", "").trim();
        return timezone.isEmpty() ? ZoneId.systemDefault() : ZoneId.of(timezone);
    }

    boolean needsBindingReminder(Player player) {
        return !bindingRequired() && config().getBoolean("binding.reminder.enabled", true)
                && authenticated(player) && !bound.contains(player.getUniqueId());
    }

    void remindBinding(Player player) {
        if (!needsBindingReminder(player) || reminders == null) return;
        UUID uuid = player.getUniqueId();
        LocalDate today = LocalDate.now(reminderZone());
        if (today.equals(reminderDays.get(uuid)) || !pendingReminders.add(uuid)) return;
        String name = player.getName();
        if (!submit(() -> {
            try {
                if (!ready || bound.contains(uuid)) return;
                var code = bindings.issueBind(uuid, name);
                boolean due = reminders.claim(uuid, today);
                reminderDays.put(uuid, today);
                if (due) sync(() -> {
                    if (connections.get(uuid) == player && player.isOnline() && needsBindingReminder(player))
                        player.sendMessage(componentMsg("reminder.binding", "player", name, "code", code.code(),
                                "group", config().getString("integration.group-id", ""),
                                "ttl", bindingSettings().bindTtl().toSeconds()));
                });
            } catch (Exception ex) {
                logger().warning("QQ 绑定提醒未完成：" + ex.getClass().getSimpleName());
            } finally { pendingReminders.remove(uuid); }
        })) pendingReminders.remove(uuid);
    }

    AuthPolicy policy() {
        return new AuthPolicy(config().getInt("auth.bcrypt-cost", 12), config().getInt("auth.min-password-length", 10),
                config().getInt("auth.max-password-length", 64), config().getInt("auth.max-accounts-per-ip", 3),
                config().getInt("auth.max-attempts", 8), Duration.ofSeconds(config().getLong("auth.attempt-window-seconds", 300)),
                config().getInt("auth.max-attempt-entries", 20000), config().getBoolean("auth.sessions.enabled", false),
                Duration.ofSeconds(config().getLong("auth.sessions.ttl-seconds", 86400)), config().getInt("auth.sessions.max-sessions", 100000));
    }

    BindingSettings bindingSettings() {
        Map<String, Integer> quotas = new HashMap<>();
        var section = config().getConfigurationSection("binding.per-qq-limits");
        if (section != null) for (String key : section.getKeys(false)) quotas.put(key, section.getInt(key));
        return new BindingSettings(config().getInt("binding.code-length", 6),
                Duration.ofSeconds(config().getLong("binding.bind-ttl-seconds", 600)),
                Duration.ofSeconds(config().getLong("binding.unbind-ttl-seconds", 600)),
                Duration.ofSeconds(config().getLong("binding.reset-ttl-seconds", 300)),
                config().getInt("binding.max-pending-codes", 10000), config().getInt("binding.max-per-qq", 1), quotas);
    }

    private void startTransport() throws Exception {
        String mode = config().getString("integration.mode", "astrbot");
        if (mode.equals("astrbot")) {
            var server = new AstrBotHttpServer(logger(), new AstrBotSettings(
                    config().getString("integration.astrbot.bind-address", "127.0.0.1"),
                    config().getInt("integration.astrbot.port", 12312), config().getString("integration.astrbot.token")), this::groupMessage,
                    this::monitorRequest, this::moderationRequest);
            server.start(); transport = server;
        } else if (mode.equals("onebot")) {
            var client = new OneBotClient(logger(), new OneBotSettings(URI.create(config().getString("integration.onebot.endpoint")),
                    config().getString("integration.onebot.token", ""), Duration.ofSeconds(config().getLong("integration.onebot.reconnect-seconds", 5))), this::groupMessage);
            client.start(); transport = client;
        }
        if (config().getString("integration.group-id", "").contains("REPLACE_"))
            logger().warning("尚未配置 integration.group-id，群验证将被拒绝。设置正确群 ID 后重新加载模块。");
    }

    private String moderationRequest(JsonObject payload) {
        if (!active || !ready || moderation == null)
            return QQAuthModeration.reply(template("mod_not_ready", "⚠ **服务器正在加载**\n请稍后重试。")).toString();
        try {
            return work(() -> moderation.handle(payload)).toString();
        } catch (IllegalArgumentException invalid) {
            throw invalid;
        } catch (Exception failure) {
            logger().log(java.util.logging.Level.WARNING, "群管理操作未完成", failure);
            return QQAuthModeration.reply(template("mod_failed", "⚠ **操作未完成**\n请查询玩家状态后再重试。")).toString();
        }
    }

    private String monitorRequest(JsonObject request) {
        JsonObject snapshot = health.snapshot();
        if (!ready || adminOutbox == null) {
            snapshot.add("events", new JsonArray());
            snapshot.add("active_mutes", new JsonArray());
            return snapshot.toString();
        }
        try {
            if (request.has("ack_ids")) {
                if (!request.get("ack_ids").isJsonArray()) throw new IllegalArgumentException("Invalid acknowledgments");
                List<String> ids = new ArrayList<>();
                for (var id : request.getAsJsonArray("ack_ids")) {
                    if (!id.isJsonPrimitive() || !id.getAsJsonPrimitive().isString())
                        throw new IllegalArgumentException("Invalid acknowledgment");
                    ids.add(id.getAsString());
                }
                adminOutbox.acknowledge(ids);
            }
            List<Binding> allBindings = bindings.repository().all();
            JsonArray events = new JsonArray();
            for (JsonObject event : adminOutbox.pending()) {
                JsonObject data = event.getAsJsonObject("data");
                data.addProperty("server_name", msg("group.server-name"));
                JsonArray routes = new JsonArray();
                String target = data.has("target") && !data.get("target").isJsonNull() ? data.get("target").getAsString() : "";
                for (Binding binding : allBindings) if (binding.uuid().toString().equals(target)) routes.add(bindingRoute(binding));
                data.remove("target");
                data.add("bindings", routes);
                events.add(event);
            }
            snapshot.add("events", events);
            JsonArray activeMutes = new JsonArray();
            var bans = api().services().get(BanService.class);
            if (bans.isPresent()) {
                Set<UUID> seen = new HashSet<>();
                for (Binding binding : allBindings) if (seen.add(binding.uuid())) {
                    var mute = bans.get().activeMute(binding.uuid()).filter(punishment -> !punishment.isExpired());
                    if (mute.isEmpty()) continue;
                    JsonObject item = new JsonObject();
                    item.addProperty("id", Long.toString(mute.get().id()));
                    item.addProperty("player", binding.playerName());
                    item.addProperty("expires_at", mute.get().expiresAt() == null ? 0 : mute.get().expiresAt());
                    JsonArray routes = new JsonArray();
                    for (Binding route : allBindings) if (route.uuid().equals(binding.uuid())) routes.add(bindingRoute(route));
                    item.add("bindings", routes);
                    activeMutes.add(item);
                }
            }
            snapshot.add("active_mutes", activeMutes);
            snapshot.addProperty("mute_state_available", bans.isPresent());
            return snapshot.toString();
        } catch (IllegalArgumentException invalid) {
            throw invalid;
        } catch (Exception failure) {
            throw new IllegalStateException("Cannot read admin notifications", failure);
        }
    }

    private static JsonObject bindingRoute(Binding binding) {
        JsonObject route = new JsonObject();
        route.addProperty("qq", binding.qq());
        route.addProperty("group", binding.group());
        return route;
    }

    GroupResult groupMessage(String group, String sender, String message) {
        if (!active || !ready) return GroupResult.reply(template("auth_not_ready", msg("group.not-ready")));
        String[] args = message.strip().split("\\s+");
        String command = args[0].replaceFirst("^/", "");
        String expected = config().getString("integration.group-id", "");
        if (!command.equals("查询") && (expected.isBlank() || expected.contains("REPLACE_")
                || (!expected.equals("*") && !expected.equals(group)))) return GroupResult.ignored();
        if (!Set.of("验证", "解绑", "改密", "账号状态", "紧急冻结", "解除冻结", "恢复", "查询").contains(command)) return GroupResult.ignored();
        if (!admitGroup(group + ":" + sender + ":" + command))
            return GroupResult.reply(template("auth_rate_limited", msg("group.rate-limited")));
        if (Set.of("账号状态", "紧急冻结", "解除冻结", "查询").contains(command)) {
            if (args.length != 1) return GroupResult.reply(template("auth_simple_usage", "格式：/" + command, "command", command));
            try { return safetyCommand(group, sender, command); }
            catch (Exception ex) {
                logger().warning("账号状态操作未完成：" + ex.getClass().getSimpleName());
                return groupUnavailable();
            }
        }
        if (command.equals("恢复")) {
            if (args.length != 2 || !args[1].matches("[0-9]{8}"))
                return GroupResult.reply(template("auth_recovery_usage", "格式：/恢复 <8位验证码>；请使用绑定 QQ 在原验证群提交。"));
            try {
                var owned = bindings.repository().findAllByQq(group, sender);
                var result = safety.recover(group, sender, args[1]);
                if (result == AccountSafety.Recovery.SUCCESS) {
                    for (var binding : owned) revokeAuthentication(binding.uuid());
                    audit("QQ:" + sender, "qq-recover", String.join(",", owned.stream().map(Binding::playerName).toList()));
                }
                return GroupResult.reply(switch (result) {
                    case SUCCESS -> template("auth_recovery_success", "账号恢复验证完成，请重新连接游戏并使用密码登录。");
                    case NOT_BOUND -> noGroupBinding();
                    case TOO_MANY_ATTEMPTS -> template("auth_recovery_limit", "恢复码错误次数已达上限，请等待当前验证码过期，再连接游戏获取新码。");
                    case INVALID_CODE -> template("auth_recovery_invalid", "恢复码无效或已过期，请连接游戏获取验证码，并使用绑定 QQ 在原验证群提交。");
                });
            } catch (Exception ex) { return groupUnavailable(); }
        }
        if (args.length != 2 || !args[1].matches("[0-9]{6,8}"))
            return GroupResult.reply(template("auth_code_usage", msg("group.usage", "command", command), "command", command));
        try {
            BindingService.Result result = switch (command) {
                case "验证" -> bindings.redeemBind(args[1], group, sender);
                case "解绑" -> bindings.redeemUnbind(args[1], group, sender);
                default -> bindings.redeemReset(args[1], group, sender);
            };
            if (result.status() == BindingService.Status.SUCCESS) {
                if (command.equals("验证")) {
                    if (result.previousUuid() != null) {
                        bound.remove(result.previousUuid());
                        granted.remove(result.previousUuid());
                        kick(result.previousUuid(), msg("kick.qq-completed"));
                    }
                    bound.add(result.binding().uuid());
                    sync(() -> {
                        Player player = Bukkit.getPlayer(result.binding().uuid());
                        if (player != null) player.sendMessage(componentMsg("command.bind-completed"));
                    });
                }
                if (command.equals("解绑")) bound.remove(result.binding().uuid());
                if (!command.equals("验证")) kick(result.binding().uuid(), msg("kick.qq-completed"));
                audit("QQ:" + sender, "qq-" + command, result.binding().playerName());
                boolean continuePlaying = command.equals("验证") && !bindingRequired() && result.previousUuid() == null;
                String fallback = msg(continuePlaying ? "group.bind-success" : "group.success",
                        "command", command, "player", result.binding().playerName());
                return GroupResult.reply(template(continuePlaying ? "auth_bind_success" : "auth_code_success", fallback,
                        "command", command, "player", result.binding().playerName()));
            }
            String bindingStatus = bindingStatus(result.status());
            var reason = template("auth_binding_reason_" + result.status().name().toLowerCase(Locale.ROOT), bindingStatus);
            return GroupResult.reply(template("auth_binding_failed", msg("group.failed", "status", bindingStatus),
                    "status", reason));
        } catch (Exception ex) {
            logger().log(java.util.logging.Level.WARNING, "QQ 验证处理失败", ex);
            return groupUnavailable();
        }
    }

    private GroupResult groupUnavailable() {
        return GroupResult.reply(template("auth_unavailable", msg("group.unavailable")));
    }

    private static GroupReply.Template noGroupBinding() {
        return template("auth_no_binding", "当前 QQ 在此群没有绑定游戏账号。");
    }

    private GroupResult safetyCommand(String group, String sender, String command) throws Exception {
        String serverName = msg("group.server-name");
        if (command.equals("查询")) return GroupResult.reply(health.groupReply(serverName));
        var owned = bindings.repository().findAllByQq(group, sender);
        if (owned.isEmpty()) return GroupResult.reply(noGroupBinding());
        if (command.equals("账号状态")) {
            boolean fresh = health.snapshot().get("available").getAsBoolean();
            List<GroupReply.Template> rows = new ArrayList<>();
            for (Binding binding : owned.stream().limit(20).toList()) {
                Player player = connections.get(binding.uuid());
                var state = safety.entry(binding.uuid(), binding.playerName()).orElse(null);
                var account = auth.account(binding.playerName());
                var bans = api().services().get(BanService.class);
                List<GroupReply.Template> statuses = new ArrayList<>();
                if (state != null) statuses.add(state.state() == AccountSafety.State.FROZEN
                        ? template("status_frozen", "🔒 已冻结") : template("status_awaiting_recovery", "🔑 等待恢复验证"));
                if (bans.isPresent()) {
                    var ban = bans.get().activeBan(binding.uuid()).filter(value -> !value.isExpired());
                    ban.ifPresent(value -> {
                        String reason = Messages.plain(value.reason());
                        var remaining = value.expiresAt() == null ? GroupReply.permanent()
                                : GroupReply.durationTemplate(value.expiresAt() - System.currentTimeMillis());
                        statuses.add(template("status_account_banned", "⛔ 已封禁（原因：" + GroupReply.escape(reason)
                                + "，剩余：" + remaining.fallback() + "）", "reason", reason, "remaining", remaining));
                    });
                } else statuses.add(template("status_ban_unavailable", "⚠ 封禁状态暂不可用"));
                if (account.isEmpty()) statuses.add(template("status_unregistered", "📝 尚未注册"));
                else if (account.get().locked()) statuses.add(template("status_admin_locked", "🔐 管理员锁定"));
                statuses.add(GroupReply.online(fresh, player != null, fresh && player != null && authenticated(player)));
                var states = GroupReply.join(" · ", statuses);
                rows.add(template("status_account_row", "👤 **账号**：" + GroupReply.code(binding.playerName())
                        + "\n📋 **状态**：" + states.fallback(), "player", binding.playerName(), "states", states));
            }
            var accounts = GroupReply.join("\n\n", rows);
            return GroupResult.reply(template("status_account", GroupReply.heading(serverName, "账号状态") + accounts.fallback(),
                    "server_name", serverName, "accounts", accounts));
        }
        int changed = 0;
        for (Binding binding : owned) {
            if (command.equals("紧急冻结")) { safety.freeze(binding, "QQ:" + sender); changed++; }
            else {
                if (!safety.beginRecovery(binding, "QQ:" + sender)) continue;
                changed++;
            }
            revokeAuthentication(binding.uuid());
            bindings.cancel(binding.uuid());
            audit("QQ:" + sender, command.equals("紧急冻结") ? "qq-emergency-freeze" : "qq-unfreeze-request", binding.playerName());
            String reason = msg(command.equals("紧急冻结") ? "login.frozen" : "login.recovery-pending");
            sync(() -> {
                for (Player player : Bukkit.getOnlinePlayers())
                    if (player.getUniqueId().equals(binding.uuid()) || player.getName().equalsIgnoreCase(binding.playerName())) {
                        revokeAuthentication(player.getUniqueId());
                        player.kick(Messages.render(reason));
                    }
            });
        }
        if (changed == 0) return GroupResult.reply(template("auth_freeze_missing", "当前绑定账号没有冻结记录。"));
        return GroupResult.reply(command.equals("紧急冻结")
                ? template("auth_frozen", "已紧急冻结 " + changed + " 个绑定账号并撤销登录，账号无法重新加入。", "count", changed)
                : template("auth_unfreezing", "已提交 " + changed + " 个账号的恢复申请。请连接游戏获取恢复码，再使用绑定 QQ 在原验证群发送 /恢复 <验证码>；验证完成前仍无法进入。",
                        "count", changed));
    }

    private void revokeAuthentication(UUID uuid) {
        authenticationEpochs.merge(uuid, 1L, Long::sum);
        auth.logout(uuid);
        granted.remove(uuid);
    }

    <T> T work(java.util.concurrent.Callable<T> task) throws Exception {
        var future = new java.util.concurrent.FutureTask<T>(task);
        if (!submit(future)) throw new java.util.concurrent.RejectedExecutionException("认证队列已满");
        // Wait for this accepted mutation: do not timeout and later silently commit it.
        try { return future.get(); }
        catch (java.util.concurrent.ExecutionException ex) {
            if (ex.getCause() instanceof Exception cause) throw cause;
            throw new IllegalStateException("认证任务失败");
        }
    }
    boolean submit(Runnable task) {
        try { workers.execute(task); return true; }
        catch (RejectedExecutionException ex) { return false; }
    }
    static void stopWorkers(ThreadPoolExecutor executor) {
        if (executor != null) executor.shutdownNow();
    }
    boolean authenticated(Player p) { return ready && !safetyBlocked(p.getUniqueId(), p.getName()) && bindingAllowed(p.getUniqueId()) && granted.get(p.getUniqueId()) == p && auth.isAuthenticated(p.getUniqueId()); }
    String ip(Player p) { return p.getAddress() == null ? "unknown" : p.getAddress().getAddress().getHostAddress(); }
    void sync(Runnable task) { if (active) runTask(() -> { if (active) task.run(); }); }
    void kick(UUID uuid, String reason) {
        if (auth != null) auth.logout(uuid);
        sync(() -> { Player p = Bukkit.getPlayer(uuid); if (p != null) p.kick(Messages.render(reason)); });
    }
    @Override public boolean supportsConfigReload() { return false; }
    @Override public void onReload() { throw new IllegalStateException(msg("lifecycle.reload-instructions")); }
    @Override public void onDisable() {
        synchronized (this) { active = false; ready = false; epoch++; }
        movement.close();
        if (transport != null) try { transport.close(); } catch (Exception ex) { logger().warning("关闭 QQ 桥接失败"); }
        // onDisable runs on the server thread. Stop queued auth work without waiting for
        // in-flight BCrypt or database operations to finish on this thread.
        stopWorkers(workers);
        if (bindings != null) bindings.clear();
        busy.clear(); joined.clear(); granted.clear(); connections.clear(); bound.clear();
        reminderDays.clear(); pendingReminders.clear(); reminders = null;
        authenticationEpochs.clear();
        synchronized (this) { groupAttempts.clear(); }
        for (Player p : Bukkit.getOnlinePlayers()) p.kick(componentMsg("kick.disabled"));
    }
}
