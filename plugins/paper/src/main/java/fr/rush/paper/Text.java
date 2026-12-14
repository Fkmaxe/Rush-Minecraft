package fr.rush.paper;

import net.md_5.bungee.api.ChatColor;
import net.md_5.bungee.api.ChatMessageType;
import net.md_5.bungee.api.chat.BaseComponent;
import net.md_5.bungee.api.chat.ClickEvent;
import net.md_5.bungee.api.chat.HoverEvent;
import net.md_5.bungee.api.chat.TextComponent;
import org.bukkit.Sound;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Single place for the network's visual identity: chat prefix, colors, sounds and titles.
 *
 * <p>Messages are written in a MiniMessage subset: the 16 named colors and hex colors (shown as the
 * nearest named color, 1.9 has no others), bold/b, italic/i/em, underlined/u, strikethrough/st,
 * obfuscated/obf, reset, click (run_command, suggest_command, open_url) and hover:show_text. A
 * backslash escapes "&lt;". Any other tag, such as "&lt;pseudo&gt;" in a usage line, stays as text.
 * They are rendered as § codes (items, scoreboards, titles, kicks) or chat components (click and
 * hover).
 */
final class Text {
    static final String PREFIX = "<dark_gray>[</dark_gray><gold>Rush</gold><dark_gray>]</dark_gray> ";
    private static final String[] NAMES = {"black", "dark_blue", "dark_green", "dark_aqua", "dark_red", "dark_purple", "gold",
        "gray", "dark_gray", "blue", "green", "aqua", "red", "light_purple", "yellow", "white"};
    private static final int[] RGB = {0x000000, 0x0000AA, 0x00AA00, 0x00AAAA, 0xAA0000, 0xAA00AA, 0xFFAA00,
        0xAAAAAA, 0x555555, 0x5555FF, 0x55FF55, 0x55FFFF, 0xFF5555, 0xFF55FF, 0xFFFF55, 0xFFFFFF};
    private static final String CODES = "0123456789abcdef";
    private Text() {}

    private static final class Style implements Cloneable {
        char color;  // 0: default color.
        boolean bold, italic, underlined, strikethrough, obfuscated;
        ClickEvent click;
        BaseComponent[] hover;

        Style copy() {
            try { return (Style) clone(); } catch (CloneNotSupportedException e) { throw new AssertionError(e); }
        }
        boolean sameFormat(Style o) {
            return color == o.color && bold == o.bold && italic == o.italic && underlined == o.underlined
                && strikethrough == o.strikethrough && obfuscated == o.obfuscated;
        }
        /** Decorations as § codes, except those already on in the given style. */
        String decorations(Style except) {
            StringBuilder b = new StringBuilder();
            if (obfuscated && (except == null || !except.obfuscated)) b.append("§k");
            if (bold && (except == null || !except.bold)) b.append("§l");
            if (strikethrough && (except == null || !except.strikethrough)) b.append("§m");
            if (underlined && (except == null || !except.underlined)) b.append("§n");
            if (italic && (except == null || !except.italic)) b.append("§o");
            return b.toString();
        }
        boolean removesFrom(Style o) {
            return o.bold && !bold || o.italic && !italic || o.underlined && !underlined || o.strikethrough && !strikethrough
                || o.obfuscated && !obfuscated;
        }
    }

    private static final class Run {
        final String text;
        final Style style;
        Run(String text, Style style) { this.text = text; this.style = style; }
    }

    private static char color(String name) {
        for (int i = 0; i < NAMES.length; i++) if (NAMES[i].equals(name)) return CODES.charAt(i);
        if (name.matches("#[0-9a-f]{6}")) {
            int rgb = Integer.parseInt(name.substring(1), 16), best = 0;
            long bestDistance = Long.MAX_VALUE;
            for (int i = 0; i < RGB.length; i++) {
                long dr = (rgb >> 16 & 255) - (RGB[i] >> 16 & 255), dg = (rgb >> 8 & 255) - (RGB[i] >> 8 & 255), db = (rgb & 255) - (RGB[i] & 255);
                long distance = dr * dr * 3 + dg * dg * 4 + db * db * 2;
                if (distance < bestDistance) { bestDistance = distance; best = i; }
            }
            return CODES.charAt(best);
        }
        return 0;
    }

    private static String canonical(String key) {
        switch (key) {
            case "b": return "bold";
            case "i": case "em": return "italic";
            case "u": return "underlined";
            case "st": return "strikethrough";
            case "obf": return "obfuscated";
            case "grey": return "gray";
            case "dark_grey": return "dark_gray";
            default: return key;
        }
    }

