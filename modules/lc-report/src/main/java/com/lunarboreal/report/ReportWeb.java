package com.lunarboreal.report;

import com.lunarboreal.api.web.HttpException;
import com.lunarboreal.api.web.WebContext;
import com.lunarboreal.api.web.WebPanel;

import java.io.IOException;
import java.nio.file.NoSuchFileException;
import java.util.Comparator;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

final class ReportWeb {
    static final String REVIEW = "report.review";
    private static final Map<String, String> REPLAY_LABELS = Map.of(
            "RECORDING", "录制中", "READY", "可下载", "UNAVAILABLE", "无回放", "FAILED", "录制失败");
    private final ReportModule module;

    ReportWeb(ReportModule module) {
        this.module = module;
    }

    void register() {
        module.webPermission(REVIEW, "查看玩家举报与下载回放");
        module.webRoutes(routes -> routes
                .get("/reports", REVIEW, this::list)
                .get("/reports/{id}/replay", REVIEW, this::download));
        module.webPanel(WebPanel.of("report", "玩家举报").icon("message-square-warning").group("安全").order(35)
                .permission(REVIEW)
                .section(new WebPanel.Table("举报记录", "reports").rowKey("id").pageSize(10).refresh(5)
                        .column("targetName", "被举报玩家")
                        .column("reporterName", "举报人")
                        .column("category", "举报类型").valueLabels("category", PlayerReport.Category.labels())
                        .column(new WebPanel.Column("createdAt", "举报时间", "datetime", true))
                        .column("replayStatus", "回放状态", "tag").valueLabels("replayStatus", REPLAY_LABELS)
                        .rowAction(new WebPanel.Action("download-replay", "下载回放", "reports/{id}/replay")
                                .method("GET").permission(REVIEW).visibleWhen("replayStatus", "READY")
                                .downloadAs("{replayFilename}"))));
    }

    private void list(WebContext context) {
        requireReady();
        int page = Math.max(1, context.queryInt("page", 1));
        int size = Math.clamp(context.queryInt("size", 10), 1, 100);
        String search = context.query("q", "").strip().toLowerCase(Locale.ROOT);
        Comparator<PlayerReport> comparator = Comparator.comparingLong(PlayerReport::createdAt)
                .thenComparing(PlayerReport::id);
        if (!"asc".equals(context.query("order", "desc"))) comparator = comparator.reversed();
        var reports = module.reports().stream()
                .filter(report -> search.isEmpty() || report.searchable().contains(search))
                .sorted(comparator).toList();
        int first = (int) Math.min(reports.size(), (page - 1L) * size);
        int last = (int) Math.min(reports.size(), (long) first + size);
        context.page(reports.size(), reports.subList(first, last).stream().map(this::row).toList());
    }

    private Map<String, Object> row(PlayerReport report) {
        var status = module.replayStatus(report);
        return Map.of("id", report.id().toString(), "reporterId", report.reporterId().toString(),
                "reporterName", report.reporterName(), "targetId", report.targetId().toString(),
                "targetName", report.targetName(), "category", report.category().name(),
                "createdAt", report.createdAt(), "replayStatus", status.name(),
                "replayFilename", status == PlayerReport.ReplayStatus.READY ? report.replayFilename() : "");
    }

    private void download(WebContext context) throws IOException {
        requireReady();
        UUID id;
        try {
            id = UUID.fromString(context.pathParam("id"));
        } catch (IllegalArgumentException invalid) {
            throw HttpException.notFound("举报记录不存在");
        }
        PlayerReport report = module.report(id);
        if (report == null) throw HttpException.notFound("举报记录不存在");
        switch (module.replayStatus(report)) {
            case RECORDING -> throw new HttpException(409, "回放尚未保存");
            case UNAVAILABLE, FAILED -> throw HttpException.notFound("回放文件不存在");
            case READY -> {
                try {
                    context.sendDownload(module.replayFile(report), report.replayFilename());
                } catch (NoSuchFileException removed) {
                    throw HttpException.notFound("回放文件不存在");
                }
                module.audit("web:" + context.user().username(), "download-replay", id.toString());
            }
        }
    }

    private void requireReady() {
        if (!module.ready()) throw new HttpException(503, "玩家举报暂不可用，请稍后再试");
    }
}
