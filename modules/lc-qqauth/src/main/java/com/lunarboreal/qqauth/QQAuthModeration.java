package com.lunarboreal.qqauth;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.lunarboreal.api.service.BanService;
import com.lunarboreal.qqauth.binding.Binding;
import com.lunarboreal.qqauth.bridge.GroupReply;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/** Privileged group commands use transport-attested roles, never roles from message text. */
final class QQAuthModeration {
    private static final Pattern DURATION = Pattern.compile("([1-9][0-9]*)(month|s|m|h|d|w|y)", Pattern.CASE_INSENSITIVE);
    private static final String MISSING_TARGET = "🔎 **未找到玩家**\n请检查玩家名称或被提及 QQ 的绑定关系。";
    private final QQAuthModule module;
    private final Map<String, JsonObject> completed = new LinkedHashMap<>();

    QQAuthModeration(QQAuthModule module) { this.module = module; }

    synchronized JsonObject handle(JsonObject request) throws Exception {
        String action = string(request, "action", 20).toLowerCase(Locale.ROOT);
        boolean preflight = action.equals("resolve_mute");
        if (!preflight && !Set.of("lookup", "mute", "ban", "warn", "kick", "unmute", "unban").contains(action))
            throw new IllegalArgumentException("Unknown moderation action");
        try {
            return handleAction(request, action, preflight);
        } catch (IllegalArgumentException invalid) {
            if (!preflight) throw invalid;
            return reply("invalid_request", "📝 **禁言预检参数无效**\n请检查目标和操作后重试。");
        }
    }

