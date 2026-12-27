package dev.loginmc;

import dev.loginmc.AccountDatabase.Account;
import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickCallback;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.Particle;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitTask;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Join flow:
 *  1. blindness + frozen, check the bypass tag EVERY tick for wait-ticks (default 20 = 1s)
 *  2. tag found at any time -> silent bypass (no screen, no log)
 *  3. otherwise look up the account -> session auto-login, or login/register dialog
 */
final class AuthManager {

    private static final ClickCallback.Options OPTS = ClickCallback.Options.builder()
            .uses(ClickCallback.UNLIMITED_USES)
            .lifetime(Duration.ofMinutes(10))
            .build();

    static final class Session {
        boolean authed, decided, busy, loggedIn, blinded, wasInvulnerable, hadGravity, locked;
        Location origin;
        int ticks, failed;
        Account account;
        BukkitTask task;
        BossBar bar;
    }

    private static final class IpLimitException extends RuntimeException {}

    private final LoginMC plugin;
    private final Map<UUID, Session> sessions = new ConcurrentHashMap<>();
    private final Set<String> onlineNames = ConcurrentHashMap.newKeySet();

    AuthManager(LoginMC plugin) {
        this.plugin = plugin;
    }

    private FileConfiguration cfg() { return plugin.getConfig(); }
    private Lang lang() { return plugin.lang(); }
    private AccountDatabase db() { return plugin.db(); }

    // ---------- queries ----------

    boolean hasTag(Player p) {
        return p.getScoreboardTags().contains(cfg().getString("bypass.tag", "vexbot"));
    }

    /** Locked = has a session, not authed, and does not carry the bypass tag. Main thread only. */
    boolean isLocked(Player p) {
        Session s = sessions.get(p.getUniqueId());
        return s != null && !s.authed && !hasTag(p);
    }

    /** Thread-safe variant without the tag check (for async chat). */
    boolean isUnauthed(UUID id) {
        Session s = sessions.get(id);
        return s != null && !s.authed;
    }

    boolean isNameOnline(String name) {
        return onlineNames.contains(name.toLowerCase(Locale.ROOT));
    }

    boolean isAllowedCommand(String label) {
        for (String c : cfg().getStringList("allowed-commands")) {
            if (c.equalsIgnoreCase(label)) return true;
        }
        return false;
    }

    private static String ip(Player p) {
        var a = p.getAddress();
        return a == null ? "unknown" : a.getAddress().getHostAddress();
    }

    private static String key(Player p) {
        return p.getName().toLowerCase(Locale.ROOT);
    }

    // ---------- join / quit ----------

    void join(Player p) {
        onlineNames.add(key(p));
        Session s = new Session();
        sessions.put(p.getUniqueId(), s);

        // Nothing is applied here: the first tick checks the bypass tag, and only
        // players WITHOUT the tag get locked (so bots are never touched).
        s.task = Bukkit.getScheduler().runTaskTimer(plugin, () -> tick(p, s), 0L, 1L);
    }

    void quit(Player p) {
        onlineNames.remove(key(p));
        Session s = sessions.remove(p.getUniqueId());
        if (s == null) return;
        if (s.task != null) s.task.cancel();
        if (s.bar != null) p.hideBossBar(s.bar);
        if (!s.authed) {
            s.wasInvulnerable = false;   // real players are never meant to stay invulnerable
            restoreState(p, s);
        }
        if (s.loggedIn) {
            db().touch(key(p), ip(p), System.currentTimeMillis());
        }
    }

    // ---------- per-tick check ----------

