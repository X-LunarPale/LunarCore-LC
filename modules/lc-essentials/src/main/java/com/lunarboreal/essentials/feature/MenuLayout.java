package com.lunarboreal.essentials.feature;

import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.configuration.ConfigurationSection;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;

public record MenuLayout(String title, int rows, List<Button> items, Placeholder placeholder,
                         BackButton backButton, List<Submenu> submenus) {
    public record Button(int slot, String material, String name, String lore, String command, String submenu) {
        Map<String, Object> fields() {
            return Map.of("slot", slot, "material", material, "name", name, "lore", lore,
                    "command", command, "submenu", submenu);
        }
    }

    public record Placeholder(boolean enabled, String material, String name, String lore) {
        Map<String, Object> fields() {
            return Map.of("enabled", enabled, "material", material, "name", name, "lore", lore);
        }
    }

    public record BackButton(String material, String name, String lore) {
        Map<String, Object> fields() {
            return Map.of("material", material, "name", name, "lore", lore);
        }
    }

    public record Submenu(String id, String title, int rows, List<Button> items) {
        Map<String, Object> fields() {
            return Map.of("id", id, "title", title, "rows", rows,
                    "items", items.stream().map(Button::fields).toList());
        }
    }

    public static MenuLayout parse(Map<?, ?> fields, Predicate<String> isItem) {
        String title = text(fields, "title", 64, "");
        if (title.isEmpty()) throw new IllegalArgumentException("请输入菜单标题");
        int rows = number(fields.get("rows"), 1, 6);
        var items = buttons(fields.get("items"), rows, isItem, false);

        var placeholderFields = map(fields.get("placeholder"));
        boolean placeholderEnabled = bool(placeholderFields.get("enabled"), !placeholderFields.isEmpty());
        String placeholderMaterial = material(placeholderFields, "material", "GRAY_STAINED_GLASS_PANE", isItem);
        var placeholder = new Placeholder(placeholderEnabled, placeholderMaterial,
                text(placeholderFields, "name", 80, ""), text(placeholderFields, "lore", 512, ""));

        var backFields = map(fields.get("backButton"));
        var backButton = new BackButton(material(backFields, "material", "ARROW", isItem),
                text(backFields, "name", 80, "&e返回主菜单"), text(backFields, "lore", 512, ""));

        Object rawSubmenus = fields.get("submenus");
        if (rawSubmenus != null && !(rawSubmenus instanceof List<?>))
            throw new IllegalArgumentException("二级菜单列表无效");
        List<?> entries = rawSubmenus instanceof List<?> list ? list : List.of();
        if (entries.size() > 12) throw new IllegalArgumentException("最多创建 12 个二级菜单");
        var submenus = new ArrayList<Submenu>();
        var ids = new HashSet<String>();
        for (Object entry : entries) {
            if (!(entry instanceof Map<?, ?> submenu)) throw new IllegalArgumentException("二级菜单格式无效");
            String id = text(submenu, "id", 32, "");
            if (!id.matches("[a-z0-9_-]{1,32}") || !ids.add(id))
                throw new IllegalArgumentException("二级菜单标识无效或重复");
            String submenuTitle = text(submenu, "title", 64, "");
            if (submenuTitle.isEmpty()) throw new IllegalArgumentException("请输入二级菜单标题");
            int submenuRows = number(submenu.get("rows"), 1, 6);
            List<Button> submenuItems = buttons(submenu.get("items"), submenuRows, isItem, true);
            if (submenuItems.stream().anyMatch(button -> button.slot() == submenuRows * 9 - 1))
                throw new IllegalArgumentException("二级菜单最后一格由返回按钮保留");
            submenus.add(new Submenu(id, submenuTitle, submenuRows, submenuItems));
        }
        for (Button button : items) {
            if (!button.submenu().isEmpty() && !ids.contains(button.submenu()))
                throw new IllegalArgumentException("按钮指向不存在的二级菜单：" + button.submenu());
        }
        return new MenuLayout(title, rows, List.copyOf(items), placeholder, backButton, List.copyOf(submenus));
    }

    private static List<Button> buttons(Object raw, int rows, Predicate<String> isItem, boolean submenuPage) {
        if (!(raw instanceof List<?> entries) || entries.size() > rows * 9)
            throw new IllegalArgumentException("菜单物品列表无效");
        var items = new ArrayList<Button>();
        var occupied = new HashSet<Integer>();
        for (Object entry : entries) {
            if (!(entry instanceof Map<?, ?> item)) throw new IllegalArgumentException("菜单物品格式无效");
            int slot = number(item.get("slot"), 0, rows * 9 - 1);
            if (!occupied.add(slot)) throw new IllegalArgumentException("菜单格子重复");
            String material = material(item, "material", "", isItem);
            String name = text(item, "name", 80, "");
            String lore = text(item, "lore", 512, "");
            String command = text(item, "command", 256, "");
            if (command.startsWith("/")) command = command.substring(1).strip();
            String submenu = text(item, "submenu", 32, "");
            if (name.isEmpty()) throw new IllegalArgumentException("请输入物品名称");
            if (submenuPage && !submenu.isEmpty())
                throw new IllegalArgumentException("二级菜单不能再打开其他菜单");
            if (!submenu.isEmpty() && !submenu.matches("[a-z0-9_-]{1,32}"))
                throw new IllegalArgumentException("二级菜单标识无效");
            if (!submenu.isEmpty() && !command.isEmpty())
                throw new IllegalArgumentException("按钮不能同时执行命令和打开二级菜单");
            if (!command.isEmpty() && !command.matches("[\\p{L}0-9_:.+-]+(?: .*)?"))
                throw new IllegalArgumentException("请输入单条玩家命令");
            items.add(new Button(slot, material, name, lore, command, submenu));
        }
        return items;
    }

    private static String material(Map<?, ?> fields, String key, String fallback, Predicate<String> isItem) {
        String value = text(fields, key, 80, fallback).toUpperCase(Locale.ROOT);
        if (!isItem.test(value)) throw new IllegalArgumentException("无效的物品材质：" + value);
        return value;
    }

    private static Map<?, ?> map(Object value) {
        if (value instanceof ConfigurationSection section) return section.getValues(false);
        return value instanceof Map<?, ?> result ? result : Map.of();
    }

    private static boolean bool(Object value, boolean fallback) {
        if (value == null) return fallback;
        if (value instanceof Boolean result) return result;
        throw new IllegalArgumentException("菜单占位图标设置无效");
    }

    private static int number(Object value, int min, int max) {
        if (value instanceof Number n && n.doubleValue() == n.intValue()
                && n.intValue() >= min && n.intValue() <= max) return n.intValue();
        throw new IllegalArgumentException("菜单行数或格子序号无效");
    }

    private static String text(Map<?, ?> fields, String key, int limit, String fallback) {
        Object value = fields.get(key);
        if (value == null) return fallback;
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
        file.set("placeholder", placeholder.fields());
        file.set("backButton", backButton.fields());
        file.set("submenus", submenus.stream().map(Submenu::fields).toList());
        return file;
    }
}
