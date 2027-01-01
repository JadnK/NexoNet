package de.jadenk.nexonet.node.web;

import com.fasterxml.jackson.databind.JsonNode;
import de.jadenk.nexonet.node.HeadServices;
import de.jadenk.nexonet.node.auth.AccessContext;
import de.jadenk.nexonet.node.auth.Permission;
import de.jadenk.nexonet.node.util.Json;
import de.jadenk.nexonet.node.discord.DiscordService;
import io.javalin.Javalin;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** The Discord page: bot token, server, status channel, rank ↔ role pairs and linked players. */
final class DiscordRoutes {
    private final HeadServices s;
    private final DiscordService discord;

    DiscordRoutes(HeadServices s) {
        this.s = s;
        this.discord = new DiscordService(s);
    }

    void start() {
        s.services().setDiscord(discord::verify, discord::active);
        discord.start();
    }

    void stop() {
        discord.stop();
    }

    void register(Javalin app) {
        app.get("/api/discord", ctx -> {
            Api.access(ctx).require(Permission.DISCORD_MANAGE);
            ctx.json(discord.status());
        });

        app.put("/api/discord", ctx -> {
            AccessContext access = Api.access(ctx);
            access.require(Permission.DISCORD_MANAGE);
            JsonNode b = Api.body(ctx);
            List<DiscordService.Mapping> mappings = new ArrayList<>();
            for (JsonNode m : b.path("mappings")) {
                DiscordService.Direction direction;
                try {
                    direction = DiscordService.Direction.valueOf(m.path("direction").asText("TO_DISCORD").toUpperCase(Locale.ROOT));
                } catch (IllegalArgumentException e) {
                    throw new IllegalArgumentException("Unbekannte Richtung: " + m.path("direction").asText());
                }
                mappings.add(new DiscordService.Mapping(m.path("group").asText(), m.path("role").asText(), direction));
            }
            boolean newToken = !b.path("token").asText("").isBlank();
            discord.configure(new DiscordService.Settings(b.path("token").asText(""), b.path("guild").asText(""),
                    b.path("statusChannel").asText(""), b.path("enabled").asBoolean(false), mappings));
            s.audit().log(access, "discord.settings", b.path("guild").asText(""),
                    (b.path("enabled").asBoolean(false) ? "aktiv" : "aus") + (newToken ? ", neuer Bot-Token" : "")
                            + ", " + mappings.size() + " Rollen-Zuordnungen");
            ctx.json(discord.status());
        });

        app.delete("/api/discord/token", ctx -> {
            AccessContext access = Api.access(ctx);
            access.require(Permission.DISCORD_MANAGE);
            discord.removeToken();
            s.audit().log(access, "discord.token.remove", "discord");
            ctx.json(discord.status());
        });

        app.get("/api/discord/roles", ctx -> {
            Api.access(ctx).require(Permission.DISCORD_MANAGE);
            ctx.json(discord.roles());
        });

        app.get("/api/discord/channels", ctx -> {
            Api.access(ctx).require(Permission.DISCORD_MANAGE);
            ctx.json(discord.channels());
        });

        app.get("/api/discord/links", ctx -> {
            Api.access(ctx).require(Permission.DISCORD_MANAGE);
            ctx.json(discord.links());
        });

        /* ---------------- bot features: welcome, tickets, role menus, commands, messages */

        app.get("/api/discord/bot", ctx -> {
            Api.access(ctx).require(Permission.DISCORD_MANAGE);
            ctx.json(discord.botConfig());
        });

        app.put("/api/discord/bot", ctx -> {
            AccessContext access = Api.access(ctx);
            access.require(Permission.DISCORD_MANAGE);
            de.jadenk.nexonet.node.discord.BotConfig config =
                    Json.read(ctx.body(), de.jadenk.nexonet.node.discord.BotConfig.class);
            var saved = discord.saveBotConfig(config);
            s.audit().log(access, "discord.bot", null, "Willkommen " + (saved.welcome.enabled ? "an" : "aus")
                    + ", Tickets " + (saved.tickets.enabled ? "an" : "aus") + ", " + saved.roleMenus.size() + " Rollen-Menüs, "
                    + saved.commands.size() + " Befehle, " + saved.messages.size() + " Nachrichten");
            ctx.json(saved);
        });

        app.post("/api/discord/bot/publish", ctx -> {
            AccessContext access = Api.access(ctx);
            access.require(Permission.DISCORD_MANAGE);
            JsonNode b = Api.body(ctx);
            String kind = b.path("kind").asText();
            String id = b.path("id").asText("");
            String messageId = discord.publish(kind, id);
            s.audit().log(access, "discord.publish", kind + (id.isEmpty() ? "" : ":" + id), null);
            ctx.json(Map.of("messageId", messageId, "config", discord.botConfig()));
        });

        app.post("/api/discord/bot/test", ctx -> {
            Api.access(ctx).require(Permission.DISCORD_MANAGE);
            discord.testWelcome(Api.body(ctx).path("kind").asText("welcome"));
            ctx.json(Map.of("ok", true));
        });

        app.get("/api/discord/features", ctx -> {
            Api.access(ctx).require(Permission.DISCORD_MANAGE);
            ctx.json(discord.featureCatalog());
        });

        app.get("/api/discord/tickets", ctx -> {
            Api.access(ctx).require(Permission.DISCORD_MANAGE);
            ctx.json(discord.tickets(200));
        });

        app.get("/api/discord/tickets/{id}/transcript", ctx -> {
            Api.access(ctx).require(Permission.DISCORD_MANAGE);
            long id;
            try {
                id = Long.parseLong(ctx.pathParam("id"));
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("Ungültige Ticket-Nummer");
            }
            String text = discord.ticketTranscript(id).orElseThrow(() -> new IllegalArgumentException("Kein Verlauf gespeichert"));
            ctx.header("Content-Disposition", "inline; filename=\"ticket-" + id + ".txt\"");
            ctx.contentType("text/plain; charset=utf-8");
            ctx.result(text);
        });

        app.delete("/api/discord/links/{uuid}", ctx -> {
            AccessContext access = Api.access(ctx);
            access.require(Permission.DISCORD_MANAGE);
            String uuid = ctx.pathParam("uuid").toLowerCase(Locale.ROOT);
            var link = discord.linkByUuid(uuid).orElseThrow(() -> new IllegalArgumentException("Keine Verknüpfung"));
            discord.unlink(uuid);
            s.audit().log(access, "discord.unlink", link.name(), "Discord " + link.discordName());
            ctx.json(Map.of("ok", true));
        });
    }
}
