package com.lunarboreal.core.web;

import com.lunarboreal.api.web.HttpException;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.ItemMeta;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

final class PlayerInventoryApiTest {
    private Map<String, Object> request() {
        return new LinkedHashMap<>(Map.of("revision", "a".repeat(64), "displayName", "&bSword",
                "displayNameFormat", "legacy", "amount", 1, "damage", 0,
                "enchantments", List.of(Map.of("key", "minecraft:sharpness", "level", 255)),
                "confirmed", true));
    }

    @Test void acceptsLevel255AndNormalizesNamespacedEnchantments() {
        PlayerInventoryApi.Edit edit = PlayerInventoryApi.parse(request());
        assertEquals(255, edit.enchantments().getFirst().level());
        assertEquals("minecraft:sharpness", edit.enchantments().getFirst().key());
        Map<String, Object> shorthand = request();
        shorthand.put("enchantments", List.of(Map.of("key", "sharpness", "level", 1.0)));
        assertEquals("minecraft:sharpness", PlayerInventoryApi.parse(shorthand).enchantments().getFirst().key());
    }

    @Test void rejectsInvalidNumbersRatherThanTruncatingOrCoercing() {
        for (String field : List.of("amount", "damage")) {
            for (Object value : List.of(-1, 1.5, "2", true, Double.NaN, Double.POSITIVE_INFINITY)) {
                Map<String, Object> body = request();
                body.put(field, value);
                assertEquals(400, assertThrows(HttpException.class, () -> PlayerInventoryApi.parse(body)).status());
            }
        }
        for (Object level : List.of(0, 256, 1.5, "255", Double.NaN)) {
            Map<String, Object> body = request();
            body.put("enchantments", List.of(Map.of("key", "minecraft:sharpness", "level", level)));
            assertThrows(HttpException.class, () -> PlayerInventoryApi.parse(body));
        }
    }

    @Test void rejectsDuplicateEnchantmentsAndUnknownFields() {
        Map<String, Object> body = request();
        body.put("enchantments", List.of(Map.of("key", "minecraft:sharpness", "level", 1),
                Map.of("key", "sharpness", "level", 2)));
        assertThrows(HttpException.class, () -> PlayerInventoryApi.parse(body));
        for (String field : List.of("type", "customData", "nbt")) {
            Map<String, Object> modified = request();
            modified.put(field, "replace");
            assertThrows(HttpException.class, () -> PlayerInventoryApi.parse(modified));
        }
    }

    @Test void requiresExplicitConfirmationAndAnItemRevision() {
        for (Object confirmation : List.of(false, "true", 1)) {
            Map<String, Object> body = request();
            body.put("confirmed", confirmation);
            assertThrows(HttpException.class, () -> PlayerInventoryApi.parse(body));
        }
        Map<String, Object> missing = request();
        missing.remove("revision");
        assertThrows(HttpException.class, () -> PlayerInventoryApi.parse(missing));
    }

    @Test void checksAllPlayerInventorySlotsIncludingArmorAndOffhand() {
        for (int slot = 0; slot <= 40; slot++) assertEquals(slot, PlayerInventoryApi.slot(Integer.toString(slot)));
        for (String invalid : List.of("-1", "41", "0.5", "mainhand", "2147483648"))
            assertThrows(HttpException.class, () -> PlayerInventoryApi.slot(invalid));
    }

    @Test void refusesStaleSlotEdits() {
        String original = PlayerInventoryApi.digest("original item including custom data".getBytes(StandardCharsets.UTF_8));
        String modified = PlayerInventoryApi.digest("moved or changed item".getBytes(StandardCharsets.UTF_8));
        PlayerInventoryApi.requireRevision(original, original);
        assertEquals(409, assertThrows(HttpException.class,
                () -> PlayerInventoryApi.requireRevision(original, modified)).status());
        assertEquals(original, PlayerInventoryApi.digest("original item including custom data".getBytes(StandardCharsets.UTF_8)));
    }

