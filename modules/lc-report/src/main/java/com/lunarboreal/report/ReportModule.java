package com.lunarboreal.report;

import com.lunarboreal.api.command.LcCommand;
import com.lunarboreal.api.module.LcModule;
import com.lunarboreal.api.service.AdminNotificationService;
import com.lunarboreal.report.PlayerReport.ReplayStatus;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.scheduler.BukkitTask;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;

public final class ReportModule extends LcModule implements Listener {
    static final String PERMISSION = "lc.report.use";
    private static final long RECORDING_TICKS = 30 * 20L;
    private final Map<UUID, Capture> capturesByTarget = new HashMap<>();
    private final Set<UUID> pendingReplays = ConcurrentHashMap.newKeySet();
    private volatile boolean active;
    private ReportStore store;
    private ReportNotifications notifications;
    private ReportMenu menu;
    private Path replayDirectory;
    private boolean recordingEnabled;
    private int maxConcurrent;

    @Override
    public void onEnable() {
        if (!api().isPaper()) throw new IllegalStateException("玩家举报需要 Paper");
        defaultPermissions(PERMISSION);
        loadSettings();
        Path data = dataFolder().toPath().toAbsolutePath().normalize();
        replayDirectory = data.resolve("replays");
        store = new ReportStore(data.resolve("reports"), logger());
        notifications = new ReportNotifications(store);
        menu = new ReportMenu(this);
        active = true;
        store.load().whenComplete((ignored, failure) -> {
            if (failure != null) logger().log(Level.SEVERE, "无法加载举报记录", failure);
            else onMain(() -> Bukkit.getOnlinePlayers().forEach(this::notifyReporter));
        });
        registerListener(this);
        registerListener(menu);
        registerCommand(new LcCommand("report", PERMISSION, "jubao") {
            @Override
            public void execute(CommandSender sender, String label, String[] args) {
                if (sender instanceof Player player) open(player, args);
            }

            @Override
            public List<String> tabComplete(CommandSender sender, String alias, String[] args) {
                if (!(sender instanceof Player player) || args.length != 1) return List.of();
                String prefix = args[0].toLowerCase(Locale.ROOT);
                return Bukkit.getOnlinePlayers().stream()
                        .filter(target -> canReport(player, target))
                        .map(Player::getName)
                        .filter(name -> name.toLowerCase(Locale.ROOT).startsWith(prefix))
                        .sorted(String.CASE_INSENSITIVE_ORDER).toList();
            }
        }.description("举报在线玩家").usage("/report [玩家]").playerOnly(true));
        new ReportWeb(this).register();
        runTaskTimer(() -> {
            if (ready()) Bukkit.getOnlinePlayers().forEach(this::notifyReporter);
        }, 100, 100);
    }

    @Override
    public void onReload() {
        super.onReload();
        loadSettings();
    }

    private void loadSettings() {
        recordingEnabled = config().getBoolean("recording.enabled", true);
        maxConcurrent = Math.max(1, config().getInt("recording.max-concurrent", 4));
    }

    @Override
    public void onDisable() {
        active = false;
        if (menu != null) menu.closeAll();
        for (Capture capture : List.copyOf(capturesByTarget.values())) stopCapture(capture);
        if (store != null) store.close();
    }

    boolean ready() {
        return active && store.ready();
    }

    Component component(String key, Object... values) {
        return api().messages().component(id() + "." + key, values);
    }

    private void open(Player player, String[] args) {
        if (!ready()) {
            msg(player, "error.unavailable");
        } else if (args.length == 0) {
            menu.choosePlayer(player, 0);
        } else {
            chooseCategory(player, Bukkit.getPlayerExact(String.join(" ", args)));
        }
    }

    boolean canReport(Player viewer, Player target) {
        return target != null && target.isOnline() && !viewer.getUniqueId().equals(target.getUniqueId())
                && viewer.canSee(target);
    }

    private boolean requireTarget(Player viewer, Player target) {
        if (target != null && target.getUniqueId().equals(viewer.getUniqueId())) {
            msg(viewer, "error.self");
            return false;
        }
        if (canReport(viewer, target)) return true;
        msg(viewer, "error.offline");
        return false;
    }

