package com.lunarboreal.chat;

import com.lunarboreal.api.service.CreatorBadgeService;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;
import java.util.*;

/** Main-thread TAB owner; yields individual fields when another writer replaces them. */
final class TabList {
    static final String DEFAULT_NAME_FORMAT = "{world} {title} {creator} {player}";
    static final String PREVIOUS_NAME_FORMAT = "{world} {title} {player}";
    static final String LEGACY_NAME_FORMAT = "{world} {player}";
    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.builder().character('&').hexColors().useUnusualXRepeatedCharacterHexFormat().build();
    private static final class View {
        Component originalName, originalHeader, originalFooter, lastName, lastHeader, lastFooter;
        Component desiredName, lastTitle, lastBadge;
        boolean nameOwned, headerOwned, footerOwned, headerBlocked, footerBlocked;
    }
    private final ChatModule module;
    private final Map<UUID, View> previous = new HashMap<>();
    private BukkitTask task;
    private BukkitTask appearanceTask;
    private BukkitTask queuedRefresh;
    record NameColor(String permission, int priority, TextColor color) {}
    private List<NameColor> nameColors = List.of();
    TabList(ChatModule module) { this.module=module; }
    static long period(long seconds) { return Math.max(1,Math.min(3600,seconds))*20L; }
    static String nameFormat(org.bukkit.configuration.file.FileConfiguration config) {
        if(config.contains("tablist.player-name-format",true))return config.getString("tablist.player-name-format",DEFAULT_NAME_FORMAT);
        if(config.contains("tablist.name-format",true))return config.getString("tablist.name-format",DEFAULT_NAME_FORMAT);
        return config.getString("tablist.player-name-format",DEFAULT_NAME_FORMAT);
    }
    static boolean needsTitles(ConfigurationSection config) {
        return config.getBoolean("nameplate.enabled", false)
                || config.getBoolean("format.enabled", true) && config.getBoolean("format.title.enabled", true)
                || config.getBoolean("tablist.enabled", true) && config.getBoolean("tablist.show-current-title", true);
    }
    void restart() {
        stop();
        nameColors = nameColors(module.config().getConfigurationSection("tablist.name-colors"));
        boolean titles = needsTitles(module.config());
        boolean enabled = module.config().getBoolean("tablist.enabled", true);
        if (titles || enabled) {
            refreshAppearance(titles, false);
            appearanceTask = module.runTaskTimer(() -> refreshAppearance(titles, enabled), 20L, 20L);
        }
        if (!enabled) return;
        refresh(); long ticks=period(module.config().getLong("tablist.refresh-seconds",5));
        task=module.runTaskTimer(this::refresh,ticks,ticks);
    }
    void stop() {
        if(task!=null){task.cancel();task=null;}
        if(appearanceTask!=null){appearanceTask.cancel();appearanceTask=null;}
        if (queuedRefresh != null) {
            queuedRefresh.cancel();
            queuedRefresh = null;
        }
        for(Player p:Bukkit.getOnlinePlayers())restore(p);
        previous.clear();
        module.formatter.appearance.clear();
    }

    void requestRefresh() {
        if (task == null || queuedRefresh != null) return;
        queuedRefresh = module.runTask(() -> {
            queuedRefresh = null;
            refresh();
        });
    }

