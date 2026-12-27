package dev.loginmc;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/** Tiny YAML subset: nested maps (2+ space indent), "key: value", quoted strings, "- item" lists, # comments. */
final class SimpleYaml {

    private final Map<String, String> values = new LinkedHashMap<>();
    private final Map<String, List<String>> lists = new LinkedHashMap<>();

    static SimpleYaml load(Path file) {
        try {
            return parse(Files.readAllLines(file, StandardCharsets.UTF_8));
        } catch (IOException e) {
            return new SimpleYaml();
        }
    }

    static SimpleYaml parse(List<String> lines) {
        SimpleYaml y = new SimpleYaml();
        Deque<Integer> indents = new ArrayDeque<>();
        Deque<String> names = new ArrayDeque<>();

        for (String raw : lines) {
            String line = raw.stripTrailing();
            String t = line.stripLeading();
            if (t.isEmpty() || t.startsWith("#")) continue;
            int indent = line.length() - t.length();

            if (t.startsWith("- ")) {
                y.lists.computeIfAbsent(path(names, null), k -> new ArrayList<>())
                        .add(unquote(t.substring(2).trim()));
                continue;
            }

            while (!indents.isEmpty() && indents.peek() >= indent) {
                indents.pop();
                names.pop();
            }
            int c = colon(t);
            if (c < 0) continue;
            String key = t.substring(0, c).trim();
            String rest = t.substring(c + 1).trim();
            if (rest.isEmpty()) {
                indents.push(indent);
                names.push(key);
            } else {
                y.values.put(path(names, key), unquote(rest));
            }
        }
        return y;
    }

    private static String path(Deque<String> names, String key) {
        StringBuilder sb = new StringBuilder();
        Iterator<String> it = names.descendingIterator();
        while (it.hasNext()) {
            if (sb.length() > 0) sb.append('.');
            sb.append(it.next());
        }
        if (key != null) {
            if (sb.length() > 0) sb.append('.');
            sb.append(key);
        }
        return sb.toString();
    }

    private static int colon(String t) {
        for (int i = 0; i < t.length(); i++) {
            if (t.charAt(i) == ':' && (i + 1 == t.length() || t.charAt(i + 1) == ' ')) return i;
        }
        return -1;
    }

    private static String unquote(String s) {
        if (s.startsWith("\"")) {
            StringBuilder sb = new StringBuilder();
            for (int i = 1; i < s.length(); i++) {
                char ch = s.charAt(i);
                if (ch == '\\' && i + 1 < s.length()) {
                    sb.append(s.charAt(++i));
                } else if (ch == '"') {
                    break;
                } else {
                    sb.append(ch);
                }
            }
            return sb.toString();
        }
        if (s.startsWith("'")) {
            int end = s.indexOf('\'', 1);
            return end < 0 ? s.substring(1) : s.substring(1, end);
        }
        int hash = s.indexOf(" #");
        return (hash >= 0 ? s.substring(0, hash) : s).trim();
    }

    String getString(String key, String def) {
        return values.getOrDefault(key, def);
    }

    int getInt(String key, int def) {
        try {
            return Integer.parseInt(values.get(key).trim());
        } catch (RuntimeException e) {
            return def;
        }
    }

    double getDouble(String key, double def) {
        try {
            return Double.parseDouble(values.get(key).trim());
        } catch (RuntimeException e) {
            return def;
        }
    }

    boolean getBool(String key, boolean def) {
        String v = values.get(key);
        return v == null ? def : v.trim().equalsIgnoreCase("true");
    }

    List<String> getList(String key) {
        List<String> l = lists.get(key);
        if (l != null) return l;
        String inline = values.get(key);   // admins: [a, b]
        if (inline != null && inline.startsWith("[") && inline.endsWith("]")) {
            List<String> out = new ArrayList<>();
            for (String part : inline.substring(1, inline.length() - 1).split(",")) {
                if (!part.isBlank()) out.add(part.trim());
            }
            return out;
        }
        return List.of();
    }

    boolean has(String key) {
        return values.containsKey(key);
    }
}
