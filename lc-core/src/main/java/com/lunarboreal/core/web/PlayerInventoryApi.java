package com.lunarboreal.core.web;

import com.lunarboreal.api.web.HttpException;
import com.lunarboreal.api.web.WebContext;
import com.lunarboreal.core.message.LcMessageService;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Online inventory operations run together on the game thread, including the revision check. */
final class PlayerInventoryApi {
    private static final MiniMessage MM = MiniMessage.miniMessage();
    private static final Set<String> FIELDS = Set.of("revision", "displayName", "displayNameFormat",
            "amount", "damage", "enchantments", "confirmed");

    record EnchantEdit(String key, int level) {}
    record Edit(String revision, String displayName, String format, int amount, int damage,
                List<EnchantEdit> enchantments) {}

    void register(WebServer web) {
        web.registerPermission("core.players.inventory.view", "查看在线玩家背包", web);
        web.registerPermission("core.players.inventory.manage", "编辑在线玩家背包", web);
        web.routes.add("GET", "/api/players/{uuid}/inventory", "core.players.inventory.view",
                false, ctx -> ctx.json(ctx.sync(() -> snapshot(online(ctx)))), web, "core");
        web.routes.add("POST", "/api/players/{uuid}/inventory/{slot}", "core.players.inventory.manage",
                false, ctx -> {
                    Edit edit = parse(ctx.bodyMap());
                    int slot = slot(ctx.pathParam("slot"));
                    Map<String, Object> result = ctx.sync(() -> {
                        Player player = online(ctx);
                        ItemStack before = player.getInventory().getItem(slot);
                        requireRevision(edit.revision(), revision(before));
                        if (empty(before)) throw HttpException.badRequest("空槽位没有可编辑的物品");
                        ItemStack after = apply(before, edit);
                        Map<String, Object> oldValue = project(slot, before);
                        Map<String, Object> newValue = project(slot, after);
                        player.getInventory().setItem(slot, after);
                        player.updateInventory();
                        web.audit((WebContextImpl) ctx, "player.inventory.edit", Json.GSON.toJson(Json.of(
                                "uuid", player.getUniqueId().toString(), "player", player.getName(),
                                "slot", slot, "before", oldValue, "after", newValue)));
                        Map<String, Object> out = snapshot(player);
                        out.put("ok", true);
                        out.put("message", "物品已保存");
                        return out;
                    });
                    ctx.json(result);
                }, web, "core");
    }

    private static Player online(WebContext ctx) {
        UUID id;
        try { id = UUID.fromString(ctx.pathParam("uuid")); }
        catch (IllegalArgumentException ex) { throw HttpException.badRequest("玩家 UUID 无效"); }
        Player player = Bukkit.getPlayer(id);
        if (player == null || !player.isOnline()) throw new HttpException(409, "玩家已离线，请在上线后重新打开背包");
        return player;
    }

    static int slot(String value) {
        try {
            int slot = Integer.parseInt(value);
            if (slot >= 0 && slot <= 40) return slot;
        } catch (NumberFormatException ignored) {}
        throw HttpException.badRequest("背包槽位必须在 0 到 40 之间");
    }

