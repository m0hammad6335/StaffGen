package ir.devwebs.staffgen.util;

import ir.devwebs.staffgen.compat.ServerPresentation;

import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Interprets colors and style tags in trusted YAML templates before inserting player text. */
public final class TextStyle {
    private static final Pattern TAG =
            Pattern.compile("<(#[a-fA-F0-9]{6}|/?(?:bold|italic|underlined|strikethrough)|reset)>");

    private static final Pattern GRADIENT =
            Pattern.compile(
                    "<gradient:((?:#[A-Fa-f0-9]{6}:?){2,8})>(.*?)</gradient>", Pattern.DOTALL);

    /** Keep the text formatter stateless. */
    private TextStyle() {}

    /** Converts supported tags and legacy ampersand codes to Bukkit's legacy text format. */
    public static String format(String template) {
        String hex =
                Pattern.compile("&#([0-9a-fA-F]{6})")
                        .matcher(template)
                        .replaceAll(
                                match ->
                                        Matcher.quoteReplacement(
                                                ServerPresentation.color("#" + match.group(1))));
        String legacy = org.bukkit.ChatColor.translateAlternateColorCodes('&', hex);
        return GRADIENT.matcher(legacy)
                .replaceAll(m -> Matcher.quoteReplacement(gradient(m)))
                .transform(value -> TAG.matcher(value).replaceAll(TextStyle::tag));
    }

    /** Color each glyph across the original MiniMessage gradient stops. */
    private static String gradient(MatchResult match) {
        String body = match.group(2);
        String style = body.startsWith("<bold>") && body.endsWith("</bold>") ? "§l" : "";
        if (!style.isEmpty()) body = body.substring(6, body.length() - 7);
        String[] parts = match.group(1).split(":");
        int[] stops =
                java.util.Arrays.stream(parts)
                        .mapToInt(value -> Integer.parseInt(value.substring(1), 16))
                        .toArray();
        int[] glyphs = body.codePoints().toArray();
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < glyphs.length; i++) {
            double progress =
                    glyphs.length <= 1 ? 0 : (double) i * (stops.length - 1) / (glyphs.length - 1);
            int segment = Math.min((int) progress, stops.length - 2);
            int color = blend(stops[segment], stops[segment + 1], progress - segment);
            text.append(ServerPresentation.color(String.format("#%06x", color)))
                    .append(style)
                    .appendCodePoint(glyphs[i]);
        }
        return text.append("§r").toString();
    }

    /** Interpolate the RGB channels separately between neighboring gradient stops. */
    private static int blend(int first, int second, double step) {
        int result = 0;
        for (int shift : new int[] {16, 8, 0}) {
            int from = first >> shift & 255;
            int to = second >> shift & 255;
            result |= (int) Math.round(from + (to - from) * step) << shift;
        }
        return result;
    }

    /** Removes formatting controls from a value supplied by a player. */
    public static String plain(String value) {
        return org.bukkit.ChatColor.stripColor(value).replace("§", "");
    }

    /** Compile only the supported styling tags. Closing tags reset formatting. */
    private static String tag(MatchResult match) {
        String tag = match.group(1);
        if (tag.startsWith("#")) return ServerPresentation.color(tag);
        return switch (tag) {
            case "bold" -> "§l";
            case "italic" -> "§o";
            case "underlined" -> "§n";
            case "strikethrough" -> "§m";
            default -> "§r";
        };
    }
}
