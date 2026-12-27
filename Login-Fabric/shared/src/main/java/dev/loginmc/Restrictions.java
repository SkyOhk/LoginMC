package dev.loginmc;

import net.fabricmc.fabric.api.event.player.AttackBlockCallback;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;

/** Blocks interaction and chat while a player is locked. Movement is handled in AuthManager's tick. */
final class Restrictions {

    private Restrictions() {}

    private static boolean locked(Player p, AuthManager auth) {
        return p instanceof ServerPlayer sp && auth.isLocked(sp);
    }

    static void register(AuthManager auth) {
        UseBlockCallback.EVENT.register((player, level, hand, hit) ->
                locked(player, auth) ? InteractionResult.FAIL : InteractionResult.PASS);
        UseItemCallback.EVENT.register((player, level, hand) ->
                locked(player, auth) ? InteractionResult.FAIL : InteractionResult.PASS);
        AttackBlockCallback.EVENT.register((player, level, hand, pos, dir) ->
                locked(player, auth) ? InteractionResult.FAIL : InteractionResult.PASS);
        AttackEntityCallback.EVENT.register((player, level, hand, entity, hit) ->
                locked(player, auth) ? InteractionResult.FAIL : InteractionResult.PASS);
        UseEntityCallback.EVENT.register((player, level, hand, entity, hit) ->
                locked(player, auth) ? InteractionResult.FAIL : InteractionResult.PASS);

        ServerMessageEvents.ALLOW_CHAT_MESSAGE.register((message, sender, params) -> !auth.isUnauthed(sender));
    }
}
