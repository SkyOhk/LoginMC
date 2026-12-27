package dev.loginmc;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

final class Lang {

    private static final MiniMessage MM = MiniMessage.miniMessage();

    private final LoginMC plugin;
    private YamlConfiguration active;
    private YamlConfiguration fallback;

    Lang(LoginMC plugin) {
        this.plugin = plugin;
    }

    void load() {
        File dir = new File(plugin.getDataFolder(), "lang");
        dir.mkdirs();
        for (String name : new String[]{"tr", "en"}) {
            if (!new File(dir, name + ".yml").exists()) {
                plugin.saveResource("lang/" + name + ".yml", false);
            }
        }
        fallback = new YamlConfiguration();
        try (InputStream in = plugin.getResource("lang/tr.yml")) {
            if (in != null) {
                fallback = YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
            }
        } catch (Exception ignored) {
        }

        String code = plugin.getConfig().getString("language", "tr");
        File f = new File(dir, code + ".yml");
        if (!f.exists()) {
            plugin.getLogger().warning("Language file lang/" + code + ".yml not found, using tr.");
            f = new File(dir, "tr.yml");
        }
        active = YamlConfiguration.loadConfiguration(f);
    }

    String raw(String key) {
        return active.getString(key, fallback.getString(key, key));
    }

    /** Key followed by placeholder pairs: get("x", "player", "Steve"). */
    Component get(String key, String... pairs) {
        TagResolver.Builder b = TagResolver.builder();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            b.resolver(Placeholder.unparsed(pairs[i], pairs[i + 1]));
        }
        return MM.deserialize(raw(key), b.build());
    }
}
