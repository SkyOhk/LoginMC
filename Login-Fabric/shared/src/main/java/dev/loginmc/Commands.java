package dev.loginmc;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import dev.loginmc.AccountDatabase.Account;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

import java.io.File;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;

final class Commands {

    private Commands() {}

    private static Lang lang() { return LoginMod.lang(); }

    static void register(CommandDispatcher<CommandSourceStack> d) {
        d.register(net.minecraft.commands.Commands.literal("login")
                .executes(c -> login(c.getSource(), null))
                .then(net.minecraft.commands.Commands.argument("password", StringArgumentType.string())
                        .executes(c -> login(c.getSource(), StringArgumentType.getString(c, "password")))));

        d.register(net.minecraft.commands.Commands.literal("register")
                .executes(c -> register(c.getSource(), null, null))
                .then(net.minecraft.commands.Commands.argument("password", StringArgumentType.string())
                        .then(net.minecraft.commands.Commands.argument("confirm", StringArgumentType.string())
                                .executes(c -> register(c.getSource(),
                                        StringArgumentType.getString(c, "password"),
                                        StringArgumentType.getString(c, "confirm"))))));

        d.register(net.minecraft.commands.Commands.literal("changepassword")
                .executes(c -> msg(c.getSource(), "cmd.changepassword.usage"))
                .then(net.minecraft.commands.Commands.argument("old", StringArgumentType.string())
                        .then(net.minecraft.commands.Commands.argument("new", StringArgumentType.string())
                                .executes(c -> changePassword(c.getSource(),
                                        StringArgumentType.getString(c, "old"),
                                        StringArgumentType.getString(c, "new"))))));

        d.register(net.minecraft.commands.Commands.literal("unregister")
                .then(net.minecraft.commands.Commands.argument("player", StringArgumentType.word())
                        .executes(c -> unregister(c.getSource(), StringArgumentType.getString(c, "player")))));

        d.register(net.minecraft.commands.Commands.literal("loginmc")
                .then(net.minecraft.commands.Commands.literal("reload").executes(c -> {
                    if (!isAdmin(c.getSource())) return msg(c.getSource(), "cmd.no-permission");
                    LoginMod.reload();
                    return msg(c.getSource(), "cmd.reload");
                })));

        d.register(net.minecraft.commands.Commands.literal("import-passwords")
                .executes(c -> importPasswords(c.getSource(), "authme"))
                .then(net.minecraft.commands.Commands.argument("source", StringArgumentType.word())
                        .suggests((ctx, b) -> {
                            b.suggest("authme");
                            return b.buildFuture();
                        })
                        .executes(c -> importPasswords(c.getSource(), StringArgumentType.getString(c, "source")))));
    }

    private static int msg(CommandSourceStack src, String key, String... pairs) {
        src.sendSystemMessage(lang().get(key, pairs));
        return 1;
    }

    /** Console, names in config "admins", or op level 2 (checked by reflection so it survives permission API changes). */
    private static boolean isAdmin(CommandSourceStack src) {
        ServerPlayer p = src.getPlayer();
        if (p == null) return true;
        String name = AuthManager.name(p);
        for (String a : LoginMod.config().getList("admins")) {
            if (a.equalsIgnoreCase(name)) return true;
        }
        try {
            Method m = src.getClass().getMethod("hasPermission", int.class);
            return (boolean) m.invoke(src, 2);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return false;
        }
    }

    // ---------- player commands ----------

    private static int login(CommandSourceStack src, String pw) {
        ServerPlayer p = src.getPlayer();
        if (p == null) return msg(src, "cmd.players-only");
        AuthManager auth = LoginMod.auth();
        if (!auth.isLocked(p)) return msg(src, "msg.already-logged-in");
        if (pw == null) auth.reopen(p);
        else auth.onLogin(p, pw);
        return 1;
    }

    private static int register(CommandSourceStack src, String pw, String pw2) {
        ServerPlayer p = src.getPlayer();
        if (p == null) return msg(src, "cmd.players-only");
        AuthManager auth = LoginMod.auth();
        if (!auth.isLocked(p)) return msg(src, "msg.already-logged-in");
        if (pw == null) auth.reopen(p);
        else auth.onRegister(p, pw, pw2);
        return 1;
    }