    private JsonObject handleAction(JsonObject request, String action, boolean preflight) throws Exception {
        String group = string(request, "group_id", 255);
        String sender = string(request, "sender_id", 255);
        String platform = string(request, "platform_id", 255);
        Set<String> bindingGroups = action.equals("ban") || action.equals("warn") ? bindingGroups(request, group) : null;
        boolean transportAdmin = request.has("actor_admin") && request.get("actor_admin").isJsonPrimitive()
                && request.getAsJsonPrimitive("actor_admin").isBoolean() && request.get("actor_admin").getAsBoolean();
        if (!transportAdmin && (module.serverAdministrators().isEmpty() || module.bindings.repository().all().stream()
                .noneMatch(binding -> binding.qq().equals(sender) && inBindingGroups(binding, bindingGroups)
                        && module.serverAdministrators().contains(binding.uuid()))))
            return reply(preflight ? "forbidden" : null, "🔐 **无权操作**\n此命令仅限服务器、机器人或当前群管理员使用。");
        String requestId = string(request, "request_id", 255);
        String key = platform + "\n" + group + "\n" + sender + "\n" + requestId;
        if (!preflight) {
            JsonObject previous = completed.get(key);
            if (previous != null) return previous.deepCopy();
        }
        String rateKey = preflight ? "resolve_mute\n" + platform + "\n" + group + "\n" + sender : group + ":" + sender;
        if (!module.admitModeration(rateKey))
            return reply(preflight ? "rate_limited" : null, "⏳ **操作过于频繁**\n请稍后重试。");
        String operation = preflight ? string(request, "mute_action", 20).toLowerCase(Locale.ROOT) : action;
        if (preflight && !Set.of("mute", "unmute").contains(operation))
            throw new IllegalArgumentException("Invalid mute_action");
        String targetType = string(request, "target_type", 10);
        if (preflight && !Set.of("name", "qq").contains(targetType))
            throw new IllegalArgumentException("Invalid target_type");
        String target = string(request, "target", 255);
        List<Target> targets = resolve(targetType, target, bindingGroups);
        if (!preflight && targets.isEmpty()) {
            if (action.equals("warn") && targetType.equals("qq")) {
                JsonObject result = reply("unbound", "🔗 **此 QQ 尚未绑定游戏账号**");
                JsonObject data = new JsonObject();
                data.addProperty("server_name", module.msg("group.server-name"));
                result.add("data", data);
                return result;
            }
            return reply(MISSING_TARGET);
        }
        if (!preflight && !action.equals("lookup") && targets.size() > 1)
            return reply("🔎 **此 QQ 绑定了多个账号**\n请使用玩家名称指定目标："
                    + String.join("、", targets.stream().map(value -> GroupReply.code(value.name)).toList()));
        String reason = optional(request, "reason", 500);
        if (reason.isBlank()) reason = "违反服务器规则";
        Long duration = null;
        if (operation.equals("mute") || operation.equals("ban")) {
            String rawDuration = optional(request, "duration", 64);
            String invalidDuration = preflight ? "invalid_duration" : null;
            if (rawDuration.isBlank()) {
                if (operation.equals("mute")) return reply(invalidDuration,
                        "📝 **缺少禁言时长**\n格式：`/禁言 @QQ或玩家名 10m [理由]`。");
            } else {
                try { duration = duration(rawDuration); }
                catch (IllegalArgumentException invalid) {
                    return reply(invalidDuration, "📝 **时长无效**\n使用正整数及 `s/m/h/d/w/month/y`，例如 `30m`、`1month`；永久可用 `perm`。");
                }
            }
        }
        BanService bans = module.api().services().get(BanService.class).orElse(null);
        if (bans == null) return reply(preflight ? "service_unavailable" : null, "⚠ **处罚服务暂不可用**\n请检查 lc-ban 模块。");
        if (preflight) return muteResolution(targets, duration);
        if (action.equals("lookup")) {
            List<String> rows = new ArrayList<>();
            JsonArray players = new JsonArray();
            for (Target value : targets) {
                JsonObject data = describe(value, bans);
                players.add(data);
                rows.add(data.get("content").getAsString());
            }
            JsonObject result = reply(GroupReply.heading(module.msg("group.server-name"), "玩家信息") + String.join("\n\n", rows));
            JsonObject data = new JsonObject();
            data.addProperty("server_name", module.msg("group.server-name"));
            data.addProperty("player", String.join("、", targets.stream().map(Target::name).toList()));
            data.add("players", players);
            data.addProperty("content", result.get("reply").getAsString());
            result.add("data", data);
            return result;
        }

        Target value = targets.getFirst();
        String operator = "QQ:" + sender;
        JsonObject data = new JsonObject();
        data.addProperty("server_name", module.msg("group.server-name"));
        data.addProperty("player", value.name);
        data.addProperty("action", action.toUpperCase(Locale.ROOT));
        data.addProperty("operator", operator);
        data.addProperty("reason", reason);
        data.addProperty("created_at", System.currentTimeMillis());
        if (action.equals("unmute") || action.equals("unban")) {
            var punishment = action.equals("unmute") ? bans.activeMute(value.uuid) : bans.activeBan(value.uuid);
            if (punishment.isEmpty() || punishment.get().isExpired()) return reply("📋 **当前没有可解除的处罚**");
            long punishmentId = punishment.get().id();
            if (!bans.revoke(punishmentId, operator)) return reply("⚠ **解除失败**\n处罚状态已发生变化，请重新查询。");
            data.addProperty("id", Long.toString(punishmentId));
            data.addProperty("expires_at", 0);
        } else {
            if (action.equals("kick") && !module.connections.containsKey(value.uuid))
                return reply("⚪ **玩家当前离线**\n未执行踢出。");
            var punishment = bans.punish(BanService.Type.valueOf(action.toUpperCase(Locale.ROOT)),
                    value.uuid, value.name, null, reason, operator, duration);
            data.addProperty("id", Long.toString(punishment.id()));
            data.addProperty("created_at", punishment.createdAt());
            data.addProperty("expires_at", punishment.expiresAt() == null ? 0 : punishment.expiresAt());
            if (action.equals("warn")) {
                JsonArray bindings = new JsonArray();
                if (value.binding != null) {
                    JsonObject route = new JsonObject();
                    route.addProperty("qq", value.binding.qq());
                    route.addProperty("group", value.binding.group());
                    bindings.add(route);
                }
                data.add("bindings", bindings);
                try {
                    data.addProperty("warning_count", bans.history(value.uuid).stream()
                            .filter(record -> record.type() == BanService.Type.WARN).count());
                } catch (RuntimeException failure) {
                    module.logger().log(java.util.logging.Level.WARNING, "无法查询累计警告次数", failure);
                }
            }
        }
        module.audit(operator, "group-" + action, value.name);
        String label = switch (action) {
            case "mute" -> "已在服务器禁言";
            case "ban" -> "已封禁";
            case "warn" -> "已警告";
            case "kick" -> "已踢出服务器";
            case "unmute" -> "已解除服务器禁言";
            default -> "已解除封禁";
        };
        String durationLine = "";
        if (duration != null) durationLine = "\n⏱ **时长**：" + GroupReply.duration(duration);
        else if (action.equals("ban")) durationLine = "\n⏱ **时长**：永久";
        String content = GroupReply.heading(module.msg("group.server-name"), "处罚结果")
                + "👤 **玩家**：" + GroupReply.code(value.name) + "\n📋 **结果**：" + label
                + durationLine
                + (data.has("warning_count") ? "\n📋 **累计警告**：" + data.get("warning_count").getAsLong() + " 次" : "")
                + "\n📝 **理由**：" + GroupReply.escape(reason)
                + (action.equals("mute") || action.equals("unmute") ? "\n🔗 **群聊同步**：由桥接处理，结果将通知管理组。" : "");
        JsonObject result = reply(action.equals("warn") ? "applied" : null, content);
        data.addProperty("content", content);
        result.add("data", data);
        completed.put(key, result.deepCopy());
        if (completed.size() > 2000) completed.remove(completed.keySet().iterator().next());
        return result;
    }

