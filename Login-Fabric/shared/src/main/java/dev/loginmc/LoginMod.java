package dev.loginmc;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.MinecraftServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class LoginMod implements ModInitializer {

    public static final Logger LOG = LoggerFactory.getLogger("LoginMC");

    private static Path dir;
    private static SimpleYaml config = new SimpleYaml();
    private static final Lang LANG = new Lang();
    private static AccountDatabase db;
    private static AuthManager auth;
    private static MinecraftServer server;
    private static ExecutorService hashPool;

    @Override
    public void onInitialize() {
        dir = FabricLoader.getInstance().getConfigDir().resolve("loginmc");
        try {
            Files.createDirectories(dir.resolve("import"));
            Path cfg = dir.resolve("config.yml");
            if (!Files.exists(cfg)) {
                try (InputStream in = LoginMod.class.getResourceAsStream("/loginmc/config.yml")) {
                    if (in != null) Files.copy(in, cfg);
                }
            }
            db = new AccountDatabase(dir.resolve("accounts.db"));
        } catch (Exception e) {
            LOG.error("LoginMC could not start (config/database): {}", e.toString());
            throw new RuntimeException(e);
        }
        reload();

        hashPool = Executors.newFixedThreadPool(2, r -> {
            Thread t = new Thread(r, "LoginMC-hash");
            t.setDaemon(true);
            return t;
        });

        auth = new AuthManager();

        ServerLifecycleEvents.SERVER_STARTING.register(s -> server = s);
        ServerLifecycleEvents.SERVER_STOPPING.register(s -> {
            auth.shutdown();
            db.close();
            hashPool.shutdown();
        });
        ServerTickEvents.END_SERVER_TICK.register(s -> auth.tickAll());
        ServerPlayConnectionEvents.JOIN.register((handler, sender, s) -> auth.join(handler.getPlayer()));
        ServerPlayConnectionEvents.DISCONNECT.register((handler, s) -> auth.quit(handler.getPlayer()));

        Restrictions.register(auth);
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
                Commands.register(dispatcher));

        LOG.info("LoginMC enabled.");
    }

    static void reload() {
        config = SimpleYaml.load(dir.resolve("config.yml"));
        LANG.load(dir.resolve("lang"), config.getString("language", "en"));
    }

    static Path dir() { return dir; }
    static SimpleYaml config() { return config; }
    static Lang lang() { return LANG; }
    static AccountDatabase db() { return db; }
    static AuthManager auth() { return auth; }
    static MinecraftServer server() { return server; }
    static ExecutorService hashPool() { return hashPool; }

    // ---- entry points used by the mixins (kept here so mixins stay tiny) ----

    public static boolean handleClick(net.minecraft.server.level.ServerPlayer p,
                                      net.minecraft.resources.Identifier id,
                                      java.util.Optional<net.minecraft.nbt.Tag> payload) {
        return AuthManager.handleClick(p, id, payload);
    }

    public static boolean blocksCommand(net.minecraft.server.level.ServerPlayer p, String command) {
        return auth != null && auth.blocksCommand(p, command);
    }

    public static net.minecraft.network.chat.Component duplicateNameReason(String name) {
        return auth != null && auth.isNameOnline(name) ? LANG.get("kick.already-online") : null;
    }

    /** Runs on the server thread (safe to call from any thread). */
    static void sync(Runnable r) {
        MinecraftServer s = server;
        if (s == null) return;
        if (s.isSameThread()) r.run();
        else s.execute(r);
    }
}
