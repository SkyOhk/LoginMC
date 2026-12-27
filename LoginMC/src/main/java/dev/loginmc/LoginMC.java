package dev.loginmc;

import org.bukkit.Bukkit;
import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class LoginMC extends JavaPlugin {

    private Lang lang;
    private AccountDatabase db;
    private AuthManager auth;
    private ExecutorService hashPool;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        lang = new Lang(this);
        lang.load();

        hashPool = Executors.newFixedThreadPool(2, r -> {
            Thread t = new Thread(r, "LoginMC-hash");
            t.setDaemon(true);
            return t;
        });

        try {
            db = new AccountDatabase(this);
        } catch (Exception e) {
            getLogger().severe("Could not open accounts.db: " + e.getMessage());
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        new File(getDataFolder(), "import").mkdirs();

        auth = new AuthManager(this);
        getServer().getPluginManager().registerEvents(new AuthListener(this), this);

        Commands cmds = new Commands(this);
        for (String name : List.of("login", "register", "changepassword", "unregister", "loginmc", "import-passwords")) {
            PluginCommand c = getCommand(name);
            if (c != null) {
                c.setExecutor(cmds);
                c.setTabCompleter(cmds);
            }
        }

        // /reload safety: lock whoever is online
        Bukkit.getOnlinePlayers().forEach(auth::join);
    }

    @Override
    public void onDisable() {
        if (auth != null) auth.shutdown();
        if (db != null) db.close();
        if (hashPool != null) hashPool.shutdown();
    }

    void reloadAll() {
        reloadConfig();
        lang.load();
    }

    void sync(Runnable r) {
        if (Bukkit.isPrimaryThread()) r.run();
        else Bukkit.getScheduler().runTask(this, r);
    }

    Lang lang() { return lang; }
    AccountDatabase db() { return db; }
    AuthManager auth() { return auth; }
    ExecutorService hashPool() { return hashPool; }
}
