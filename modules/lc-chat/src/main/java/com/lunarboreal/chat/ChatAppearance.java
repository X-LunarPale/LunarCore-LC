package com.lunarboreal.chat;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.regex.Pattern;

/** 世界显示名与称号缓存；不修改世界目录或存档标识。 */
final class ChatAppearance {
    static final String TITLE_PLACEHOLDER = "%playerTitle_use%";
    static final String DEFAULT_COLOR = "#55ffff";
    private static final Pattern PLACEHOLDER = Pattern.compile("%[A-Za-z0-9_.:-]+%");
    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.builder()
            .character('&').hexColors().useUnusualXRepeatedCharacterHexFormat().build();
    record WorldLabel(String world, String name, String color) {
        Map<String, String> view() { return Map.of("world", world, "name", name, "color", color); }
    }
    private record Settings(Map<String, WorldLabel> worlds, Map<String, WorldLabel> normalizedWorlds,
                            String color, boolean brackets, boolean title, String placeholder) {}
    private volatile Settings settings = new Settings(Map.of(), Map.of(), DEFAULT_COLOR, false, true, TITLE_PLACEHOLDER);
    private final Map<UUID, Component> titles = new ConcurrentHashMap<>();

    void load(ConfigurationSection format) {
        if (format == null) return;
        List<WorldLabel> aliases = labels(format.getMapList("worlds.aliases"));
        Map<String, WorldLabel> worlds = new LinkedHashMap<>();
        for (WorldLabel alias : aliases) worlds.put(alias.world(), alias);
        Map<String, WorldLabel> normalized = new LinkedHashMap<>();
        worlds.forEach((world, alias) -> normalized.putIfAbsent(normalizeWorld(world), alias));
        String placeholder = format.getString("title.placeholder", TITLE_PLACEHOLDER);
        if (placeholder == null || !PLACEHOLDER.matcher(placeholder).matches()) placeholder = TITLE_PLACEHOLDER;
        settings = new Settings(Map.copyOf(worlds), Map.copyOf(normalized), format.getString("worlds.default-color", DEFAULT_COLOR), format.getBoolean("worlds.brackets", false),
                format.getBoolean("title.enabled", true), placeholder);
        titles.clear();
    }

    static List<WorldLabel> labels(List<? extends Map<?, ?>> rows) {
        List<WorldLabel> result = new ArrayList<>();
        for (Map<?, ?> row : rows) {
            String world = Objects.toString(row.get("world"), "").strip();
            if (world.isEmpty()) continue;
            String name = Objects.toString(row.get("name"), world).strip();
            String color = Objects.toString(row.get("color"), DEFAULT_COLOR).strip();
            result.add(new WorldLabel(world, name.isEmpty() ? world : name, color));
        }
        return List.copyOf(result);
    }

    static TextColor color(String value) {
        if (value == null) return null;
        return value.startsWith("#") ? TextColor.fromHexString(value) : NamedTextColor.NAMES.value(value);
    }

    Component world(String world) {
        return world(world, null);
    }

    Component world(String world, String key) {
        Settings current = settings;
        WorldLabel label = worldLabel(current, world, key);
        String name = label == null ? world : label.name();
        Component result = Component.text(current.brackets() ? "[" + name + "]" : name);
        TextColor color = color(label == null ? current.color() : label.color());
        return color == null ? result : result.color(color);
    }

    String worldName(String world) { return worldName(world, null); }

    String worldName(String world, String key) {
        WorldLabel label = worldLabel(settings, world, key);
        return label == null ? world : label.name();
    }

    private static WorldLabel worldLabel(Settings settings, String world, String key) {
        WorldLabel label = settings.worlds().get(world);
        if (label == null && key != null) label = settings.worlds().get(key);
        if (label == null) label = settings.normalizedWorlds().get(normalizeWorld(world));
        if (label == null && key != null) label = settings.normalizedWorlds().get(normalizeWorld(key));
        if (label != null) return label;
        for (String candidate : new String[]{world, key}) {
            if (candidate == null || !candidate.contains(":")) continue;
            label = settings.worlds().get(candidate.substring(candidate.indexOf(':') + 1));
            if (label != null) return label;
        }
        return null;
    }

    private static String normalizeWorld(String world) { return world.replace(':', '_'); }

    List<Map<String, String>> aliases() {
        return settings.worlds().values().stream().sorted(java.util.Comparator.comparing(WorldLabel::world))
                .map(WorldLabel::view).toList();
    }

    boolean showChatTitle() { return settings.title(); }
    String titlePlaceholder() { return settings.placeholder(); }
    Component cachedTitle(Player player) { return titles.getOrDefault(player.getUniqueId(), Component.empty()); }
    void forget(UUID player) { titles.remove(player); }
    void clear() { titles.clear(); }

    void refresh(Player player, Function<String, String> resolve) {
        titles.put(player.getUniqueId(), resolveTitle(settings.placeholder(), resolve));
    }

    static Component resolveTitle(String configured, Function<String, String> resolve) {
        for (String token : List.of(Objects.toString(configured, TITLE_PLACEHOLDER), "%lc_playertitle_current%", "%lc_titles_title%")) {
            if (token.isBlank()) continue;
            String raw;
            try { raw = resolve.apply(token); } catch (RuntimeException ex) { continue; }
            if (raw == null || raw.equals(token) || PLACEHOLDER.matcher(raw).find()) continue;
            // A resolved empty title means the player has no equipped title.
            return token.equals("%lc_titles_title%") ? TabList.renderTitle(raw) : vendorTitle(raw);
        }
        return Component.empty();
    }

    static Component vendorTitle(String raw) {
        if (raw == null || raw.isBlank() || PLACEHOLDER.matcher(raw).find()) return Component.empty();
        Component parsed = LEGACY.deserialize(raw.replace('§', '&'));
        String plain = ChatFormatter.plain(parsed).strip();
        return List.of("未佩戴", "未装备", "无称号", "none").contains(plain) || plain.isBlank()
                ? Component.empty() : parsed;
    }
}
