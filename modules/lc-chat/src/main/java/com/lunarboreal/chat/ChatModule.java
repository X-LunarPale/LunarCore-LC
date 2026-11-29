package com.lunarboreal.chat;

import com.lunarboreal.api.module.LcModule;
import com.lunarboreal.api.service.BanService;
import com.lunarboreal.api.service.CreatorBadgeService;
import com.lunarboreal.api.service.EssentialsService;
import com.lunarboreal.api.web.HttpException;
import com.lunarboreal.api.web.WebPanel;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Bukkit;
import org.bukkit.Sound;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.permissions.PermissionDefault;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.io.IOException;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;

/** 聊天与社交模块入口。 */
public final class ChatModule extends LcModule implements Listener {

    ChatStore store;
    final ChatFilter filter = new ChatFilter();
    final ChatFormatter formatter = new ChatFormatter();
    AiChatService aiChat;
    volatile boolean globalMute;
    private final AtomicInteger announceIndex = new AtomicInteger();
    private BukkitTask announcerTask;
    private boolean logEnabled;
    private final TabList tablist = new TabList(this);
    private final NameplateTitles nameplates = new NameplateTitles(this);
    private volatile boolean closing;

    @Override
    public void onLoad() {
        File file = new File(dataFolder(), "config.yml");
        if (!file.isFile()) return;
        // Preserve old display behavior before the module loader fills new defaults.
        YamlConfiguration previous = new YamlConfiguration();
        try {
            previous.load(file);
            if (ChatFormatDefaults.preserveLegacySettings(previous)) previous.save(file);
        } catch (IOException | InvalidConfigurationException e) {
            throw new IllegalStateException("无法读取聊天配置 config.yml", e);
        }
    }

    @Override
    public void onEnable() {
        closing = false;
        store = new ChatStore(api().database(), logger());
        try {
            store.createTables();
        } catch (SQLException e) {
            logger().log(Level.SEVERE, "创建聊天数据表失败", e);
        }
        loadSettings();
        aiChat = new AiChatService(this);

        defaultPermissions("lc.chat.msg", "lc.chat.reply", "lc.chat.ignore", "lc.chat.msgtoggle", "lc.chat.mail",
                "lc.chat.mail.send", "lc.chat.motd", "lc.chat.rules", "lc.chat.helpop", "lc.chat.me", "lc.chat.realname",
                "lc.chat.url", "lc.chat.item");
        registerPermission("lc.chat.color", PermissionDefault.OP, "聊天中使用 & 颜色代码");
        registerPermission("lc.chat.socialspy", PermissionDefault.OP, "社交监听");
        registerPermission("lc.chat.staffchat", PermissionDefault.OP, "管理频道");
        registerPermission("lc.chat.helpop.receive", PermissionDefault.OP, "接收求助");
        registerPermission("lc.chat.ignore.exempt", PermissionDefault.OP, "不可被屏蔽");
        registerPermission("lc.chat.bypass.filter", PermissionDefault.OP, "绕过全部聊天过滤");
        registerPermission("lc.chat.bypass.spam", PermissionDefault.OP, "绕过刷屏检测");
        registerPermission("lc.chat.bypass.ad", PermissionDefault.OP, "绕过广告拦截");
        registerPermission("lc.chat.chatmute.bypass", PermissionDefault.OP, "全服禁言时仍可发言");

        registerListener(this);
        if (api().isPaper()) {
            registerListener(new PaperChatListener(this));
        } else {
            registerListener(new BukkitChatListener(this));
        }
        ChatCommands.registerAll(this);

        // 已在线玩家（热重载）
        for (Player p : Bukkit.getOnlinePlayers()) loadUser(p, false);

        runAsyncTimer(() -> store.flushLogs(), 100L, 100L);
        runAsyncTimer(() -> store.purgeLogs(config().getInt("log.keep-days", 30)), 1200L, 72_000L);
        runAsyncTimer(store::purgeAiMemories, 1200L, 72_000L);
        startAnnouncer();
        startTablist();
        nameplates.restart();

        placeholder((player, key) -> {
            if (player == null) return null;
            return switch (key) {
                case "world_name" -> {
                    Player online = player.getPlayer();
                    yield online == null ? null : formatter.appearance.worldName(
                            online.getWorld().getName(), online.getWorld().getKey().toString());
                }
                case "nick" -> {
                    ChatUser u = store.peek(player.getUniqueId()).orElse(null);
                    yield u == null || u.nick == null ? player.getName() : ChatFormatter.plain(ChatFormatter.nick(u.nick));
                }
                case "mail_unread" -> {
                    try { yield String.valueOf(store.unread(player.getUniqueId())); } catch (SQLException e) { yield "0"; }
                }
                default -> null;
            };
        });

        registerWeb();
    }

