package com.lunarboreal.creator;

import com.lunarboreal.api.service.CreatorBadgeService;
import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.dialog.DialogResponseView;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import io.papermc.paper.registry.data.dialog.input.SingleOptionDialogInput.OptionEntry;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickCallback;
import net.kyori.adventure.text.event.ClickEvent;
import org.bukkit.entity.Player;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.BiConsumer;

final class CreatorDialog {
    private static final int WIDTH = 270;
    private static final ClickCallback.Options RESPONSE = ClickCallback.Options.builder()
            .uses(1).lifetime(Duration.ofMinutes(15)).build();

    record Fields(String platform, String accountName, String accountId, String homepage, String prefix) {
        static Fields blank() { return new Fields(CreatorPlatform.DOUYIN.id(), "", "", "", ""); }
        static Fields from(CreatorApplication previous) {
            return new Fields(previous.platform().id(), previous.accountName(), previous.accountId(),
                    previous.homepage(), previous.prefix());
        }
        static Fields from(DialogResponseView response) {
            return new Fields(response.getText("platform"), response.getText("account"),
                    response.getText("identifier"), response.getText("homepage"), response.getText("prefix"));
        }
    }

    private final CreatorModule module;
    CreatorDialog(CreatorModule module) { this.module = module; }

    void form(Player player, long revision, Fields fields, String errorKey) {
        List<DialogBody> body = new ArrayList<>();
        if (errorKey != null) body.add(DialogBody.plainMessage(module.component("form.error." + errorKey), WIDTH));
        body.add(body("copy-link"));
        List<OptionEntry> options = Arrays.stream(CreatorPlatform.values())
                .map(platform -> OptionEntry.create(platform.id(), Component.text(module.platformName(platform)),
                        platform.id().equals(fields.platform())))
                .toList();
        List<DialogInput> inputs = List.of(
                DialogInput.singleOption("platform", text("platform"), options).width(WIDTH).build(),
                input("account", fields.accountName(), CreatorApplication.MAX_ACCOUNT_NAME_LENGTH),
                input("identifier", fields.accountId(), CreatorApplication.MAX_ACCOUNT_ID_LENGTH),
                input("homepage", fields.homepage(), CreatorPlatform.MAX_LINK_LENGTH),
                input("prefix", fields.prefix(), CreatorApplication.MAX_PREFIX_LENGTH));
        ActionButton submit = click(player, "submit", (clicker, response) ->
                module.submit(clicker, revision, Fields.from(response)));
        show(player, body, inputs, DialogType.confirmation(submit, dismiss("cancel")));
    }

    void status(Player player, CreatorApplication current) {
        List<DialogBody> body = new ArrayList<>();
        body.add(DialogBody.plainMessage(module.status(current.status()), WIDTH));
        body.add(DialogBody.plainMessage(Component.text(module.platformName(current.platform()))
                .append(Component.newline()).append(Component.text(current.accountName()))
                .append(Component.newline()).append(Component.text("ID: " + current.accountId())), WIDTH));
        if (current.status() == CreatorApplication.Status.PENDING
                || current.status() == CreatorApplication.Status.APPROVED) {
            body.add(DialogBody.plainMessage(text("prefix-preview")
                    .append(Component.text(current.effectivePrefix(module.prefix()), CreatorBadgeService.COLOR)), WIDTH));
        }
        if (!current.reviewNote().isBlank()) {
            body.add(DialogBody.plainMessage(module.component("notice.reason")
                    .append(Component.text(current.reviewNote())), WIDTH));
        }
        DialogType type = switch (current.status()) {
            case PENDING -> DialogType.confirmation(
                    click(player, "withdraw", (clicker, response) -> confirmWithdraw(clicker, current)),
                    dismiss("close"));
            case APPROVED -> DialogType.multiAction(List.of(
                    ActionButton.builder(text("open-homepage"))
                            .action(DialogAction.staticAction(ClickEvent.openUrl(current.homepage()))).build(),
                    click(player, "edit-prefix", (clicker, response) -> editPrefix(clicker, current, current.prefix(), null))),
                    dismiss("close"), 2);
            case REJECTED, WITHDRAWN, REVOKED -> DialogType.confirmation(
                    click(player, "try-again", (clicker, response) -> form(clicker, current.revision(), Fields.from(current), null)),
                    dismiss("close"));
        };
        show(player, body, List.of(), type);
    }

    void editPrefix(Player player, CreatorApplication current, String value, String errorKey) {
        List<DialogBody> body = new ArrayList<>();
        if (errorKey != null) body.add(body("error." + errorKey));
        body.add(body("prefix-default"));
        show(player, body, List.of(input("prefix", value, CreatorApplication.MAX_PREFIX_LENGTH)),
                DialogType.confirmation(
                        click(player, "save", (clicker, response) ->
                                module.changeOwnPrefix(clicker, current, response.getText("prefix"))),
                        click(player, "cancel", (clicker, response) -> module.open(clicker))));
    }

    private void confirmWithdraw(Player player, CreatorApplication current) {
        show(player, List.of(body("confirm-withdraw")), List.of(), DialogType.confirmation(
                click(player, "withdraw", (clicker, response) -> module.withdraw(clicker, current.revision())),
                click(player, "cancel", (clicker, response) -> module.open(clicker))));
    }

    private DialogInput input(String key, String previous, int maxLength) {
        String initial = previous == null ? "" : previous;
        if (initial.length() > maxLength) {
            initial = initial.substring(0, maxLength);
            if (Character.isHighSurrogate(initial.charAt(initial.length() - 1))) {
                initial = initial.substring(0, initial.length() - 1);
            }
        }
        return DialogInput.text(key, text(key)).width(WIDTH).maxLength(maxLength).initial(initial).build();
    }

    private ActionButton click(Player player, String label, BiConsumer<Player, DialogResponseView> action) {
        var owner = player.getUniqueId();
        return ActionButton.builder(text(label)).action(DialogAction.customClick((response, audience) -> {
            if (!(audience instanceof Player clicker) || !owner.equals(clicker.getUniqueId())) return;
            module.onMain(() -> {
                if (module.isEnabled() && clicker.isOnline() && clicker.hasPermission(CreatorModule.PERMISSION)) {
                    action.accept(clicker, response);
                }
            });
        }, RESPONSE)).build();
    }

    private ActionButton dismiss(String key) { return ActionButton.builder(text(key)).build(); }

    private Component text(String key) { return module.component("form." + key); }
    private DialogBody body(String key) { return DialogBody.plainMessage(text(key), WIDTH); }

    private void show(Player player, List<DialogBody> body, List<DialogInput> inputs, DialogType type) {
        player.showDialog(Dialog.create(builder -> builder.empty()
                .base(DialogBase.builder(text("title").color(CreatorBadgeService.COLOR))
                        .body(body).inputs(inputs).afterAction(DialogBase.DialogAfterAction.CLOSE).build())
                .type(type)));
    }
}