    private void tick(Player p, Session s) {
        if (s.authed || sessions.get(p.getUniqueId()) != s) {
            if (s.task != null) s.task.cancel();
            return;
        }
        if (hasTag(p)) {            // bot / tagged player: silent bypass
            finish(p, s);
            return;
        }
        if (!s.locked) {
            s.locked = true;
            s.wasInvulnerable = p.isInvulnerable();
            p.setInvulnerable(true);
            if (cfg().getBoolean("blind-while-locked", true)) {
                p.addPotionEffect(new PotionEffect(PotionEffectType.BLINDNESS, PotionEffect.INFINITE_DURATION, 0, false, false, false));
                s.blinded = true;
            }
        }

        s.ticks++;
        int wait = cfg().getInt("bypass.wait-ticks", 20);

        if (!s.decided && s.ticks >= wait) {
            s.decided = true;
            lookup(p, s);
        }

        if (s.ticks >= wait && s.ticks % 20 == 0) {
            int timeout = cfg().getInt("timeout-seconds", 60);
            int left = timeout - s.ticks / 20;
            if (left <= 0) {
                kick(p, "kick.timeout");
                return;
            }
            if (s.bar != null) {
                s.bar.name(lang().get("bossbar", "seconds", String.valueOf(left)));
                s.bar.progress(Math.max(0f, Math.min(1f, left / (float) timeout)));
            }
        }
    }

    private void lookup(Player p, Session s) {
        db().find(key(p)).whenComplete((acc, err) -> plugin.sync(() -> {
            if (!p.isOnline() || s.authed || hasTag(p)) return;
            if (err != null) {
                plugin.getLogger().severe("Account lookup failed: " + err.getMessage());
                kick(p, "kick.error");
                return;
            }
            s.account = acc;

            if (acc != null && cfg().getBoolean("session.enabled", true)) {
                long limit = cfg().getLong("session.minutes", 5) * 60_000L;
                if (ip(p).equals(acc.lastip()) && System.currentTimeMillis() - acc.lastlogin() <= limit) {
                    s.loggedIn = true;
                    success(p, s, "msg.session");
                    return;
                }
            }
            prompt(p, s);
        }));
    }

    // ---------- UI ----------

    private void prompt(Player p, Session s) {
        boolean reg = s.account == null;
        int timeout = cfg().getInt("timeout-seconds", 60);

        s.bar = BossBar.bossBar(lang().get("bossbar", "seconds", String.valueOf(timeout)),
                1f, BossBar.Color.PURPLE, BossBar.Overlay.NOTCHED_10);
        p.showBossBar(s.bar);
        toLimbo(p, s);

        if (cfg().getBoolean("show-titles", false)) {
            p.showTitle(Title.title(
                    lang().get(reg ? "title.register.main" : "title.login.main"),
                    lang().get(reg ? "title.register.sub" : "title.login.sub"),
                    Title.Times.times(Duration.ofMillis(400), Duration.ofSeconds(120), Duration.ofMillis(400))));
        }
        p.playSound(p.getLocation(), "block.amethyst_block.chime", 1f, 1.4f);

        showDialog(p, s, null);
    }

    void reopen(Player p) {
        Session s = sessions.get(p.getUniqueId());
        if (s != null && s.decided && !s.authed && !s.busy && s.bar != null) {
            showDialog(p, s, null);
        }
    }

    private void showDialog(Player p, Session s, Component error) {
        p.showDialog(s.account == null ? registerDialog(p, s, error) : loginDialog(p, s, error));
    }

    private Dialog loginDialog(Player p, Session s, Component error) {
        List<DialogBody> body = new ArrayList<>();
        if (error != null) body.add(DialogBody.plainMessage(error));
        body.add(DialogBody.plainMessage(lang().get("dialog.login.body", "player", p.getName())));

        DialogBase base = DialogBase.builder(lang().get("dialog.login.title"))
                .canCloseWithEscape(false)
                .body(body)
                .inputs(List.of(DialogInput.text("password", lang().get("dialog.login.password-label"))
                        .width(250).maxLength(64).build()))
                .build();

        ActionButton ok = ActionButton.create(lang().get("dialog.login.button"), null, 130,
                DialogAction.customClick((view, audience) -> {
                    String pw = view.getText("password");
                    plugin.sync(() -> onLogin(p, s, pw));
                }, OPTS));
        ActionButton cancel = ActionButton.create(lang().get("dialog.cancel"), null, 130,
                DialogAction.customClick((view, audience) -> plugin.sync(() -> kick(p, "kick.cancelled")), OPTS));

        return Dialog.create(b -> b.empty().base(base).type(DialogType.confirmation(ok, cancel)));
    }