    private JsonObject muteResolution(List<Target> targets, Long duration) {
        JsonArray players = new JsonArray();
        for (Target target : targets) {
            JsonObject row = new JsonObject();
            row.addProperty("player", target.name);
            row.addProperty("qq", target.binding == null ? "" : target.binding.qq());
            row.addProperty("group", target.binding == null ? "" : target.binding.group());
            players.add(row);
        }
        JsonObject data = new JsonObject();
        data.addProperty("server_name", module.msg("group.server-name"));
        data.addProperty("duration_ms", duration == null ? 0L : duration);
        data.add("players", players);
        JsonObject result = reply("authorized", targets.isEmpty() ? MISSING_TARGET : "🔎 **已找到禁言目标**");
        result.add("data", data);
        return result;
    }

    private record Target(UUID uuid, String name, Binding binding) {}

    private List<Target> resolve(String type, String text, Set<String> bindingGroups) throws Exception {
        if (type.equals("qq")) return module.bindings.repository().all().stream()
                .filter(binding -> binding.qq().equals(text) && inBindingGroups(binding, bindingGroups))
                .map(binding -> new Target(binding.uuid(), binding.playerName(), binding)).toList();
        if (!type.equals("name") || !text.matches("[A-Za-z0-9_]{1,16}")) return List.of();
        Binding binding = module.bindings.findByName(text).orElse(null);
        if (binding != null) return List.of(new Target(binding.uuid(), binding.playerName(), binding));
        var account = module.auth.account(text);
        if (account.isPresent()) return List.of(new Target(account.get().uuid(), account.get().name(), null));
        return module.api().players().getByName(text)
                .map(player -> List.of(new Target(player.uuid(), player.name(), null))).orElse(List.of());
    }

    private static boolean inBindingGroups(Binding binding, Set<String> bindingGroups) {
        return bindingGroups == null || bindingGroups.contains(binding.group());
    }

    private static Set<String> bindingGroups(JsonObject request, String group) {
        if (!request.has("binding_groups")) return Set.of(group);
        JsonElement value = request.get("binding_groups");
        if (!value.isJsonArray() || value.getAsJsonArray().size() > 512)
            throw new IllegalArgumentException("Invalid binding_groups");
        Set<String> scopes = new HashSet<>();
        for (JsonElement entry : value.getAsJsonArray()) {
            if (!entry.isJsonPrimitive() || !entry.getAsJsonPrimitive().isString())
                throw new IllegalArgumentException("Invalid binding group");
            String id = entry.getAsString();
            if (id.isBlank() || id.length() > 255 || id.chars().anyMatch(character -> character < 32))
                throw new IllegalArgumentException("Invalid binding group");
            scopes.add(id);
        }
        return scopes;
    }

