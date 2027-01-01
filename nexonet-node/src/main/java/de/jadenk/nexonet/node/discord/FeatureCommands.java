package de.jadenk.nexonet.node.discord;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.jadenk.nexonet.node.util.Json;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

/** Slash commands, buttons and timed work (reminders, giveaways, polls) of the switchable features. */
final class FeatureCommands {
    private static final int EPHEMERAL = 64;
    private static final long BAN = 1L << 2;
    private static final long KICK = 1L << 1;
    private static final String[] EIGHT_BALL = {
            "Ja.", "Auf jeden Fall.", "Ohne Zweifel.", "Sieht gut aus.", "Sehr wahrscheinlich.", "Frag später noch mal.",
            "Kann ich jetzt nicht sagen.", "Konzentrier dich und frag erneut.", "Eher nicht.", "Nein.", "Meine Quellen sagen nein.",
            "Sehr zweifelhaft."};

    private final FeatureRuntime rt;

    FeatureCommands(FeatureRuntime rt) {
        this.rt = rt;
    }

    /* ---------------------------------------------------------------- definitions */

    private static ObjectNode cmd(String name, String description, Long permission) {
        ObjectNode c = Json.object().put("name", name).put("description", description).put("type", 1).put("dm_permission", false);
        if (permission != null) c.put("default_member_permissions", String.valueOf(permission));
        c.putArray("options");
        return c;
    }

    private static ObjectNode opt(ObjectNode cmd, int type, String name, String description, boolean required) {
        ObjectNode o = ((ArrayNode) cmd.get("options")).addObject().put("type", type).put("name", name)
                .put("description", description).put("required", required);
        return o;
    }

    /** The commands of all enabled features, as Discord wants them. */
    static List<ObjectNode> definitions(BotConfig config) {
        List<ObjectNode> out = new ArrayList<>();
        for (FeatureCatalog.Feature f : FeatureCatalog.FEATURES) {
            BotConfig.FeatureState state = config.features.get(f.id());
            if (state == null || !state.enabled || f.command() == null) continue;
            out.addAll(definition(f.id(), state.options));
        }
        return out;
    }

