package com.lunarboreal.creator;

import com.lunarboreal.api.service.CreatorBadgeService;
import com.lunarboreal.api.web.HttpException;
import com.lunarboreal.api.web.WebContext;
import com.lunarboreal.api.web.WebPanel;
import com.lunarboreal.creator.CreatorApplication.Status;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

final class CreatorWeb {
    private static final String REVIEW = "creator.review";
    private static final Map<String, String> STATUSES = Map.of(
            "PENDING", "待审核", "APPROVED", "已认证", "REJECTED", "已驳回",
            "WITHDRAWN", "已撤回", "REVOKED", "已撤销");

    private final CreatorModule module;

    CreatorWeb(CreatorModule module) {
        this.module = module;
    }

    void register() {
        module.webPermission(REVIEW, "审核创作者申请与设置认证前缀");
        module.webRoutes(routes -> routes
                .get("/applications", REVIEW, ctx -> handle(() -> list(ctx)))
                .get("/config", REVIEW, ctx -> handle(() -> ctx.json(Map.of("prefix", module.prefix()))))
                .post("/config", REVIEW, ctx -> handle(() -> savePrefix(ctx)))
                .post("/applications/{playerId}/{revision}/prefix", REVIEW, ctx -> handle(() -> saveApplicationPrefix(ctx)))
                .post("/applications/{playerId}/{revision}/approve", REVIEW, ctx -> handle(() -> review(ctx, Status.APPROVED)))
                .post("/applications/{playerId}/{revision}/reject", REVIEW, ctx -> handle(() -> review(ctx, Status.REJECTED)))
                .post("/applications/{playerId}/{revision}/revoke", REVIEW, ctx -> handle(() -> review(ctx, Status.REVOKED))));

        var platforms = new LinkedHashMap<String, String>();
        for (CreatorPlatform platform : CreatorPlatform.values()) platforms.put(platform.id(), platform.label());
        module.webPanel(WebPanel.of("creator", "创作者认证").icon("badge-check").group("玩家").order(45)
                .permission(REVIEW)
                .section(table("待审核", "pending", platforms)
                        .rowAction(action("approve", "通过", "primary", "PENDING")
                                .confirm("通过此申请并显示认证前缀？"))
                        .rowAction(action("reject", "驳回", "warning", "PENDING")
                                .field(reason("驳回原因（可选）"))))
                .section(table("认证记录", "reviewed", platforms)
                        .column("status", "审核状态", "tag")
                        .valueLabels("status", STATUSES)
                        .column("reviewer", "审核人")
                        .column("reviewNote", "审核意见")
                        .rowAction(action("revoke", "撤销认证", "danger", "APPROVED")
                                .field(reason("撤销原因（可选）"))))
                .section(new WebPanel.Form("默认前缀", "config", "config").savePermission(REVIEW)
                        .field(new WebPanel.Field("prefix", "默认认证前缀", "text").required(true)
                                .maxLength(CreatorApplication.MAX_PREFIX_LENGTH)
                                .help("用于未设置个性前缀的认证。")
                                .plainPreviewColor(CreatorBadgeService.COLOR.asHexString()))));
    }

    private static WebPanel.Table table(String title, String status, Map<String, String> platforms) {
        return new WebPanel.Table(title, "applications?status=" + status)
                .rowKey("playerId").pageSize(10)
                .column("playerId", "玩家", "player")
                .column("platform", "平台").valueLabels("platform", platforms)
                .column("accountName", "平台账号名")
                .column("accountId", "公开 ID")
                .column("homepage", "主页", "link")
                .column("displayPrefix", "个性前缀", "creator-prefix")
                .column(new WebPanel.Column("updatedAt", "更新时间", "datetime", true))
                .rowAction(new WebPanel.Action("edit-prefix", "编辑前缀", "applications/{playerId}/{revision}/prefix")
                        .permission(REVIEW)
                        .field(new WebPanel.Field("prefix", "个性前缀", "text")
                                .maxLength(CreatorApplication.MAX_PREFIX_LENGTH)
                                .help("留空时使用默认前缀。")
                                .plainPreviewColor(CreatorBadgeService.COLOR.asHexString())
                                .plainPreviewFallbackField("defaultPrefix")));
    }

    private static WebPanel.Action action(String verb, String label, String style, String state) {
        return new WebPanel.Action(verb, label, "applications/{playerId}/{revision}/" + verb)
                .permission(REVIEW).style(style).visibleWhen("status", state);
    }

    private static WebPanel.Field reason(String label) {
        return new WebPanel.Field("reason", label, "textarea").maxLength(240).preview(false);
    }

