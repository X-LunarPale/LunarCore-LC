package com.lunarboreal.report;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.SkullMeta;

import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

final class ReportMenu implements Listener {
    private static final int PLAYERS_PER_PAGE = 45;
    private static final int[] CATEGORY_SLOTS = {9, 11, 13, 15, 17};

    private final ReportModule module;

    ReportMenu(ReportModule module) {
        this.module = module;
    }

    void choosePlayer(Player viewer, int requestedPage) {
        var players = Bukkit.getOnlinePlayers().stream()
                .filter(candidate -> module.canReport(viewer, candidate))
                .sorted(Comparator.comparing(Player::getName, String.CASE_INSENSITIVE_ORDER))
                .toList();
        int lastPage = Math.max(0, (players.size() - 1) / PLAYERS_PER_PAGE);
        int page = Math.clamp(requestedPage, 0, lastPage);
        Menu menu = menu(viewer, 54, module.component("gui.players"));
        int first = page * PLAYERS_PER_PAGE;
        for (int index = first; index < Math.min(first + PLAYERS_PER_PAGE, players.size()); index++) {
            Player candidate = players.get(index);
            UUID targetId = candidate.getUniqueId();
            ItemStack head = new ItemStack(Material.PLAYER_HEAD);
            var meta = (SkullMeta) head.getItemMeta();
            meta.setOwningPlayer(candidate);
            meta.displayName(Component.text(candidate.getName(), NamedTextColor.WHITE)
                    .decoration(TextDecoration.ITALIC, false));
            head.setItemMeta(meta);
            menu.item(index - first, head, () -> module.chooseCategory(viewer, Bukkit.getPlayer(targetId)));
        }
        if (players.isEmpty()) put(menu, 22, Material.PAPER, "gui.empty", null);
        if (page > 0) put(menu, 45, Material.ARROW, "gui.previous", () -> choosePlayer(viewer, page - 1));
        if (page < lastPage) put(menu, 53, Material.ARROW, "gui.next", () -> choosePlayer(viewer, page + 1));
        viewer.openInventory(menu.inventory);
    }

    void chooseCategory(Player viewer, Player target) {
        UUID targetId = target.getUniqueId();
        Menu menu = menu(viewer, 27, module.component("gui.category", "player", Component.text(target.getName())));
        var categories = PlayerReport.Category.values();
        for (int index = 0; index < categories.length; index++) {
            PlayerReport.Category category = categories[index];
            put(menu, CATEGORY_SLOTS[index], category.icon, category.messageKey(),
                    () -> module.submit(viewer, targetId, category));
        }
        put(menu, 22, Material.ARROW, "gui.back", () -> choosePlayer(viewer, 0));
        viewer.openInventory(menu.inventory);
    }

    private Menu menu(Player player, int size, Component title) {
        Menu menu = new Menu(player.getUniqueId());
        menu.inventory = Bukkit.createInventory(menu, size, title);
        return menu;
    }

    private void put(Menu menu, int slot, Material material, String label, Runnable action) {
        ItemStack item = new ItemStack(material);
        var meta = item.getItemMeta();
        meta.displayName(module.component(label).decoration(TextDecoration.ITALIC, false));
        item.setItemMeta(meta);
        menu.item(slot, item, action);
    }

    @EventHandler
    public void click(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof Menu menu)) return;
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player viewer) || !menu.owner.equals(viewer.getUniqueId())
                || event.getClick() != ClickType.LEFT || menu.used) return;
        Runnable action = menu.actions.get(event.getRawSlot());
        if (action == null) return;
        menu.used = true;
        module.runTask(() -> {
            if (!viewer.isOnline() || viewer.getOpenInventory().getTopInventory().getHolder() != menu) return;
            viewer.closeInventory();
            if (module.ready() && viewer.hasPermission(ReportModule.PERMISSION)) action.run();
        });
    }

    @EventHandler
    public void drag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof Menu) event.setCancelled(true);
    }

    void closeAll() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (player.getOpenInventory().getTopInventory().getHolder() instanceof Menu) player.closeInventory();
        }
    }

    private static final class Menu implements InventoryHolder {
        private final UUID owner;
        private final Map<Integer, Runnable> actions = new HashMap<>();
        private Inventory inventory;
        private boolean used;

        private Menu(UUID owner) {
            this.owner = owner;
        }

        private void item(int slot, ItemStack item, Runnable action) {
            inventory.setItem(slot, item);
            if (action != null) actions.put(slot, action);
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