    private static int changePassword(CommandSourceStack src, String oldPw, String newPw) {
        ServerPlayer p = src.getPlayer();
        if (p == null) return msg(src, "cmd.players-only");
        if (LoginMod.auth().isLocked(p)) return msg(src, "msg.locked-command");

        int min = LoginMod.config().getInt("password.min-length", 6);
        int max = LoginMod.config().getInt("password.max-length", 32);
        if (newPw.length() < min) return msg(src, "error.too-short", "min", String.valueOf(min));
        if (newPw.length() > max) return msg(src, "error.too-long", "max", String.valueOf(max));

        String key = AuthManager.name(p).toLowerCase(Locale.ROOT);
        LoginMod.db().find(key).thenCompose((Account acc) -> {
            if (acc == null) return CompletableFuture.completedFuture(1);
            return CompletableFuture.supplyAsync(() -> PasswordHasher.verify(oldPw, acc.password()) ? 0 : 2, LoginMod.hashPool())
                    .thenCompose(code -> {
                        if (code != 0) return CompletableFuture.completedFuture(code);
                        return CompletableFuture.supplyAsync(() -> PasswordHasher.hash(newPw), LoginMod.hashPool())
                                .thenCompose(h -> LoginMod.db().setPassword(key, h))
                                .thenApply(v -> 0);
                    });
        }).whenComplete((code, err) -> LoginMod.sync(() -> {
            if (err != null) { msg(src, "kick.error"); return; }
            switch (code) {
                case 0 -> msg(src, "cmd.changepassword.changed");
                case 1 -> msg(src, "cmd.no-account");
                default -> msg(src, "cmd.changepassword.wrong-old");
            }
        }));
        return 1;
    }

    // ---------- admin commands ----------

    private static int unregister(CommandSourceStack src, String name) {
        if (!isAdmin(src)) return msg(src, "cmd.no-permission");
        LoginMod.db().delete(name.toLowerCase(Locale.ROOT)).whenComplete((deleted, err) -> LoginMod.sync(() -> {
            if (err != null) { msg(src, "kick.error"); return; }
            if (!deleted) { msg(src, "cmd.unregister.not-found"); return; }
            msg(src, "cmd.unregister.done", "player", name);
            ServerPlayer online = LoginMod.server().getPlayerList().getPlayerByName(name);
            if (online != null) LoginMod.auth().kick(online, "kick.unregistered");
        }));
        return 1;
    }

    private static int importPasswords(CommandSourceStack src, String source) {
        if (!isAdmin(src)) return msg(src, "cmd.no-permission");
        if (!source.equalsIgnoreCase("authme")) return msg(src, "cmd.import.unknown-source");

        File dir = LoginMod.dir().resolve("import").toFile();
        File file = findDb(dir);
        if (file == null) return msg(src, "cmd.import.no-file", "path", dir.getPath());

        msg(src, "cmd.import.started");
        LoginMod.db().importAuthMe(file).whenComplete((r, err) -> LoginMod.sync(() -> {
            if (err != null) {
                LoginMod.LOG.error("AuthMe import failed", err);
                msg(src, "cmd.import.error");
                return;
            }
            msg(src, "cmd.import.done",
                    "imported", String.valueOf(r.imported()),
                    "existing", String.valueOf(r.existing()),
                    "unsupported", String.valueOf(r.unsupported()),
                    "total", String.valueOf(r.total()));
        }));
        return 1;
    }

    /** Finds authme.db (or any .db) inside config/loginmc/import, also inside a sub folder. */
    private static File findDb(File dir) {
        if (!dir.isDirectory()) return null;
        try (Stream<Path> walk = Files.walk(dir.toPath(), 3)) {
            List<Path> dbs = walk.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".db"))
                    .toList();
            for (Path p : dbs) {
                if (p.getFileName().toString().equalsIgnoreCase("authme.db")) return p.toFile();
            }
            return dbs.isEmpty() ? null : dbs.get(0).toFile();
        } catch (Exception e) {
            return null;
        }
    }
}
