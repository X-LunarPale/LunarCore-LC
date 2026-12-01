package com.lunarboreal.essentials;

import com.lunarboreal.api.LC;
import com.lunarboreal.api.LunarBorealAPI;
import com.lunarboreal.api.audit.AuditLog;
import com.lunarboreal.api.command.CommandRegistry;
import com.lunarboreal.api.command.LcCommand;
import com.lunarboreal.api.message.MessageService;
import com.lunarboreal.api.module.ModuleDescription;
import com.lunarboreal.essentials.commands.PlayerCommands;
import com.lunarboreal.essentials.feature.Guis;
import com.lunarboreal.essentials.feature.VanishManager;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class EnderChestAccessTest {
    @TempDir Path temp;
    private final EssentialsModule module = new EssentialsModule();
    private final Map<String, LcCommand> commands = new HashMap<>();
    private final Set<String> permissions = new HashSet<>();
    private final List<Inventory> opened = new ArrayList<>();
    private final List<String> messages = new ArrayList<>();
    private final Inventory ownChest = proxy(Inventory.class, (name, args) -> null);
    private final Inventory otherChest = proxy(Inventory.class, (name, args) -> null);
    private final Player self = player("Alice", ownChest);
    private final Player other = player("Bob", otherChest);
    private Server previousServer;
    private LunarBorealAPI previousApi;

    @BeforeEach void setup() throws Exception {
        previousServer = Bukkit.getServer();
        previousApi = LC.isLoaded() ? LC.get() : null;
        set(Bukkit.class, null, "server", proxy(Server.class, (name, args) -> switch (name) {
            case "getPlayerExact" -> "Bob".equals(args[0]) ? other : "Alice".equals(args[0]) ? self : null;
            case "getOnlinePlayers" -> List.of(self, other);
            default -> null;
        }));
        var registry = proxy(CommandRegistry.class, (name, args) -> {
            if (name.equals("register")) commands.put(((LcCommand) args[1]).name(), (LcCommand) args[1]);
            return null;
        });
        var messagesApi = proxy(MessageService.class, (name, args) -> {
            if (name.equals("send")) messages.add((String) args[1]);
            return null;
        });
        LC.setInstance(proxy(LunarBorealAPI.class, (name, args) -> switch (name) {
            case "commands" -> registry;
            case "messages" -> messagesApi;
            case "audit" -> proxy(AuditLog.class, (method, values) -> null);
            default -> null;
        }));
        module.init(new ModuleDescription("essentials", "Essentials", "test", "", "", List.of(), List.of(), List.of()),
                temp.toFile(), getClass().getClassLoader(), Logger.getAnonymousLogger());
        set(EssentialsModule.class, module, "vanish", new VanishManager(module));
        PlayerCommands.register(module);
    }

    @AfterEach void cleanup() throws Exception {
        LC.setInstance(previousApi);
        set(Bukkit.class, null, "server", previousServer);
        Guis.READONLY_VIEWERS.remove(self.getUniqueId());
    }

    @Test void shortcutOpensTheExistingPersonalInventory() {
        command().execute(self, "ec", new String[0]);
        assertEquals(List.of(ownChest), opened);
        assertFalse(Guis.READONLY_VIEWERS.contains(self.getUniqueId()));
        assertEquals("lc.essentials.enderchest", command().permission());
    }

    @Test void otherPlayersChestRequiresSeparatePermission() {
        command().execute(self, "ec", new String[]{"Bob"});
        assertTrue(opened.isEmpty());
        assertEquals(List.of("essentials.no-permission-others"), messages);
    }

    @Test void viewingOthersIsReadOnlyUnlessModifyPermissionIsGranted() {
        permissions.add("lc.essentials.enderchest.others");
        command().execute(self, "ec", new String[]{"Bob"});
        assertEquals(List.of(otherChest), opened);
        assertTrue(Guis.READONLY_VIEWERS.contains(self.getUniqueId()));
        Guis.READONLY_VIEWERS.remove(self.getUniqueId());
        permissions.add("lc.essentials.enderchest.modify");
        command().execute(self, "ec", new String[]{"Bob"});
        assertFalse(Guis.READONLY_VIEWERS.contains(self.getUniqueId()));
    }

    private LcCommand command() { return commands.get("enderchest"); }

    private Player player(String playerName, Inventory chest) {
        UUID id = UUID.nameUUIDFromBytes(playerName.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return proxy(Player.class, (name, args) -> switch (name) {
            case "getName" -> playerName;
            case "getUniqueId" -> id;
            case "getEnderChest" -> chest;
            case "hasPermission" -> permissions.contains(args[0]);
            case "openInventory" -> { opened.add((Inventory) args[0]); yield null; }
            default -> null;
        });
    }

    private static void set(Class<?> owner, Object target, String name, Object value) throws Exception {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    @FunctionalInterface private interface Answer { Object answer(String method, Object[] args); }
    @SuppressWarnings("unchecked") private static <T> T proxy(Class<T> type, Answer answer) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (object, method, args) -> {
            if (method.getName().equals("equals")) return object == args[0];
            if (method.getName().equals("hashCode")) return System.identityHashCode(object);
            Object result = answer.answer(method.getName(), args);
            if (result != null || !method.getReturnType().isPrimitive()) return result;
            if (method.getReturnType() == boolean.class) return false;
            if (method.getReturnType() == void.class) return null;
            if (method.getReturnType() == long.class) return 0L;
            if (method.getReturnType() == double.class) return 0d;
            if (method.getReturnType() == float.class) return 0f;
            return 0;
        });
    }
}