    /** End of the tag opened at start ('>' outside quotes), or -1 when it is not a tag. */
    private static int tagEnd(String text, int start) {
        char quote = 0;
        for (int i = start + 1; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quote != 0) {
                if (c == '\\') i++;
                else if (c == quote) quote = 0;
            } else if (c == '\'' || c == '"') quote = c;
            else if (c == '>') return i > start + 1 ? i : -1;
            else if (c == '<' || c == '\n') return -1;
        }
        return -1;
    }

    /** Tag arguments split on ':' outside quotes, quotes removed. */
    private static List<String> arguments(String tag) {
        List<String> out = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        char quote = 0;
        for (int i = 0; i < tag.length(); i++) {
            char c = tag.charAt(i);
            if (quote != 0) {
                if (c == '\\' && i + 1 < tag.length()) current.append(tag.charAt(++i));
                else if (c == quote) quote = 0;
                else current.append(c);
            } else if (c == '\'' || c == '"') quote = c;
            else if (c == ':') { out.add(current.toString()); current.setLength(0); }
            else current.append(c);
        }
        out.add(current.toString());
        return out;
    }

    /** Style after an opening tag, or null for an unknown tag. */
    private static Style open(Style style, String key, List<String> args) {
        Style next = style.copy();
        switch (key) {
            case "bold": next.bold = true; return next;
            case "italic": next.italic = true; return next;
            case "underlined": next.underlined = true; return next;
            case "strikethrough": next.strikethrough = true; return next;
            case "obfuscated": next.obfuscated = true; return next;
            case "reset": return new Style();
            case "click":
                if (args.size() < 3) return null;
                ClickEvent.Action action;
                switch (args.get(1).toLowerCase(Locale.ROOT)) {
                    case "run_command": action = ClickEvent.Action.RUN_COMMAND; break;
                    case "suggest_command": action = ClickEvent.Action.SUGGEST_COMMAND; break;
                    case "open_url": action = ClickEvent.Action.OPEN_URL; break;
                    default: return null;
                }
                next.click = new ClickEvent(action, args.get(2));
                return next;
            case "hover":
                if (args.size() < 3 || !args.get(1).equalsIgnoreCase("show_text")) return null;
                next.hover = mm(args.get(2));
                return next;
            default:
                char c = color(key);
                if (c == 0) return null;
                next.color = c;
                return next;
        }
    }

    private static boolean known(String key) {
        return key.equals("click") || key.equals("hover") || open(new Style(), key, Arrays.asList(key)) != null;
    }

    private static List<Run> parse(String text) {
        List<Run> runs = new ArrayList<>();
        List<String> names = new ArrayList<>();
        List<Style> styles = new ArrayList<>();
        Style style = new Style();
        StringBuilder buffer = new StringBuilder();
        int i = 0;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (c == '\\' && i + 1 < text.length() && (text.charAt(i + 1) == '<' || text.charAt(i + 1) == '\\')) {
                buffer.append(text.charAt(i + 1));
                i += 2;
                continue;
            }
            int end = c == '<' ? tagEnd(text, i) : -1;
            if (end < 0) {
                buffer.append(c);
                i++;
                continue;
            }
            String tag = text.substring(i + 1, end);
            boolean close = tag.startsWith("/");
            List<String> args = arguments(close ? tag.substring(1) : tag);
            String key = canonical(args.get(0).toLowerCase(Locale.ROOT));
            if (close) {
                int at = names.lastIndexOf(key);
                if (at >= 0) {
                    flush(buffer, style, runs);
                    while (names.size() > at) { names.remove(names.size() - 1); styles.remove(styles.size() - 1); }
                    style = styles.isEmpty() ? new Style() : styles.get(styles.size() - 1);
                } else if (!known(key)) buffer.append(text, i, end + 1);
                i = end + 1;
                continue;
            }
            Style next = open(style, key, args);
            if (next == null) {
                buffer.append(text, i, end + 1);
            } else {
                flush(buffer, style, runs);
                if (key.equals("reset")) { names.clear(); styles.clear(); }
                else { names.add(key); styles.add(next); }
                style = next;
            }
            i = end + 1;
        }
        flush(buffer, style, runs);
        return runs;
    }

    private static void flush(StringBuilder buffer, Style style, List<Run> runs) {
        if (buffer.length() == 0) return;
        runs.add(new Run(buffer.toString(), style));
        buffer.setLength(0);
    }

    /** Server-authored text as chat components (click and hover kept); never pass player-typed text here. */
    static BaseComponent[] mm(String text) {
        List<BaseComponent> out = new ArrayList<>();
        for (Run run : parse(text)) {
            TextComponent part = new TextComponent(run.text);
            Style s = run.style;
            if (s.color != 0) part.setColor(ChatColor.getByChar(s.color));
            if (s.bold) part.setBold(true);
            if (s.italic) part.setItalic(true);
            if (s.underlined) part.setUnderlined(true);
            if (s.strikethrough) part.setStrikethrough(true);
            if (s.obfuscated) part.setObfuscated(true);
            if (s.click != null) part.setClickEvent(s.click);
            if (s.hover != null) part.setHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, s.hover));
            out.add(part);
        }
        if (out.isEmpty()) out.add(new TextComponent(""));
        return out.toArray(new BaseComponent[0]);
    }

    /** Server-authored text as § codes (click and hover dropped). */
    static String legacy(String text) {
        StringBuilder out = new StringBuilder();
        Style last = new Style();
        for (Run run : parse(text)) {
            Style s = run.style;
            // Spaces look the same in any color: no code for them (titles and scores are short).
            boolean blank = run.text.trim().isEmpty() && !s.underlined && !s.strikethrough && !last.underlined && !last.strikethrough;
            if (!blank && !s.sameFormat(last)) {
                if (s.color == last.color && !s.removesFrom(last)) out.append(s.decorations(last));
                else if (s.color != 0) out.append('§').append(s.color).append(s.decorations(null));
                else out.append("§r").append(s.decorations(null));
                last = s;
            }
            out.append(run.text);
        }
        return out.toString();
    }

    /** Item names and lore: the client italicizes custom names unless a color or reset comes first. */
    static String item(String text) {
        String s = legacy(text);
        return s.length() > 1 && s.charAt(0) == '§' && CODES.indexOf(s.charAt(1)) >= 0 ? s : "§r" + s;
    }

    /** Visible characters only. */
    static String plain(String text) { return ChatColor.stripColor(legacy(text)); }

    /** At most max characters of a § string, never ending in half a code. */
    static String fit(String legacy, int max) {
        if (legacy.length() <= max) return legacy;
        String cut = legacy.substring(0, max);
        return cut.endsWith("§") ? cut.substring(0, max - 1) : cut;
    }

    /** Plain text in a color, for player-typed or external text inside components. */
    static TextComponent raw(String text, ChatColor color) {
        TextComponent part = new TextComponent(text == null ? "" : text);
        if (color != null) part.setColor(color);
        return part;
    }

    static BaseComponent[] join(BaseComponent[] first, BaseComponent... rest) {
        BaseComponent[] out = Arrays.copyOf(first, first.length + rest.length);
        System.arraycopy(rest, 0, out, first.length, rest.length);
        return out;
    }

    static void chat(Player p, String text) { p.spigot().sendMessage(mm(text)); }
    static void send(Player p, String text) { chat(p, PREFIX + text); }
    static void ok(Player p, String text) { send(p, text); sound(p, Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 1.4f); }
    static void error(Player p, String plain) {
        p.spigot().sendMessage(join(mm(PREFIX + "<red>✘ </red>"), raw(plain == null ? "Erreur" : plain, ChatColor.RED)));
        sound(p, Sound.ENTITY_VILLAGER_NO, 1f);
    }
    static void sound(Player p, Sound sound, float pitch) { p.playSound(p.getLocation(), sound, 0.7f, pitch); }
    static void click(Player p) { sound(p, Sound.UI_BUTTON_CLICK, 1.2f); }
    static void title(Player p, String title, String subtitle, int fadeIn, int stay, int fadeOut) {
        p.showTitle(mm(title), mm(subtitle), fadeIn, stay, fadeOut);
    }
    static void clearTitle(Player p) { p.hideTitle(); }
    static void actionBar(Player p, String text) {
        p.spigot().sendMessage(ChatMessageType.ACTION_BAR, new TextComponent(legacy(text)));
    }
    static String clock(long seconds) { return String.format("%02d:%02d", Math.max(0, seconds) / 60, Math.max(0, seconds) % 60); }
    static String side(int side) { return side == 0 ? "<gold>Orange</gold>" : side == 1 ? "<light_purple>Rose</light_purple>" : "<gray>Neutre</gray>"; }
    static String sideColor(int side) { return side == 0 ? "gold" : side == 1 ? "light_purple" : "gray"; }
}
