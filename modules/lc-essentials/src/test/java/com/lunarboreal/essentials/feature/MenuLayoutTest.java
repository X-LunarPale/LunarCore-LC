package com.lunarboreal.essentials.feature;

import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class MenuLayoutTest {
    @Test void shippedMenuSurvivesSaveAndReload() throws Exception {
        try (var input = getClass().getResourceAsStream("/menu.yml")) {
            var defaults = YamlConfiguration.loadConfiguration(new InputStreamReader(input, StandardCharsets.UTF_8));
            var layout = MenuLayout.parse(defaults.getValues(false), material -> true);
            assertEquals(3, layout.rows());
            assertEquals(List.of("spawn", "home", "rtp", "signin gui", "enderchest"),
                    layout.items().stream().map(MenuLayout.Button::command).toList());
            assertTrue(layout.placeholder().enabled());
            assertEquals("GRAY_STAINED_GLASS_PANE", layout.placeholder().material());
            assertTrue(layout.submenus().isEmpty());
            var saved = new YamlConfiguration();
            saved.loadFromString(layout.yaml().saveToString());
            assertEquals(layout, MenuLayout.parse(saved.getValues(false), material -> true));
        }
    }

    private MenuLayout layout(Object rows, Object... items) {
        return MenuLayout.parse(Map.of("rows", rows, "title", "Menu", "items", List.of(items)), this::validMaterial);
    }
    private boolean validMaterial(String value) {
        return Set.of("CHEST", "ARROW", "GRAY_STAINED_GLASS_PANE").contains(value);
    }

    @Test void legacyMenuKeepsEmptySlotsAndCommandsWhenSaved() throws Exception {
        var legacy = layout(1, Map.of("slot", 8, "material", "CHEST", "name", "Sign in", "command", "signin"));
        assertFalse(legacy.placeholder().enabled());
        assertTrue(legacy.submenus().isEmpty());
        assertEquals("signin", legacy.items().getFirst().command());
        var saved = new YamlConfiguration();
        saved.loadFromString(legacy.yaml().saveToString());
        assertEquals(legacy, MenuLayout.parse(saved.getValues(false), this::validMaterial));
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

    @Test void missingCommandsAreHiddenAndRegisteredAliasesUseTheirOriginalTarget() {
        Command target = new Command("warp") {
            @Override public boolean execute(CommandSender sender, String label, String[] args) { return true; }
        };
        var registered = Map.of("enderchest", target, "warp", target, "other:spawn", target);
        assertNull(ServerMenu.resolveCommand("", name -> fail("Display item should skip lookup")));
        for (String command : List.of("enderchest", "Warp Mine", "other:spawn"))
            assertSame(target, ServerMenu.resolveCommand(command, registered::get));
        for (String command : List.of("spawn", "home", "rtp", "signin"))
            assertNull(ServerMenu.resolveCommand(command, registered::get));
    }

    @Test void secondLevelMenusAndNavigationSurviveSaveAndReload() throws Exception {
        var child = Map.of("id", "travel", "title", "旅行", "rows", 1, "items", List.of(
                Map.of("slot", 0, "material", "CHEST", "name", "回家", "command", "home")));
        var root = MenuLayout.parse(Map.of("title", "Menu", "rows", 1, "items", List.of(
                Map.of("slot", 0, "material", "CHEST", "name", "传送", "submenu", "travel")),
                "submenus", List.of(child),
                "placeholder", Map.of("enabled", true, "material", "CHEST", "name", " "),
                "backButton", Map.of("material", "CHEST", "name", "Back")),
                this::validMaterial);
        assertEquals("travel", root.items().getFirst().submenu());
        assertEquals("home", root.submenus().getFirst().items().getFirst().command());

        var saved = new YamlConfiguration();
        saved.loadFromString(root.yaml().saveToString());
        assertEquals(root, MenuLayout.parse(saved.getValues(false), this::validMaterial));
    }

    @Test void rejectsBrokenOrRecursiveSubmenusAndReservedBackSlot() {
        assertThrows(IllegalArgumentException.class, () -> MenuLayout.parse(Map.of("title", "Menu", "rows", 1,
                "items", List.of(Map.of("slot", 0, "material", "CHEST", "name", "Link", "submenu", "missing"))),
                this::validMaterial));
        var recursive = Map.of("id", "child", "title", "Child", "rows", 1, "items",
                List.of(Map.of("slot", 0, "material", "CHEST", "name", "Link", "submenu", "other")));
        assertThrows(IllegalArgumentException.class, () -> MenuLayout.parse(
                Map.of("title", "Menu", "rows", 1, "items", List.of(), "submenus", List.of(recursive)),
                this::validMaterial));
        var occupiedBack = Map.of("id", "child", "title", "Child", "rows", 1, "items",
                List.of(Map.of("slot", 8, "material", "CHEST", "name", "Home", "command", "home")));
        assertThrows(IllegalArgumentException.class, () -> MenuLayout.parse(
                Map.of("title", "Menu", "rows", 1, "items", List.of(), "submenus", List.of(occupiedBack)),
                this::validMaterial));
        assertThrows(IllegalArgumentException.class, () -> MenuLayout.parse(
                Map.of("title", "Menu", "rows", 1, "items", List.of(
                        Map.of("slot", 0, "material", "CHEST", "name", "Both", "command", "home", "submenu", "x")),
                        "submenus", List.of(Map.of("id", "x", "title", "X", "rows", 1, "items", List.of()))),
                this::validMaterial));
    }
}
