package dev.loginmc;

import dev.loginmc.AccountDatabase.Account;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundClearTitlesPacket;
import net.minecraft.network.protocol.game.ClientboundSetActionBarTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitlesAnimationPacket;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.BossEvent;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Join flow (same as the Paper version):
 *  1. first tick: bypass tag check, bots/tagged players are never touched
 *  2. otherwise blindness + invulnerable, tag checked EVERY tick for wait-ticks (20 = 1s)
 *  3. look up the account -> same-IP session auto-login, or login/register screen
 */
final class AuthManager {

    static final class Session {
        final ServerPlayer player;
        boolean authed, decided, busy, loggedIn, locked, blinded, wasInvulnerable, hadNoGravity;
        int ticks, failed;
        Account account;
        ServerBossEvent bar;
        Vec3 origin, limbo;
        float originYaw, originPitch;

        Session(ServerPlayer player) {
            this.player = player;
        }
    }

    private static final class IpLimitException extends RuntimeException {}

    private final Map<UUID, Session> sessions = new ConcurrentHashMap<>();
    private final Set<String> onlineNames = ConcurrentHashMap.newKeySet();

    private SimpleYaml cfg() { return LoginMod.config(); }
    private Lang lang() { return LoginMod.lang(); }
    private AccountDatabase db() { return LoginMod.db(); }

    // ---------- helpers ----------

    private static void playSound(ServerPlayer p, SoundEvent sound, float volume, float pitch) {
        p.level().playSound(null, p.getX(), p.getY(), p.getZ(), sound, SoundSource.MASTER, volume, pitch);
    }

    static String name(ServerPlayer p) {
        return p.getName().getString();
    }

    private static String key(ServerPlayer p) {
        return name(p).toLowerCase(Locale.ROOT);
    }

    private static String ip(ServerPlayer p) {
        try {
            String a = p.getIpAddress();
            if (a == null) return "unknown";
            if (a.startsWith("/")) a = a.substring(1);
            int colon = a.lastIndexOf(':');
            return colon > 0 && a.indexOf(':') == colon ? a.substring(0, colon) : a;
        } catch (RuntimeException e) {
            return "unknown";
        }
    }

    boolean hasTag(ServerPlayer p) {
        return Compat.hasTag(p, cfg().getString("bypass.tag", "vexbot"));
    }

    boolean isLocked(ServerPlayer p) {
        Session s = sessions.get(p.getUUID());
        return s != null && !s.authed && !hasTag(p);
    }

    boolean isUnauthed(ServerPlayer p) {
        Session s = sessions.get(p.getUUID());
        return s != null && !s.authed && !hasTag(p);
    }

    boolean isNameOnline(String name) {
        return onlineNames.contains(name.toLowerCase(Locale.ROOT));
    }

    /** Used by the command mixin: true = block the command. */
    boolean blocksCommand(ServerPlayer p, String command) {
        if (!isLocked(p)) return false;
        String label = command.startsWith("/") ? command.substring(1) : command;
        label = label.split(" ")[0].toLowerCase(Locale.ROOT);
        int colon = label.indexOf(':');
        if (colon >= 0) label = label.substring(colon + 1);
        for (String c : cfg().getList("allowed-commands")) {
            if (c.equalsIgnoreCase(label)) return false;
        }
        p.sendSystemMessage(lang().get("msg.locked-command"));
        return true;
    }

    // ---------- join / quit ----------

    void join(ServerPlayer p) {
        onlineNames.add(key(p));
        sessions.put(p.getUUID(), new Session(p));
        // nothing is applied here: the first tick decides (bots with the tag are never touched)
    }

    void quit(ServerPlayer p) {
        onlineNames.remove(key(p));
        Session s = sessions.remove(p.getUUID());
        if (s == null) return;
        if (s.bar != null) s.bar.removePlayer(p);
        if (!s.authed) {
            s.wasInvulnerable = false;   // real players are never meant to stay invulnerable
            restoreState(s);
        }
        if (s.loggedIn) db().touch(key(p), ip(p), System.currentTimeMillis());
    }

    void shutdown() {
        for (Session s : sessions.values()) {
            if (!s.authed) {
                s.wasInvulnerable = false;
                restoreState(s);
            }
        }
    }