    private void list(WebContext ctx) {
        String status = ctx.query("status", "pending");
        if (!status.equals("pending") && !status.equals("reviewed")) throw new IllegalArgumentException("query");
        boolean pending = status.equals("pending");
        String query = ctx.query("q", "").strip().toLowerCase(Locale.ROOT);
        int page = Math.max(1, ctx.queryInt("page", 1));
        int size = Math.clamp(ctx.queryInt("size", 10), 1, 100);
        var order = Comparator.comparingLong(CreatorApplication::updatedAt).thenComparing(CreatorApplication::playerId);
        if (!ctx.query("order", "desc").equals("asc")) order = order.reversed();
        String defaultPrefix = module.prefix();
        var entries = module.snapshot().stream()
                .filter(application -> (application.status() == Status.PENDING) == pending)
                .filter(application -> query.isEmpty() || searchable(application).contains(query))
                .sorted(order).toList();
        int from = (int) Math.min(entries.size(), (page - 1L) * size);
        int to = (int) Math.min(entries.size(), (long) from + size);
        ctx.page(entries.size(), entries.subList(from, to).stream()
                .map(application -> row(application, defaultPrefix)).toList());
    }

    private static String searchable(CreatorApplication application) {
        return String.join(" ", application.playerName(), application.playerId().toString(), application.platform().id(),
                application.platform().label(), application.accountName(), application.accountId(),
                application.prefix(), STATUSES.get(application.status().name())).toLowerCase(Locale.ROOT);
    }

    private static Map<String, Object> row(CreatorApplication application, String defaultPrefix) {
        var row = new LinkedHashMap<String, Object>();
        row.put("playerId", application.playerId().toString());
        row.put("playerName", application.playerName());
        row.put("platform", application.platform().id());
        row.put("accountName", application.accountName());
        row.put("accountId", application.accountId());
        row.put("homepage", application.homepage());
        row.put("prefix", application.prefix());
        row.put("defaultPrefix", defaultPrefix);
        row.put("displayPrefix", application.effectivePrefix(defaultPrefix));
        row.put("status", application.status().name());
        row.put("revision", application.revision());
        row.put("updatedAt", application.updatedAt());
        row.put("reviewNote", application.reviewNote());
        row.put("reviewer", application.reviewer());
        return row;
    }

    private void review(WebContext ctx, Status status) throws Exception {
        UUID player = UUID.fromString(ctx.pathParam("playerId"));
        String reviewer = ctx.user().username();
        String reason = text(ctx.bodyMap(), "reason");
        module.review(player, revision(ctx), status, reason, reviewer).get(15, TimeUnit.SECONDS);
        module.audit("web:" + reviewer, status.name().toLowerCase(Locale.ROOT), player.toString());
        ctx.ok(switch (status) {
            case APPROVED -> "已通过创作者认证";
            case REJECTED -> "已驳回认证申请";
            case REVOKED -> "已撤销创作者认证";
            default -> throw new IllegalStateException(status.name());
        });
    }

    private void savePrefix(WebContext ctx) throws Exception {
        String prefix = text(ctx.bodyMap(), "prefix");
        module.savePrefix(prefix).get(15, TimeUnit.SECONDS);
        module.audit("web:" + ctx.user().username(), "prefix", "creator prefix updated");
        ctx.ok("认证前缀已保存");
    }

    private void saveApplicationPrefix(WebContext ctx) throws Exception {
        UUID player = UUID.fromString(ctx.pathParam("playerId"));
        String prefix = text(ctx.bodyMap(), "prefix");
        module.updateApplicationPrefix(player, revision(ctx), prefix, false).get(15, TimeUnit.SECONDS);
        module.audit("web:" + ctx.user().username(), "edit-prefix", player.toString());
        ctx.ok("个性前缀已保存");
    }

    private static long revision(WebContext ctx) {
        long revision = Long.parseLong(ctx.pathParam("revision"));
        if (revision < 1) throw new IllegalArgumentException("query");
        return revision;
    }

    private static String text(Map<String, Object> body, String key) {
        Object value = body.get(key);
        if (value == null) return "";
        if (value instanceof String text) return text;
        throw new IllegalArgumentException(key);
    }

    @FunctionalInterface
    private interface Request {
        void run() throws Exception;
    }

    private static void handle(Request request) throws Exception {
        try {
            request.run();
        } catch (Exception error) {
            if (error instanceof InterruptedException) Thread.currentThread().interrupt();
            Throwable cause = error instanceof ExecutionException ? error.getCause() : error;
            if (cause instanceof HttpException http) throw http;
            if (cause instanceof IllegalArgumentException) {
                String key = cause.getMessage() == null ? "" : cause.getMessage();
                throw switch (key) {
                    case "conflict" -> new HttpException(409, "记录已更新，请刷新后重试");
                    case "missing" -> new HttpException(404, "认证申请不存在");
                    case "state" -> new HttpException(409, "当前状态无法执行此操作");
                    case "prefix" -> new HttpException(400, "认证前缀须为 1 至 32 个字符的纯文本");
                    case "personal-prefix" -> new HttpException(400, "个性前缀须为 32 个字符以内的纯文本");
                    case "reason" -> new HttpException(400, "审核原因须为不超过 240 个字符的纯文本");
                    default -> new HttpException(400, "请求参数不正确");
                };
            }
            throw new HttpException(503, "创作者认证暂不可用，请刷新后重试");
        }
    }
}
