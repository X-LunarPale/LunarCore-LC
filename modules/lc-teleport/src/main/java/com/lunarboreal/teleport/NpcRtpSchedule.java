package com.lunarboreal.teleport;

import org.bukkit.configuration.ConfigurationSection;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/** Daily, half-open time windows. Availability is always derived from the current clock. */
public record NpcRtpSchedule(boolean enabled, ZoneId zone, List<Period> periods) {
    public record Period(int start, int end) {
        boolean contains(int minute) {
            return end > start ? minute >= start && minute < end : minute >= start || minute < end;
        }

        @Override public String toString() { return time(start) + "-" + time(end); }
    }

    public static NpcRtpSchedule read(ConfigurationSection config, String world) {
        String base = "rtp.worlds." + world + ".npc-schedule.";
        boolean enabled = config.getBoolean(base + "enabled", false);
        String zone = config.getString(base + "timezone", "").trim();
        return parse(enabled, zone, config.getStringList(base + "periods"));
    }

    public static NpcRtpSchedule parse(boolean enabled, String timezone, Object rawPeriods) {
        ZoneId zone;
        try {
            zone = timezone == null || timezone.isBlank() ? ZoneId.systemDefault() : ZoneId.of(timezone.trim());
        } catch (DateTimeException error) {
            throw new IllegalArgumentException("NPC 开放时区无效");
        }
        List<String> values = periods(rawPeriods);
        if (values.size() > 32) throw new IllegalArgumentException("NPC 开放时间最多 32 段");
        List<Period> periods = new ArrayList<>();
        for (String value : values) {
            String[] pair = value.trim().split("-", -1);
            if (pair.length != 2) throw new IllegalArgumentException("开放时间格式应为 HH:mm-HH:mm");
            int start = minute(pair[0].trim(), false);
            int end = minute(pair[1].trim(), true);
            if (start == end) throw new IllegalArgumentException("开始与结束时间不能相同；全天开放请用 00:00-24:00");
            periods.add(new Period(start, end));
        }
        if (enabled && periods.isEmpty()) throw new IllegalArgumentException("启用 NPC 开放计划前请至少设置一个时间段");
        return new NpcRtpSchedule(enabled, zone, List.copyOf(periods));
    }

    public static List<String> periods(Object value) {
        if (value == null) return List.of();
        if (value instanceof Collection<?> values) {
            List<String> out = new ArrayList<>();
            for (Object item : values) {
                if (!(item instanceof String text)) throw new IllegalArgumentException("开放时间必须是文本");
                if (!text.isBlank()) out.add(text.trim());
            }
            return out;
        }
        if (!(value instanceof String text)) throw new IllegalArgumentException("开放时间必须是文本或文本列表");
        return text.lines().flatMap(line -> List.of(line.split(",")).stream())
                .map(String::trim).filter(s -> !s.isEmpty()).toList();
    }

    public boolean open(Instant now) {
        if (!enabled) return true;
        LocalTime time = now.atZone(zone).toLocalTime();
        int minute = time.getHour() * 60 + time.getMinute();
        return periods.stream().anyMatch(period -> period.contains(minute));
    }

    public List<String> values() { return periods.stream().map(Period::toString).toList(); }

    public String summary() { return enabled ? String.join(", ", values()) : ""; }

    private static int minute(String value, boolean end) {
        if (end && value.equals("24:00")) return 1440;
        if (!value.matches("(?:[01][0-9]|2[0-3]):[0-5][0-9]"))
            throw new IllegalArgumentException("开放时间须为 00:00 到 23:59，结束时间可使用 24:00");
        return Integer.parseInt(value.substring(0, 2)) * 60 + Integer.parseInt(value.substring(3));
    }

    private static String time(int minute) { return "%02d:%02d".formatted(minute / 60, minute % 60); }
}
