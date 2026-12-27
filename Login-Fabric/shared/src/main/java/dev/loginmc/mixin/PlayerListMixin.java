package dev.loginmc.mixin;

import dev.loginmc.LoginMod;
import net.minecraft.network.chat.Component;
import net.minecraft.server.players.NameAndId;
import net.minecraft.server.players.PlayerList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.net.SocketAddress;

/** Refuses a join while someone with the same name is already in the game. */
@Mixin(PlayerList.class)
public abstract class PlayerListMixin {

    @Inject(method = "canPlayerLogin", at = @At("HEAD"), cancellable = true, require = 0)
    private void loginmc$duplicate(SocketAddress address, NameAndId nameAndId, CallbackInfoReturnable<Component> cir) {
        Component reason = LoginMod.duplicateNameReason(nameAndId.name());
        if (reason != null) cir.setReturnValue(reason);
    }
}
