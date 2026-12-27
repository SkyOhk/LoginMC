package dev.loginmc;

import net.minecraft.network.chat.Component;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

final class Lang {

    private SimpleYaml active = new SimpleYaml();
    private SimpleYaml fallback = new SimpleYaml();

    void load(Path dir, String code) {
        try {
            Files.createDirectories(dir);
            for (String name : new String[]{"en", "tr"}) {
                Path f = dir.resolve(name + ".yml");
                if (!Files.exists(f)) {
                    try (InputStream in = Lang.class.getResourceAsStream("/loginmc/lang/" + name + ".yml")) {
                        if (in != null) Files.copy(in, f);
                    }
                }
            }
        } catch (IOException e) {
            LoginMod.LOG.warn("Could not write default language files: {}", e.toString());
        }

        try (InputStream in = Lang.class.getResourceAsStream("/loginmc/lang/en.yml")) {
            if (in != null) {
                fallback = SimpleYaml.parse(List.of(new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\\R")));
            }
        } catch (IOException ignored) {
        }

        Path f = dir.resolve(code + ".yml");
        if (!Files.exists(f)) {
            LoginMod.LOG.warn("Language file lang/{}.yml not found, using en.", code);
            f = dir.resolve("en.yml");
        }
        active = SimpleYaml.load(f);
    }

    String raw(String key) {
        return active.getString(key, fallback.getString(key, key));
    }

    /** Key followed by placeholder pairs: get("x", "player", "Steve"). */
    Component get(String key, String... pairs) {
        Map<String, String> ph = new HashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) ph.put(pairs[i], pairs[i + 1]);
        return MiniText.parse(raw(key), ph);
    }
}