    private Dialog registerDialog(Player p, Session s, Component error) {
        List<DialogBody> body = new ArrayList<>();
        if (error != null) body.add(DialogBody.plainMessage(error));
        body.add(DialogBody.plainMessage(lang().get("dialog.register.body",
                "player", p.getName(), "min", String.valueOf(cfg().getInt("password.min-length", 6)))));

        DialogBase base = DialogBase.builder(lang().get("dialog.register.title"))
                .canCloseWithEscape(false)
                .body(body)
                .inputs(List.of(
                        DialogInput.text("password", lang().get("dialog.register.password-label"))
                                .width(250).maxLength(64).build(),
                        DialogInput.text("confirm", lang().get("dialog.register.confirm-label"))
                                .width(250).maxLength(64).build()))
                .build();

        ActionButton ok = ActionButton.create(lang().get("dialog.register.button"), null, 130,
                DialogAction.customClick((view, audience) -> {
                    String pw = view.getText("password");
                    String pw2 = view.getText("confirm");
                    plugin.sync(() -> onRegister(p, s, pw, pw2));
                }, OPTS));
        ActionButton cancel = ActionButton.create(lang().get("dialog.cancel"), null, 130,
                DialogAction.customClick((view, audience) -> plugin.sync(() -> kick(p, "kick.cancelled")), OPTS));

        return Dialog.create(b -> b.empty().base(base).type(DialogType.confirmation(ok, cancel)));
    }

    private void error(Player p, Session s, Component msg) {
        p.playSound(p.getLocation(), "block.note_block.bass", 1f, 0.7f);
        showDialog(p, s, msg);
    }

    // ---------- actions ----------

    private void onLogin(Player p, Session s, String pw) {
        if (!p.isOnline() || s.authed || s.busy || s.account == null) return;
        if (pw == null || pw.isEmpty()) {
            error(p, s, lang().get("error.empty"));
            return;
        }
        s.busy = true;
        Account acc = s.account;

        CompletableFuture.supplyAsync(() -> PasswordHasher.verify(pw, acc.password()), plugin.hashPool())
                .whenComplete((ok, err) -> plugin.sync(() -> {
                    s.busy = false;
                    if (!p.isOnline() || s.authed) return;
                    if (err != null) {
                        plugin.getLogger().severe("Password check failed: " + err.getMessage());
                        kick(p, "kick.error");
                        return;
                    }
                    int max = cfg().getInt("max-failed-attempts", 3);
                    if (ok) {
                        if (PasswordHasher.isLegacy(acc.password())) {
                            CompletableFuture.supplyAsync(() -> PasswordHasher.hash(pw), plugin.hashPool())
                                    .thenCompose(h -> db().setPassword(acc.username(), h));
                        }
                        db().touch(acc.username(), ip(p), System.currentTimeMillis());
                        plugin.getLogger().info(p.getName() + " logged in with " + s.failed + " failed attempts");
                        s.loggedIn = true;
                        success(p, s, "msg.logged-in");
                    } else {
                        s.failed++;
                        if (s.failed > max) {
                            plugin.getLogger().info(p.getName() + " was kicked: wrong password");
                            kick(p, "kick.wrong-password");
                        } else {
                            int left = max + 1 - s.failed;
                            error(p, s, lang().get("error.wrong-password", "left", String.valueOf(left)));
                        }
                    }
                }));
    }

    private void onRegister(Player p, Session s, String pw, String pw2) {
        if (!p.isOnline() || s.authed || s.busy || s.account != null) return;
        int min = cfg().getInt("password.min-length", 6);
        int max = cfg().getInt("password.max-length", 32);

        if (pw == null || pw.isEmpty()) { error(p, s, lang().get("error.empty")); return; }
        if (pw.length() < min) { error(p, s, lang().get("error.too-short", "min", String.valueOf(min))); return; }
        if (pw.length() > max) { error(p, s, lang().get("error.too-long", "max", String.valueOf(max))); return; }
        if (!pw.equals(pw2)) { error(p, s, lang().get("error.mismatch")); return; }

        s.busy = true;
        int limit = cfg().getInt("max-accounts-per-ip", 0);
        String ip = ip(p);

        CompletableFuture<Integer> count = limit > 0 ? db().countByRegIp(ip) : CompletableFuture.completedFuture(0);
        count.thenCompose(c -> {
                    if (limit > 0 && c >= limit) throw new IpLimitException();
                    return CompletableFuture.supplyAsync(() -> PasswordHasher.hash(pw), plugin.hashPool());
                })
                .thenCompose(hash -> {
                    Account a = new Account(key(p), p.getName(), hash, ip, ip, System.currentTimeMillis());
                    return db().insert(a).thenApply(v -> a);
                })
                .whenComplete((acc, err) -> plugin.sync(() -> {
                    s.busy = false;
                    if (!p.isOnline() || s.authed) return;
                    if (err != null) {
                        Throwable t = err;
                        while (t instanceof CompletionException && t.getCause() != null) t = t.getCause();
                        if (t instanceof IpLimitException) {
                            error(p, s, lang().get("error.ip-limit"));
                        } else {
                            plugin.getLogger().severe("Register failed: " + t.getMessage());
                            kick(p, "kick.error");
                        }
                        return;
                    }
                    s.account = acc;
                    s.loggedIn = true;
                    success(p, s, "msg.registered");
                }));
    }

