package de.jadenk.nexonet.node.web;

import com.fasterxml.jackson.databind.JsonNode;
import de.jadenk.nexonet.node.HeadServices;
import de.jadenk.nexonet.node.auth.AccessContext;
import de.jadenk.nexonet.node.auth.Permission;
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