    private static List<ObjectNode> definition(String id, JsonNode o) {
        ObjectNode c;
        switch (id) {
            case "mod.ban" -> {
                c = cmd("ban", "Mitglied bannen", BAN);
                opt(c, 6, "nutzer", "Wer", true);
                opt(c, 3, "grund", "Warum", false).put("max_length", 400);
                return List.of(c);
            }
            case "mod.kick" -> {
                c = cmd("kick", "Mitglied kicken", KICK);
                opt(c, 6, "nutzer", "Wer", true);
                opt(c, 3, "grund", "Warum", false).put("max_length", 400);
                return List.of(c);
            }
            case "mod.timeout" -> {
                c = cmd("timeout", "Mitglied stummschalten", FeatureRuntime.MODERATE_MEMBERS);
                opt(c, 6, "nutzer", "Wer", true);
                opt(c, 4, "minuten", "Wie lange", true).put("min_value", 1).put("max_value", o.path("maxMinutes").asInt(40320));
                opt(c, 3, "grund", "Warum", false).put("max_length", 400);
                return List.of(c);
            }
            case "mod.untimeout" -> {
                c = cmd("untimeout", "Timeout aufheben", FeatureRuntime.MODERATE_MEMBERS);
                opt(c, 6, "nutzer", "Wer", true);
                return List.of(c);
            }
            case "mod.warn" -> {
                c = cmd("warn", "Mitglied verwarnen", FeatureRuntime.MODERATE_MEMBERS);
                opt(c, 6, "nutzer", "Wer", true);
                opt(c, 3, "grund", "Warum", true).put("max_length", 400);
                return List.of(c);
            }
            case "mod.warnings" -> {
                ObjectNode list = cmd("warnings", "Verwarnungen eines Mitglieds", FeatureRuntime.MODERATE_MEMBERS);
                opt(list, 6, "nutzer", "Wer", true);
                ObjectNode clear = cmd("clearwarns", "Verwarnungen eines Mitglieds löschen", FeatureRuntime.MODERATE_MEMBERS);
                opt(clear, 6, "nutzer", "Wer", true);
                return List.of(list, clear);
            }
            case "mod.purge" -> {
                c = cmd("purge", "Nachrichten löschen", FeatureRuntime.MANAGE_MESSAGES);
                opt(c, 4, "anzahl", "Wie viele", true).put("min_value", 1).put("max_value", o.path("max").asInt(100));
                opt(c, 6, "nutzer", "Nur von", false);
                return List.of(c);
            }
            case "mod.slowmode" -> {
                c = cmd("slowmode", "Slowmode im Kanal", FeatureRuntime.MANAGE_CHANNELS);
                opt(c, 4, "sekunden", "0 = aus", true).put("min_value", 0).put("max_value", 21600);
                return List.of(c);
            }
            case "mod.lock" -> {
                return List.of(cmd("lock", "Kanal sperren", FeatureRuntime.MANAGE_CHANNELS), cmd("unlock", "Kanal entsperren", FeatureRuntime.MANAGE_CHANNELS));
            }
            case "level.rank" -> {
                c = cmd("rank", "Level und XP", null);
                opt(c, 6, "nutzer", "Von wem", false);
                return List.of(c);
            }
            case "level.leaderboard" -> {
                return List.of(cmd("leaderboard", "Die Aktivsten des Servers", null));
            }
            case "cmd.ping" -> {
                return List.of(cmd("ping", "Reaktionszeit des Bots", null));
            }
            case "cmd.serverinfo" -> {
                return List.of(cmd("serverinfo", "Infos über den Server", null));
            }
            case "cmd.userinfo" -> {
                c = cmd("userinfo", "Infos über ein Mitglied", null);
                opt(c, 6, "nutzer", "Wer", false);
                return List.of(c);
            }
            case "cmd.avatar" -> {
                c = cmd("avatar", "Profilbild groß", null);
                opt(c, 6, "nutzer", "Von wem", false);
                return List.of(c);
            }
            case "cmd.poll" -> {
                c = cmd("poll", "Umfrage starten", null);
                opt(c, 3, "frage", "Die Frage", true).put("max_length", 200);
                opt(c, 3, "antworten", "2 bis 5 Antworten, mit Komma getrennt", true).put("max_length", 400);
                opt(c, 4, "stunden", "Wie lange (Standard 24)", false).put("min_value", 1).put("max_value", o.path("maxHours").asInt(168));
                return List.of(c);
            }
            case "cmd.giveaway" -> {
                c = cmd("giveaway", "Gewinnspiel starten", FeatureRuntime.MANAGE_GUILD);
                opt(c, 3, "preis", "Was es zu gewinnen gibt", true).put("max_length", 200);
                opt(c, 4, "minuten", "Wie lange", true).put("min_value", 1).put("max_value", 43200);
                opt(c, 4, "gewinner", "Wie viele Gewinner (Standard 1)", false).put("min_value", 1).put("max_value", 20);
                return List.of(c);
            }
            case "cmd.remind" -> {
                c = cmd("remind", "Erinnerung stellen", null);
                opt(c, 4, "minuten", "In wie vielen Minuten", true).put("min_value", 1).put("max_value", o.path("maxHours").asInt(720) * 60);
                opt(c, 3, "text", "Woran", true).put("max_length", 500);
                return List.of(c);
            }
            case "cmd.say" -> {
                c = cmd("say", "Den Bot etwas schreiben lassen", FeatureRuntime.MANAGE_MESSAGES);
                opt(c, 3, "text", "Was", true).put("max_length", 2000);
                opt(c, 7, "kanal", "Wohin (Standard: hier)", false).putArray("channel_types").add(0).add(5);
                return List.of(c);
            }
            case "fun.coinflip" -> {
                return List.of(cmd("coinflip", "Kopf oder Zahl", null));
            }
            case "fun.roll" -> {
                c = cmd("roll", "Würfeln", null);
                opt(c, 4, "seiten", "Wie viele Seiten (Standard 6)", false).put("min_value", 2).put("max_value", 1000000);
                return List.of(c);
            }
            case "fun.8ball" -> {
                c = cmd("8ball", "Frag die magische Kugel", null);
                opt(c, 3, "frage", "Deine Ja/Nein-Frage", true).put("max_length", 200);
                return List.of(c);
            }
            case "fun.choose" -> {
                c = cmd("choose", "Zufällig auswählen", null);
                opt(c, 3, "optionen", "Mit Komma getrennt", true).put("max_length", 400);
                return List.of(c);
            }
            case "nexo.status" -> {
                return List.of(cmd("status", "Status des Minecraft-Netzwerks", null));
            }
            case "nexo.online" -> {
                return List.of(cmd("online", "Wer gerade spielt", null));
            }
            default -> {
                return List.of();
            }
        }
    }

    /* ---------------------------------------------------------------- answering */

    private void respond(JsonNode d, int type, ObjectNode data) throws IOException {
        ObjectNode response = Json.object().put("type", type);
        if (data != null) response.set("data", data);
        rt.c().post("/interactions/" + d.path("id").asText() + "/" + d.path("token").asText() + "/callback", response);
    }

    private void reply(JsonNode d, ObjectNode data) throws IOException {
        respond(d, 4, data);
    }

    private void ephemeral(JsonNode d, String text) throws IOException {
        reply(d, FeatureRuntime.noPings(Json.object().put("content", text).put("flags", EPHEMERAL)));
    }

    private static ObjectNode text(String content) {
        return FeatureRuntime.noPings(Json.object().put("content", content));
    }

    private static Map<String, JsonNode> args(JsonNode d) {
        Map<String, JsonNode> out = new HashMap<>();
        d.path("data").path("options").forEach(o -> out.put(o.path("name").asText(), o.path("value")));
        return out;
    }

    private static JsonNode resolvedUser(JsonNode d, String id) {
        return d.path("data").path("resolved").path("users").path(id);
    }

    private static JsonNode resolvedMember(JsonNode d, String id) {
        return d.path("data").path("resolved").path("members").path(id);
    }

    private static String invoker(JsonNode d) {
        return d.path("member").path("user").path("id").asText();
    }

