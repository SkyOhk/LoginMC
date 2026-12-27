package dev.loginmc.mixin;

import dev.loginmc.LoginMod;
import net.minecraft.network.protocol.common.ServerboundCustomClickActionPacket;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Catches the button clicks of LoginMC's dialog screens (custom click action packets in the "loginmc" namespace). */
@Mixin(ServerCommonPacketListenerImpl.class)
public abstract class ClickActionMixin {

    @Inject(method = "handleCustomClickAction", at = @At("HEAD"), cancellable = true)
    private void loginmc$onClick(ServerboundCustomClickActionPacket packet, CallbackInfo ci) {
        if (!((Object) this instanceof ServerGamePacketListenerImpl game)) return;
        if (LoginMod.handleClick(game.getPlayer(), packet.id(), packet.payload())) ci.cancel();
    }
}
