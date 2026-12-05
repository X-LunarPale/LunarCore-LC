package com.lunarboreal.qqauth;

import com.lunarboreal.api.web.*;
import com.lunarboreal.api.service.BanService;
import com.lunarboreal.qqauth.auth.AuthService;
import java.util.*;

final class QQAuthWeb {
    static void register(QQAuthModule m) {
        QQAuthConfig configuration = new QQAuthConfig(m);
        m.webPermission("qqauth.view",m.msg("web.permission.view"));
        m.webPermission("qqauth.manage",m.msg("web.permission.manage"));
        m.webRoutes(r -> {
            r.get("/config", "qqauth.manage", c -> c.json(configuration.read()));
            r.post("/config", "qqauth.manage", c -> {
                c.json(configuration.save(c.bodyMap()));
                m.audit(c.user().username(), "web-config", "保存 QQAuth 配置并应用提示消息");
            });
            r.post("/messages/preview", "qqauth.manage", c -> {
                Object value = c.bodyMap().get("text");
                if (!(value instanceof String text) || text.length() > 4096) throw HttpException.badRequest("提示消息无效");
                var preview = new org.bukkit.configuration.file.YamlConfiguration();
                preview.set("messages.preview", text);
                Messages messages = new Messages(preview);
                String formatted = messages.formatted("preview", "player", "Steve", "code", "123456",
                        "group", "示例群", "ttl", "600", "command", "验证", "status", "成功", "count", "3", "ready", "true", "error", "示例错误");
                c.json(Map.of("plain", Messages.plain(formatted), "formatted", formatted));
            });
            r.get("/stats","qqauth.view",c -> c.json(List.of(Map.of("label",m.msg("web.stats.module-status"),"value",m.msg(m.ready?"web.status.ready":"web.status.not-ready")),
                    Map.of("label",m.msg("web.stats.account-count"),"value",m.auth==null?0:m.auth.accounts().size()))));
            r.get("/accounts","qqauth.view",c -> {
                if(!m.ready) { c.status(503); c.json(Map.of("error",m.msg("web.error.not-ready"))); return; }
                String q=c.query("q","").toLowerCase(Locale.ROOT);
                var all=m.auth.accounts().stream().filter(a -> a.name().toLowerCase(Locale.ROOT).contains(q)).sorted(Comparator.comparing(a -> a.name())).toList();
                int size=Math.max(1,Math.min(100,c.queryInt("size",20))),page=Math.max(1,c.queryInt("page",1));
                int from=(int)Math.min(all.size(),(long)(page-1)*size);
                BanService bans = m.api().services().get(BanService.class).orElse(null);
                var rows=all.subList(from,Math.min(all.size(),from+size)).stream().map(a -> {
                    var safety = m.safety == null ? null : m.safety.entry(a.uuid(), a.name()).orElse(null);
                    var ban = activePunishment(bans, a.uuid(), false);
                    var mute = activePunishment(bans, a.uuid(), true);
                    var row = new LinkedHashMap<String, Object>(Map.of("uuid",a.uuid().toString(),"name",a.name(),"locked",a.locked(),
                            "authenticated",ban.value() == null && !m.safetyBlocked(a.uuid(), a.name()) && m.auth.isAuthenticated(a.uuid()),
                            "frozen",safety != null,"recoveryPending",safety != null && safety.state() == com.lunarboreal.qqauth.safety.AccountSafety.State.VERIFYING,
                            "frozenAt",safety == null ? 0L : safety.frozenAt(),
                            "createdAt",a.createdAt()));
                    punishmentFields(row, "ban", "banned", ban);
                    punishmentFields(row, "mute", "muted", mute);
                    return row;
                }).toList();
                c.page(all.size(),rows);
            });
            r.get("/accounts/{name}/punishments", "qqauth.view", c -> {
                if(!m.ready) { c.status(503); c.json(Map.of("error",m.msg("web.error.not-ready"))); return; }
                var account = m.auth.account(c.pathParam("name")).orElse(null);
                if(account==null) { c.status(404); c.json(Map.of("error",m.msg("web.error.account-not-found"))); return; }
                BanService bans = m.api().services().get(BanService.class).orElse(null);
                boolean available = bans != null;
                List<BanService.Punishment> history = List.of();
                if (bans != null) {
                    try {
                        history = bans.history(account.uuid()).stream()
                                .sorted(Comparator.comparingLong(BanService.Punishment::createdAt)
                                        .thenComparingLong(BanService.Punishment::id).reversed()).toList();
                    } catch (RuntimeException unavailable) { available = false; }
                }
                c.json(Map.of("name", account.name(), "available", available, "total", history.size(), "limit", 20,
                        "items", history.stream().limit(20).map(QQAuthWeb::punishmentRow).toList()));
            });
            r.post("/accounts/{name}/{action}","qqauth.manage",c -> {
                if(!m.ready) { c.status(503); c.json(Map.of("error",m.msg("web.error.not-ready"))); return; }
                String name=c.pathParam("name"),action=c.pathParam("action");
                var account=m.auth.account(name).orElse(null);
                if(account==null) { c.status(404); c.json(Map.of("error",m.msg("web.error.account-not-found"))); return; }
                var body=c.bodyMap();
                AuthService.Result result=AuthService.Result.SUCCESS;
                switch(action) {
                    case "lock" -> result=m.auth.setLocked(name,true);
                    case "unlock" -> result=m.auth.setLocked(name,false);
                    case "delete" -> result=m.auth.deleteAccount(name);
                    case "reset" -> {
                        Object password=body.get("password");
                        if(!(password instanceof String value)) { c.status(400); c.json(Map.of("error",m.msg("web.error.password-required"))); return; }
                        try { result=m.work(() -> m.auth.adminReset(name,value)); }
                        catch (java.util.concurrent.RejectedExecutionException ex) { c.status(429); c.json(Map.of("error",m.msg("web.error.queue-full"))); return; }
                    }
                    case "forceunbind" -> {
                        var unbind=m.bindings.forceUnbind(name);
                        if(unbind.status()!=com.lunarboreal.qqauth.binding.BindingService.Status.SUCCESS) { c.status(409); c.json(Map.of("error",m.msg("web.error.operation-failed","status",m.bindingStatus(unbind.status())))); return; }
                        m.bound.remove(account.uuid());
                    }
                    default -> { c.status(400); c.json(Map.of("error",m.msg("web.error.unknown-action"))); return; }
                }
                if(result!=AuthService.Result.SUCCESS) { c.status(409); c.json(Map.of("error",m.msg("web.error.operation-failed","status",m.authStatus(result)))); return; }
                m.bindings.cancel(account.uuid());
                m.kick(account.uuid(),m.msg("kick.web-updated"));
                m.audit(c.user().username(),"web-"+action,name);
                c.ok(m.msg("web.operation-complete"));
            });
        });
        var table=new WebPanel.Table(m.msg("web.table.title"),"accounts").rowKey("uuid")
                .column("name",m.msg("web.column.name")).column("locked",m.msg("web.column.locked"),"bool")
                .column("frozen",m.msg("web.column.frozen"),"bool").column("recoveryPending",m.msg("web.column.recovery-pending"),"bool")
                .column("banStatusKnown",m.msg("web.column.ban-status-known"),"bool").column("banned",m.msg("web.column.banned"),"bool")
                .column("banReason",m.msg("web.column.ban-reason")).column("banExpiresAt",m.msg("web.column.ban-expires-at"),"datetime")
                .column("banOperator",m.msg("web.column.ban-operator")).column("banCreatedAt",m.msg("web.column.ban-created-at"),"datetime")
                .column("muteStatusKnown",m.msg("web.column.mute-status-known"),"bool").column("muted",m.msg("web.column.muted"),"bool")
                .column("muteReason",m.msg("web.column.mute-reason")).column("muteExpiresAt",m.msg("web.column.mute-expires-at"),"datetime")
                .column("muteOperator",m.msg("web.column.mute-operator")).column("muteCreatedAt",m.msg("web.column.mute-created-at"),"datetime")
                .column("authenticated",m.msg("web.column.authenticated"),"bool").column("frozenAt",m.msg("web.column.frozen-at"),"datetime")
                .column("createdAt",m.msg("web.column.created-at"),"datetime");
        for(String action:List.of("lock","unlock","delete","forceunbind"))
            table.rowAction(new WebPanel.Action(action,m.msg("web.action."+action),"accounts/{name}/"+action)
                    .permission("qqauth.manage").confirm(m.msg("web.confirm.action")));
        table.rowAction(new WebPanel.Action("reset",m.msg("web.action.reset"),"accounts/{name}/reset").permission("qqauth.manage")
                .field(new WebPanel.Field("password",m.msg("web.field.new-password"),"password").required(true)).confirm(m.msg("web.confirm.reset")));
        m.webPanel(WebPanel.of("accounts",m.msg("web.panel.title")).icon("shield").permission("qqauth.view")
                .section(new WebPanel.Stats(m.msg("web.section.auth-status"),"stats").refresh(10)).section(table)
                .section(new WebPanel.Text(m.msg("web.section.configuration"),m.msg("web.configuration-description"))));
    }

