package dev.loginmc;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;

import java.util.*;

/**
 * MiniMessage subset so the lang files are identical to the Paper version:
 * colors (names and #rrggbb), bold/italic/underlined/strikethrough/obfuscated (and b/i/u/st/obf),
 * reset, newline/br, gradient:#a:#b[:#c], plus placeholders like &lt;player&gt;.
 * Unknown tags are printed as normal text.
 */
final class MiniText {

    private enum Kind { TEXT, OPEN, CLOSE, BR }

    private record Tok(Kind kind, String text, List<String> args) {}

    private record Grad(int[] colors, int total, int[] pos) {}

    private static final Map<String, ChatFormatting> COLORS = new HashMap<>();
    private static final Set<String> STYLES = Set.of("bold", "b", "italic", "i", "underlined", "u",
            "strikethrough", "st", "obfuscated", "obf", "reset");

    static {
        for (ChatFormatting f : ChatFormatting.values()) {
            if (f.isColor()) COLORS.put(f.getName(), f);
        }
    }

    private MiniText() {}

    static MutableComponent parse(String src, Map<String, String> placeholders) {
        List<Tok> toks = tokenize(src, placeholders);
        MutableComponent out = Component.empty();
        render(toks, 0, toks.size(), Style.EMPTY, null, out);
        return out;
    }

    // ---------- tokenizer ----------

    private static boolean known(String name) {
        return STYLES.contains(name) || COLORS.containsKey(name) || name.equals("gradient")
                || (name.startsWith("#") && name.length() == 7);
    }

    private static List<Tok> tokenize(String s, Map<String, String> ph) {
        List<Tok> out = new ArrayList<>();
        StringBuilder text = new StringBuilder();
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c == '<') {
                int j = s.indexOf('>', i);
                if (j > i) {
                    String inner = s.substring(i + 1, j);
                    String lower = inner.toLowerCase(Locale.ROOT);
                    Tok tok = null;
                    if (lower.startsWith("/")) {
                        String name = lower.substring(1);
                        if (known(name)) tok = new Tok(Kind.CLOSE, name, List.of());
                    } else {
                        String[] parts = inner.split(":");
                        String name = parts[0].toLowerCase(Locale.ROOT);
                        if (ph.containsKey(inner)) {
                            flush(out, text);
                            out.add(new Tok(Kind.TEXT, ph.get(inner), List.of()));
                            i = j + 1;
                            continue;
                        } else if (name.equals("newline") || name.equals("br")) {
                            tok = new Tok(Kind.BR, name, List.of());
                        } else if (known(name)) {
                            tok = new Tok(Kind.OPEN, name, Arrays.asList(parts).subList(1, parts.length));
                        }
                    }
                    if (tok != null) {
                        flush(out, text);
                        out.add(tok);
                        i = j + 1;
                        continue;
                    }
                }
            }
            text.append(c);
            i++;
        }
        flush(out, text);
        return out;
    }

    private static void flush(List<Tok> out, StringBuilder text) {
        if (text.length() > 0) {
            out.add(new Tok(Kind.TEXT, text.toString(), List.of()));
            text.setLength(0);
        }
    }

    // ---------- renderer ----------

    private static void render(List<Tok> toks, int from, int to, Style base, Grad grad, MutableComponent out) {
        Deque<Style> stack = new ArrayDeque<>();
        Style cur = base;
        for (int i = from; i < to; i++) {
            Tok t = toks.get(i);
            switch (t.kind()) {
                case TEXT -> append(out, t.text(), cur, grad);
                case BR -> out.append(Component.literal("\n"));
                case CLOSE -> {
                    if (!stack.isEmpty()) cur = stack.pop();
                }
                case OPEN -> {
                    if (t.text().equals("gradient")) {
                        int j = findClose(toks, i, to);
                        Grad g = new Grad(parseColors(t.args()), textLength(toks, i + 1, j), new int[]{0});
                        render(toks, i + 1, j, cur, g, out);
                        i = j;
                    } else {
                        stack.push(cur);
                        cur = applyStyle(cur, t.text());
                    }
                }
            }
        }
    }

    private static int findClose(List<Tok> toks, int open, int to) {
        int depth = 0;
        for (int j = open + 1; j < to; j++) {
            Tok t = toks.get(j);
            if (t.text().equals("gradient")) {
                if (t.kind() == Kind.OPEN) depth++;
                else if (t.kind() == Kind.CLOSE) {
                    if (depth == 0) return j;
                    depth--;
                }
            }
        }
        return to;
    }

    private static int textLength(List<Tok> toks, int from, int to) {
        int n = 0;
        for (int i = from; i < to; i++) {
            Tok t = toks.get(i);
            if (t.kind() == Kind.TEXT) n += t.text().codePointCount(0, t.text().length());
        }
        return n;
    }

    private static Style applyStyle(Style s, String name) {
        return switch (name) {
            case "bold", "b" -> s.withBold(true);
            case "italic", "i" -> s.withItalic(true);
            case "underlined", "u" -> s.withUnderlined(true);
            case "strikethrough", "st" -> s.withStrikethrough(true);
            case "obfuscated", "obf" -> s.withObfuscated(true);
            case "reset" -> Style.EMPTY;
            default -> {
                if (name.startsWith("#") && name.length() == 7) {
                    try {
                        yield s.withColor(TextColor.fromRgb(Integer.parseInt(name.substring(1), 16)));
                    } catch (NumberFormatException e) {
                        yield s;
                    }
                }
                ChatFormatting f = COLORS.get(name);
                yield f != null ? s.withColor(f) : s;
            }
        };
    }

    private static int[] parseColors(List<String> args) {
        List<Integer> cols = new ArrayList<>();
        for (String a : args) {
            if (a.startsWith("#") && a.length() == 7) {
                try {
                    cols.add(Integer.parseInt(a.substring(1), 16));
                } catch (NumberFormatException ignored) {
                }
            } else if (COLORS.containsKey(a.toLowerCase(Locale.ROOT))) {
                Integer rgb = COLORS.get(a.toLowerCase(Locale.ROOT)).getColor();
                if (rgb != null) cols.add(rgb);
            }
        }
        if (cols.size() < 2) return new int[]{0xFFFFFF, 0xFFFFFF};
        return cols.stream().mapToInt(Integer::intValue).toArray();
    }

    private static void append(MutableComponent out, String text, Style style, Grad g) {
        if (text.isEmpty()) return;
        if (g == null) {
            out.append(Component.literal(text).withStyle(style));
            return;
        }
        for (int k = 0; k < text.length(); ) {
            int cp = text.codePointAt(k);
            k += Character.charCount(cp);
            float f = g.total() <= 1 ? 0f : (float) g.pos()[0] / (g.total() - 1);
            g.pos()[0]++;
            out.append(Component.literal(new String(Character.toChars(cp)))
                    .withStyle(style.withColor(TextColor.fromRgb(lerp(g.colors(), f)))));
        }
    }

    private static int lerp(int[] colors, float f) {
        int segments = colors.length - 1;
        float scaled = Math.max(0f, Math.min(1f, f)) * segments;
        int idx = Math.min((int) scaled, segments - 1);
        float local = scaled - idx;
        int a = colors[idx], b = colors[idx + 1];
        int r = (int) (((a >> 16) & 255) + (((b >> 16) & 255) - ((a >> 16) & 255)) * local);
        int gr = (int) (((a >> 8) & 255) + (((b >> 8) & 255) - ((a >> 8) & 255)) * local);
        int bl = (int) ((a & 255) + ((b & 255) - (a & 255)) * local);
        return (r << 16) | (gr << 8) | bl;
    }
}