    void forget(Player p){restore(p);previous.remove(p.getUniqueId());}
    static boolean stillOwns(Component current,Component last,boolean owned){return owned&&Objects.equals(current,last);}
    static boolean defaultListName(Component current, String username) {
        return current == null || username.equals(ChatFormatter.plain(current));
    }
    private void restore(Player p){
        View v=previous.get(p.getUniqueId());if(v==null)return;
        if(stillOwns(p.playerListName(),v.lastName,v.nameOwned))p.playerListName(v.originalName);
        Component h=empty(p.playerListHeader()),f=empty(p.playerListFooter());
        Component restoreH=stillOwns(h,v.lastHeader,v.headerOwned)?v.originalHeader:h;
        Component restoreF=stillOwns(f,v.lastFooter,v.footerOwned)?v.originalFooter:f;
        if(!h.equals(restoreH)||!f.equals(restoreF))p.sendPlayerListHeaderAndFooter(restoreH,restoreF);
    }
    private static Component empty(Component value){return value==null?Component.empty():value;}
    private boolean externalProvider(){
        for(String name:List.of("TAB","PlayerListPlus","AnimatedNames","PlayerScoreboard"))if(Bukkit.getPluginManager().isPluginEnabled(name))return true;
        return false;
    }
    void refresh(){
        double tps=20,mspt=0;
        try{tps=Bukkit.getServer().getTPS()[0];mspt=Bukkit.getServer().getAverageTickTime();}catch(LinkageError ignored){}
        String header=String.join("<newline>",module.config().getStringList("tablist.header"));
        String footer=String.join("<newline>",module.config().getStringList("tablist.footer"));
        String name=nameFormat(module.config());boolean foreign=externalProvider();Set<UUID>online=new HashSet<>();
        CreatorBadgeService badges = foreign ? null : module.creatorBadges();
        for(Player p:Bukkit.getOnlinePlayers()){
            online.add(p.getUniqueId());
            if(foreign){restore(p);previous.remove(p.getUniqueId());continue;}
            View v=previous.computeIfAbsent(p.getUniqueId(),ignored->{View created=new View();created.originalHeader=empty(p.playerListHeader());created.originalFooter=empty(p.playerListFooter());
                created.headerBlocked=!created.originalHeader.equals(Component.empty());created.footerBlocked=!created.originalFooter.equals(Component.empty());return created;});
            if(v.headerOwned&&!empty(p.playerListHeader()).equals(v.lastHeader)){v.headerOwned=false;v.headerBlocked=true;}
            if(v.footerOwned&&!empty(p.playerListFooter()).equals(v.lastFooter)){v.footerOwned=false;v.footerBlocked=true;}
            Map<String,String>vars=module.vars("player",p.getName(),"world_name",ChatFormatter.MM.escapeTags(p.getWorld().getName()),"ping",p.getPing(),"online",Bukkit.getOnlinePlayers().size(),"max_players",Bukkit.getMaxPlayers(),"tps",String.format(Locale.ROOT,"%.2f",Math.min(20,tps)),"mspt",String.format(Locale.ROOT,"%.2f",mspt));
            Component title=currentTitle(p);var titleTag=Placeholder.component("title",title);var display=Placeholder.component("displayname",colorName(p.displayName(),nameColors,p::hasPermission));var world=Placeholder.component("world",module.formatter.appearance.world(p.getWorld().getName(), p.getWorld().getKey().toString()));
            v.lastTitle = title;
            var playerTag=Placeholder.component("player_name",colorName(Component.text(p.getName()),nameColors,p::hasPermission));
            Component nextH=v.headerBlocked?empty(p.playerListHeader()):render(p,header,vars,display,titleTag,world);
            Component nextF=v.footerBlocked?empty(p.playerListFooter()):render(p,footer,vars,display,titleTag,world);
            if(!v.headerBlocked){v.lastHeader=nextH;v.headerOwned=true;}if(!v.footerBlocked){v.lastFooter=nextF;v.footerOwned=true;}
            if(!nextH.equals(empty(p.playerListHeader()))||!nextF.equals(empty(p.playerListFooter())))p.sendPlayerListHeaderAndFooter(nextH,nextF);
            if (name != null && !name.isBlank()) {
                Component current = p.playerListName();
                v.nameOwned = stillOwns(current, v.lastName, v.nameOwned);
                if (!v.nameOwned && !defaultListName(current, p.getName())) continue;
                Component badge = badge(badges, p.getUniqueId());
                String template = nameTemplate(module.formatter.titleTokens(name), title, badge);
                Component desired = render(p, template, vars, display, titleTag, world, playerTag,
                        Placeholder.component("creator", badge));
                if (!v.nameOwned) v.originalName = current;
                if (!v.nameOwned || !Objects.equals(v.desiredName, desired)) {
                    if (!Objects.equals(desired, current)) p.playerListName(desired);
                    // The server can normalize the Component before returning it.
                    v.lastName = p.playerListName();
                    v.desiredName = desired;
                }
                v.nameOwned = true;
                v.lastBadge = badge;
            }
        }
        previous.keySet().retainAll(online);
    }
    static List<NameColor> nameColors(ConfigurationSection config){
        if(config==null)return List.of();
        List<NameColor> result=new ArrayList<>();
        for(String key:config.getKeys(false)){
            ConfigurationSection row=config.getConfigurationSection(key);if(row==null)continue;
            TextColor color=ChatAppearance.color(row.getString("color"));if(color==null)continue;
            result.add(new NameColor(row.getString("permission",""),row.getInt("priority",0),color));
        }
        result.sort(Comparator.comparingInt(NameColor::priority).reversed());
        return List.copyOf(result);
    }
    static Component colorName(Component name,List<NameColor> colors,java.util.function.Predicate<String> permission){
        for(NameColor rule:colors)if(rule.permission().isBlank()||permission.test(rule.permission()))return name.color(rule.color());
        return name;
    }
    private Component currentTitle(Player p){
        if(!module.config().getBoolean("tablist.show-current-title",true))return Component.empty();
        return module.formatter.appearance.cachedTitle(p);
    }
    private void refreshAppearance(boolean titles, boolean tabEnabled) {
        boolean rendersTab = tabEnabled && !externalProvider();
        String template = rendersTab ? nameFormat(module.config()) : "";
        boolean rendersNames = template != null && !template.isBlank();
        CreatorBadgeService badges = rendersNames ? module.creatorBadges() : null;
        boolean changed = false;
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (titles) {
                module.formatter.appearance.refresh(player, token -> module.api().placeholders().apply(player, token));
            }
            if (!rendersTab) continue;
            View view = previous.get(player.getUniqueId());
            if (view == null || !Objects.equals(view.lastTitle, currentTitle(player))) {
                changed = true;
                continue;
            }
            if (rendersNames) {
                Component current = player.playerListName();
                if (view.nameOwned) {
                    changed |= !Objects.equals(current, view.lastName)
                            || !Objects.equals(view.lastBadge, badge(badges, player.getUniqueId()));
                } else {
                    changed |= defaultListName(current, player.getName());
                }
            }
        }
        if (changed || tabEnabled && !rendersTab && !previous.isEmpty()) refresh();
    }
    private static Component badge(CreatorBadgeService badges, UUID playerId) {
        return badges == null ? Component.empty() : badges.badge(playerId, false);
    }
    static Component vendorTitle(String raw){
        return ChatAppearance.vendorTitle(raw);
    }
    static String withoutEmptyTitle(String template,Component title){
        if(!PlainTextComponentSerializer.plainText().serialize(title).isBlank())return template;
        return template.replaceAll("(?i)(?:\\{title}|<title>|%lc_(?:playertitle_current|titles_title)%|%playertitle_use%)\\s*","").strip();
    }
    static Component renderTitle(String sanitizedMiniMessage){return ChatFormatter.SAFE_MM.deserialize(sanitizedMiniMessage);}
    static String nameTemplate(String template, Component title, Component badge) {
        return ChatFormatter.withCreatorToken(withoutEmptyTitle(template, title), badge)
                .replace("{player}", "<player_name>");
    }
    static Component renderName(String template,Component displayName,Component title){
        return ChatFormatter.MM.deserialize(nameTemplate(template, title, Component.empty()).replace("{title}","<title>"),
                Placeholder.component("displayname",displayName),Placeholder.component("title",title),
                Placeholder.component("player_name", displayName));
    }
    private Component render(Player player,String template,Map<String,String>vars,net.kyori.adventure.text.minimessage.tag.resolver.TagResolver...tags){
        String text=ChatFormatter.withDisplayTokens(module.formatter.titleTokens(template),Component.text("title"));
        for(var e:vars.entrySet())text=text.replace("{"+e.getKey()+"}",e.getValue());
        var matcher=java.util.regex.Pattern.compile("%[A-Za-z0-9_.:-]+%").matcher(text);StringBuilder out=new StringBuilder();
        List<net.kyori.adventure.text.minimessage.tag.resolver.TagResolver> resolvers=new ArrayList<>(Arrays.asList(tags));
        int index=0;
        while(matcher.find()){
            String token=matcher.group(),raw=module.api().placeholders().apply(player,token),key="papi"+index++;
            Component value=raw==null||raw.equals(token)?Component.empty():LEGACY.deserialize(raw.replace('§','&'));
            resolvers.add(Placeholder.component(key,value));matcher.appendReplacement(out,"<"+key+">");
        }
        matcher.appendTail(out);return ChatFormatter.MM.deserialize(out.toString(),resolvers.toArray(net.kyori.adventure.text.minimessage.tag.resolver.TagResolver[]::new));
    }
}