    private static boolean may(JsonNode d, long permission) {
        try {
            long p = Long.parseLong(d.path("member").path("permissions").asText("0"));
            return (p & (FeatureRuntime.ADMINISTRATOR | permission)) != 0;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    /** True if the command belongs to an enabled feature. */
    boolean onCommand(JsonNode d, String name) throws IOException {
        String feature = null;
        for (FeatureCatalog.Feature f : FeatureCatalog.FEATURES) {
            if (f.command() == null) continue;
            boolean match = f.command().equals(name) || f.id().equals("mod.warnings") && name.equals("clearwarns")
                    || f.id().equals("mod.lock") && name.equals("unlock");
            if (match) {
                feature = f.id();
                break;
            }
        }
        if (feature == null) return false;
        FeatureRuntime.Feat f = rt.on(feature);
        if (f == null) {
            ephemeral(d, "Dieser Befehl ist gerade ausgeschaltet.");
            return true;
        }
        Map<String, JsonNode> a = args(d);
        String me = invoker(d);
        String moderator = FeatureRuntime.name(d.path("member").path("user"));
        String targetId = a.containsKey("nutzer") ? a.get("nutzer").asText() : me;
        JsonNode target = a.containsKey("nutzer") ? resolvedUser(d, targetId) : d.path("member").path("user");
        String targetName = FeatureRuntime.name(target);
        String reason = a.containsKey("grund") ? a.get("grund").asText() : "Kein Grund angegeben";
        String base = "/guilds/" + rt.guild.get() + "/members/" + targetId;

        switch (name) {
            case "ban", "kick", "timeout", "warn" -> {
                long needed = name.equals("ban") ? BAN : name.equals("kick") ? KICK : FeatureRuntime.MODERATE_MEMBERS;
                if (!may(d, needed)) {
                    ephemeral(d, "Dafür fehlt dir das Recht.");
                    return true;
                }
                if (targetId.equals(me) || targetId.equals(rt.botUserId)) {
                    ephemeral(d, "Das geht nicht.");
                    return true;
                }
                try {
                    switch (name) {
                        case "ban" -> {
                            if (f.b("dm")) rt.dm(targetId, "Du wurdest von **" + rt.bot.guildName() + "** gebannt. Grund: " + reason);
                            rt.c().put("/guilds/" + rt.guild.get() + "/bans/" + targetId,
                                    Json.object().put("delete_message_seconds", f.i("deleteDays") * 86400));
                            reply(d, text("🔨 **" + targetName + "** wurde gebannt. Grund: " + reason));
                            rt.modLog("Gebannt", targetId, targetName, moderator, reason);
                        }
                        case "kick" -> {
                            if (f.b("dm")) rt.dm(targetId, "Du wurdest von **" + rt.bot.guildName() + "** gekickt. Grund: " + reason);
                            rt.c().delete(base);
                            reply(d, text("👢 **" + targetName + "** wurde gekickt. Grund: " + reason));
                            rt.modLog("Gekickt", targetId, targetName, moderator, reason);
                        }
                        case "timeout" -> {
                            int minutes = Math.min(a.get("minuten").asInt(10), f.i("maxMinutes"));
                            rt.timeout(targetId, minutes, reason);
                            reply(d, text("🔇 **" + targetName + "** ist für " + duration(minutes) + " stumm. Grund: " + reason));
                            rt.modLog("Timeout", targetId, targetName, moderator, reason + " · " + duration(minutes));
                        }
                        default -> {
                            int count = warn(targetId, targetName, moderator, reason);
                            reply(d, text("⚠️ **" + targetName + "** wurde verwarnt (" + count + ". Verwarnung). Grund: " + reason));
                        }
                    }
                } catch (DiscordClient.DiscordException e) {
                    ephemeral(d, e.status() == 403 ? "Das darf der Bot nicht – seine Rolle muss über der des Mitglieds stehen."
                            : "Das hat nicht geklappt: Discord " + e.status());
                }
            }
            case "untimeout" -> {
                rt.timeout(targetId, 0, "aufgehoben");
                reply(d, text("🔊 Timeout von **" + targetName + "** aufgehoben."));
                rt.modLog("Timeout aufgehoben", targetId, targetName, moderator, "–");
            }
            case "warnings" -> {
                List<String> lines = rt.db.query("SELECT reason, moderator, created_at FROM discord_warnings WHERE user_id = ? ORDER BY id DESC LIMIT 15",
                        rs -> "<t:" + rs.getLong(3) / 1000 + ":d> · " + rs.getString(1) + " – *" + rs.getString(2) + "*", targetId);
                ObjectNode body = FeatureRuntime.embed("Verwarnungen von " + targetName,
                        lines.isEmpty() ? "Keine Verwarnungen." : String.join("\n", lines), 0xFAA61A);
                body.put("flags", EPHEMERAL);
                reply(d, body);
            }
            case "clearwarns" -> {
                int removed = rt.db.update("DELETE FROM discord_warnings WHERE user_id = ?", targetId);
                ephemeral(d, removed + " Verwarnung(en) von **" + targetName + "** gelöscht.");
                rt.modLog("Verwarnungen gelöscht", targetId, targetName, moderator, removed + " Stück");
            }
            case "purge" -> purge(d, a);
            case "slowmode" -> {
                int seconds = a.get("sekunden").asInt();
                rt.c().patch("/channels/" + d.path("channel_id").asText(), Json.object().put("rate_limit_per_user", seconds));
                reply(d, text(seconds == 0 ? "🐇 Slowmode aus." : "🐢 Slowmode: " + seconds + " Sekunden zwischen Nachrichten."));
            }
            case "lock", "unlock" -> {
                String channel = d.path("channel_id").asText();
                JsonNode info = rt.c().get("/channels/" + channel);
                long allow = 0;
                long deny = 0;
                for (JsonNode ow : info.path("permission_overwrites")) {
                    if (ow.path("id").asText().equals(rt.guild.get())) {
                        allow = Long.parseLong(ow.path("allow").asText("0"));
                        deny = Long.parseLong(ow.path("deny").asText("0"));
                    }
                }
                boolean lock = name.equals("lock");
                if (lock) {
                    deny |= FeatureRuntime.SEND;
                    allow &= ~FeatureRuntime.SEND;
                } else {
                    deny &= ~FeatureRuntime.SEND;
                }
                rt.c().put("/channels/" + channel + "/permissions/" + rt.guild.get(),
                        Json.object().put("type", 0).put("allow", String.valueOf(allow)).put("deny", String.valueOf(deny)));
                reply(d, text(lock ? "🔒 Kanal gesperrt – nur das Team kann schreiben." : "🔓 Kanal wieder offen."));
                rt.modLog(lock ? "Kanal gesperrt" : "Kanal entsperrt", me, moderator, moderator, "<#" + channel + ">");
            }
            case "rank" -> {
                long xp = rt.db.one("SELECT xp FROM discord_levels WHERE user_id = ?", rs -> rs.getLong(1), targetId).orElse(0L);
                long place = rt.db.one("SELECT COUNT(*) FROM discord_levels WHERE xp > ?", rs -> rs.getLong(1), xp).orElse(0L) + 1;
                int level = FeatureRuntime.level(xp);
                long into = FeatureRuntime.xpIntoLevel(xp);
                long need = FeatureRuntime.xpFor(level);
                int filled = (int) Math.round(10.0 * into / need);
                ObjectNode body = FeatureRuntime.embed(targetName, "**Level " + level + "** · Platz #" + place + "\n"
                        + "▰".repeat(filled) + "▱".repeat(10 - filled) + " " + into + " / " + need + " XP", 0x5865F2);
                ((ObjectNode) body.path("embeds").get(0)).putObject("thumbnail").put("url", FeatureRuntime.avatar(target));
                FeatureRuntime.field(body, "XP gesamt", String.valueOf(xp), true);
                reply(d, body);
            }
            case "leaderboard" -> {
                List<String> lines = new ArrayList<>();
                List<String[]> rows = rt.db.query("SELECT user_id, user_name, xp FROM discord_levels ORDER BY xp DESC LIMIT 10",
                        rs -> new String[] {rs.getString(1), rs.getString(2), String.valueOf(rs.getLong(3))});
                String[] medals = {"🥇", "🥈", "🥉"};
                for (int i = 0; i < rows.size(); i++) {
                    long xp = Long.parseLong(rows.get(i)[2]);
                    lines.add((i < 3 ? medals[i] : "`" + (i + 1) + ".`") + " **" + rows.get(i)[1] + "** – Level " + FeatureRuntime.level(xp) + " · " + xp + " XP");
                }
                reply(d, FeatureRuntime.embed("Rangliste – " + rt.bot.guildName(), lines.isEmpty() ? "Noch niemand hat XP gesammelt." : String.join("\n", lines), 0xFEE75C));
            }
            case "ping" -> {
                long sent = FeatureRuntime.snowflakeTime(d.path("id").asText());
                long ms = Math.max(1, System.currentTimeMillis() - sent);
                ephemeral(d, "🏓 Pong! " + ms + " ms");
            }
            case "serverinfo" -> {
                JsonNode g = rt.c().get("/guilds/" + rt.guild.get() + "?with_counts=true");
                int channels = rt.c().get("/guilds/" + rt.guild.get() + "/channels").size();
                ObjectNode body = FeatureRuntime.embed(g.path("name").asText(), g.path("description").asText(""), 0x5865F2);
                String icon = g.path("icon").asText("");
                if (!icon.isEmpty() && !icon.equals("null")) {
                    ((ObjectNode) body.path("embeds").get(0)).putObject("thumbnail").put("url", "https://cdn.discordapp.com/icons/" + rt.guild.get() + "/" + icon + ".png?size=256");
                }
                FeatureRuntime.field(body, "Mitglieder", g.path("approximate_member_count").asInt() + " (" + g.path("approximate_presence_count").asInt() + " online)", true);
                FeatureRuntime.field(body, "Kanäle", String.valueOf(channels), true);
                FeatureRuntime.field(body, "Rollen", String.valueOf(g.path("roles").size()), true);
                FeatureRuntime.field(body, "Boosts", g.path("premium_subscription_count").asInt() + " (Stufe " + g.path("premium_tier").asInt() + ")", true);
                FeatureRuntime.field(body, "Besitzer", "<@" + g.path("owner_id").asText() + ">", true);
                FeatureRuntime.field(body, "Gegründet", "<t:" + FeatureRuntime.snowflakeTime(rt.guild.get()) / 1000 + ":D>", true);
                reply(d, body);
            }
            case "userinfo" -> {
                JsonNode member = a.containsKey("nutzer") ? resolvedMember(d, targetId) : d.path("member");
                ObjectNode body = FeatureRuntime.embed(targetName, "<@" + targetId + ">", 0x5865F2);
                ((ObjectNode) body.path("embeds").get(0)).putObject("thumbnail").put("url", FeatureRuntime.avatar(target));
                FeatureRuntime.field(body, "Konto erstellt", "<t:" + FeatureRuntime.snowflakeTime(targetId) / 1000 + ":D>", true);
                String joined = member.path("joined_at").asText("");
                if (!joined.isEmpty()) FeatureRuntime.field(body, "Beigetreten", "<t:" + Instant.parse(joined).getEpochSecond() + ":D>", true);
                List<String> roles = FeatureRuntime.roles(member);
                FeatureRuntime.field(body, "Rollen (" + roles.size() + ")", roles.isEmpty() ? "–" : String.join(" ", roles.stream().map(r -> "<@&" + r + ">").toList()), false);
                reply(d, body);
            }
            case "avatar" -> {
                ObjectNode body = FeatureRuntime.embed("Profilbild von " + targetName, "", 0x5865F2);
                ((ObjectNode) body.path("embeds").get(0)).putObject("image").put("url", FeatureRuntime.avatar(target).replace("size=512", "size=1024"));
                reply(d, body);
            }
            case "poll" -> startPoll(d, a, f);
            case "giveaway" -> startGiveaway(d, a, f, moderator);
            case "remind" -> {
                int minutes = a.get("minuten").asInt();
                long due = System.currentTimeMillis() + minutes * 60_000L;
                long open = rt.db.one("SELECT COUNT(*) FROM discord_reminders WHERE user_id = ?", rs -> rs.getLong(1), me).orElse(0L);
                if (open >= 25) {
                    ephemeral(d, "Du hast schon 25 offene Erinnerungen.");
                    return true;
                }
                rt.db.insert("INSERT INTO discord_reminders (channel_id, user_id, text, due_at) VALUES (?, ?, ?, ?)",
                        d.path("channel_id").asText(), me, a.get("text").asText(), due);
                ephemeral(d, "⏰ Ich erinnere dich <t:" + due / 1000 + ":R>.");
            }
            case "say" -> {
                String channel = a.containsKey("kanal") ? a.get("kanal").asText() : d.path("channel_id").asText();
                rt.c().post("/channels/" + channel + "/messages", text(a.get("text").asText()));
                ephemeral(d, "Gesendet in <#" + channel + ">.");
            }
            case "coinflip" -> reply(d, text(ThreadLocalRandom.current().nextBoolean() ? "🪙 **Kopf**" : "🪙 **Zahl**"));
            case "roll" -> {
                int sides = a.containsKey("seiten") ? a.get("seiten").asInt() : 6;
                reply(d, text("🎲 " + (ThreadLocalRandom.current().nextInt(sides) + 1) + " (W" + sides + ")"));
            }
            case "8ball" -> reply(d, text("🎱 *" + FeatureRuntime.cut(a.get("frage").asText(), 200) + "*\n**" + EIGHT_BALL[ThreadLocalRandom.current().nextInt(EIGHT_BALL.length)] + "**"));
            case "choose" -> {
                List<String> options = split(a.get("optionen").asText());
                if (options.size() < 2) {
                    ephemeral(d, "Gib mindestens zwei Möglichkeiten an, mit Komma getrennt.");
                } else {
                    reply(d, text("🤔 Ich nehme: **" + options.get(ThreadLocalRandom.current().nextInt(options.size())) + "**"));
                }
            }
            case "status" -> {
                ObjectNode body = FeatureRuntime.embed(rt.bot.guildName() + " – Netzwerk", "", 0x3BA55D);
                FeatureRuntime.field(body, "Spieler online", String.valueOf(rt.network.players()), true);
                FeatureRuntime.field(body, "Server", rt.network.services() + " laufen", true);
                if (!f.s("address").isBlank()) FeatureRuntime.field(body, "Adresse", "`" + f.s("address") + "`", false);
                reply(d, body);
            }
            case "online" -> {
                Map<String, List<String>> byServer = rt.network.playersByServer();
                ObjectNode body = FeatureRuntime.embed("Online: " + rt.network.players(), byServer.isEmpty() ? "Gerade spielt niemand." : "", 0x3BA55D);
                byServer.entrySet().stream().limit(25).forEach(e -> FeatureRuntime.field(body, e.getKey() + " (" + e.getValue().size() + ")",
                        FeatureRuntime.cut(String.join(", ", e.getValue()), 1024), false));
                reply(d, body);
            }
            default -> {
                return false;
            }
        }
        return true;
    }

    private static String duration(int minutes) {
        if (minutes % 1440 == 0) return minutes / 1440 + (minutes == 1440 ? " Tag" : " Tage");
        if (minutes % 60 == 0) return minutes / 60 + (minutes == 60 ? " Stunde" : " Stunden");
        return minutes + " Minuten";
    }

    static List<String> split(String text) {
        List<String> out = new ArrayList<>();
        for (String part : text.split("[,;|]")) {
            String t = part.trim();
            if (!t.isEmpty()) out.add(FeatureRuntime.cut(t, 80));
        }
        return out;
    }

    /** Adds a warning; with enough of them the configured punishment follows. Returns the count. */
    int warn(String userId, String userName, String moderator, String reason) throws IOException {
        rt.db.insert("INSERT INTO discord_warnings (user_id, user_name, moderator, reason, created_at) VALUES (?, ?, ?, ?, ?)",
                userId, userName, moderator, reason, System.currentTimeMillis());
        int count = rt.db.one("SELECT COUNT(*) FROM discord_warnings WHERE user_id = ?", rs -> rs.getInt(1), userId).orElse(1);
        rt.modLog("Verwarnt (" + count + ".)", userId, userName, moderator, reason);
        FeatureRuntime.Feat f = rt.on("mod.warn");
        if (f != null && f.b("dm")) rt.dm(userId, "⚠️ Du wurdest auf **" + rt.bot.guildName() + "** verwarnt (" + count + ". Verwarnung). Grund: " + reason);
        int threshold = f == null ? 0 : f.i("threshold");
        if (threshold > 0 && count >= threshold && count % threshold == 0) {
            String why = count + " Verwarnungen";
            try {
                switch (f.s("punishment")) {
                    case "ban" -> rt.c().put("/guilds/" + rt.guild.get() + "/bans/" + userId, Json.object().put("delete_message_seconds", 0));
                    case "kick" -> rt.c().delete("/guilds/" + rt.guild.get() + "/members/" + userId);
                    default -> rt.timeout(userId, f.i("punishMinutes"), why);
                }
                rt.modLog("Automatische Strafe: " + f.s("punishment"), userId, userName, "Verwarnungen", why);
            } catch (IOException e) {
                rt.modLog("Automatische Strafe fehlgeschlagen", userId, userName, "Verwarnungen", e.getMessage());
            }
        }
        return count;
    }

    private void purge(JsonNode d, Map<String, JsonNode> a) throws IOException {
        respond(d, 5, Json.object().put("flags", EPHEMERAL));
        String channel = d.path("channel_id").asText();
        int amount = a.get("anzahl").asInt();
        String only = a.containsKey("nutzer") ? a.get("nutzer").asText() : null;
        JsonNode recent = rt.c().get("/channels/" + channel + "/messages?limit=100");
        long limit = System.currentTimeMillis() - 14L * 86_400_000L + 60_000;
        List<String> ids = new ArrayList<>();
        for (JsonNode m : recent) {
            if (ids.size() >= amount) break;
            if (FeatureRuntime.snowflakeTime(m.path("id").asText()) < limit) break;
            if (m.path("pinned").asBoolean(false)) continue;
            if (only != null && !only.equals(m.path("author").path("id").asText())) continue;
            ids.add(m.path("id").asText());
        }
        if (ids.size() == 1) {
            rt.c().delete("/channels/" + channel + "/messages/" + ids.get(0));
        } else if (ids.size() > 1) {
            ObjectNode body = Json.object();
            ArrayNode list = body.putArray("messages");
            ids.forEach(list::add);
            rt.c().post("/channels/" + channel + "/messages/bulk-delete", body);
        }
        rt.c().patch("/webhooks/" + d.path("application_id").asText() + "/" + d.path("token").asText() + "/messages/@original",
                Json.object().put("content", "🧹 " + ids.size() + " Nachricht(en) gelöscht."));
        rt.modLog("Nachrichten gelöscht", invoker(d), FeatureRuntime.name(d.path("member").path("user")),
                FeatureRuntime.name(d.path("member").path("user")), ids.size() + " in <#" + channel + ">");
    }

    /* ---------------------------------------------------------------- polls */

    private void startPoll(JsonNode d, Map<String, JsonNode> a, FeatureRuntime.Feat f) throws IOException {
        List<String> options = split(a.get("antworten").asText());
        if (options.size() < 2 || options.size() > 5) {
            ephemeral(d, "Gib 2 bis 5 Antworten an, mit Komma getrennt.");
            return;
        }
        int hours = Math.min(a.containsKey("stunden") ? a.get("stunden").asInt() : 24, f.i("maxHours"));
        long ends = System.currentTimeMillis() + hours * 3_600_000L;
        String question = FeatureRuntime.cut(a.get("frage").asText(), 200);
        String author = FeatureRuntime.name(d.path("member").path("user"));
        long id = rt.db.insert("INSERT INTO discord_polls (channel_id, question, options, author, ends_at) VALUES (?, ?, ?, ?, ?)",
                d.path("channel_id").asText(), question, Json.write(options), author, ends);
        ObjectNode body = pollMessage(id, question, options, Map.of(), author, ends, false);
        String message = rt.c().post("/channels/" + d.path("channel_id").asText() + "/messages", body).path("id").asText();
        rt.db.update("UPDATE discord_polls SET message_id = ? WHERE id = ?", message, id);
        ephemeral(d, "📊 Umfrage gestartet.");
    }

    static ObjectNode pollMessage(long id, String question, List<String> options, Map<String, Integer> votes, String author, long ends, boolean ended) {
        int[] counts = new int[options.size()];
        votes.values().forEach(v -> { if (v >= 0 && v < counts.length) counts[v]++; });
        int total = votes.size();
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < options.size(); i++) {
            int percent = total == 0 ? 0 : Math.round(100f * counts[i] / total);
            int filled = Math.round(percent / 10f);
            text.append("**").append(options.get(i)).append("**\n").append("▰".repeat(filled)).append("▱".repeat(10 - filled))
                    .append(' ').append(percent).append(" % (").append(counts[i]).append(")\n");
        }
        text.append('\n').append(total).append(total == 1 ? " Stimme" : " Stimmen").append(" · ")
                .append(ended ? "Beendet" : "endet <t:" + ends / 1000 + ":R>");
        ObjectNode body = FeatureRuntime.embed("📊 " + question, text.toString(), ended ? 0x747F8D : 0x5865F2);
        ((ObjectNode) body.path("embeds").get(0)).putObject("footer").put("text", "Umfrage von " + author);
        List<ObjectNode> buttons = new ArrayList<>();
        for (int i = 0; i < options.size(); i++) {
            ObjectNode b = BotMessages.button(FeatureRuntime.cut(options.get(i), 80), "", "secondary", "nx:pv:" + id + ":" + i);
            if (ended) b.put("disabled", true);
            buttons.add(b);
        }
        body.set("components", BotMessages.rows(buttons));
        return body;
    }

    private void vote(JsonNode d, long id, int option) throws IOException {
        var poll = rt.db.one("SELECT question, options, votes, author, ends_at, ended FROM discord_polls WHERE id = ?", rs -> new Object[] {
                rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getLong(5), rs.getInt(6)}, id);
        if (poll.isEmpty() || (int) poll.get()[5] == 1) {
            ephemeral(d, "Diese Umfrage ist vorbei.");
            return;
        }
        Object[] p = poll.get();
        List<String> options = Json.read((String) p[1], new TypeReference<List<String>>() { });
        Map<String, Integer> votes = new LinkedHashMap<>(Json.read((String) p[2], new TypeReference<Map<String, Integer>>() { }));
        String me = invoker(d);
        if (Integer.valueOf(option).equals(votes.get(me))) votes.remove(me);
        else votes.put(me, option);
        rt.db.update("UPDATE discord_polls SET votes = ? WHERE id = ?", Json.write(votes), id);
        respond(d, 7, pollMessage(id, (String) p[0], options, votes, (String) p[3], (long) p[4], false));
    }

    /* ---------------------------------------------------------------- giveaways */

    private void startGiveaway(JsonNode d, Map<String, JsonNode> a, FeatureRuntime.Feat f, String host) throws IOException {
        int minutes = a.get("minuten").asInt();
        int winners = a.containsKey("gewinner") ? a.get("gewinner").asInt() : 1;
        long ends = System.currentTimeMillis() + minutes * 60_000L;
        String prize = FeatureRuntime.cut(a.get("preis").asText(), 200);
        long id = rt.db.insert("INSERT INTO discord_giveaways (channel_id, prize, winners, host, role_id, ends_at) VALUES (?, ?, ?, ?, ?, ?)",
                d.path("channel_id").asText(), prize, winners, host, f.s("role"), ends);
        ObjectNode body = giveawayMessage(id, prize, winners, host, f.s("role"), ends, 0, null);
        String message = rt.c().post("/channels/" + d.path("channel_id").asText() + "/messages", body).path("id").asText();
        rt.db.update("UPDATE discord_giveaways SET message_id = ? WHERE id = ?", message, id);
        ephemeral(d, "🎉 Gewinnspiel gestartet.");
    }

    static ObjectNode giveawayMessage(long id, String prize, int winners, String host, String role, long ends, int entrants, List<String> won) {
        boolean ended = won != null;
        StringBuilder text = new StringBuilder();
        if (ended) {
            text.append(won.isEmpty() ? "Niemand hat teilgenommen." : "Gewonnen: " + String.join(", ", won.stream().map(w -> "<@" + w + ">").toList()));
        } else {
            text.append("Klick auf den Button, um mitzumachen!\nEndet <t:").append(ends / 1000).append(":R>");
            if (!role.isBlank()) text.append("\nNur mit <@&").append(role).append(">");
        }
        text.append("\n\n").append(winners).append(winners == 1 ? " Gewinner" : " Gewinner").append(" · von ").append(host);
        ObjectNode body = FeatureRuntime.embed("🎉 " + prize, text.toString(), ended ? 0x747F8D : 0xF47FFF);
        ObjectNode button = BotMessages.button("Teilnehmen (" + entrants + ")", "🎉", "primary", "nx:gj:" + id);
        if (ended) button.put("disabled", true);
        body.set("components", BotMessages.rows(List.of(button)));
        return body;
    }

    private void joinGiveaway(JsonNode d, long id) throws IOException {
        var row = rt.db.one("SELECT channel_id, message_id, prize, winners, host, role_id, entrants, ends_at, ended FROM discord_giveaways WHERE id = ?",
                rs -> new Object[] {rs.getString(1), rs.getString(2), rs.getString(3), rs.getInt(4), rs.getString(5), rs.getString(6),
                        rs.getString(7), rs.getLong(8), rs.getInt(9)}, id);
        if (row.isEmpty() || (int) row.get()[8] == 1) {
            ephemeral(d, "Dieses Gewinnspiel ist vorbei.");
            return;
        }
        Object[] g = row.get();
        String role = (String) g[5];
        if (!role.isBlank() && !FeatureRuntime.roles(d.path("member")).contains(role)) {
            ephemeral(d, "Mitmachen geht nur mit der Rolle <@&" + role + ">.");
            return;
        }
        Set<String> entrants = new LinkedHashSet<>(Json.read((String) g[6], new TypeReference<List<String>>() { }));
        String me = invoker(d);
        boolean joined = entrants.add(me);
        if (!joined) entrants.remove(me);
        rt.db.update("UPDATE discord_giveaways SET entrants = ? WHERE id = ?", Json.write(new ArrayList<>(entrants)), id);
        ephemeral(d, joined ? "🎉 Du bist dabei! Viel Glück." : "Du machst nicht mehr mit.");
        rt.c().patch("/channels/" + g[0] + "/messages/" + g[1],
                giveawayMessage(id, (String) g[2], (int) g[3], (String) g[4], role, (long) g[7], entrants.size(), null));
    }

    /* ---------------------------------------------------------------- buttons */

    /** True if the button was one of these features'. */
    boolean onComponent(JsonNode d, String[] parts) throws IOException {
        switch (parts[1]) {
            case "pv" -> vote(d, Long.parseLong(parts[2]), Integer.parseInt(parts[3]));
            case "gj" -> joinGiveaway(d, Long.parseLong(parts[2]));
            case "vf" -> {
                FeatureRuntime.Feat f = rt.on("members.verify");
                if (f == null || f.s("role").isBlank()) {
                    ephemeral(d, "Die Freischaltung ist gerade aus.");
                } else if (FeatureRuntime.roles(d.path("member")).contains(f.s("role"))) {
                    ephemeral(d, "Du bist schon freigeschaltet.");
                } else {
                    try {
                        rt.c().put("/guilds/" + rt.guild.get() + "/members/" + invoker(d) + "/roles/" + f.s("role"));
                        ephemeral(d, "✅ Freigeschaltet – viel Spaß!");
                    } catch (DiscordClient.DiscordException e) {
                        ephemeral(d, "Das hat nicht geklappt – sag bitte dem Team Bescheid.");
                    }
                }
            }
            default -> {
                return false;
            }
        }
        return true;
    }

    /** Sends the verification message (Discord → Funktionen → Verifizierung → Senden). */
    String publishVerify() throws IOException {
        FeatureRuntime.Feat f = rt.on("members.verify");
        if (f == null) throw new IOException("Erst die Verifizierung einschalten und speichern");
        ObjectNode body = BotMessages.render(f.msg("message"), Map.of("server", rt.bot.guildName()));
        body.set("components", BotMessages.rows(List.of(BotMessages.button(f.s("button").isBlank() ? "Freischalten" : f.s("button"), "✅", "success", "nx:vf"))));
        String old = rt.state("verify.message");
        String channel = f.s("channel");
        if (old != null && old.startsWith(channel + ":")) {
            try {
                rt.c().patch("/channels/" + channel + "/messages/" + old.substring(channel.length() + 1), body);
                return old.substring(channel.length() + 1);
            } catch (DiscordClient.DiscordException e) {
                if (e.status() != 404) throw e;
            }
        }
        String id = rt.c().post("/channels/" + channel + "/messages", body).path("id").asText();
        rt.state("verify.message", channel + ":" + id);
        return id;
    }

    /* ---------------------------------------------------------------- timers */

    /** Every 30 seconds: due reminders, finished giveaways and polls. */
    void tick() throws IOException {
        long now = System.currentTimeMillis();
        List<Object[]> reminders = rt.db.query("SELECT id, channel_id, user_id, text FROM discord_reminders WHERE due_at <= ? LIMIT 50",
                rs -> new Object[] {rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4)}, now);
        for (Object[] r : reminders) {
            rt.db.update("DELETE FROM discord_reminders WHERE id = ?", r[0]);
            ObjectNode body = Json.object().put("content", "⏰ <@" + r[2] + "> Erinnerung: " + FeatureRuntime.cut((String) r[3], 1900));
            BotMessages.allowMentions(body, List.of((String) r[2]), List.of());
            rt.send((String) r[1], body);
        }
        List<Object[]> giveaways = rt.db.query("SELECT id, channel_id, message_id, prize, winners, host, role_id, entrants, ends_at FROM discord_giveaways "
                + "WHERE ended = 0 AND ends_at <= ?", rs -> new Object[] {rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4),
                rs.getInt(5), rs.getString(6), rs.getString(7), rs.getString(8), rs.getLong(9)}, now);
        for (Object[] g : giveaways) {
            List<String> entrants = new ArrayList<>(Json.read((String) g[7], new TypeReference<List<String>>() { }));
            Collections.shuffle(entrants);
            List<String> won = entrants.subList(0, Math.min((int) g[4], entrants.size()));
            rt.db.update("UPDATE discord_giveaways SET ended = 1, result = ? WHERE id = ?", Json.write(won), g[0]);
            try {
                rt.c().patch("/channels/" + g[1] + "/messages/" + g[2],
                        giveawayMessage((long) g[0], (String) g[3], (int) g[4], (String) g[5], (String) g[6], (long) g[8], entrants.size(), won));
            } catch (IOException ignored) {
                // message deleted
            }
            if (!won.isEmpty()) {
                ObjectNode body = Json.object().put("content", "🎉 Glückwunsch " + String.join(", ", won.stream().map(w -> "<@" + w + ">").toList())
                        + " – gewonnen: **" + g[3] + "**!");
                BotMessages.allowMentions(body, won, List.of());
                rt.send((String) g[1], body);
            }
        }
        List<Object[]> polls = rt.db.query("SELECT id, channel_id, message_id, question, options, votes, author, ends_at FROM discord_polls "
                + "WHERE ended = 0 AND ends_at <= ?", rs -> new Object[] {rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4),
                rs.getString(5), rs.getString(6), rs.getString(7), rs.getLong(8)}, now);
        for (Object[] p : polls) {
            rt.db.update("UPDATE discord_polls SET ended = 1 WHERE id = ?", p[0]);
            try {
                rt.c().patch("/channels/" + p[1] + "/messages/" + p[2], pollMessage((long) p[0], (String) p[3],
                        Json.read((String) p[4], new TypeReference<List<String>>() { }),
                        Json.read((String) p[5], new TypeReference<Map<String, Integer>>() { }), (String) p[6], (long) p[7], true));
            } catch (IOException ignored) {
                // message deleted
            }
        }
    }
}
