package com.lunarboreal.essentials.feature;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class MenuLayoutTest {
    @Test void shippedMenuSurvivesSaveAndReload() throws Exception {
        try (var input = getClass().getResourceAsStream("/menu.yml")) {
            var defaults = YamlConfiguration.loadConfiguration(new InputStreamReader(input, StandardCharsets.UTF_8));
            var layout = MenuLayout.parse(defaults.getValues(false), material -> true);
            assertEquals(3, layout.rows());
            assertEquals(List.of("spawn", "home", "rtp", "signin", "enderchest"),
                    layout.items().stream().map(MenuLayout.Button::command).toList());
            var saved = new YamlConfiguration();
            saved.loadFromString(layout.yaml().saveToString());
            assertEquals(layout, MenuLayout.parse(saved.getValues(false), material -> true));
        }
    }

    private MenuLayout layout(Object rows, Object... items) {
        return MenuLayout.parse(Map.of("rows", rows, "title", "Menu", "items", List.of(items)), "CHEST"::equals);
    }

    @Test void validatesSlotsItemsAndSinglePlayerCommands() {
        var button = Map.of("slot", 8, "material", "chest", "name", "Chest", "command", "/warp Mine");
        assertEquals("warp Mine", layout(1, button).items().getFirst().command());
        assertThrows(IllegalArgumentException.class, () -> layout(1, button, button));
        assertThrows(IllegalArgumentException.class, () -> layout(7));
        assertThrows(IllegalArgumentException.class, () -> layout(1.5));
        assertThrows(IllegalArgumentException.class, () -> layout(1, Map.of("slot", 9, "name", "a", "material", "CHEST")));
        assertThrows(IllegalArgumentException.class, () -> layout(1, Map.of("slot", 0, "name", "a", "material", "AIR")));
        assertThrows(IllegalArgumentException.class, () -> layout(1, Map.of("slot", 0, "name", "a",
                "material", "CHEST", "command", "/spawn\nother")));
    }

    @Test void missingOptionalCommandsAreHiddenAndRegisteredAliasesRemainAvailable() {
        var registered = java.util.Set.of("enderchest", "warp", "other:spawn");
        assertTrue(ServerMenu.available("", registered::contains));
        assertTrue(ServerMenu.available("enderchest", registered::contains));
        assertTrue(ServerMenu.available("Warp Mine", registered::contains));
        assertTrue(ServerMenu.available("other:spawn", registered::contains));
        for (String command : List.of("spawn", "home", "rtp", "signin"))
            assertFalse(ServerMenu.available(command, registered::contains), command);
    }
}
