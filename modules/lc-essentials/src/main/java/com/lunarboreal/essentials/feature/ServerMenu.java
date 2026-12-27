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
import java.util.function.Predicate;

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
            if (layout == null) layout = new MenuLayout("服务器菜单", 3, List.of());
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
        var menu = new Menu(current);
        menu.inventory = Bukkit.createInventory(menu, current.rows() * 9, text(current.title()));
        for (var button : current.items()) {
            if (!available(button.command(), name -> Bukkit.getCommandMap().getCommand(name) != null)) continue;
            ItemStack stack = new ItemStack(Material.valueOf(button.material()));
            stack.editMeta(meta -> {
                meta.displayName(text(button.name()));
                meta.lore(button.lore().lines().map(this::text).toList());
            });
            menu.inventory.setItem(button.slot(), stack);
        }
        player.openInventory(menu.inventory);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void click(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof Menu menu)) return;
        event.setCancelled(true);
        if (menu.used || !(event.getWhoClicked() instanceof Player player)
                || event.getClick() != ClickType.LEFT && event.getClick() != ClickType.RIGHT) return;
        for (var button : menu.snapshot.items()) {
            if (event.getRawSlot() != button.slot() || button.command().isEmpty()) continue;
            menu.used = true;
            // Leave the inventory transaction before switching screens or running a command.
            module.runTask(() -> {
                if (!player.isOnline() || player.getOpenInventory().getTopInventory().getHolder() != menu) return;
                player.closeInventory();
                if (layout != menu.snapshot) { open(player); return; }
                if (player.hasPermission("lc.essentials.menu")
                        && available(button.command(), name -> Bukkit.getCommandMap().getCommand(name) != null))
                    player.chat("/" + button.command());
            });
            return;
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

    static boolean available(String command, Predicate<String> registered) {
        return command.isEmpty() || registered.test(command.split(" ", 2)[0].toLowerCase(java.util.Locale.ROOT));
    }

    private static final class Menu implements InventoryHolder {
        private final MenuLayout snapshot;
        private Inventory inventory;
        private boolean used;

        Menu(MenuLayout snapshot) { this.snapshot = snapshot; }
        @Override public Inventory getInventory() { return inventory; }
    }
}