    static Edit parse(Map<String, Object> body) {
        if (!FIELDS.containsAll(body.keySet())) throw HttpException.badRequest("包含不可编辑的物品字段");
        if (!Boolean.TRUE.equals(body.get("confirmed"))) throw HttpException.badRequest("请确认物品修改");
        String revision = string(body.get("revision"), "revision", 80);
        if (!revision.matches("[a-f0-9]{64}")) throw HttpException.badRequest("物品版本无效，请刷新背包");
        String name = string(body.get("displayName"), "displayName", 1024);
        String format = string(body.get("displayNameFormat"), "displayNameFormat", 16);
        if (!format.equals("legacy") && !format.equals("minimessage"))
            throw HttpException.badRequest("物品名称格式无效");
        int amount = integer(body.get("amount"), "物品数量", 1, 99);
        int damage = integer(body.get("damage"), "损耗", 0, Integer.MAX_VALUE);
        if (!(body.get("enchantments") instanceof List<?> values) || values.size() > 256)
            throw HttpException.badRequest("附魔列表无效");
        Map<String, EnchantEdit> edits = new LinkedHashMap<>();
        for (Object value : values) {
            if (!(value instanceof Map<?, ?> enchant) || !enchant.keySet().equals(Set.of("key", "level")))
                throw HttpException.badRequest("附魔格式无效");
            String key = string(enchant.get("key"), "附魔类型", 256);
            NamespacedKey parsed = NamespacedKey.fromString(key);
            if (parsed == null) throw HttpException.badRequest("附魔类型无效");
            key = parsed.toString();
            int level = integer(enchant.get("level"), "附魔等级", 1, 255);
            if (edits.putIfAbsent(key, new EnchantEdit(key, level)) != null)
                throw HttpException.badRequest("同一种附魔不能重复");
        }
        return new Edit(revision, name, format, amount, damage, List.copyOf(edits.values()));
    }

    private static String string(Object value, String label, int max) {
        if (!(value instanceof String text) || text.length() > max)
            throw HttpException.badRequest(label + " 必须为不超过 " + max + " 个字符的文本");
        return text;
    }

    private static int integer(Object value, String label, int min, int max) {
        if (!(value instanceof Number number)) throw HttpException.badRequest(label + " 必须为整数");
        double numeric = number.doubleValue();
        if (!Double.isFinite(numeric) || numeric != Math.rint(numeric) || numeric < min || numeric > max)
            throw HttpException.badRequest(label + " 必须在 " + min + " 到 " + max + " 之间");
        return (int) numeric;
    }

    static Component name(String text, String format) {
        try { return MM.deserialize(format.equals("legacy") ? LcMessageService.convertLegacy(text) : text); }
        catch (RuntimeException ex) { throw HttpException.badRequest("物品名称格式无效"); }
    }

    static void requireRevision(String expected, String actual) {
        if (!expected.equals(actual)) throw new HttpException(409, "该槽位物品已变化，请刷新后重新编辑");
    }

    static String digest(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }

    static String revision(ItemStack item) {
        return digest(empty(item) ? new byte[0] : item.serializeAsBytes());
    }

    private static boolean empty(ItemStack item) {
        return item == null || item.isEmpty();
    }

    private static int durability(ItemStack item, ItemMeta meta) {
        if (!(meta instanceof Damageable damageable)) return 0;
        return damageable.hasMaxDamage() ? damageable.getMaxDamage() : item.getType().getMaxDurability();
    }

    static ItemStack apply(ItemStack before, Edit edit) {
        if (edit.amount() > before.getMaxStackSize()) throw HttpException.badRequest("数量超过该物品的堆叠上限");
        ItemStack after = before.clone();
        ItemMeta meta = after.getItemMeta();
        if (meta == null) throw HttpException.badRequest("该物品不支持编辑");
        int maxDamage = durability(before, meta);
        if (edit.damage() > maxDamage) throw HttpException.badRequest("损耗超过该物品的耐久度上限");
        List<Map.Entry<Enchantment, Integer>> enchants = new ArrayList<>();
        for (EnchantEdit requested : edit.enchantments()) {
            Enchantment enchantment = Registry.ENCHANTMENT.get(NamespacedKey.fromString(requested.key()));
            if (enchantment == null) throw HttpException.badRequest("未知附魔：" + requested.key());
            if (!(meta instanceof EnchantmentStorageMeta) && !enchantment.canEnchantItem(before))
                throw HttpException.badRequest("该附魔不适用于此物品：" + requested.key());
            for (var previous : enchants) {
                if (enchantment.conflictsWith(previous.getKey()) || previous.getKey().conflictsWith(enchantment))
                    throw HttpException.badRequest("附魔互相冲突：" + requested.key() + " / " + previous.getKey().getKey());
            }
            enchants.add(Map.entry(enchantment, requested.level()));
        }
        meta.customName(edit.displayName().isEmpty() ? null : name(edit.displayName(), edit.format()));
        if (meta instanceof Damageable damageable) damageable.setDamage(edit.damage());
        if (meta instanceof EnchantmentStorageMeta stored) {
            for (Enchantment enchantment : new ArrayList<>(stored.getStoredEnchants().keySet()))
                stored.removeStoredEnchant(enchantment);
            for (var enchantment : enchants) stored.addStoredEnchant(enchantment.getKey(), enchantment.getValue(), true);
        } else {
            meta.removeEnchantments();
            for (var enchantment : enchants) meta.addEnchant(enchantment.getKey(), enchantment.getValue(), true);
        }
        if (!after.setItemMeta(meta)) throw HttpException.badRequest("物品数据不兼容");
        after.setAmount(edit.amount());
        return after;
    }