    private JsonObject describe(Target value, BanService bans) {
        List<String> states = new ArrayList<>();
        var player = module.connections.get(value.uuid);
        states.add(player == null ? "⚪ 离线" : module.authenticated(player) ? "🟢 在线 · 已登录" : "🟡 在线 · 等待登录");
        if (module.safety != null) module.safety.entry(value.uuid, value.name).ifPresent(safety ->
                states.add(safety.state() == com.lunarboreal.qqauth.safety.AccountSafety.State.FROZEN ? "🔒 已冻结" : "🔑 恢复验证中"));
        module.auth.account(value.name).filter(account -> account.locked()).ifPresent(account -> states.add("🔐 管理员锁定"));
        for (var entry : List.of(Map.entry("⛔ 封禁", bans.activeBan(value.uuid)), Map.entry("🔇 禁言", bans.activeMute(value.uuid)))) {
            entry.getValue().filter(punishment -> !punishment.isExpired()).ifPresent(punishment ->
                    states.add(entry.getKey() + "（" + GroupReply.escape(Messages.plain(punishment.reason()))
                            + "，剩余：" + (punishment.expiresAt() == null ? "永久"
                            : GroupReply.duration(punishment.expiresAt() - System.currentTimeMillis())) + "）"));
        }
        JsonObject data = new JsonObject();
        data.addProperty("player", value.name);
        data.addProperty("status", String.join(" · ", states));
        data.addProperty("qq", value.binding == null ? "未绑定" : value.binding.qq());
        data.addProperty("content", "👤 **玩家**：" + GroupReply.code(value.name) + "\n📋 **状态**：" + data.get("status").getAsString()
                + "\n🔗 **绑定 QQ**：" + (value.binding == null ? "未绑定" : GroupReply.code(value.binding.qq())));
        return data;
    }

    static Long duration(String text) {
        if (Set.of("perm", "permanent", "永久").contains(text.toLowerCase(Locale.ROOT))) return null;
        var match = DURATION.matcher(text);
        if (!match.matches()) throw new IllegalArgumentException("Invalid duration");
        long unit = switch (match.group(2).toLowerCase(Locale.ROOT)) {
            case "s" -> 1000L;
            case "m" -> 60_000L;
            case "h" -> 3_600_000L;
            case "d" -> 86_400_000L;
            case "w" -> 604_800_000L;
            case "month" -> 2_592_000_000L;
            default -> 31_536_000_000L;
        };
        try {
            long duration = Math.multiplyExact(Long.parseLong(match.group(1)), unit);
            Math.addExact(System.currentTimeMillis(), duration);
            return duration;
        } catch (ArithmeticException | NumberFormatException invalid) { throw new IllegalArgumentException("Duration overflow"); }
    }

    private static String string(JsonObject object, String key, int max) {
        String value = optional(object, key, max);
        if (value.isBlank()) throw new IllegalArgumentException("Missing " + key);
        return value;
    }

    private static String optional(JsonObject object, String key, int max) {
        if (!object.has(key)) return "";
        var value = object.get(key);
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) throw new IllegalArgumentException("Invalid " + key);
        String text = value.getAsString().strip();
        if (text.length() > max || text.chars().anyMatch(character -> character < 32)) throw new IllegalArgumentException("Invalid " + key);
        return text;
    }

    static JsonObject reply(String content) {
        return reply(null, content);
    }

    private static JsonObject reply(String status, String content) {
        JsonObject result = new JsonObject();
        result.addProperty("ok", true);
        result.addProperty("handled", true);
        if (status != null) result.addProperty("status", status);
        result.addProperty("reply", content);
        return result;
    }
}
