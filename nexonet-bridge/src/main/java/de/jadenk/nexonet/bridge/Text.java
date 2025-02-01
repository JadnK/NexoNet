package de.jadenk.nexonet.bridge;

import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Messages in the panel are written with MiniMessage tags ({@code <red>}, {@code <bold>}). Paper
 * and Velocity parse them with Adventure; BungeeCord gets them converted to legacy colour codes.
 */
public final class Text {

    private static final Map<String, Character> CODES = Map.ofEntries(
            Map.entry("black", '0'), Map.entry("dark_blue", '1'), Map.entry("dark_green", '2'),
            Map.entry("dark_aqua", '3'), Map.entry("dark_red", '4'), Map.entry("dark_purple", '5'),
            Map.entry("gold", '6'), Map.entry("gray", '7'), Map.entry("grey", '7'), Map.entry("dark_gray", '8'),
            Map.entry("dark_grey", '8'), Map.entry("blue", '9'), Map.entry("green", 'a'), Map.entry("aqua", 'b'),
            Map.entry("red", 'c'), Map.entry("light_purple", 'd'), Map.entry("yellow", 'e'), Map.entry("white", 'f'),
            Map.entry("obfuscated", 'k'), Map.entry("bold", 'l'), Map.entry("b", 'l'), Map.entry("strikethrough", 'm'),
            Map.entry("underlined", 'n'), Map.entry("u", 'n'), Map.entry("italic", 'o'), Map.entry("i", 'o'),
            Map.entry("reset", 'r'));
    private static final Pattern TAG = Pattern.compile("<(/?)([a-z_#0-9:]+)>");

    private Text() {
    }

    /** Converts MiniMessage colour/decoration tags to §-codes. Unknown tags are dropped. */
    public static String legacy(String mini) {
        if (mini == null) {
            return "";
        }
        Matcher matcher = TAG.matcher(mini);
        StringBuilder out = new StringBuilder();
        while (matcher.find()) {
            String replacement;
            if (matcher.group(1).equals("/")) {
                replacement = "§r";
            } else {
                Character code = CODES.get(matcher.group(2));
                replacement = code == null ? "" : "§" + code;
            }
            matcher.appendReplacement(out, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(out);
        return out.toString().replaceAll("&([0-9a-fk-orA-FK-OR])", "§$1");
    }
}