    // ---------- per tick ----------

    void tickAll() {
        for (Session s : sessions.values()) {
            if (!s.authed) tick(s);
        }
    }

    private void tick(Session s) {
        ServerPlayer p = s.player;
        if (hasTag(p)) {            // bot / tagged player: silent bypass
            finish(s);
            return;
        }
        if (!s.locked) {
            s.locked = true;
            s.wasInvulnerable = p.isInvulnerable();
            p.setInvulnerable(true);
            if (cfg().getBool("blind-while-locked", true)) {
                p.addEffect(new MobEffectInstance(MobEffects.BLINDNESS, MobEffectInstance.INFINITE_DURATION, 0, false, false, false));
                s.blinded = true;
            }
        }

        s.ticks++;
        int wait = cfg().getInt("bypass.wait-ticks", 20);

        // hold the player in limbo
        if (s.origin != null && s.limbo != null && p.position().distanceToSqr(s.limbo) > 1.0) {
            p.connection.teleport(s.limbo.x, s.limbo.y, s.limbo.z, 0f, 0f);
        }

        if (!s.decided && s.ticks >= wait) {
            s.decided = true;
            lookup(s);
        }

        if (s.ticks >= wait && s.ticks % 20 == 0) {
            int timeout = cfg().getInt("timeout-seconds", 60);
            int left = timeout - s.ticks / 20;
            if (left <= 0) {
                kick(p, "kick.timeout");
                return;
            }
            if (s.bar != null) {
                s.bar.setName(lang().get("bossbar", "seconds", String.valueOf(left)));
                s.bar.setProgress(Math.max(0f, Math.min(1f, left / (float) timeout)));
            }
        }
    }

    private boolean valid(Session s) {
        return !s.authed && sessions.get(s.player.getUUID()) == s;
    }

    private void lookup(Session s) {
        ServerPlayer p = s.player;
        db().find(key(p)).whenComplete((acc, err) -> LoginMod.sync(() -> {
            if (!valid(s) || hasTag(p)) return;
            if (err != null) {
                LoginMod.LOG.error("Account lookup failed: {}", err.toString());
                kick(p, "kick.error");
                return;
            }
            s.account = acc;

            if (acc != null && cfg().getBool("session.enabled", true)) {
                long limit = cfg().getInt("session.minutes", 5) * 60_000L;
                if (ip(p).equals(acc.lastip()) && System.currentTimeMillis() - acc.lastlogin() <= limit) {
                    s.loggedIn = true;
                    success(s, "msg.session");
                    return;
                }
            }
            prompt(s);
        }));
    }

    // ---------- UI ----------

    private void prompt(Session s) {
        ServerPlayer p = s.player;
        int timeout = cfg().getInt("timeout-seconds", 60);

        s.bar = Compat.newBar(lang().get("bossbar", "seconds", String.valueOf(timeout)),
                BossEvent.BossBarColor.PURPLE, BossEvent.BossBarOverlay.NOTCHED_10);
        s.bar.addPlayer(p);
        toLimbo(s);
        playSound(p, SoundEvents.AMETHYST_BLOCK_CHIME, 1f, 1.4f);
        showPrompt(s, null);
    }

    void reopen(ServerPlayer p) {
        Session s = sessions.get(p.getUUID());
        if (s != null && s.decided && !s.authed && !s.busy && s.bar != null) showPrompt(s, null);
    }

    private void showPrompt(Session s, Component error) {
        ServerPlayer p = s.player;
        boolean register = s.account == null;
        if (cfg().getString("prompt", "dialog").equalsIgnoreCase("title")) {
            p.connection.send(new ClientboundSetTitlesAnimationPacket(5, 100000, 5));
            p.connection.send(new ClientboundSetTitleTextPacket(
                    lang().get(register ? "title.register.main" : "title.login.main")));
            p.connection.send(new ClientboundSetSubtitleTextPacket(
                    lang().get(register ? "title.register.sub" : "title.login.sub")));
            if (error != null) p.connection.send(new ClientboundSetActionBarTextPacket(error));
        } else {
            DialogUi.show(p, register, error);
        }
    }

    private void error(Session s, Component msg) {
        playSound(s.player, SoundEvents.VILLAGER_NO, 1f, 0.8f);
        showPrompt(s, msg);
    }