    void chooseCategory(Player viewer, Player target) {
        if (requireTarget(viewer, target)) menu.chooseCategory(viewer, target);
    }

    void submit(Player viewer, UUID targetId, PlayerReport.Category category) {
        Player target = Bukkit.getPlayer(targetId);
        if (!requireTarget(viewer, target)) return;
        PlayerReport report = new PlayerReport(UUID.randomUUID(), viewer.getUniqueId(), viewer.getName(),
                targetId, target.getName(), category, System.currentTimeMillis(), ReplayStatus.RECORDING);
        pendingReplays.add(report.id());
        store.submit(report).whenComplete((result, failure) -> {
            if (failure != null || result != ReportStore.Submission.SAVED) pendingReplays.remove(report.id());
            if (failure != null) logger().log(Level.WARNING, "无法保存玩家举报", failure);
            else if (result == ReportStore.Submission.SAVED) publish("report_created", Map.of(
                    "report_id", report.id().toString(), "reporter", report.reporterName(),
                    "player", report.targetName(), "category", report.category().name(),
                    "created_at", report.createdAt()));
            onMain(() -> submitted(report, result, failure));
        });
    }

    CompletableFuture<ReportStore.CloseResult> closeReport(UUID id, String operator, String conclusion) {
        return store.closeReport(id, operator, conclusion, System.currentTimeMillis()).thenApply(result -> {
            if (result.status() == ReportStore.CloseStatus.CLOSED) {
                PlayerReport report = result.report();
                publish("report_closed", Map.of("report_id", report.id().toString(),
                        "reporter", report.reporterName(), "player", report.targetName(),
                        "category", report.category().name(), "conclusion", report.conclusion(),
                        "operator", report.closedBy(), "closed_at", report.closedAt()));
                audit(operator, "close", report.id() + " conclusion=" + report.conclusion());
                onMain(() -> {
                    Player reporter = Bukkit.getPlayer(report.reporterId());
                    if (reporter != null && reporter.isOnline()) notifyReporter(reporter);
                });
            }
            return result;
        });
    }

    private void publish(String type, Map<String, Object> data) {
        try {
            api().services().get(AdminNotificationService.class).ifPresent(service -> service.publish(type, data));
        } catch (RuntimeException failure) {
            logger().log(Level.WARNING, "无法排队发送举报管理通知", failure);
        }
    }

    private void notifyReporter(Player player) {
        if (!ready() || !player.isOnline()) return;
        notifications.deliver(player.getUniqueId(), report -> msg(player, "closed-notice",
                "player", report.targetName(), "category", raw(report.category().messageKey()),
                "conclusion", report.conclusion(), "operator", report.closedBy()))
                .whenComplete((ignored, failure) -> {
                    if (failure != null && active)
                        logger().log(Level.WARNING, "无法保存举报结案通知状态", failure);
                });
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        runTaskLater(() -> {
            if (active && player.isOnline()) notifyReporter(player);
        }, 40);
    }

    private void submitted(PlayerReport report, ReportStore.Submission result, Throwable failure) {
        Player viewer = Bukkit.getPlayer(report.reporterId());
        if (failure != null) {
            if (viewer != null) msg(viewer, "error.unavailable");
            return;
        }
        if (result != ReportStore.Submission.SAVED) {
            if (viewer != null) msg(viewer, "error." + result.name().toLowerCase(Locale.ROOT));
            return;
        }
        boolean recording = startCapture(report);
        audit(report.reporterId().toString(), "submit", report.id().toString());
        if (viewer != null) msg(viewer, recording ? "submitted-recording" : "submitted");
    }

