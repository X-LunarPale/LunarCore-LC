package com.lunarboreal.creator;

import com.lunarboreal.api.command.LcCommand;
import com.lunarboreal.api.module.LcModule;
import com.lunarboreal.api.service.CreatorBadgeService;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.logging.Level;

public final class CreatorModule extends LcModule implements Listener {
    static final String PERMISSION = "lc.creator.use";
    static final String DEFAULT_PREFIX = "[认证创作者]";
    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.builder()
            .character('&').hexColors().useUnusualXRepeatedCharacterHexFormat().build();

    private final Map<UUID, Long> delivering = new HashMap<>();
    private volatile boolean active;
    private CreatorStore store;
    private CreatorDialog dialog;
    private volatile Map<CreatorPlatform, String> platformNames;

    @Override public void onEnable() {
        if (!api().isPaper()) throw new IllegalStateException("创作者认证需要 Paper 的原版对话框");
        defaultPermissions(PERMISSION);
        loadPlatformNames();
        dialog = new CreatorDialog(this);
        store = new CreatorStore(dataFolder().toPath().resolve("applications.yml"));
        active = true;
        store.load(DEFAULT_PREFIX).whenComplete((ignored, failure) -> {
            if (failure != null) logStorage(failure);
            else onMain(() -> Bukkit.getOnlinePlayers().forEach(this::deliverNotice));
        });
        registerListener(this);
        registerCommand(new LcCommand("renzheng", PERMISSION, "rz") {
            @Override public void execute(CommandSender sender, String label, String[] args) {
                if (sender instanceof Player player) open(player);
            }

            @Override public List<String> tabComplete(CommandSender sender, String alias, String[] args) {
                return List.of();
            }
        }.description("打开创作者认证").usage("/renzheng").playerOnly(true));
        provide(CreatorBadgeService.class, this::badge);
        placeholder((player, key) -> player == null || !key.equals("badge") ? null
                : LEGACY.serialize(badge(player.getUniqueId(), false)));
        new CreatorWeb(this).register();
    }

    @Override public void onReload() {
        loadPlatformNames();
    }

    @Override public void onDisable() {
        active = false;
        delivering.clear();
        if (store != null) store.close();
    }

    private void loadPlatformNames() {
        var labels = new HashMap<CreatorPlatform, String>();
        for (CreatorPlatform platform : CreatorPlatform.values()) {
            labels.put(platform, raw("platform." + platform.id()));
        }
        platformNames = Map.copyOf(labels);
    }

    List<CreatorApplication> snapshot() {
        return List.copyOf(state().applications().values());
    }

    String prefix() {
        return state().prefix();
    }

    CompletableFuture<String> savePrefix(String prefix) {
        state();
        return store.savePrefix(prefix);
    }

    CompletableFuture<CreatorApplication> review(UUID playerId, long revision, CreatorApplication.Status target,
                                                  String reason, String reviewer) {
        state();
        return store.update(playerId, previous -> required(previous).review(revision, target, reason, reviewer,
                System.currentTimeMillis())).whenComplete((updated, failure) -> {
            if (failure == null) onMain(() -> {
                Player player = Bukkit.getPlayer(playerId);
                if (player != null) deliverNotice(player);
            });
            else if (!(unwrap(failure) instanceof IllegalArgumentException)) logStorage(failure);
        });
    }

    private static CreatorApplication required(CreatorApplication previous) {
        if (previous == null) throw CreatorApplication.problem("missing");
        return previous;
    }

    String platformName(CreatorPlatform platform) {
        return platformNames.get(platform);
    }

    Component component(String key, Object... values) {
        return api().messages().component(id() + "." + key, values);
    }

    Component status(CreatorApplication.Status status) {
        return component("status." + status.name().toLowerCase(Locale.ROOT));
    }

    private CreatorStore.Snapshot state() {
        if (!active) throw new IllegalStateException("loading");
        return store.snapshot();
    }

    private Component badge(UUID playerId, boolean interactive) {
        CreatorStore.Snapshot current;
        try {
            current = state();
        } catch (IllegalStateException unavailable) {
            return Component.empty();
        }
        CreatorApplication application = current.applications().get(playerId);
        return application == null ? Component.empty()
                : application.badge(current.prefix(), platformName(application.platform()), interactive);
    }

    void open(Player player) {
        if (!isEnabled() || !active || !player.hasPermission(PERMISSION)) return;
        CreatorApplication previous;
        try {
            previous = state().applications().get(player.getUniqueId());
        } catch (IllegalStateException unavailable) {
            msg(player, "error.loading");
            return;
        }
        if (previous == null) dialog.form(player, 0, CreatorDialog.Fields.blank(), null);
        else dialog.status(player, previous);
    }

