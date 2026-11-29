package com.lunarboreal.chat;

import com.lunarboreal.api.LC;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextReplacementConfig;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.OfflinePlayer;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** 聊天格式化工具。 */
final class ChatFormatter {

    private record FormatGroup(String id, String permission, int priority, String format) {}

    static final MiniMessage MM = MiniMessage.miniMessage();
    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacyAmpersand();
    private static final Pattern URL = Pattern.compile("(?i)\\bhttps?://[^\\s]+");
    private static final Pattern PERSONAL_PLACEHOLDER = Pattern.compile("%[A-Za-z0-9_.:-]+%");
    private static final String CREATOR_SLOT = "(?:\\{creator}|<creator>|%lc_creator_badge%)";
    private static final Pattern CREATOR_TOKEN = Pattern.compile(CREATOR_SLOT, Pattern.CASE_INSENSITIVE);
    private static final Pattern EMPTY_CREATOR = Pattern.compile(CREATOR_SLOT + "\\h*", Pattern.CASE_INSENSITIVE);
    private static final String TAG_CONTENT = "[^<>'\"\\\\]|\\\\.|'[^'\\\\]*(?:\\\\.[^'\\\\]*)*'|\"[^\"\\\\]*(?:\\\\.[^\"\\\\]*)*\"";
    private static final Pattern TAG_OR_PLAYER = Pattern.compile("\\\\.|<(?:" + TAG_CONTENT + ")*+>|\\{player}");

    private volatile List<FormatGroup> groups = List.of();
    private String itemPlaceholder = "[item]";
    private boolean mentions;
    private String mentionColor = "<gold>";
    final ChatAppearance appearance = new ChatAppearance();

    void load(ConfigurationSection format) {
        appearance.load(format);
        List<FormatGroup> list = new ArrayList<>();
        ConfigurationSection gs = format == null ? null : format.getConfigurationSection("groups");
        if (gs != null) {
            for (String id : gs.getKeys(false)) {
                ConfigurationSection g = gs.getConfigurationSection(id);
                if (g == null) continue;
                list.add(new FormatGroup(id, g.getString("permission", ""), g.getInt("priority", 0),
                        g.getString("format", "<displayname>: <message>")));
            }
        }
        list.sort(Comparator.comparingInt(FormatGroup::priority).reversed());
        if (list.isEmpty()) list.add(new FormatGroup("default", "", 0, "<displayname><aqua>: <white><message>"));
        groups = list;
        if (format != null) {
            itemPlaceholder = format.getString("item-placeholder", "[item]");
            mentions = format.getBoolean("mentions.enabled", true);
            mentionColor = format.getString("mentions.color", "<gold>");
        }
    }

    String formatFor(Player player) {
        for (FormatGroup g : groups) {
            if (g.permission().isEmpty() || player.hasPermission(g.permission())) return g.format();
        }
        return groups.getLast().format();
    }

    String defaultFormat() {
        for (FormatGroup group : groups) if (group.id().equals("default")) return group.format();
        return groups.getLast().format();
    }

    /** 替换文本变量与 %lc_..% 变量，再解析 MiniMessage。 */
    static Component render(OfflinePlayer context, String template, Map<String, String> vars, TagResolver... resolvers) {
        String text = template;
        if (vars != null) {
            for (Map.Entry<String, String> e : vars.entrySet()) {
                text = text.replace("{" + e.getKey() + "}", e.getValue() == null ? "" : e.getValue());
            }
        }
        try {
            text = LC.get().placeholders().apply(context, text);
        } catch (RuntimeException ignored) {
            // 变量服务不可用时忽略
        }
        return MM.deserialize(text, resolvers);
    }

    /** 把玩家输入的文本转为组件（按权限决定颜色、链接、物品展示）。 */
    Component playerText(Player player, String raw) {
        boolean color = player.hasPermission("lc.chat.color");
        Component c = color ? LEGACY.deserialize(raw) : Component.text(raw);
        if (player.hasPermission("lc.chat.url")) {
            c = c.replaceText(TextReplacementConfig.builder().match(URL)
                    .replacement((m, b) -> b.clickEvent(ClickEvent.openUrl(m.group()))
                            .hoverEvent(HoverEvent.showText(Component.text("打开链接"))).decoration(net.kyori.adventure.text.format.TextDecoration.UNDERLINED, true))
                    .build());
        }
        if (!itemPlaceholder.isEmpty() && raw.contains(itemPlaceholder) && player.hasPermission("lc.chat.item")) {
            ItemStack item = player.getInventory().getItemInMainHand();
            if (!item.getType().isAir()) {
                Component itemComp = Component.text("[").append(item.effectiveName()).append(Component.text(" x" + item.getAmount() + "]"))
                        .color(net.kyori.adventure.text.format.NamedTextColor.AQUA)
                        .hoverEvent(item.asHoverEvent());
                c = c.replaceText(TextReplacementConfig.builder().matchLiteral(itemPlaceholder).replacement(itemComp).once().build());
            }
        }
        return c;
    }