    @Test void supportsBothLegacyAndMiniMessageNames() {
        assertEquals(NamedTextColor.AQUA, PlayerInventoryApi.name("&bSword", "legacy").color());
        assertEquals(NamedTextColor.RED, PlayerInventoryApi.name("<red>Sword</red>", "minimessage").color());
        assertThrows(HttpException.class, () -> {
            Map<String, Object> body = request();
            body.put("displayNameFormat", "html");
            PlayerInventoryApi.parse(body);
        });
    }

    @Test void editsACloneAndPreservesUnrelatedCustomData() {
        TestStack original = new TestStack();
        Map<String, Object> body = request();
        body.put("amount", 3);
        body.put("damage", 31);
        body.put("enchantments", List.of());
        TestStack changed = (TestStack) PlayerInventoryApi.apply(original, PlayerInventoryApi.parse(body));
        assertNotSame(original, changed);
        assertEquals(1, original.getAmount());
        assertEquals(0, original.state.damage);
        assertNull(original.state.name);
        assertEquals(3, changed.getAmount());
        assertEquals(31, changed.state.damage);
        assertEquals(NamedTextColor.AQUA, changed.state.name.color());
        assertEquals(original.state.customData, changed.state.customData);
        assertNotEquals(PlayerInventoryApi.revision(original), PlayerInventoryApi.revision(changed));
    }

    @Test void refusesItemSpecificLimitsBeforeChangingAnything() {
        TestStack original = new TestStack();
        for (Map<String, Object> invalid : List.of(Map.<String, Object>of("amount", 65),
                Map.<String, Object>of("damage", 1562))) {
            Map<String, Object> body = request();
            body.put("enchantments", List.of());
            body.putAll(invalid);
            assertThrows(HttpException.class, () -> PlayerInventoryApi.apply(original, PlayerInventoryApi.parse(body)));
            assertEquals(1, original.getAmount());
            assertEquals(0, original.state.damage);
        }
    }

    private static final class TestStack extends ItemStack {
        private MetaState state = new MetaState();
        private int amount = 1;
        @Override public int getMaxStackSize() { return 64; }
        @Override public int getAmount() { return amount; }
        @Override public void setAmount(int value) { amount = value; }
        @Override public boolean isEmpty() { return false; }
        @Override public ItemMeta getItemMeta() { return state.copy().proxy(); }
        @Override public boolean setItemMeta(ItemMeta value) {
            state = ((MetaState.Handler) Proxy.getInvocationHandler(value)).state;
            return true;
        }
        @Override public TestStack clone() {
            TestStack copy = new TestStack();
            copy.amount = amount;
            copy.state = state.copy();
            return copy;
        }
        @Override public byte[] serializeAsBytes() {
            return (amount + ":" + state.damage + ":" + state.name + ":" + state.customData).getBytes(StandardCharsets.UTF_8);
        }
    }

    private static final class MetaState {
        int damage;
        Component name;
        String customData = "other-plugin:owner=original; lore=unchanged";
        MetaState copy() {
            MetaState result = new MetaState();
            result.damage = damage;
            result.name = name;
            result.customData = customData;
            return result;
        }
        Damageable proxy() {
            return (Damageable) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{Damageable.class},
                    new Handler(this));
        }
        private record Handler(MetaState state) implements java.lang.reflect.InvocationHandler {
            @Override public Object invoke(Object proxy, java.lang.reflect.Method method, Object[] args) {
                return switch (method.getName()) {
                    case "hasMaxDamage" -> true;
                    case "getMaxDamage" -> 1561;
                    case "customName" -> {
                        if (args == null) yield state.name;
                        state.name = (Component) args[0];
                        yield null;
                    }
                    case "setDamage" -> { state.damage = (int) args[0]; yield null; }
                    case "removeEnchantments" -> null;
                    default -> throw new UnsupportedOperationException(method.getName());
                };
            }
        }
    }
}
