package dev.loginmc;

import dev.loginmc.AccountDatabase.Account;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;

final class Commands implements CommandExecutor, TabCompleter {

    private final LoginMC plugin;

    Commands(LoginMC plugin) {
        this.plugin = plugin;
    }

    private Lang lang() { return plugin.lang(); }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        switch (cmd.getName().toLowerCase(Locale.ROOT)) {
            case "login", "register" -> {
                if (!(sender instanceof Player p)) { sender.sendMessage(lang().get("cmd.players-only")); return true; }
                if (plugin.auth().isLocked(p)) plugin.auth().reopen(p);
                else p.sendMessage(lang().get("msg.already-logged-in"));
            }
            case "changepassword" -> changePassword(sender, args);
            case "unregister" -> unregister(sender, args);
            case "import-passwords" -> importPasswords(sender);
            case "loginmc" -> {
                if (args.length >= 1 && args[0].equalsIgnoreCase("reload")) {
                    plugin.reloadAll();
                    sender.sendMessage(lang().get("cmd.reload"));
                } else {
                    sender.sendMessage("/loginmc reload");
                }
            }
            default -> { return false; }
        }
        return true;
    }

    private void changePassword(CommandSender sender, String[] args) {
        if (!(sender instanceof Player p)) { sender.sendMessage(lang().get("cmd.players-only")); return; }
        if (plugin.auth().isLocked(p)) { p.sendMessage(lang().get("msg.locked-command")); return; }
        if (args.length != 2) { p.sendMessage(lang().get("cmd.changepassword.usage")); return; }

        int min = plugin.getConfig().getInt("password.min-length", 6);
        int max = plugin.getConfig().getInt("password.max-length", 32);
        String oldPw = args[0], newPw = args[1];
        if (newPw.length() < min) { p.sendMessage(lang().get("error.too-short", "min", String.valueOf(min))); return; }
        if (newPw.length() > max) { p.sendMessage(lang().get("error.too-long", "max", String.valueOf(max))); return; }

        String key = p.getName().toLowerCase(Locale.ROOT);
        plugin.db().find(key).thenCompose(acc -> {
            if (acc == null) return CompletableFuture.completedFuture(1);
            return CompletableFuture.supplyAsync(() -> {
                if (!PasswordHasher.verify(oldPw, acc.password())) return 2;
                return 0;
            }, plugin.hashPool()).thenCompose(code -> {
                if (code != 0) return CompletableFuture.completedFuture(code);
                return CompletableFuture.supplyAsync(() -> PasswordHasher.hash(newPw), plugin.hashPool())
                        .thenCompose(h -> plugin.db().setPassword(key, h))
                        .thenApply(v -> 0);
            });
        }).whenComplete((code, err) -> plugin.sync(() -> {
            if (err != null) { p.sendMessage(lang().get("kick.error")); return; }
            switch (code) {
                case 0 -> p.sendMessage(lang().get("cmd.changepassword.changed"));
                case 1 -> p.sendMessage(lang().get("cmd.no-account"));
                default -> p.sendMessage(lang().get("cmd.changepassword.wrong-old"));
            }
        }));
    }

    private void unregister(CommandSender sender, String[] args) {
        if (args.length != 1) { sender.sendMessage(lang().get("cmd.unregister.usage")); return; }
        String name = args[0];
        plugin.db().delete(name.toLowerCase(Locale.ROOT)).whenComplete((deleted, err) -> plugin.sync(() -> {
            if (err != null) { sender.sendMessage(lang().get("kick.error")); return; }
            if (!deleted) { sender.sendMessage(lang().get("cmd.unregister.not-found")); return; }
            sender.sendMessage(lang().get("cmd.unregister.done", "player", name));
            Player online = Bukkit.getPlayerExact(name);
            if (online != null) plugin.auth().kick(online, "kick.unregistered");
        }));
    }

    private void importPasswords(CommandSender sender) {
        File dir = new File(plugin.getDataFolder(), "import");
        File src = findDb(dir);
        if (src == null) {
            sender.sendMessage(lang().get("cmd.import.no-file", "path", dir.getPath()));
            return;
        }
        sender.sendMessage(lang().get("cmd.import.started"));
        plugin.db().importAuthMe(src).whenComplete((r, err) -> plugin.sync(() -> {
            if (err != null) {
                plugin.getLogger().severe("AuthMe import failed: " + err);
                sender.sendMessage(lang().get("cmd.import.error"));
                return;
            }
            sender.sendMessage(lang().get("cmd.import.done",
                    "imported", String.valueOf(r.imported()),
                    "existing", String.valueOf(r.existing()),
                    "unsupported", String.valueOf(r.unsupported()),
                    "total", String.valueOf(r.total())));
        }));
    }

    /** Finds authme.db (or any .db) inside plugins/LoginMC/import, also when it is inside a sub folder. */
    private File findDb(File dir) {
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

    @Override
    public List<String> onTabComplete(CommandSender sender, Command cmd, String label, String[] args) {
        if (cmd.getName().equalsIgnoreCase("loginmc") && args.length == 1) return List.of("reload");
        return List.of();
    }
}
