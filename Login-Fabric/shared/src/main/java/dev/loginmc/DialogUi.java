package dev.loginmc;

import net.minecraft.core.Holder;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.common.ClientboundShowDialogPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.server.dialog.ActionButton;
import net.minecraft.server.dialog.CommonButtonData;
import net.minecraft.server.dialog.CommonDialogData;
import net.minecraft.server.dialog.ConfirmationDialog;
import net.minecraft.server.dialog.Dialog;
import net.minecraft.server.dialog.DialogAction;
import net.minecraft.server.dialog.Input;
import net.minecraft.server.dialog.action.CustomAll;
import net.minecraft.server.dialog.body.DialogBody;
import net.minecraft.server.dialog.body.PlainMessage;
import net.minecraft.server.dialog.input.TextInput;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Builds the vanilla dialog screens (Minecraft 1.21.6+). Button clicks come back as a
 * ServerboundCustomClickActionPacket, caught in ClickActionMixin.
 * All dialog class usage is kept in this one file.
 */
final class DialogUi {

    static final String NAMESPACE = "loginmc";

    private DialogUi() {}

    static void show(ServerPlayer p, boolean register, Component error) {
        Lang lang = LoginMod.lang();
        SimpleYaml cfg = LoginMod.config();

        List<DialogBody> body = new ArrayList<>();
        if (error != null) body.add(new PlainMessage(error, 300));
        if (register) {
            body.add(new PlainMessage(lang.get("dialog.register.body", "player", p.getName().getString(),
                    "min", String.valueOf(cfg.getInt("password.min-length", 6))), 300));
        } else {
            body.add(new PlainMessage(lang.get("dialog.login.body", "player", p.getName().getString()), 300));
        }

        List<Input> inputs = new ArrayList<>();
        inputs.add(new Input("password", new TextInput(250,
                lang.get(register ? "dialog.register.password-label" : "dialog.login.password-label"),
                true, "", 64, Optional.empty())));
        if (register) {
            inputs.add(new Input("confirm", new TextInput(250,
                    lang.get("dialog.register.confirm-label"), true, "", 64, Optional.empty())));
        }

        CommonDialogData common = new CommonDialogData(
                lang.get(register ? "dialog.register.title" : "dialog.login.title"),
                Optional.empty(),
                false,                // cannot be closed with escape
                false,                // does not pause a single player game
                DialogAction.CLOSE,
                body,
                inputs);

        ActionButton ok = new ActionButton(
                new CommonButtonData(lang.get(register ? "dialog.register.button" : "dialog.login.button"),
                        Optional.empty(), 130),
                Optional.of(new CustomAll(Identifier.fromNamespaceAndPath(NAMESPACE, register ? "register" : "login"),
                        Optional.empty())));
        ActionButton cancel = new ActionButton(
                new CommonButtonData(lang.get("dialog.cancel"), Optional.empty(), 130),
                Optional.of(new CustomAll(Identifier.fromNamespaceAndPath(NAMESPACE, "cancel"), Optional.empty())));

        Dialog dialog = new ConfirmationDialog(common, ok, cancel);
        p.connection.send(new ClientboundShowDialogPacket(Holder.direct(dialog)));
    }
}