    void submit(Player player, long revision, CreatorDialog.Fields fields) {
        UUID playerId = player.getUniqueId();
        String playerName = player.getName();
        CreatorPlatform platform;
        try {
            platform = CreatorPlatform.byId(fields.platform());
            CreatorApplication.text(fields.accountName(), 1, CreatorApplication.MAX_ACCOUNT_NAME_LENGTH, "account");
            CreatorApplication.text(fields.accountId(), 1, CreatorApplication.MAX_ACCOUNT_ID_LENGTH, "identifier");
            platform.homepage(fields.homepage());
            CreatorApplication.personalPrefix(fields.prefix());
        } catch (IllegalArgumentException invalid) {
            dialog.form(player, revision, fields, invalid.getMessage());
            return;
        }
        complete(playerId, store.update(playerId, previous -> CreatorApplication.submit(previous, revision, playerId,
                playerName, platform, fields.accountName(), fields.accountId(), fields.homepage(),
                fields.prefix(), System.currentTimeMillis())), "submit", "submitted");
    }

    void changeOwnPrefix(Player player, CreatorApplication current, String input) {
        try {
            CreatorApplication.personalPrefix(input);
        } catch (IllegalArgumentException invalid) {
            dialog.editPrefix(player, current, input, invalid.getMessage());
            return;
        }
        UUID playerId = player.getUniqueId();
        complete(playerId, updateApplicationPrefix(playerId, current.revision(), input, true), "edit-prefix", "prefix-saved");
    }

    CompletableFuture<CreatorApplication> updateApplicationPrefix(UUID playerId, long revision, String prefix,
                                                                  boolean approvedOnly) {
        state();
        return store.update(playerId, previous -> {
            CreatorApplication application = required(previous);
            if (approvedOnly && application.status() != CreatorApplication.Status.APPROVED) {
                throw CreatorApplication.problem("state");
            }
            return application.withPrefix(revision, prefix);
        });
    }

    void withdraw(Player player, long revision) {
        UUID playerId = player.getUniqueId();
        complete(playerId, store.update(playerId, previous -> required(previous).withdraw(revision, System.currentTimeMillis())),
                "withdraw", "withdrawn");
    }

    private void complete(UUID playerId, CompletableFuture<CreatorApplication> result, String action, String message) {
        result.whenComplete((application, failure) -> onMain(() -> {
            if (failure == null) audit(playerId.toString(), action, playerId.toString());
            Player player = Bukkit.getPlayer(playerId);
            if (failure != null) {
                Throwable cause = unwrap(failure);
                String key = "storage";
                if (cause instanceof IllegalArgumentException invalid) {
                    key = invalid.getMessage();
                } else {
                    logStorage(cause);
                }
                if (player != null) msg(player, "error." + key);
            } else if (player != null) {
                msg(player, message);
                open(player);
            }
        }));
    }

    @EventHandler public void onJoin(PlayerJoinEvent event) {
        deliverNotice(event.getPlayer());
    }

    private void deliverNotice(Player player) {
        if (!active) return;
        UUID playerId = player.getUniqueId();
        CreatorApplication current;
        try {
            current = state().applications().get(playerId);
        } catch (IllegalStateException unavailable) {
            return;
        }
        if (current == null || !current.needsNotice() || delivering.containsKey(playerId)) return;
        long revision = current.revision();
        delivering.put(playerId, revision);
        msg(player, "notice." + current.status().name().toLowerCase(Locale.ROOT));
        if (!current.reviewNote().isBlank()) {
            player.sendMessage(component("notice.reason").append(Component.text(current.reviewNote())));
        }
        store.update(playerId, app -> required(app).noticeDelivered(current)).whenComplete((updated, failure) -> onMain(() -> {
            delivering.remove(playerId, revision);
            if (failure != null) logStorage(failure);
            else if (updated.needsNotice() && player.isOnline()) deliverNotice(player);
        }));
    }

    void onMain(Runnable action) {
        if (!active) return;
        if (Bukkit.isPrimaryThread()) {
            action.run();
            return;
        }
        try {
            runTask(() -> { if (active) action.run(); });
        } catch (IllegalStateException stopping) {
            if (active && plugin().isEnabled()) throw stopping;
        }
    }

    private void logStorage(Throwable failure) {
        logger().log(Level.WARNING, "创作者认证存储操作失败", unwrap(failure));
    }

    private static Throwable unwrap(Throwable failure) {
        while (failure instanceof CompletionException && failure.getCause() != null) failure = failure.getCause();
        return failure;
    }
}
