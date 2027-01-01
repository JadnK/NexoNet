package de.jadenk.nexonet.node.discord;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.jadenk.nexonet.node.util.Json;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Turns a {@link BotConfig.Message} into the JSON Discord expects, with placeholders like {user} filled in. */
final class BotMessages {
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{([a-z.]{2,30})}");
    private static final Pattern CUSTOM_EMOJI = Pattern.compile("<(a?):([A-Za-z0-9_]{2,32}):(\\d{5,25})>");

    private BotMessages() {
    }

    static String fill(String text, Map<String, String> values) {
        if (text == null || text.isEmpty()) return "";
        Matcher m = PLACEHOLDER.matcher(text);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String value = values.get(m.group(1));
            m.appendReplacement(out, Matcher.quoteReplacement(value != null ? value : m.group()));
        }
        m.appendTail(out);
        return out.toString();
    }

    private static String cut(String text, int max) {
        return text.length() <= max ? text : text.substring(0, max - 1) + "…";
    }

    /** Message body for POST/PATCH /channels/{id}/messages or an interaction answer. */
    static ObjectNode render(BotConfig.Message message, Map<String, String> values) {
        ObjectNode body = Json.object();
        String content = cut(fill(message.content, values), 2000);
        body.put("content", content);
        ArrayNode embeds = body.putArray("embeds");
        for (BotConfig.Embed e : message.embeds) {
            ObjectNode embed = Json.object();
            putIf(embed, "title", cut(fill(e.title, values), 256));
            putIf(embed, "url", fill(e.url, values));
            putIf(embed, "description", cut(fill(e.description, values), 4096));
            if (e.color >= 0) embed.put("color", e.color);
            if (!blank(e.authorName)) {
                ObjectNode author = embed.putObject("author").put("name", cut(fill(e.authorName, values), 256));
                putIf(author, "icon_url", fill(e.authorIcon, values));
            }
            if (!blank(e.thumbnail)) embed.putObject("thumbnail").put("url", fill(e.thumbnail, values));
            if (!blank(e.image)) embed.putObject("image").put("url", fill(e.image, values));
            if (!blank(e.footer)) {
                ObjectNode footer = embed.putObject("footer").put("text", cut(fill(e.footer, values), 2048));
                putIf(footer, "icon_url", fill(e.footerIcon, values));
            }
            if (e.timestamp) embed.put("timestamp", Instant.now().toString());
            if (!e.fields.isEmpty()) {
                ArrayNode fields = embed.putArray("fields");
                for (BotConfig.Field f : e.fields) {
                    String name = cut(fill(f.name, values), 256);
                    String value = cut(fill(f.value, values), 1024);
                    fields.addObject().put("name", name.isBlank() ? "\u200b" : name)
                            .put("value", value.isBlank() ? "\u200b" : value).put("inline", f.inline);
                }
            }
            if (embed.size() > (embed.has("color") ? 1 : 0)) embeds.add(embed);
        }
        if (content.isBlank() && embeds.isEmpty()) body.put("content", "\u200b");
        // nobody gets pinged by text from the panel except the user the message is about and chosen roles
        body.putObject("allowed_mentions").putArray("parse");
        return body;
    }

    static void allowMentions(ObjectNode body, List<String> users, List<String> roles) {
        ObjectNode allowed = body.putObject("allowed_mentions");
        allowed.putArray("parse");
        ArrayNode u = allowed.putArray("users");
        users.forEach(u::add);
        ArrayNode r = allowed.putArray("roles");
        roles.forEach(r::add);
    }

    private static void putIf(ObjectNode node, String key, String value) {
        if (!blank(value)) node.put(key, value);
    }

    private static boolean blank(String text) {
        return text == null || text.isBlank();
    }

    /** Buttons in rows of five (at most five rows). */
    static ArrayNode rows(List<ObjectNode> buttons) {
        ArrayNode rows = Json.array();
        ObjectNode row = null;
        for (int i = 0; i < buttons.size() && i < 25; i++) {
            if (i % 5 == 0) {
                row = rows.addObject().put("type", 1);
                row.putArray("components");
            }
            ((ArrayNode) row.get("components")).add(buttons.get(i));
        }
        return rows;
    }

    static ObjectNode button(BotConfig.Button b, String customId) {
        ObjectNode button = Json.object().put("type", 2).put("style", style(b.style)).put("custom_id", customId);
        if (!blank(b.label)) button.put("label", b.label);
        emoji(button, b.emoji);
        return button;
    }

    static ObjectNode button(String label, String emoji, String style, String customId) {
        BotConfig.Button b = new BotConfig.Button();
        b.label = label;
        b.emoji = emoji;
        b.style = style;
        return button(b, customId);
    }

    static ObjectNode link(BotConfig.LinkButton l) {
        ObjectNode button = Json.object().put("type", 2).put("style", 5).put("url", l.url).put("label", l.label);
        emoji(button, l.emoji);
        return button;
    }

    private static void emoji(ObjectNode button, String emoji) {
        if (blank(emoji)) return;
        Matcher custom = CUSTOM_EMOJI.matcher(emoji.trim());
        if (custom.matches()) {
            button.putObject("emoji").put("id", custom.group(3)).put("name", custom.group(2))
                    .put("animated", !custom.group(1).isEmpty());
        } else {
            button.putObject("emoji").put("name", emoji.trim());
        }
    }

    static int style(String style) {
        return switch (style == null ? "" : style) {
            case "secondary" -> 2;
            case "success" -> 3;
            case "danger" -> 4;
            default -> 1;
        };
    }
}