    @Override
    public synchronized void onDisable() {
        closing = true;
        if (aiChat != null) aiChat.stop();
        nameplates.stop();
        tablist.stop();
        stopAnnouncer();
        if (store != null) store.flushLogs();
    }

    @Override
    public void onReload() {
        super.onReload();
        loadSettings();
        if (aiChat != null) aiChat.reload();
        startAnnouncer();
        tablist.restart();
        nameplates.restart();
    }

    void loadSettings() {
        if (ChatFormatDefaults.migrate(config())) saveConfig();
        filter.load(config().getConfigurationSection("anti-spam"));
        formatter.load(config().getConfigurationSection("format"));
        logEnabled = config().getBoolean("log.enabled", true);
    }

    // ---------------- 公共工具 ----------------

    ChatUser user(Player p) {
        return store.cached(p.getUniqueId());
    }

    Component creatorBadge(Player player, boolean interactive) {
        CreatorBadgeService badges = creatorBadges();
        return badges == null ? Component.empty() : badges.badge(player.getUniqueId(), interactive);
    }

    CreatorBadgeService creatorBadges() {
        return api().services().get(CreatorBadgeService.class).orElse(null);
    }

    Map<String, String> vars(Object... kv) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) m.put(String.valueOf(kv[i]), String.valueOf(kv[i + 1]));
        return m;
    }

    boolean isMuted(Player p) {
        return api().services().get(BanService.class).map(b -> b.isMuted(p.getUniqueId())).orElse(false);
    }

    boolean isVanished(Player p) {
        return api().services().get(EssentialsService.class).map(e -> e.isVanished(p.getUniqueId())).orElse(false);
    }

    boolean canSee(CommandSender viewer, Player target) {
        return api().services().get(EssentialsService.class).map(e -> e.canSee(viewer, target)).orElse(true);
    }

    /** 查找可见的在线玩家（精确名或前缀，隐身玩家对无权限者不可见）。 */
    Player findVisible(CommandSender viewer, String name) {
        Player exact = Bukkit.getPlayerExact(name);
        Player p = exact != null ? exact : Bukkit.getPlayer(name);
        if (p == null || !canSee(viewer, p)) return null;
        return p;
    }

    void logChat(Player p, String channel, String message) {
        logChat(p == null ? null : p.getUniqueId(), p == null ? "CONSOLE" : p.getName(), channel, message);
    }

    void logVirtualChat(String name, String channel, String message) {
        logChat(null, name, channel, message);
    }

    private void logChat(UUID id, String name, String channel, String message) {
        if (logEnabled) store.queueLog(id, name, channel, message);
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("time", System.currentTimeMillis());
            payload.put("player", name);
            payload.put("channel", channel);
            payload.put("message", message);
            api().web().broadcast("chat", payload);
        } catch (RuntimeException ignored) {
            // web 未启动
        }
    }

    void applyNick(Player p, ChatUser u) {
        Component display;
        if (u.nick == null || u.nick.isBlank()) {
            display = Component.text(p.getName());
        } else {
            String prefix = config().getString("nick.prefix", "");
            display = ChatFormatter.MM.deserialize(prefix == null ? "" : prefix).append(ChatFormatter.nick(u.nick));
        }
        p.displayName(display);
        tablist.requestRefresh();
    }

    void sendMentionSounds(List<Player> mentioned) {
        if (mentioned.isEmpty() || !config().getBoolean("format.mentions.sound", true)) return;
        runTask(() -> mentioned.forEach(m -> { if (m.isOnline()) m.playSound(m.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 1f, 1.2f); }));
    }

    void runCommands(List<String> commands) {
        if (commands.isEmpty()) return;
        runTask(() -> commands.forEach(c -> Bukkit.dispatchCommand(Bukkit.getConsoleSender(), c)));
    }

    // ---------------- 加入/退出 ----------------

    private void loadUser(Player p, boolean join) {
        UUID id = p.getUniqueId();
        runAsync(() -> {
            try {
                ChatUser u = store.load(id);
                int unread = store.unread(id);
                synchronized (this) {
                    if (closing) return;
                    runTask(() -> {
                        if (closing || !p.isOnline()) return;
                        applyNick(p, u);
                        if (join && unread > 0) msg(p, "mail.unread", "count", unread);
                    });
                }
            } catch (SQLException e) {
                logger().warning("加载 " + p.getName() + " 的聊天数据失败: " + e.getMessage());
            }
        });
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        tablist.requestRefresh();
        loadUser(p, true);
        if (config().getBoolean("join-quit.enabled", true) && e.joinMessage() != null) {
            String silent = config().getString("join-quit.silent-permission", "lc.chat.silentjoin");
            if (isVanished(p) || (!silent.isEmpty() && p.hasPermission(silent) && !p.isOp())) {
                e.joinMessage(null);
            } else if (!p.hasPlayedBefore() && !config().getString("join-quit.first-join", "").isEmpty()) {
                int count = Bukkit.getOfflinePlayers().length;
                e.joinMessage(ChatFormatter.render(p, config().getString("join-quit.first-join"), vars("player", p.getName(), "count", count)));
            } else {
                e.joinMessage(ChatFormatter.render(p, config().getString("join-quit.join", ""), vars("player", p.getName())));
            }
        }
        if (config().getBoolean("motd.enabled", true)) {
            runTaskLater(() -> { if (p.isOnline()) sendMotd(p); }, 10L);
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onQuit(PlayerQuitEvent e) {
        Player p = e.getPlayer();
        if (config().getBoolean("join-quit.enabled", true) && e.quitMessage() != null) {
            String silent = config().getString("join-quit.silent-permission", "lc.chat.silentjoin");
            if (isVanished(p) || (!silent.isEmpty() && p.hasPermission(silent) && !p.isOp())) {
                e.quitMessage(null);
            } else {
                e.quitMessage(ChatFormatter.render(p, config().getString("join-quit.quit", ""), vars("player", p.getName())));
            }
        }
        tablist.forget(p);
        tablist.requestRefresh();
        nameplates.quit(p.getUniqueId());
        formatter.appearance.forget(p.getUniqueId());
        store.evict(p.getUniqueId());
        filter.forget(p.getUniqueId());
        for (ChatUser u : store.allCached()) if (p.getUniqueId().equals(u.lastMessaged)) u.lastMessaged = null;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorldChange(PlayerChangedWorldEvent event) {
        tablist.requestRefresh();
    }

    void sendMotd(CommandSender to) {
        for (String line : config().getStringList("motd.lines")) {
            to.sendMessage(ChatFormatter.render(to instanceof Player pl ? pl : null, line,
                    vars("player", to.getName())));
        }
    }

    // ---------------- 公告与 Tab ----------------

    private void startAnnouncer() {
        stopAnnouncer();
        ConfigurationSection a = config().getConfigurationSection("announcer");
        if (a == null || !a.getBoolean("enabled", true)) return;
        long period = announcerPeriod(a.getLong("interval-seconds", 300));
        announcerTask = runTaskTimer(() -> {
            List<String> list = config().getStringList("announcer.messages");
            if (list.isEmpty() || Bukkit.getOnlinePlayers().isEmpty()) return;
            String msg = "random".equalsIgnoreCase(config().getString("announcer.mode"))
                    ? list.get(ThreadLocalRandom.current().nextInt(list.size()))
                    : list.get(Math.floorMod(announceIndex.getAndIncrement(), list.size()));
            String prefix = config().getString("announcer.prefix", "");
            for (Player p : Bukkit.getOnlinePlayers()) {
                p.sendMessage(ChatFormatter.render(p, prefix + msg, vars("player", p.getName())));
            }
        }, period, period);
    }

    private void stopAnnouncer() {
        if (announcerTask != null) {
            announcerTask.cancel();
            announcerTask = null;
        }
    }

    static long announcerPeriod(long seconds) {
        return Math.max(10, Math.min(Long.MAX_VALUE / 20, seconds)) * 20L;
    }

    private void startTablist() {
        tablist.restart();
    }

    // ---------------- Web 面板 ----------------

    private void registerWeb() {
        webPermission("chat.view", "查看聊天记录");
        webPermission("chat.manage", "管理聊天（广播/禁言/配置）");
        webPermission("chat.ai.manage", "管理 AI 聊天及服务商密钥");

        webRoutes(r -> r
                .get("/stats", "chat.view", ctx -> {
                    long since = LocalDate.now(ZoneId.systemDefault()).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli();
                    store.flushLogs();
                    List<Map<String, Object>> stats = new ArrayList<>();
                    stats.add(stat("今日聊天消息", store.countSince(since), "message-circle"));
                    stats.add(stat("邮件总数", store.totalMails(), "mail"));
                    stats.add(stat("全服禁言", globalMute ? "开启" : "关闭", "volume-x"));
                    ctx.json(stats);
                })
                .get("/logs", "chat.view", ctx -> {
                    store.flushLogs();
                    int page = Math.max(1, ctx.queryInt("page", 1));
                    int size = Math.min(200, Math.max(1, ctx.queryInt("size", 20)));
                    String q = ctx.query("q");
                    ctx.page(store.countLogs(q), store.logs(q, (page - 1) * size, size));
                })
                .post("/broadcast", "chat.manage", ctx -> {
                    Object m = ctx.bodyMap().get("message");
                    if (m == null || m.toString().isBlank()) throw HttpException.badRequest("消息不能为空");
                    String text = m.toString();
                    ctx.sync(() -> { broadcast(text); return null; });
                    audit("web:" + ctx.user().username(), "broadcast", text);
                    ctx.ok("已广播");
                })
                .post("/chatmute", "chat.manage", ctx -> {
                    globalMute = !globalMute;
                    String actor = "web:" + ctx.user().username();
                    ctx.sync(() -> { Bukkit.getOnlinePlayers().forEach(p -> msg(p, globalMute ? "chatmute.on" : "chatmute.off", "actor", actor)); return null; });
                    audit(actor, "chatmute", String.valueOf(globalMute));
                    ctx.ok(globalMute ? "已开启全服禁言" : "已关闭全服禁言");
                })
                .get("/config", "chat.manage", ctx -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("antiSpam", config().getBoolean("anti-spam.enabled"));
                    m.put("cooldownMs", config().getLong("anti-spam.cooldown-ms"));
                    m.put("antiAd", config().getBoolean("anti-spam.anti-ad.enabled"));
                    m.put("badWords", String.join("\n", config().getStringList("anti-spam.bad-words")));
                    m.put("announcer", config().getBoolean("announcer.enabled"));
                    m.put("announceInterval", config().getLong("announcer.interval-seconds"));
                    m.put("announcements", String.join("\n", config().getStringList("announcer.messages")));
                    m.put("motd", String.join("\n", config().getStringList("motd.lines")));
                    m.put("logEnabled", config().getBoolean("log.enabled"));
                    m.put("tabEnabled", config().getBoolean("tablist.enabled", true));
                    m.put("tabRefresh", config().getLong("tablist.refresh-seconds", 5));
                    m.put("tabHeader", String.join("\n", config().getStringList("tablist.header")));
                    m.put("tabFooter", String.join("\n", config().getStringList("tablist.footer")));
                    m.put("tabName", TabList.nameFormat(config()));
                    m.put("tabShowTitle", config().getBoolean("tablist.show-current-title", true));
                    m.put("defaultChatFormat", formatter.defaultFormat());
                    m.put("chatShowTitle", config().getBoolean("format.title.enabled", true));
                    m.put("titlePlaceholder", config().getString("format.title.placeholder", ChatAppearance.TITLE_PLACEHOLDER));
                    m.put("worldDefaultColor", config().getString("format.worlds.default-color", ChatAppearance.DEFAULT_COLOR));
                    m.put("worldBrackets", config().getBoolean("format.worlds.brackets", false));
                    var nameplate = NameplateTitles.Settings.load(config());
                    m.put("nameplateEnabled", nameplate.enabled());
                    m.put("nameplateHeight", nameplate.height());
                    m.put("nameplateViewRange", nameplate.range());
                    m.put("worldAliases", ctx.sync(() -> {
                        Map<String, Map<String, String>> rows = new LinkedHashMap<>();
                        for (Map<String, String> row : formatter.appearance.aliases()) rows.put(row.get("world"), row);
                        for (var world : Bukkit.getWorlds()) rows.putIfAbsent(world.getName(), Map.of(
                                "world", world.getName(), "name", world.getName(), "color", config().getString("format.worlds.default-color", ChatAppearance.DEFAULT_COLOR)));
                        return new ArrayList<>(rows.values());
                    }));
                    ctx.json(m);
                })
                .post("/config", "chat.manage", ctx -> {
                    Map<String, Object> b = ctx.bodyMap();
                    validateTabConfig(b);
                    validateChatConfig(b);
                    ctx.sync(() -> {
                        setIf(b, "tabEnabled", "tablist.enabled", Boolean.class);
                        if (b.get("tabRefresh") instanceof Number n) config().set("tablist.refresh-seconds", n.longValue());
                        setLines(b, "tabHeader", "tablist.header");
                        setLines(b, "tabFooter", "tablist.footer");
                        setIf(b, "tabName", "tablist.player-name-format", String.class);
                        setIf(b, "tabShowTitle", "tablist.show-current-title", Boolean.class);
                        setIf(b, "defaultChatFormat", "format.groups.default.format", String.class);
                        setIf(b, "chatShowTitle", "format.title.enabled", Boolean.class);
                        setIf(b, "titlePlaceholder", "format.title.placeholder", String.class);
                        setIf(b, "worldDefaultColor", "format.worlds.default-color", String.class);
                        setIf(b, "worldBrackets", "format.worlds.brackets", Boolean.class);
                        setIf(b, "nameplateEnabled", "nameplate.enabled", Boolean.class);
                        if (b.get("nameplateHeight") instanceof Number n) config().set("nameplate.height", n.doubleValue());
                        if (b.get("nameplateViewRange") instanceof Number n) config().set("nameplate.view-range", n.doubleValue());
                        if (b.containsKey("worldAliases")) config().set("format.worlds.aliases", b.get("worldAliases"));
                        setIf(b, "antiSpam", "anti-spam.enabled", Boolean.class);
                        if (b.get("cooldownMs") instanceof Number n) config().set("anti-spam.cooldown-ms", n.longValue());
                        setIf(b, "antiAd", "anti-spam.anti-ad.enabled", Boolean.class);
                        setLines(b, "badWords", "anti-spam.bad-words");
                        setIf(b, "announcer", "announcer.enabled", Boolean.class);
                        if (b.get("announceInterval") instanceof Number n) config().set("announcer.interval-seconds", n.longValue());
                        setLines(b, "announcements", "announcer.messages");
                        setLines(b, "motd", "motd.lines");
                        setIf(b, "logEnabled", "log.enabled", Boolean.class);
                        saveConfig();
                        onReload();
                        return null;
                    });
                    audit("web:" + ctx.user().username(), "config", "更新聊天配置");
                    ctx.ok("已保存并应用聊天设置");
                })
                .get("/ai/settings", "chat.ai.manage", ctx -> ctx.json(aiChat.settings().publicView()))
                .post("/ai/settings", "chat.ai.manage", ctx -> {
                    Map<String, Object> body = ctx.bodyMap();
                    ctx.sync(() -> { aiChat.save(body); return null; });
                    audit("web:" + ctx.user().username(), "ai-settings", "更新 AI 聊天设置");
                    ctx.json(aiChat.settings().publicView());
                })
                .get("/ai/models", "chat.ai.manage", ctx -> {
                    try { ctx.json(aiChat.models(ctx.query("bot"))); }
                    catch (HttpException ex) { throw ex; }
                    catch (Exception ex) { throw new HttpException(502, "上游模型列表暂不可用（" + ex.getClass().getSimpleName() + "）"); }
                })
                .post("/ai/models", "chat.ai.manage", ctx -> {
                    try { ctx.json(aiChat.previewModels(ctx.bodyMap())); }
                    catch (HttpException ex) { throw ex; }
                    catch (Exception ex) { throw new HttpException(502, "上游模型列表暂不可用（" + ex.getClass().getSimpleName() + "）"); }
                })
                .get("/ai/balance", "chat.ai.manage", ctx -> {
                    try { ctx.json(aiChat.balance(ctx.query("bot"))); }
                    catch (HttpException ex) { throw ex; }
                    catch (Exception ex) { throw new HttpException(502, "余额查询失败（" + ex.getClass().getSimpleName() + "）"); }
                })
                .post("/ai/memory/clear", "chat.ai.manage", ctx -> {
                    Map<String, Object> body = ctx.bodyMap();
                    if (body.keySet().stream().anyMatch(key -> !"playerUuid".equals(key))) throw HttpException.badRequest("未知字段");
                    UUID player = null;
                    if (body.containsKey("playerUuid")) {
                        try { player = UUID.fromString((String) body.get("playerUuid")); }
                        catch (RuntimeException ex) { throw HttpException.badRequest("玩家 UUID 无效"); }
                    }
                    int removed = store.clearAiMemories(player);
                    audit("web:" + ctx.user().username(), "ai-memory-clear", player == null ? "全部" : player.toString());
                    ctx.json(Map.of("removed", removed));
                }));

        webPanel(WebPanel.of("chat", "聊天管理").icon("message-circle").group("玩家").order(30).permission("chat.view")
                .section(new WebPanel.Stats("概览", "stats").refresh(10))
                .section(new WebPanel.Table("聊天记录", "logs")
                        .column("time", "时间", "datetime")
                        .column("name", "玩家", "player")
                        .column("channel", "频道", "tag")
                        .column("message", "内容")
                        .toolbarAction(new WebPanel.Action("broadcast", "发送广播", "broadcast").style("primary").permission("chat.manage")
                                .field(new WebPanel.Field("message", "广播内容 (MiniMessage)", "textarea").required(true)))
                        .toolbarAction(new WebPanel.Action("chatmute", "切换全服禁言", "chatmute").style("warning").permission("chat.manage")
                                .confirm("确定切换全服禁言状态吗？")))
                .section(new WebPanel.Form("聊天设置", "config", "config")
                        .field(new WebPanel.Field("antiSpam", "启用反刷屏", "bool").group("聊天过滤"))
                        .field(new WebPanel.Field("cooldownMs", "发言间隔(毫秒)", "number").group("聊天过滤"))
                        .field(new WebPanel.Field("antiAd", "广告拦截", "bool").group("聊天过滤"))
                        .field(new WebPanel.Field("badWords", "敏感词（每行一个）", "textarea").group("聊天过滤"))
                        .field(new WebPanel.Field("logEnabled", "记录聊天到数据库", "bool").group("聊天过滤"))
                        .field(new WebPanel.Field("announcer", "启用自动公告", "bool").group("公告与欢迎"))
                        .field(new WebPanel.Field("announceInterval", "公告间隔(秒)", "number").group("公告与欢迎"))
                        .field(new WebPanel.Field("announcements", "公告内容（每行一条，MiniMessage）", "textarea").group("公告与欢迎"))
                        .field(new WebPanel.Field("motd", "登录欢迎消息（每行一条）", "textarea").group("公告与欢迎"))
                        .field(new WebPanel.Field("defaultChatFormat", "默认玩家聊天格式", "text").group("聊天外观")
                                .help("{world} 世界显示名、{title} 当前称号、<displayname> 玩家显示名、<message> 消息；{world_name} 保留原始世界名。"))
                        .field(new WebPanel.Field("chatShowTitle", "聊天显示当前称号", "bool").group("聊天外观"))
                        .field(new WebPanel.Field("worldDefaultColor", "默认世界颜色", "text").group("聊天外观"))
                        .field(new WebPanel.Field("worldBrackets", "世界名称自带同色方括号", "bool").group("聊天外观"))
                        .field(new WebPanel.Field("worldAliases", "世界显示名称", "world-aliases"))
                        .field(new WebPanel.Field("titlePlaceholder", "PlayerTitle 占位符", "text").group("头顶称号"))
                        .field(new WebPanel.Field("nameplateEnabled", "显示头顶称号", "bool").group("头顶称号"))
                        .field(new WebPanel.Field("nameplateHeight", "称号高度（格）", "number").range(NameplateTitles.MIN_HEIGHT, NameplateTitles.MAX_HEIGHT, 0.05).group("头顶称号"))
                        .field(new WebPanel.Field("nameplateViewRange", "称号可见距离（格）", "number").range(4, 64, 1).group("头顶称号"))
                        .field(new WebPanel.Field("tabEnabled", "启用 TAB", "bool").group("玩家列表"))
                        .field(new WebPanel.Field("tabRefresh", "TAB 刷新秒数（1–3600）", "number").range(1, 3600, 1).group("玩家列表"))
                        .field(new WebPanel.Field("tabHeader", "玩家列表顶部文字（每行一条）", "textarea").group("玩家列表"))
                        .field(new WebPanel.Field("tabFooter", "玩家列表底部文字（每行一条）", "textarea").group("玩家列表"))
                        .field(new WebPanel.Field("tabShowTitle", "玩家名称前显示当前称号", "bool").group("玩家列表"))
                        .field(new WebPanel.Field("tabName", "玩家列表名称格式", "text").group("玩家列表").help("{title} 表示当前称号，{player} 表示玩家名称；未佩戴时不显示称号。检测到其他玩家列表插件或外部修改时让出对应显示。"))));

        webPanel(WebPanel.of("ai", "AI 聊天").icon("bot").group("玩家").order(31).permission("chat.ai.manage")
                .section(new WebPanel.Text("配置", "AI 在游戏公开聊天中以默认玩家格式回复；设置仅授权账号可见，API Key 不会返回浏览器。")));
    }

    static void validateTabConfig(Map<String, Object> body) {
        validateAppearanceConfig(body);
        if (body.containsKey("tabEnabled") && !(body.get("tabEnabled") instanceof Boolean)) throw HttpException.badRequest("玩家列表开关必须为布尔值");
        if (body.containsKey("tabShowTitle") && !(body.get("tabShowTitle") instanceof Boolean)) throw HttpException.badRequest("称号显示开关必须为布尔值");
        if (body.containsKey("tabRefresh")) {
            Object value = body.get("tabRefresh");
            if (!(value instanceof Number n) || !Double.isFinite(n.doubleValue()) || n.doubleValue() != n.longValue() || n.longValue() < 1 || n.longValue() > 3600)
                throw HttpException.badRequest("TAB 刷新间隔必须为 1–3600 的整数");
        }
        for (String key : List.of("tabHeader", "tabFooter", "tabName")) {
            if (body.containsKey(key) && (!(body.get(key) instanceof String s) || s.length() > (key.equals("tabName") ? 1024 : 8192))) throw HttpException.badRequest(key + " 文本类型或长度无效");
        }
        if (body.containsKey("defaultChatFormat")) {
            Object value = body.get("defaultChatFormat");
            if (!(value instanceof String s) || s.isBlank() || s.length() > 1024
                    || !s.contains("<displayname>") || !s.contains("<message>")) {
                throw HttpException.badRequest("默认聊天格式需包含 <displayname> 与 <message>，长度不超过1024字符");
            }
        }
    }

    static void validateAppearanceConfig(Map<String, Object> body) {
        for (String key : List.of("worldBrackets", "nameplateEnabled")) {
            if (body.containsKey(key) && !(body.get(key) instanceof Boolean))
                throw HttpException.badRequest("世界括号与头顶称号开关必须为布尔值");
        }
        validateRange(body, "nameplateHeight", NameplateTitles.MIN_HEIGHT, NameplateTitles.MAX_HEIGHT, false, "称号高度须为 2.3–8 格");
        validateRange(body, "nameplateViewRange", 4, 64, false, "称号可见距离须为 4–64 格");
        if (body.containsKey("chatShowTitle") && !(body.get("chatShowTitle") instanceof Boolean))
            throw HttpException.badRequest("聊天称号开关必须为布尔值");
        if (body.containsKey("titlePlaceholder") && (!(body.get("titlePlaceholder") instanceof String token)
                || !token.matches("%[A-Za-z0-9_.:-]{1,128}%")))
            throw HttpException.badRequest("称号占位符格式无效");
        if (body.containsKey("worldDefaultColor") && (!(body.get("worldDefaultColor") instanceof String color) || ChatAppearance.color(color) == null))
            throw HttpException.badRequest("世界颜色需使用 #RRGGBB 或 Minecraft 颜色名称");
        if (!body.containsKey("worldAliases")) return;
        if (!(body.get("worldAliases") instanceof List<?> rows) || rows.size() > 500)
            throw HttpException.badRequest("世界名称列表格式无效");
        java.util.Set<String> names = new java.util.HashSet<>();
        for (Object value : rows) {
            if (!(value instanceof Map<?, ?> row)
                    || !(row.get("world") instanceof String world) || world.isBlank() || world.length() > 256 || !names.add(world)
                    || !(row.get("name") instanceof String name) || name.isBlank() || name.length() > 64 || name.codePoints().anyMatch(Character::isISOControl)
                    || !(row.get("color") instanceof String color) || ChatAppearance.color(color) == null)
                throw HttpException.badRequest("世界名称、颜色或重复条目无效");
        }
    }

    static void validateChatConfig(Map<String, Object> body) {
        for (String key : List.of("antiSpam", "antiAd", "announcer", "logEnabled")) {
            if (body.containsKey(key) && !(body.get(key) instanceof Boolean))
                throw HttpException.badRequest("聊天开关必须为布尔值");
        }
        validateRange(body, "cooldownMs", 0, Long.MAX_VALUE, true, "发言间隔须为非负整数");
        validateRange(body, "announceInterval", 10, Long.MAX_VALUE / 20, true, "公告间隔须为不少于 10 秒的整数");
        for (String key : List.of("badWords", "announcements", "motd")) {
            if (body.containsKey(key) && !(body.get(key) instanceof String))
                throw HttpException.badRequest("聊天消息列表必须为文本");
        }
    }

    private static void validateRange(Map<String, Object> body, String key, double min, double max,
                                      boolean integer, String message) {
        if (!body.containsKey(key)) return;
        if (!(body.get(key) instanceof Number n) || !Double.isFinite(n.doubleValue())
                || n.doubleValue() < min || n.doubleValue() > max || integer && n.doubleValue() != n.longValue())
            throw HttpException.badRequest(message);
    }

    private static Map<String, Object> stat(String label, Object value, String icon) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("label", label);
        m.put("value", String.valueOf(value));
        m.put("icon", icon);
        return m;
    }

    private void setIf(Map<String, Object> body, String key, String path, Class<?> type) {
        Object v = body.get(key);
        if (type.isInstance(v)) config().set(path, v);
    }

    private void setLines(Map<String, Object> body, String key, String path) {
        Object v = body.get(key);
        if (v == null) return;
        List<String> lines = new ArrayList<>();
        for (String s : v.toString().split("\\r?\\n")) if (!s.isBlank()) lines.add(s);
        config().set(path, lines);
    }

    void broadcast(String text) {
        Component c = ChatFormatter.render(null, config().getString("broadcast.format", "<message>"), null,
                Placeholder.component("message", ChatFormatter.legacyOrMini(text)));
        Bukkit.getServer().sendMessage(c);
        logChat(null, "broadcast", text);
    }
}