    // ---------- results ----------

    /** Ends the locked state silently (used for bots and as the base of success). */
    private void finish(Player p, Session s) {
        s.authed = true;
        if (s.task != null) s.task.cancel();
        if (s.bar != null) {
            p.hideBossBar(s.bar);
            s.bar = null;
        }
        restoreState(p, s);
    }

    /** Undoes blindness, invulnerability, no-gravity and the limbo teleport. */
    private void restoreState(Player p, Session s) {
        if (s.blinded) {
            p.removePotionEffect(PotionEffectType.BLINDNESS);
            s.blinded = false;
        }
        if (s.locked) p.setInvulnerable(s.wasInvulnerable);
        if (s.origin != null) {
            p.setGravity(s.hadGravity);
            p.teleport(s.origin);
            p.setFallDistance(0f);
            s.origin = null;
        }
    }

    /**
     * Moves a locked player to the limbo coordinates so F3 never shows the real position.
     * Only done after the tag check, so bots are never moved.
     */
    private void toLimbo(Player p, Session s) {
        if (!cfg().getBoolean("limbo.enabled", true) || s.origin != null) return;
        String name = cfg().getString("limbo.world", "");
        World w = (name == null || name.isEmpty()) ? Bukkit.getWorlds().get(0) : Bukkit.getWorld(name);
        if (w == null) return;

        Location limbo = new Location(w, cfg().getDouble("limbo.x", 0.5), cfg().getDouble("limbo.y", 1000),
                cfg().getDouble("limbo.z", 0.5), 0f, 0f);
        Location here = p.getLocation();

        if (here.getWorld() == w && here.distanceSquared(limbo) < 25) {
            // joined while still saved in limbo (crash recovery): send to world spawn afterwards
            s.origin = w.getSpawnLocation();
            s.hadGravity = true;
        } else {
            s.origin = here.clone();
            s.hadGravity = p.hasGravity();
        }
        p.setGravity(false);
        p.teleport(limbo);
    }

    /** Called on plugin disable so nobody stays stuck in limbo. */
    void shutdown() {
        for (Map.Entry<UUID, Session> e : sessions.entrySet()) {
            Player p = Bukkit.getPlayer(e.getKey());
            if (p != null && !e.getValue().authed) {
                e.getValue().wasInvulnerable = false;
                restoreState(p, e.getValue());
            }
        }
    }

    private void success(Player p, Session s, String messageKey) {
        s.wasInvulnerable = false;   // heals accounts saved invulnerable by older builds
        finish(p, s);
        if (cfg().getBoolean("show-titles", false)) {
            p.clearTitle();
            p.showTitle(Title.title(
                    lang().get("title.success.main"),
                    lang().get("title.success.sub", "player", p.getName()),
                    Title.Times.times(Duration.ofMillis(200), Duration.ofMillis(1500), Duration.ofMillis(600))));
        }
        p.playSound(p.getLocation(), "entity.player.levelup", 1f, 1.2f);
        p.spawnParticle(Particle.TOTEM_OF_UNDYING, p.getLocation().add(0, 1, 0), 40, 0.4, 0.6, 0.4, 0.2);
        p.sendMessage(lang().get(messageKey));
    }

    void kick(Player p, String key) {
        p.kick(lang().get(key));
    }
}
