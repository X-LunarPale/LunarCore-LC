package com.lunarboreal.report;

import com.lunarboreal.api.web.HttpException;
import com.lunarboreal.api.web.WebContext;
import com.lunarboreal.api.web.WebPanel;

import java.io.IOException;
import java.nio.file.NoSuchFileException;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

final class ReportWeb {
    static final String REVIEW = "report.review";
    static final String CLOSE = "report.close";
    private static final Map<String, String> REPLAY_LABELS = Map.of(
            "RECORDING", "录制中", "READY", "可下载", "UNAVAILABLE", "无回放", "FAILED", "录制失败");
    private final ReportModule module;

    ReportWeb(ReportModule module) {
        this.module = module;
    }

    void register() {
        module.webPermission(REVIEW, "查看玩家举报与下载回放");
        module.webPermission(CLOSE, "填写处理结论并结案玩家举报");
        module.webRoutes(routes -> routes
                .get("/reports", REVIEW, this::list)
                .get("/reports/{id}/replay", REVIEW, this::download)
                .post("/reports/{id}/close", CLOSE, this::close));
        module.webPanel(WebPanel.of("report", "玩家举报").icon("message-square-warning").group("安全").order(35)
                .permission(REVIEW)
                .section(new WebPanel.Table("举报记录", "reports").rowKey("id").pageSize(10).refresh(5)
                        .column("targetName", "被举报玩家")
                        .column("reporterName", "举报人")
                        .column("category", "举报类型").valueLabels("category", PlayerReport.Category.labels())
                        .column(new WebPanel.Column("createdAt", "举报时间", "datetime", true))
                        .column("status", "处理状态", "tag")
                        .valueLabels("status", Map.of("OPEN", "待处理", "CLOSED", "已结案"))
                        .column("conclusion", "处理结论")
                        .column("closedBy", "结案管理员")
                        .column("closedAt", "结案时间", "datetime")
                        .column("replayStatus", "回放状态", "tag").valueLabels("replayStatus", REPLAY_LABELS)
                        .rowAction(new WebPanel.Action("close-report", "结案", "reports/{id}/close")
                                .permission(CLOSE).visibleWhen("status", "OPEN").style("primary")
                                .field(new WebPanel.Field("conclusion", "处理结论", "textarea")
                                        .required(true).maxLength(1000).preview(false))
                                .confirm("结案后会将处理结论通知举报人，确认结案？"))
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
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", report.id().toString());
        row.put("reporterId", report.reporterId().toString());
        row.put("reporterName", report.reporterName());
        row.put("targetId", report.targetId().toString());
        row.put("targetName", report.targetName());
        row.put("category", report.category().name());
        row.put("createdAt", report.createdAt());
        row.put("status", report.status().name());
        row.put("conclusion", report.conclusion());
        row.put("closedBy", report.closedBy());
        row.put("closedAt", report.closedAt());
        row.put("reporterNotified", report.reporterNotified());
        row.put("replayStatus", status.name());
        row.put("replayFilename", status == PlayerReport.ReplayStatus.READY ? report.replayFilename() : "");
        return row;
    }

    private void close(WebContext context) {
        requireReady();
        UUID id = reportId(context);
        Object conclusion = context.bodyMap().get("conclusion");
        if (!(conclusion instanceof String text)) throw HttpException.badRequest("请填写处理结论");
        ReportStore.CloseResult result;
        try {
            result = module.closeReport(id, "web:" + context.user().username(), text).join();
        } catch (IllegalArgumentException invalid) {
            throw HttpException.badRequest(invalid.getMessage());
        }
        switch (result.status()) {
            case NOT_FOUND -> throw HttpException.notFound("举报记录不存在");
            case ALREADY_CLOSED -> throw new HttpException(409, "该举报已结案，请刷新列表");
            case CLOSED -> context.ok("举报已结案，处理结论将通知举报人");
        }
    }

    private UUID reportId(WebContext context) {
        try {
            return UUID.fromString(context.pathParam("id"));
        } catch (IllegalArgumentException invalid) {
            throw HttpException.notFound("举报记录不存在");
        }
    }

    private void download(WebContext context) throws IOException {
        requireReady();
        UUID id = reportId(context);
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