    private boolean startCapture(PlayerReport report) {
        Player target = Bukkit.getPlayer(report.targetId());
        if (!recordingEnabled || target == null || !target.isOnline()
                || capturesByTarget.size() >= maxConcurrent || capturesByTarget.containsKey(report.targetId())) {
            finish(report, ReplayStatus.UNAVAILABLE);
            return false;
        }
        try {
            FlashbackReplay recorder = FlashbackReplay.find();
            if (recorder == null || !recorder.start(target)) {
                finish(report, ReplayStatus.UNAVAILABLE);
                return false;
            }
            Capture capture = new Capture(report, target, recorder);
            capturesByTarget.put(report.targetId(), capture);
            try {
                capture.timer = runTaskLater(() -> stopCapture(capture), RECORDING_TICKS);
            } catch (RuntimeException scheduling) {
                stopCapture(capture);
                throw scheduling;
            }
            return true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            logger().log(Level.WARNING, "无法开始举报回放录制 " + report.id(), failure);
            finish(report, ReplayStatus.FAILED);
            return false;
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onQuit(PlayerQuitEvent event) {
        // FlashbackServer's own NORMAL listener otherwise saves to its default folder.
        Capture capture = capturesByTarget.get(event.getPlayer().getUniqueId());
        if (capture != null) stopCapture(capture);
    }

    private void stopCapture(Capture capture) {
        PlayerReport report = capture.report;
        if (!capturesByTarget.remove(report.targetId(), capture)) return;
        if (capture.timer != null) capture.timer.cancel();
        Path staging = replayDirectory.resolve(report.id() + ".part");
        try {
            // The public API is keyed by player. An outside stop followed by a new start has no session token.
            capture.recorder.stop(capture.player, staging)
                    .whenComplete((produced, failure) -> publishReplay(report, produced, staging, failure));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            logger().log(Level.WARNING, "无法结束举报回放录制 " + report.id(), failure);
            finish(report, ReplayStatus.FAILED);
        }
    }

    private void publishReplay(PlayerReport report, Path produced, Path staging, Throwable failure) {
        ReplayStatus status = ReplayStatus.FAILED;
        try {
            if (failure == null) {
                status = FlashbackReplay.publish(produced, staging, replayFile(report))
                        ? ReplayStatus.READY : ReplayStatus.UNAVAILABLE;
            } else {
                logger().log(Level.WARNING, "无法生成举报回放 " + report.id(), failure);
            }
        } catch (IOException | RuntimeException invalid) {
            logger().log(Level.WARNING, "无法保存举报回放 " + report.id(), invalid);
        } finally {
            try {
                Files.deleteIfExists(staging);
            } catch (IOException cleanup) {
                logger().log(Level.WARNING, "无法清除临时回放文件 " + staging, cleanup);
            }
            finish(report, status);
        }
    }

    private void finish(PlayerReport report, ReplayStatus status) {
        store.finish(report.id(), status).whenComplete((ignored, failure) -> {
            pendingReplays.remove(report.id());
            if (failure != null && active) logger().log(Level.WARNING, "无法保存举报回放状态 " + report.id(), failure);
        });
    }

    private void onMain(Runnable action) {
        if (!active) return;
        try {
            runTask(() -> {
                if (active) action.run();
            });
        } catch (RuntimeException scheduling) {
            if (active && plugin().isEnabled()) throw scheduling;
        }
    }

    List<PlayerReport> reports() {
        return store.entries();
    }

    PlayerReport report(UUID id) {
        return store.get(id);
    }

    Path replayFile(PlayerReport report) {
        return replayDirectory.resolve(report.replayFilename());
    }

    ReplayStatus replayStatus(PlayerReport report) {
        if (report.replayStatus() == ReplayStatus.UNAVAILABLE) return ReplayStatus.UNAVAILABLE;
        if (Files.isRegularFile(replayFile(report), LinkOption.NOFOLLOW_LINKS)) return ReplayStatus.READY;
        return pendingReplays.contains(report.id()) ? ReplayStatus.RECORDING : ReplayStatus.FAILED;
    }

    private static final class Capture {
        private final PlayerReport report;
        private final Player player;
        private final FlashbackReplay recorder;
        private BukkitTask timer;

        private Capture(PlayerReport report, Player player, FlashbackReplay recorder) {
            this.report = report;
            this.player = player;
            this.recorder = recorder;
        }
    }
}