    private static Map<String, Object> project(int slot, ItemStack item) {
        if (empty(item)) return Json.of("slot", slot, "empty", true, "type", "minecraft:air", "amount", 0,
                "revision", revision(item));
        ItemMeta meta = item.getItemMeta();
        Map<Enchantment, Integer> enchants = meta instanceof EnchantmentStorageMeta stored
                ? stored.getStoredEnchants() : item.getEnchantments();
        List<Map<String, Object>> enchantments = enchants.entrySet().stream()
                .sorted(Comparator.comparing(entry -> entry.getKey().getKey().toString()))
                .map(entry -> Json.of("key", entry.getKey().getKey().toString(), "level", entry.getValue())).toList();
        return Json.of("slot", slot, "empty", false, "type", item.getType().getKey().toString(),
                "amount", item.getAmount(), "maxStackSize", item.getMaxStackSize(),
                "displayName", meta != null && meta.hasCustomName() ? MM.serialize(meta.customName()) : "",
                "plainDisplayName", meta != null && meta.hasCustomName()
                        ? PlainTextComponentSerializer.plainText().serialize(meta.customName()) : "",
                "displayNameFormat", "minimessage",
                "damage", meta instanceof Damageable damageable ? damageable.getDamage() : 0,
                "maxDurability", durability(item, meta), "enchantments", enchantments,
                "customData", meta == null ? "" : meta.getAsComponentString(), "revision", revision(item));
    }

    private static Map<String, Object> snapshot(Player player) {
        List<Map<String, Object>> slots = new ArrayList<>(41);
        StringBuilder revisions = new StringBuilder();
        for (int slot = 0; slot <= 40; slot++) {
            Map<String, Object> item = project(slot, player.getInventory().getItem(slot));
            slots.add(item);
            revisions.append(item.get("revision"));
        }
        List<Enchantment> available = new ArrayList<>();
        Registry.ENCHANTMENT.forEach(available::add);
        available.sort(Comparator.comparing(enchantment -> enchantment.getKey().toString()));
        List<Map<String, Object>> enchantments = available.stream().map(enchantment -> Json.of(
                "key", enchantment.getKey().toString(),
                "name", PlainTextComponentSerializer.plainText().serialize(enchantment.description()),
                "maxLevel", enchantment.getMaxLevel(), "editableMaxLevel", 255,
                "conflicts", available.stream().filter(other -> !other.equals(enchantment)
                        && (enchantment.conflictsWith(other) || other.conflictsWith(enchantment)))
                        .map(other -> other.getKey().toString()).toList())).toList();
        return Json.of("player", Json.of("uuid", player.getUniqueId().toString(), "name", player.getName(), "online", true),
                "revision", digest(revisions.toString().getBytes(StandardCharsets.UTF_8)),
                "slots", slots, "enchantments", enchantments);
    }
}
