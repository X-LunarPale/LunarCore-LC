package com.lunarboreal.qqauth.bridge;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.util.ArrayList;
import java.util.List;

/** Shared formatting for the account and server status replies sent to QQ. */
public final class GroupReply {
    private GroupReply() {}

    public record Template(String key, String fallback, JsonObject args) {
        public void writeTo(JsonObject json) {
            json.addProperty("message_key", key);
            json.add("message_args", args.deepCopy());
        }

        private JsonObject json() {
            JsonObject json = new JsonObject();
            writeTo(json);
            return json;
        }
    }

    public record Joined(String separator, List<Template> items) {
        public Joined { items = List.copyOf(items); }

        public String fallback() {
            return String.join(separator, items.stream().map(Template::fallback).toList());
        }

        private JsonObject json() {
            JsonArray values = new JsonArray();
            items.forEach(item -> values.add(item.json()));
            JsonObject json = new JsonObject();
            json.add("items", values);
            json.addProperty("join", separator);
            return json;
        }
    }

    public static Joined join(String separator, List<Template> items) {
        return new Joined(separator, items);
    }

    public static Template template(String key, String fallback, Object... args) {
        JsonObject values = new JsonObject();
        for (int i = 0; i < args.length; i += 2) {
            JsonElement value = switch (args[i + 1]) {
                case Template message -> message.json();
                case Joined messages -> messages.json();
                default -> new JsonPrimitive(singleLine(String.valueOf(args[i + 1])));
            };
            values.add((String) args[i], value);
        }
        return new Template(key, fallback, values);
    }

    public static String heading(String serverName, String title) {
        return "🌙 **" + escape(serverName) + "**\n\n**" + title + "**\n";
    }

    public static String escape(String value) {
        StringBuilder result = new StringBuilder();
        for (char ch : singleLine(value).toCharArray()) {
            if ("\\`*_{}[]()<>#+-.!|~".indexOf(ch) >= 0) result.append('\\');
            result.append(ch);
        }
        return result.toString();
    }

    public static String code(String value) {
        String text = singleLine(value);
        String fence = "`";
        while (text.contains(fence)) fence += "`";
        String padding = text.startsWith("`") || text.endsWith("`") ? " " : "";
        return fence + padding + text + padding + fence;
    }

    public static String duration(long millis) {
        return durationTemplate(millis).fallback();
    }

    public static Template durationTemplate(long millis) {
        long seconds = Math.max(0, millis) / 1000;
        List<Template> parts = new ArrayList<>();
        if (seconds >= 86_400) parts.add(durationPart("day", seconds / 86_400, "天"));
        if (seconds / 3600 % 24 > 0) parts.add(durationPart("hour", seconds / 3600 % 24, "小时"));
        if (seconds / 60 % 60 > 0) parts.add(durationPart("minute", seconds / 60 % 60, "分钟"));
        if (seconds % 60 > 0 || parts.isEmpty()) parts.add(durationPart("second", seconds % 60, "秒"));
        Joined units = join(" ", parts);
        return template("status_duration", units.fallback(), "units", units);
    }

    private static Template durationPart(String unit, long amount, String label) {
        return template("status_duration_" + unit, amount + " " + label, "amount", amount);
    }

    public static Template permanent() {
        return template("status_permanent", "永久");
    }

    public static Template online(boolean fresh, boolean connected, boolean loggedIn) {
        if (!fresh) return template("status_online_unavailable", "⚠ 在线状态暂不可用");
        if (!connected) return template("status_offline", "⚪ 离线");
        return loggedIn ? template("status_online_logged_in", "🟢 在线 · 已登录")
                : template("status_online_waiting_login", "🟡 在线 · 等待登录");
    }

    private static String singleLine(String value) {
        return value.replace('\r', ' ').replace('\n', ' ').strip();
    }
}
