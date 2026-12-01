package com.lunarboreal.world;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerPortalEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.persistence.PersistentDataType;

import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Restores a shared nether's vanilla fallback to the world that the player entered from. */
final class NetherPortalReturnListener implements Listener {
    static final NamespacedKey ORIGIN_KEY = new NamespacedKey("lunarcore", "nether_portal_origin");
    private final Map<UUID, Origin> pending = new HashMap<>();
    private final WorldModule module;

    NetherPortalReturnListener(WorldModule module) { this.module = module; }

    record Origin(UUID world, UUID nether) {
        byte[] encode() {
            return ByteBuffer.allocate(32)
                    .putLong(world.getMostSignificantBits()).putLong(world.getLeastSignificantBits())
                    .putLong(nether.getMostSignificantBits()).putLong(nether.getLeastSignificantBits()).array();
        }

        static Origin decode(byte[] bytes) {
            if (bytes == null || bytes.length != 32) return null;
            ByteBuffer buffer = ByteBuffer.wrap(bytes);
            return new Origin(new UUID(buffer.getLong(), buffer.getLong()), new UUID(buffer.getLong(), buffer.getLong()));
        }
    }

    // Run before ordinary portal-link plugins; their explicitly configured targets may override this fallback.
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void route(PlayerPortalEvent event) {
        if (!module.config().getBoolean("nether-portals.restore-source-world", true)
                || event.getCause() != PlayerTeleportEvent.TeleportCause.NETHER_PORTAL) return;
        World from = event.getFrom().getWorld();
        Location to = event.getTo();
        if (from == null || to == null || to.getWorld() == null
                || from.getEnvironment() != World.Environment.NETHER
                || to.getWorld().getEnvironment() != World.Environment.NORMAL) return;
        Origin origin = Origin.decode(event.getPlayer().getPersistentDataContainer().get(ORIGIN_KEY, PersistentDataType.BYTE_ARRAY));
        if (origin == null || !from.getUID().equals(origin.nether())) return;
        World primary = Bukkit.getWorlds().getFirst();
        if (!to.getWorld().getUID().equals(primary.getUID())) return;
        World original = Bukkit.getWorld(origin.world());
        if (original == null || original.getEnvironment() != World.Environment.NORMAL) {
            event.setCancelled(true);
            module.msg(event.getPlayer(), "portal.origin-unavailable");
            return;
        }
        if (original.getUID().equals(primary.getUID())) return;
        Location corrected = to.clone();
        corrected.setWorld(original);
        event.setTo(corrected);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void rememberPortal(PlayerPortalEvent event) { remember(event); }

    @EventHandler(priority = EventPriority.MONITOR)
    public void remember(PlayerTeleportEvent event) {
        UUID player = event.getPlayer().getUniqueId();
        pending.remove(player);
        if (event.isCancelled() || event.getCause() != PlayerTeleportEvent.TeleportCause.NETHER_PORTAL) return;
        World from = event.getFrom().getWorld();
        World to = event.getTo() == null ? null : event.getTo().getWorld();
        if (from == null || to == null || from.getEnvironment() != World.Environment.NORMAL
                || to.getEnvironment() != World.Environment.NETHER) return;
        pending.put(player, new Origin(from.getUID(), to.getUID()));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void changedWorld(PlayerChangedWorldEvent event) {
        Origin origin = pending.remove(event.getPlayer().getUniqueId());
        if (origin != null && origin.world().equals(event.getFrom().getUID())
                && origin.nether().equals(event.getPlayer().getWorld().getUID())) {
            event.getPlayer().getPersistentDataContainer().set(ORIGIN_KEY, PersistentDataType.BYTE_ARRAY, origin.encode());
        } else if (event.getPlayer().getWorld().getEnvironment() == World.Environment.NETHER) {
            event.getPlayer().getPersistentDataContainer().remove(ORIGIN_KEY);
        }
    }

    @EventHandler
    public void quit(PlayerQuitEvent event) { pending.remove(event.getPlayer().getUniqueId()); }
}