    // ---------- click packets (dialog buttons) ----------

    /** Called from ClickActionMixin on the network thread. Returns true if the click was ours. */
    static boolean handleClick(ServerPlayer p, Identifier id, Optional<Tag> payload) {
        if (!DialogUi.NAMESPACE.equals(id.getNamespace())) return false;
        AuthManager auth = LoginMod.auth();
        if (auth == null) return true;

        String action = id.getPath();
        String pw = "", pw2 = "";
        if (payload.isPresent() && payload.get() instanceof CompoundTag ct) {
            pw = ct.getStringOr("password", "");
            pw2 = ct.getStringOr("confirm", "");
        }
        final String fpw = pw, fpw2 = pw2;
        LoginMod.sync(() -> {
            Session s = auth.sessions.get(p.getUUID());
            if (s == null || s.authed) return;
            switch (action) {
                case "login" -> auth.onLogin(s, fpw);
                case "register" -> auth.onRegister(s, fpw, fpw2);
                case "cancel" -> auth.kick(p, "kick.cancelled");
                default -> { }
            }
        });
        return true;
    }

    // ---------- actions (also used by /login and /register commands) ----------

    void onLogin(ServerPlayer p, String pw) {
        Session s = sessions.get(p.getUUID());
        if (s != null) onLogin(s, pw);
    }

    void onRegister(ServerPlayer p, String pw, String pw2) {
        Session s = sessions.get(p.getUUID());
        if (s != null) onRegister(s, pw, pw2);
    }

    private void onLogin(Session s, String pw) {
        ServerPlayer p = s.player;
        if (!valid(s) || s.busy || s.account == null || !s.decided) return;
        if (pw == null || pw.isEmpty()) {
            error(s, lang().get("error.empty"));
            return;
        }
        s.busy = true;
        Account acc = s.account;

        CompletableFuture.supplyAsync(() -> PasswordHasher.verify(pw, acc.password()), LoginMod.hashPool())
                .whenComplete((ok, err) -> LoginMod.sync(() -> {
                    s.busy = false;
                    if (!valid(s)) return;
                    if (err != null) {
                        LoginMod.LOG.error("Password check failed: {}", err.toString());
                        kick(p, "kick.error");
                        return;
                    }
                    int max = cfg().getInt("max-failed-attempts", 3);
                    if (ok) {
                        if (PasswordHasher.isLegacy(acc.password())) {
                            CompletableFuture.supplyAsync(() -> PasswordHasher.hash(pw), LoginMod.hashPool())
                                    .thenCompose(h -> db().setPassword(acc.username(), h));
                        }
                        db().touch(acc.username(), ip(p), System.currentTimeMillis());
                        LoginMod.LOG.info("{} logged in with {} failed attempts", name(p), s.failed);
                        s.loggedIn = true;
                        success(s, "msg.logged-in");
                    } else {
                        s.failed++;
                        if (s.failed > max) {
                            LoginMod.LOG.info("{} was kicked: wrong password", name(p));
                            kick(p, "kick.wrong-password");
                        } else {
                            int left = max + 1 - s.failed;
                            error(s, lang().get("error.wrong-password", "left", String.valueOf(left)));
                        }
                    }
                }));
    }

