package com.lunarboreal.qqauth.bridge;

import java.util.ArrayList;
import java.util.List;

/** Shared formatting for the account and server status replies sent to QQ. */
public final class GroupReply {
    private GroupReply() {}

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
        long seconds = Math.max(0, millis) / 1000;
        List<String> parts = new ArrayList<>();
        if (seconds >= 86_400) parts.add(seconds / 86_400 + " 天");
        if (seconds / 3600 % 24 > 0) parts.add(seconds / 3600 % 24 + " 小时");
        if (seconds / 60 % 60 > 0) parts.add(seconds / 60 % 60 + " 分钟");
        if (seconds % 60 > 0 || parts.isEmpty()) parts.add(seconds % 60 + " 秒");
        return String.join(" ", parts);
    }

    private static String singleLine(String value) {
        return value.replace('\r', ' ').replace('\n', ' ').strip();
    }
}
