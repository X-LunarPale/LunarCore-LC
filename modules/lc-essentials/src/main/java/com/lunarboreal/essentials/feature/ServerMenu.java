package com.lunarboreal.essentials.feature;

import com.lunarboreal.essentials.EssentialsModule;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

public final class ServerMenu implements Listener {
    private final EssentialsModule module;
    private final Path file;
    private volatile MenuLayout layout;

    public ServerMenu(EssentialsModule module) {
        this.module = module;
        file = module.dataFolder().toPath().resolve("menu.yml");
        module.saveResource("menu.yml", false);
        reload();
    }

    public void reload() {
        try {
            var yaml = new YamlConfiguration();
            yaml.load(file.toFile());
            layout = MenuLayout.parse(yaml.getValues(false), ServerMenu::isItem);
        } catch (Exception error) {
            module.logger().warning("menu.yml: " + error.getMessage());
            if (layout == null) layout = new MenuLayout("服务器菜单", 3, List.of(),
                    new MenuLayout.Placeholder(false, "GRAY_STAINED_GLASS_PANE", " ", ""),
                    new MenuLayout.BackButton("ARROW", "&e返回主菜单", ""), List.of());
        }
    }

    private static boolean isItem(String value) {
        Material material = Material.getMaterial(value);
        return material != null && !material.isLegacy() && material.isItem() && !material.isAir();
    }

    public Map<String, Object> settings() {
        return Map.of("layout", layout, "materials", Arrays.stream(Material.values())
                .filter(m -> isItem(m.name())).map(Material::name).toList());
    }

    public synchronized MenuLayout save(Map<String, Object> values) throws IOException {
        var next = MenuLayout.parse(values, ServerMenu::isItem);
        Path temp = Files.createTempFile(file.getParent(), "menu-", ".tmp");
        try {
            next.yaml().save(temp.toFile());
            Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            layout = next;
            return next;
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private Component text(String value) {
        return module.api().messages().parse(value).decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE);
    }

    public void open(Player player) {
        MenuLayout current = layout;
        open(player, current, null);
    }

    private void open(Player player, MenuLayout current, MenuLayout.Submenu submenu) {
        int rows = submenu == null ? current.rows() : submenu.rows();
        String title = submenu == null ? current.title() : submenu.title();
        List<MenuLayout.Button> items = submenu == null ? current.items() : submenu.items();
        var menu = new Menu(current, submenu == null ? "" : submenu.id(), items);
        menu.inventory = Bukkit.createInventory(menu, rows * 9, text(title));
        if (current.placeholder().enabled()) {
            ItemStack filler = icon(current.placeholder().material(), current.placeholder().name(),
                    current.placeholder().lore());
            for (int slot = 0; slot < menu.inventory.getSize(); slot++) menu.inventory.setItem(slot, filler);
        }
        for (var button : items) menu.inventory.setItem(button.slot(), icon(button.material(), button.name(), button.lore()));
        if (submenu != null) {
            int backSlot = menu.inventory.getSize() - 1;
            menu.inventory.setItem(backSlot, icon(current.backButton().material(),
                    current.backButton().name(), current.backButton().lore()));
        }
        player.openInventory(menu.inventory);
    }

    private ItemStack icon(String material, String name, String lore) {
        ItemStack stack = new ItemStack(Material.valueOf(material));
        stack.editMeta(meta -> {
            meta.displayName(text(name));
            meta.lore(lore.lines().map(this::text).toList());
        });
        return stack;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void click(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof Menu menu)) return;
        event.setCancelled(true);
        if (menu.used || !(event.getWhoClicked() instanceof Player player)
                || event.getClick() != ClickType.LEFT && event.getClick() != ClickType.RIGHT) return;
        for (var button : menu.items) {
            if (event.getRawSlot() != button.slot()) continue;
            if (button.command().isEmpty() && button.submenu().isEmpty()) return;
            menu.used = true;
            module.runTask(() -> {
                if (!player.isOnline() || player.getOpenInventory().getTopInventory().getHolder() != menu) return;
                if (layout != menu.snapshot) { open(player); return; }
                if (!button.submenu().isEmpty()) {
                    MenuLayout.Submenu submenu = layout.submenus().stream()
                            .filter(page -> page.id().equals(button.submenu())).findFirst().orElse(null);
                    if (submenu == null) { open(player); return; }
                    open(player, layout, submenu);
                    return;
                }
                player.closeInventory();
                if (player.hasPermission("lc.essentials.menu")) player.chat("/" + button.command());
            });
            return;
        }
        if (!menu.submenuId.isEmpty() && event.getRawSlot() == menu.inventory.getSize() - 1) {
            menu.used = true;
            module.runTask(() -> {
                if (!player.isOnline() || player.getOpenInventory().getTopInventory().getHolder() != menu) return;
                if (layout != menu.snapshot) { open(player); return; }
                open(player);
            });
        }
    }

    @EventHandler
    public void drag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof Menu) event.setCancelled(true);
    }

    public void close() {
        for (Player player : Bukkit.getOnlinePlayers())
            if (player.getOpenInventory().getTopInventory().getHolder() instanceof Menu) player.closeInventory();
    }

    private static final class Menu implements InventoryHolder {
        private final MenuLayout snapshot;
        private final String submenuId;
        private final List<MenuLayout.Button> items;
        private Inventory inventory;
        private boolean used;

        Menu(MenuLayout snapshot, String submenuId, List<MenuLayout.Button> items) {
            this.snapshot = snapshot;
            this.submenuId = submenuId;
            this.items = items;
        }
        @Override public Inventory getInventory() { return inventory; }
    }
}
