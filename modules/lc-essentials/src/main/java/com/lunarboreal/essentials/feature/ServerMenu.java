package com.lunarboreal.essentials.feature;

import com.lunarboreal.essentials.EssentialsModule;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.PluginIdentifiableCommand;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.help.GenericCommandHelpTopic;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

public final class ServerMenu implements Listener {
    private static final String PERMISSION = "lc.essentials.menu";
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

    public void refreshHelp() {
        // Paper keeps the old unregistered command in /help after a module reload.
        // The existing /cd alias resolves its target through the same help map.
        var command = Bukkit.getCommandMap().getCommand("menu");
        if (!(command instanceof PluginIdentifiableCommand owned) || owned.getPlugin() != module.plugin()
                || !PERMISSION.equals(command.getPermission())) return;
        var help = Bukkit.getHelpMap();
        var topic = new GenericCommandHelpTopic(command);
        var previous = help.getHelpTopic(topic.getName());
        if (previous != null && previous.getClass() == GenericCommandHelpTopic.class
                && !previous.canSee(Bukkit.getConsoleSender()) && help.getHelpTopics().remove(previous)) {
            help.addTopic(topic);
        }
    }

    public void open(Player player) {
        MenuLayout current = layout;
        open(player, current, null);
    }

    private void open(Player player, MenuLayout current, MenuLayout.Submenu submenu) {
        int rows = submenu == null ? current.rows() : submenu.rows();
        String title = submenu == null ? current.title() : submenu.title();
        List<MenuLayout.Button> items = submenu == null ? current.items() : submenu.items();
        var menu = new Menu(current, submenu);
        menu.inventory = Bukkit.createInventory(menu, rows * 9, text(title));
        if (current.placeholder().enabled()) {
            ItemStack filler = icon(current.placeholder().material(), current.placeholder().name(),
                    current.placeholder().lore());
            for (int slot = 0; slot < menu.inventory.getSize(); slot++) menu.inventory.setItem(slot, filler);
        }
        for (var button : items) {
            Command target = commandFor(button);
            if (!button.command().isEmpty() && target == null) continue;
            menu.inventory.setItem(button.slot(), icon(button.material(), button.name(), button.lore()));
            if (target != null || !button.submenu().isEmpty()) {
                menu.actions.put(button.slot(), new Action(button, target));
            }
        }
        if (submenu != null) {
            int backSlot = menu.inventory.getSize() - 1;
            menu.inventory.setItem(backSlot, icon(current.backButton().material(),
                    current.backButton().name(), current.backButton().lore()));
        }
        player.openInventory(menu.inventory);
    }

    private static Command commandFor(MenuLayout.Button button) {
        return resolveCommand(button.command(), Bukkit.getCommandMap()::getCommand);
    }

    static Command resolveCommand(String command, Function<String, Command> lookup) {
        if (command.isEmpty()) return null;
        return lookup.apply(command.split(" ", 2)[0].toLowerCase(Locale.ROOT));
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
        Action action = menu.actions.get(event.getRawSlot());
        boolean back = menu.submenu != null && event.getRawSlot() == menu.inventory.getSize() - 1;
        if (action == null && !back) return;
        menu.used = true;
        module.runTask(() -> {
            if (!player.isOnline() || player.getOpenInventory().getTopInventory().getHolder() != menu) return;
            if (!player.hasPermission(PERMISSION)) {
                player.closeInventory();
                module.api().messages().send(player, "core.no-permission", "permission", PERMISSION);
                return;
            }
            var current = layout;
            if (back || current != menu.snapshot) {
                open(player);
                return;
            }
            var button = action.button();
            if (!button.submenu().isEmpty()) {
                var target = current.submenus().stream()
                        .filter(page -> page.id().equals(button.submenu())).findFirst().orElse(null);
                open(player, current, target);
                return;
            }
            // A command can disappear or change owners while the inventory is open.
            if (commandFor(button) != action.command()) {
                open(player, current, menu.submenu);
                return;
            }
            player.closeInventory();
            player.chat("/" + button.command());
        });
    }

    @EventHandler
    public void drag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof Menu) event.setCancelled(true);
    }

    public void close() {
        for (Player player : Bukkit.getOnlinePlayers())
            if (player.getOpenInventory().getTopInventory().getHolder() instanceof Menu) player.closeInventory();
    }

    private record Action(MenuLayout.Button button, Command command) {}

    private static final class Menu implements InventoryHolder {
        private final MenuLayout snapshot;
        private final MenuLayout.Submenu submenu;
        private final Map<Integer, Action> actions = new HashMap<>();
        private Inventory inventory;
        private boolean used;

        Menu(MenuLayout snapshot, MenuLayout.Submenu submenu) {
            this.snapshot = snapshot;
            this.submenu = submenu;
        }
        @Override public Inventory getInventory() { return inventory; }
    }
}
