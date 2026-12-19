package de.jadenk.nexonet.node.web;

import de.jadenk.nexonet.node.HeadServices;
import de.jadenk.nexonet.node.auth.AccessContext;
import de.jadenk.nexonet.node.auth.Permission;
import de.jadenk.nexonet.node.moderation.PunishmentService;
import de.jadenk.nexonet.node.moderation.PunishmentService.Punishment;
import de.jadenk.nexonet.node.notify.Notifier;
import io.javalin.Javalin;
import io.javalin.http.BadRequestResponse;
import io.javalin.http.ForbiddenResponse;
import java.util.Map;

/** Bans and mutes, and the Discord test message. */
final class PunishmentRoutes {

    private final HeadServices s;

    PunishmentRoutes(HeadServices services) {
        this.s = services;
    }

    void register(Javalin app) {
        app.get("/api/punishments", ctx -> {
            AccessContext access = Api.access(ctx);
            if (!access.can(Permission.PLAYERS_PUNISH) && !access.canAny(Permission.SERVICES_VIEW)) {
                throw new ForbiddenResponse("Keine Berechtigung");
            }
            String uuid = ctx.queryParam("uuid");
            ctx.json(uuid == null || uuid.isBlank() ? s.punishments().active() : valid(() -> s.punishments().history(uuid)));
        });

        app.post("/api/punishments", ctx -> {
            AccessContext access = Api.access(ctx);
            access.require(Permission.PLAYERS_PUNISH);
            var body = Api.body(ctx);
            String kind = body.path("kind").asText();
            Punishment p = valid(() -> s.punishments().create(kind, body.path("uuid").asText(), body.path("name").asText(),
                    body.path("reason").asText(), duration(body.path("duration")), access.username()));
            s.audit().log(access, "player." + kind, p.name(), p.reason() + " · " + until(p));
            s.notifier().send(Notifier.Kind.PUNISH, p.name() + (kind.equals("ban") ? " wurde gebannt" : " wurde gemutet"),
                    "Grund: " + p.reason() + "\n" + until(p) + " · von " + access.username());
            ctx.json(p);
        });

        app.post("/api/punishments/{id}/revoke", ctx -> {
            AccessContext access = Api.access(ctx);
            access.require(Permission.PLAYERS_PUNISH);
            long id = Long.parseLong(ctx.pathParam("id").replaceAll("[^0-9]", "0"));
            Punishment p = valid(() -> s.punishments().revoke(id, access.username()));
            s.audit().log(access, "player.un" + p.kind(), p.name());
            s.notifier().send(Notifier.Kind.PUNISH, p.name() + (p.kind().equals("ban") ? " ist entbannt" : " ist entmutet"),
                    "Aufgehoben von " + access.username());
            ctx.json(Api.ok());
        });

        app.post("/api/punishments/revoke-active", ctx -> {
            AccessContext access = Api.access(ctx);
            access.require(Permission.PLAYERS_PUNISH);
            var body = Api.body(ctx);
            var lifted = valid(() -> s.punishments().revokeActive(body.path("uuid").asText(), body.path("kind").asText(), access.username()));
            lifted.ifPresent(p -> s.audit().log(access, "player.un" + p.kind(), p.name()));
            ctx.json(Map.of("lifted", lifted.isPresent()));
        });

        app.post("/api/settings/notify/test", ctx -> {
            AccessContext access = Api.access(ctx);
            access.require(Permission.SETTINGS_MANAGE);
            String error = s.notifier().test();
            if (error != null) {
                throw new BadRequestResponse(error);
            }
            ctx.json(Map.of("ok", true));
        });
    }

    private static String until(Punishment p) {
        if (p.expiresAt() == null) {
            return "dauerhaft";
        }
        long seconds = Math.round((p.expiresAt() - p.createdAt()) / 1000.0);
        return "für " + PunishmentService.describe(seconds);
    }

    /** Seconds as number, or text like "1d 12h". */
    private static long duration(com.fasterxml.jackson.databind.JsonNode node) {
        if (node.isMissingNode() || node.isNull()) {
            return 0;
        }
        if (node.isNumber()) {
            return node.asLong();
        }
        return valid(() -> PunishmentService.parseDuration(node.asText()));
    }

    private static <T> T valid(java.util.function.Supplier<T> action) {
        try {
            return action.get();
        } catch (IllegalArgumentException e) {
            throw new BadRequestResponse(e.getMessage());
        }
    }
}
