package com.lunarboreal.qqauth;

import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.dialog.DialogResponseView;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickCallback;
import net.kyori.adventure.text.event.ClickEvent;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.persistence.PersistentDataType;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Dialog buttons submit directly to QQAuth. Never put passwords into a chat command. */
final class AuthDialog {
    private static final NamespacedKey COMMAND_MODE = new NamespacedKey("lunarcore", "auth_command_mode");
    private final QQAuthModule module;
    private final Map<UUID, Boolean> choices = new HashMap<>();
    private final Map<UUID, Object> screens = new HashMap<>();

    AuthDialog(QQAuthModule module) { this.module = module; }

    private boolean pending(Player p) {
        return module.ready && p.isOnline() && module.connections.get(p.getUniqueId()) == p
                && !module.safetyBlocked(p.getUniqueId(), p.getName()) && !module.authenticated(p);
    }

    private boolean commandMode(Player p) {
        return choices.getOrDefault(p.getUniqueId(), p.getPersistentDataContainer().has(COMMAND_MODE, PersistentDataType.BYTE));
    }

    void prompt(Player p) {
        if (!module.isEnabled()) return;
        module.runTaskLater(() -> {
            if (!pending(p) || screens.containsKey(p.getUniqueId())) return;
            if (commandMode(p)) p.sendMessage(restore());
            else show(p, null);
        }, 5L);
    }

    void enable(Player p) {
        if (module.authenticated(p)) p.getPersistentDataContainer().remove(COMMAND_MODE);
        else if (pending(p)) {
            choices.put(p.getUniqueId(), false);
            show(p, null);
        }
        p.sendMessage(text("enabled"));
    }

    void retry(Player p, String message) {
        if (pending(p) && !commandMode(p)) show(p, Messages.render(message));
    }

    void succeeded(Player p) {
        // A connection that has not proved ownership cannot change another player's preference.
        Boolean command = choices.remove(p.getUniqueId());
        if (Boolean.TRUE.equals(command)) p.getPersistentDataContainer().set(COMMAND_MODE, PersistentDataType.BYTE, (byte) 1);
        else if (Boolean.FALSE.equals(command)) p.getPersistentDataContainer().remove(COMMAND_MODE);
        if (screens.remove(p.getUniqueId()) != null) p.closeDialog();
    }

    void disconnect(Player p) {
        screens.remove(p.getUniqueId());
        choices.remove(p.getUniqueId());
    }

    private Component text(String key) { return module.componentMsg("dialog." + key); }
    private Component restore() { return text("restore").clickEvent(ClickEvent.runCommand("/auth gui")); }

    private void show(Player p, Component error) {
        UUID id = p.getUniqueId();
        Object ticket = new Object();
        screens.put(id, ticket);
        boolean register = module.auth.account(p.getName()).isEmpty();
        List<DialogBody> body = new ArrayList<>();
        body.add(DialogBody.plainMessage(module.componentMsg("dialog.account", "player", p.getName())));
        if (error != null) body.add(DialogBody.plainMessage(error));
        if (register) body.add(DialogBody.plainMessage(module.componentMsg("dialog.length",
                "min", module.config().getInt("auth.min-password-length", 10),
                "max", module.config().getInt("auth.max-password-length", 64))));
        body.add(DialogBody.plainMessage(text("visible")));
        List<DialogInput> inputs = new ArrayList<>();
        inputs.add(input("password"));
        if (register) inputs.add(input("confirm"));
        var submit = button(register ? "submit-register" : "submit-login", id, ticket, register, false);
        var command = button("command", id, ticket, register, true);
        p.showDialog(Dialog.create(builder -> builder.empty()
                .base(DialogBase.builder(text(register ? "register" : "login"))
                        .body(body).inputs(inputs).pause(false).canCloseWithEscape(true)
                        .afterAction(DialogBase.DialogAfterAction.CLOSE).build())
                .type(DialogType.multiAction(List.of(submit, command), null, 1))));
    }

    private DialogInput input(String key) {
        return DialogInput.text(key, text(key)).width(248).maxLength(72).build();
    }

    private ActionButton button(String key, UUID owner, Object ticket, boolean register, boolean command) {
        var options = ClickCallback.Options.builder().uses(1).lifetime(Duration.ofMinutes(5)).build();
        return ActionButton.builder(text(key)).width(248).action(DialogAction.customClick((response, audience) -> {
            if (!(audience instanceof Player p) || !owner.equals(p.getUniqueId())) return;
            module.sync(() -> {
                if (!pending(p) || !screens.remove(owner, ticket)) return;
                if (command) useCommands(p, register);
                else submit(p, register, response);
            });
        }, options)).build();
    }

    private void useCommands(Player p, boolean register) {
        choices.put(p.getUniqueId(), true);
        p.sendMessage(restore());
        p.showDialog(Dialog.create(builder -> builder.empty()
                .base(DialogBase.builder(text("command-title")).body(List.of(
                        DialogBody.plainMessage(module.componentMsg(register ? "usage.register" : "usage.login")),
                        DialogBody.plainMessage(text("restore")))).build())
                .type(DialogType.notice(ActionButton.builder(text("done")).build()))));
    }

    static boolean validInput(String password) {
        return password != null && !password.isBlank() && password.length() <= 72
                && password.codePoints().noneMatch(c -> Character.isWhitespace(c) || Character.isISOControl(c));
    }

    private void submit(Player p, boolean register, DialogResponseView response) {
        String password = response.getText("password");
        if (!validInput(password)) { show(p, text("invalid")); return; }
        if (register && !password.equals(response.getText("confirm"))) {
            show(p, module.componentMsg("command.password-mismatch"));
            return;
        }
        AuthCommands.execute(module, p, register ? "register" : "login",
                register ? new String[]{password, password} : new String[]{password});
    }
}