    private record ActivePunishment(boolean known, BanService.Punishment value) {}

    private static ActivePunishment activePunishment(BanService service, UUID uuid, boolean mute) {
        if (service == null) return new ActivePunishment(false, null);
        try {
            var value = (mute ? service.activeMute(uuid) : service.activeBan(uuid))
                    .filter(punishment -> punishment.active() && !punishment.isExpired()).orElse(null);
            return new ActivePunishment(true, value);
        } catch (RuntimeException unavailable) {
            return new ActivePunishment(false, null);
        }
    }

    private static void punishmentFields(Map<String, Object> row, String prefix, String status, ActivePunishment state) {
        var value = state.value();
        row.put(prefix + "StatusKnown", state.known());
        row.put(status, state.known() ? value != null : null);
        row.put(prefix + "Reason", value == null ? "" : punishmentText(value.reason()));
        row.put(prefix + "Operator", value == null ? "" : punishmentText(value.operator()));
        row.put(prefix + "CreatedAt", value == null ? 0L : value.createdAt());
        row.put(prefix + "ExpiresAt", value == null || value.expiresAt() == null ? 0L : value.expiresAt());
    }

    private static Map<String, Object> punishmentRow(BanService.Punishment value) {
        boolean expired = value.isExpired();
        String revokedBy = punishmentText(value.revokedBy());
        String status = value.type() == BanService.Type.KICK ? "executed"
                : !revokedBy.isBlank() ? "revoked" : expired ? "expired" : value.active() ? "active" : "inactive";
        var row = new LinkedHashMap<String, Object>();
        row.put("id", value.id());
        row.put("type", value.type().name());
        row.put("reason", punishmentText(value.reason()));
        row.put("operator", punishmentText(value.operator()));
        row.put("createdAt", value.createdAt());
        row.put("expiresAt", value.expiresAt() == null ? 0L : value.expiresAt());
        row.put("active", value.active() && !expired && value.type() != BanService.Type.KICK);
        row.put("expired", expired);
        row.put("revokedBy", revokedBy);
        row.put("status", status);
        return row;
    }

    private static String punishmentText(String value) {
        return value == null ? "" : Messages.plain(value);
    }
}
