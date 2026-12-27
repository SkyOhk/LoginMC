package dev.loginmc;

import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.BossEvent;

/** Pieces that differ between Minecraft versions. This is the 1.21.11 copy. */
final class Compat {

    private Compat() {}

    static boolean hasTag(ServerPlayer p, String tag) {
        return p.getTags().contains(tag);
    }

    static ServerBossEvent newBar(Component name, BossEvent.BossBarColor color, BossEvent.BossBarOverlay overlay) {
        return new ServerBossEvent(name, color, overlay);
    }
}