    private void onRegister(Session s, String pw, String pw2) {
        ServerPlayer p = s.player;
        if (!valid(s) || s.busy || s.account != null || !s.decided) return;
        int min = cfg().getInt("password.min-length", 6);
        int max = cfg().getInt("password.max-length", 32);

        if (pw == null || pw.isEmpty()) { error(s, lang().get("error.empty")); return; }
        if (pw.length() < min) { error(s, lang().get("error.too-short", "min", String.valueOf(min))); return; }
        if (pw.length() > max) { error(s, lang().get("error.too-long", "max", String.valueOf(max))); return; }
        if (!pw.equals(pw2)) { error(s, lang().get("error.mismatch")); return; }

        s.busy = true;
        int limit = cfg().getInt("max-accounts-per-ip", 0);
        String ip = ip(p);

        CompletableFuture<Integer> count = limit > 0 ? db().countByRegIp(ip) : CompletableFuture.completedFuture(0);
        count.thenCompose(c -> {
                    if (limit > 0 && c >= limit) throw new IpLimitException();
                    return CompletableFuture.supplyAsync(() -> PasswordHasher.hash(pw), LoginMod.hashPool());
                })
                .thenCompose(hash -> {
                    Account a = new Account(key(p), name(p), hash, ip, ip, System.currentTimeMillis());
                    return db().insert(a).thenApply(v -> a);
                })
                .whenComplete((acc, err) -> LoginMod.sync(() -> {
                    s.busy = false;
                    if (!valid(s)) return;
                    if (err != null) {
                        Throwable t = err;
                        while (t instanceof CompletionException && t.getCause() != null) t = t.getCause();
                        if (t instanceof IpLimitException) {
                            error(s, lang().get("error.ip-limit"));
                        } else {
                            LoginMod.LOG.error("Register failed: {}", t.toString());
                            kick(p, "kick.error");
                        }
                        return;
                    }
                    s.account = acc;
                    s.loggedIn = true;
                    success(s, "msg.registered");
                }));
    }

    // ---------- results ----------

    private void finish(Session s) {
        s.authed = true;
        if (s.bar != null) {
            s.bar.removePlayer(s.player);
            s.bar = null;
        }
        restoreState(s);
    }

    /** Undoes blindness, invulnerability, no-gravity and the limbo teleport. */
    private void restoreState(Session s) {
        ServerPlayer p = s.player;
        if (s.blinded) {
            p.removeEffect(MobEffects.BLINDNESS);
            s.blinded = false;
        }
        if (s.locked) p.setInvulnerable(s.wasInvulnerable);
        if (s.origin != null) {
            p.setNoGravity(s.hadNoGravity);
            p.connection.teleport(s.origin.x, s.origin.y, s.origin.z, s.originYaw, s.originPitch);
            p.resetFallDistance();
            s.origin = null;
        }
    }

    /** Moves a locked player to the limbo coordinates (same dimension) so F3 never shows the real position. */
    private void toLimbo(Session s) {
        if (!cfg().getBool("limbo.enabled", true) || s.origin != null) return;
        ServerPlayer p = s.player;
        Vec3 limbo = new Vec3(cfg().getDouble("limbo.x", 0.5), cfg().getDouble("limbo.y", 1000), cfg().getDouble("limbo.z", 0.5));
        Vec3 here = p.position();

        if (here.distanceToSqr(limbo) < 25) {
            // joined while still saved in limbo (crash recovery): go to the world spawn afterwards
            ServerLevel level = (ServerLevel) p.level();
            int top = level.getHeight(Heightmap.Types.MOTION_BLOCKING, 0, 0);
            s.origin = new Vec3(0.5, top, 0.5);
            s.hadNoGravity = false;
        } else {
            s.origin = here;
            s.hadNoGravity = p.isNoGravity();
        }
        s.originYaw = p.getYRot();
        s.originPitch = p.getXRot();
        s.limbo = limbo;
        p.setNoGravity(true);
        p.connection.teleport(limbo.x, limbo.y, limbo.z, 0f, 0f);
    }

    private void success(Session s, String messageKey) {
        ServerPlayer p = s.player;
        s.wasInvulnerable = false;   // heals accounts saved invulnerable by older builds
        finish(s);

        if (cfg().getString("prompt", "dialog").equalsIgnoreCase("title")) {
            p.connection.send(new ClientboundClearTitlesPacket(true));
            p.connection.send(new ClientboundSetTitlesAnimationPacket(4, 30, 12));
            p.connection.send(new ClientboundSetTitleTextPacket(lang().get("title.success.main")));
            p.connection.send(new ClientboundSetSubtitleTextPacket(lang().get("title.success.sub", "player", name(p))));
        }
        playSound(p, SoundEvents.PLAYER_LEVELUP, 1f, 1.2f);
        if (p.level() instanceof ServerLevel level) {
            level.sendParticles(ParticleTypes.TOTEM_OF_UNDYING, p.getX(), p.getY() + 1, p.getZ(), 40, 0.4, 0.6, 0.4, 0.2);
        }
        p.sendSystemMessage(lang().get(messageKey));
    }

    void kick(ServerPlayer p, String key) {
        p.connection.disconnect(lang().get(key));
    }
}