    /** @玩家 高亮，返回被提及的在线玩家。 */
    Component highlightMentions(Component message, String plain, List<Player> mentioned) {
        if (!mentions || !plain.contains("@")) return message;
        Component result = message;
        for (Player p : org.bukkit.Bukkit.getOnlinePlayers()) {
            String tag = "@" + p.getName();
            if (plain.toLowerCase().contains(tag.toLowerCase())) {
                mentioned.add(p);
                Component hl = MM.deserialize(mentionColor + MM.escapeTags(tag));
                result = result.replaceText(TextReplacementConfig.builder()
                        .match(Pattern.compile(Pattern.quote(tag), Pattern.CASE_INSENSITIVE)).replacement(hl).build());
            }
        }
        return result;
    }

    Component formatChat(Player player, Component message, Component creator) {
        Component title = appearance.cachedTitle(player);
        return formatLine(player, formatFor(player), player.getWorld().getName(), player.getName(),
                player.displayName(), title, creator, message);
    }

    Component formatVirtualChat(String worldName, String name, Component message) {
        // A virtual speaker must not inherit the triggering player's placeholder values.
        String template = PERSONAL_PLACEHOLDER.matcher(withCreatorToken(
                        withDisplayTokens(titleTokens(defaultFormat()), Component.empty()), Component.empty())).replaceAll("")
                .replace("{player}", MM.escapeTags(name))
                .replace("{world_name}", MM.escapeTags(worldName));
        return MM.deserialize(template,
                Placeholder.component("world", appearance.world(worldName)),
                Placeholder.component("title", Component.empty()),
                Placeholder.component("displayname", Component.text(name)),
                Placeholder.component("message", message));
    }

    static String withDisplayTokens(String template, Component title) {
        return TabList.withoutEmptyTitle(template, title).replace("{world}", "<world>")
                .replace("{title}", "<title>");
    }

    static String withCreatorToken(String template, Component badge) {
        if (badge.equals(Component.empty())) return EMPTY_CREATOR.matcher(template).replaceAll("");
        var explicit = CREATOR_TOKEN.matcher(template);
        if (explicit.find()) return explicit.replaceAll("<creator>");

        // Skip MiniMessage arguments such as "/msg {player}" when placing the badge by the visible name.
        var slots = TAG_OR_PLAYER.matcher(template);
        while (slots.find()) {
            String slot = slots.group();
            if (slot.equals("{player}") || slot.equalsIgnoreCase("<displayname>") || slot.equalsIgnoreCase("<player_name>")) {
                return template.substring(0, slots.start()) + "<creator> " + template.substring(slots.start());
            }
        }
        return template;
    }

    String titleTokens(String template) {
        return template.replace(appearance.titlePlaceholder(), "{title}")
                .replace(ChatAppearance.TITLE_PLACEHOLDER, "{title}")
                .replace("%lc_playertitle_current%", "{title}").replace("%lc_titles_title%", "{title}");
    }

    Component formatLine(OfflinePlayer context, String template, String world, String name, Component displayName,
                         Component title, Component message) {
        return formatLine(context, template, world, name, displayName, title, Component.empty(), message);
    }

    Component formatLine(OfflinePlayer context, String template, String world, String name, Component displayName,
                         Component title, Component creator, Component message) {
        if (!appearance.showChatTitle()) title = Component.empty();
        String worldKey = context instanceof Player player ? player.getWorld().getKey().toString() : null;
        return render(context, withCreatorToken(withDisplayTokens(titleTokens(template), title), creator),
                Map.of("player", MM.escapeTags(name), "world_name", MM.escapeTags(world)),
                Placeholder.component("world", appearance.world(world, worldKey)),
                Placeholder.component("title", title),
                Placeholder.component("creator", creator),
                Placeholder.component("displayname", displayName),
                Placeholder.component("message", message));
    }

    static String plain(Component c) {
        return PlainTextComponentSerializer.plainText().serialize(c);
    }

    /** 仅允许颜色/装饰/渐变/彩虹/重置的 MiniMessage（用于玩家可控文本，如昵称，防止 click/hover/insert/selector 注入）。 */
    static final MiniMessage SAFE_MM = MiniMessage.builder()
            .tags(TagResolver.resolver(net.kyori.adventure.text.minimessage.tag.standard.StandardTags.color(),
                    net.kyori.adventure.text.minimessage.tag.standard.StandardTags.decorations(),
                    net.kyori.adventure.text.minimessage.tag.standard.StandardTags.gradient(),
                    net.kyori.adventure.text.minimessage.tag.standard.StandardTags.rainbow(),
                    net.kyori.adventure.text.minimessage.tag.standard.StandardTags.reset()))
            .build();

    /** 玩家昵称：& 颜色码或受限 MiniMessage。 */
    static Component nick(String raw) {
        if (raw == null) return Component.empty();
        if (raw.indexOf('<') >= 0 && raw.indexOf('>') > raw.indexOf('<')) return SAFE_MM.deserialize(raw);
        return LEGACY.deserialize(raw);
    }

    static Component legacyOrMini(String raw) {
        if (raw == null) return Component.empty();
        if (raw.indexOf('<') >= 0 && raw.indexOf('>') > raw.indexOf('<')) return MM.deserialize(raw);
        return LEGACY.deserialize(raw);
    }
}
