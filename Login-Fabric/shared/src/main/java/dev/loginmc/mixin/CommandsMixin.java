package dev.loginmc.mixin;

import com.mojang.brigadier.ParseResults;
import dev.loginmc.LoginMod;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Blocks every command except the allowed ones while a player is not logged in. */
@Mixin(Commands.class)
public abstract class CommandsMixin {

    @Inject(method = "performCommand", at = @At("HEAD"), cancellable = true, require = 0)
    private void loginmc$block(ParseResults<CommandSourceStack> results, String command, CallbackInfo ci) {
        ServerPlayer p = results.getContext().getSource().getPlayer();
        if (p != null && LoginMod.blocksCommand(p, command)) ci.cancel();
    }
}
