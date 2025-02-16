package de.jadenk.nexonet.node.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.jadenk.nexonet.node.auth.AccessContext;
import de.jadenk.nexonet.node.config.NodeConfig;
import de.jadenk.nexonet.node.util.Json;
import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.UnauthorizedResponse;

/** Small helpers shared by all route classes. */
final class Api {

    static final String ACCESS = "nexonet.access";

    private Api() {
    }

    static AccessContext access(Context ctx) {
        AccessContext access = ctx.attribute(ACCESS);
        if (access == null) {
            throw new UnauthorizedResponse("Nicht angemeldet");
        }
        return access;
    }

    static JsonNode body(Context ctx) {
        String raw = ctx.body();
        if (raw == null || raw.isBlank()) {
            return Json.object();
        }
        try {
            return Json.tree(raw);
        } catch (RuntimeException e) {
            throw new BadRequestResponse("Ungültiges JSON");
        }
    }

    static <T> T body(Context ctx, Class<T> type) {
        try {
            return Json.read(ctx.body(), type);
        } catch (RuntimeException e) {
            throw new BadRequestResponse("Ungültige Daten: " + e.getMessage());
        }
    }

    static String required(JsonNode body, String field) {
        JsonNode value = body.get(field);
        if (value == null || value.isNull() || value.asText().isBlank()) {
            throw new BadRequestResponse("Feld fehlt: " + field);
        }
        return value.asText();
    }

    static String query(Context ctx, String name) {
        String value = ctx.queryParam(name);
        if (value == null) {
            throw new BadRequestResponse("Parameter fehlt: " + name);
        }
        return value;
    }

    static int intQuery(Context ctx, String name, int fallback) {
        String value = ctx.queryParam(name);
        if (value == null || value.isBlank()) {
            return fallback;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            throw new BadRequestResponse("Ungültige Zahl: " + name);
        }
    }

    static ObjectNode ok() {
        return Json.object().put("ok", true);
    }

    static String ip(Context ctx, NodeConfig config) {
        if (config.web.trustForwardedHeaders) {
            String forwarded = ctx.header("X-Forwarded-For");
            if (forwarded != null && !forwarded.isBlank()) {
                return forwarded.split(",")[0].trim();
            }
            String real = ctx.header("X-Real-IP");
            if (real != null && !real.isBlank()) {
                return real.trim();
            }
        }
        return ctx.req().getRemoteAddr();
    }
}
