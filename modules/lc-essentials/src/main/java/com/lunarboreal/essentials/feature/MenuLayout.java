package com.lunarboreal.essentials.feature;

import org.bukkit.configuration.file.YamlConfiguration;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;

public record MenuLayout(String title, int rows, List<Button> items) {
    public record Button(int slot, String material, String name, String lore, String command) {
        Map<String, Object> fields() {
            return Map.of("slot", slot, "material", material, "name", name, "lore", lore, "command", command);
        }
    }

    public static MenuLayout parse(Map<?, ?> fields, Predicate<String> isItem) {
        String title = text(fields, "title", 64);
        if (title.isEmpty()) throw new IllegalArgumentException("请输入菜单标题");
        int rows = number(fields.get("rows"), 1, 6);
        if (!(fields.get("items") instanceof List<?> entries) || entries.size() > rows * 9)
            throw new IllegalArgumentException("菜单物品列表无效");
        var items = new ArrayList<Button>();
        var occupied = new HashSet<Integer>();
        for (Object entry : entries) {
            if (!(entry instanceof Map<?, ?> item)) throw new IllegalArgumentException("菜单物品格式无效");
            int slot = number(item.get("slot"), 0, rows * 9 - 1);
            if (!occupied.add(slot)) throw new IllegalArgumentException("菜单格子重复");
            String material = text(item, "material", 80).toUpperCase(Locale.ROOT);
            if (!isItem.test(material)) throw new IllegalArgumentException("无效的物品材质：" + material);
            String name = text(item, "name", 80);
            String lore = text(item, "lore", 512);
            String command = text(item, "command", 256);
            if (command.startsWith("/")) command = command.substring(1).strip();
            if (name.isEmpty()) throw new IllegalArgumentException("请输入物品名称");
            if (!command.isEmpty() && !command.matches("[\\p{L}0-9_:.+-]+(?: .*)?"))
                throw new IllegalArgumentException("请输入单条玩家命令");
            items.add(new Button(slot, material, name, lore, command));
        }
        return new MenuLayout(title, rows, List.copyOf(items));
    }

    private static int number(Object value, int min, int max) {
        if (value instanceof Number n && n.doubleValue() == n.intValue() && n.intValue() >= min && n.intValue() <= max)
            return n.intValue();
        throw new IllegalArgumentException("菜单行数或格子序号无效");
    }

    private static String text(Map<?, ?> fields, String key, int limit) {
        Object value = fields.get(key);
        if (value == null && ("lore".equals(key) || "command".equals(key))) return "";
        if (!(value instanceof String s) || s.length() > limit
                || s.chars().anyMatch(c -> Character.isISOControl(c) && !(key.equals("lore") && c == '\n')))
            throw new IllegalArgumentException("菜单字段格式错误：" + key);
        return s.strip();
    }

    public YamlConfiguration yaml() {
        var file = new YamlConfiguration();
        file.set("title", title);
        file.set("rows", rows);
        file.set("items", items.stream().map(Button::fields).toList());
        return file;
    }
}
