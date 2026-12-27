package dev.loginmc;

import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.BossEvent;

import java.lang.reflect.Method;
import java.util.Set;
import java.util.UUID;

/** Pieces that differ between Minecraft versions. This is the 26.x copy. */
final class Compat {

    private static Method tagsMethod;

    private Compat() {}

    /** The entity tag getter was renamed in 26.x, so it is looked up by name once instead of hard coded. */
    @SuppressWarnings("unchecked")
    static boolean hasTag(ServerPlayer p, String tag) {
        try {
            if (tagsMethod == null) {
                for (String name : new String[]{"getTags", "entityTags", "tags", "getEntityTags"}) {
                    for (Method m : ServerPlayer.class.getMethods()) {
                        if (m.getName().equals(name) && m.getParameterCount() == 0 && Set.class.isAssignableFrom(m.getReturnType())) {
                            tagsMethod = m;
                            break;
                        }
                    }
                    if (tagsMethod != null) break;
                }
                if (tagsMethod == null) {
                    throw new IllegalStateException("LoginMC: could not find the entity tags method on this Minecraft version");
                }
            }
            return ((Set<String>) tagsMethod.invoke(p)).contains(tag);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    static ServerBossEvent newBar(Component name, BossEvent.BossBarColor color, BossEvent.BossBarOverlay overlay) {
        return new ServerBossEvent(UUID.randomUUID(), name, color, overlay);
    }
}
