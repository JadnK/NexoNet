package de.jadenk.nexonet.node.web;

import com.fasterxml.jackson.databind.JsonNode;
import de.jadenk.nexonet.node.HeadServices;
import de.jadenk.nexonet.node.auth.AccessContext;
import de.jadenk.nexonet.node.auth.Permission;
import de.jadenk.nexonet.node.auth.PermissionSet;
import de.jadenk.nexonet.node.auth.UserService;
import de.jadenk.nexonet.node.util.Ids;
import io.javalin.Javalin;
import io.javalin.http.BadRequestResponse;
import io.javalin.http.ForbiddenResponse;
import io.javalin.http.NotFoundResponse;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Users and roles. Every change goes through an escalation check: nobody can create, assign or
 * edit a role that grants more than they hold themselves, and nobody can touch an account that
 * has more rights than they do.
 */
final class UserRoutes {

    private static final Logger LOG = LoggerFactory.getLogger(UserRoutes.class);
    private static final long INVITATION_TTL_MS = 24 * 60 * 60_000L;
    private final HeadServices s;
    private final Object[] invitationLocks = new Object[64];

    UserRoutes(HeadServices services) {
        this.s = services;
        Arrays.setAll(invitationLocks, ignored -> new Object());
    }

    private boolean deliverInvitation(UserService.User user, String token) {
        try {
            s.mail().invitation(user, token);
            return true;
        } catch (jakarta.mail.MessagingException | IllegalArgumentException e) {
            LOG.warn("Einladungs-E-Mail für Benutzer {} konnte nicht versendet werden: {}", user.username(), e.getMessage());
            return false;
        }
    }

    private List<Long> roleIds(JsonNode body) {
        List<Long> ids = new ArrayList<>();
        body.path("roleIds").forEach(n -> ids.add(n.asLong()));
        return ids;
    }

    private List<String> access(JsonNode body) {
        List<String> access = new ArrayList<>();
        body.path("access").forEach(n -> access.add(n.asText()));
        try {
            return UserService.cleanAccess(access);
        } catch (IllegalArgumentException e) {
            throw new BadRequestResponse(e.getMessage());
        }
    }

    private void requireCoversLimit(AccessContext access, List<String> limit) {
        if (!access.permissions().coversLimit(limit)) {
            throw new ForbiddenResponse("Du bist selbst auf bestimmte Tasks beschränkt und kannst nur Zugriff innerhalb davon vergeben");
        }
    }

    private List<String> grantsOf(List<Long> roleIds) {
        List<String> grants = new ArrayList<>();
        for (Long id : roleIds) {
            UserService.Role role = s.users().findRole(id).orElseThrow(() -> new BadRequestResponse("Rolle " + id + " existiert nicht"));
            grants.addAll(role.permissions());
        }
        return grants;
    }

    private void requireCovers(AccessContext access, List<String> grants, String what) {
        requireCovers(access, grants, List.of(), what);
    }

    /** For users: their access limit narrows what the roles give, so it counts in the check. */
    private void requireCovers(AccessContext access, List<String> grants, List<String> limit, String what) {
        if (!access.permissions().coversAll(grants, limit)) {
            throw new ForbiddenResponse(what + " würde Rechte vergeben, die du selbst nicht hast");
        }
    }

    private UserService.User user(long id) {
        return s.users().findUser(id).orElseThrow(() -> new NotFoundResponse("Benutzer nicht gefunden"));
    }

    private void requireCanManage(AccessContext access, UserService.User target) {
        access.require(Permission.USERS_MANAGE);
        if (!access.permissions().coversAll(target.grants(), target.access()) || !access.permissions().coversLimit(target.access())) {
            throw new ForbiddenResponse("Dieser Benutzer hat mehr Rechte als du");
        }
    }

    private boolean wouldRemoveLastAdmin(UserService.User target, List<String> newGrants, List<String> newAccess,
                                         boolean disable) {
        boolean isAdmin = !target.disabled() && PermissionSet.of(target.grants(), target.access()).isAdmin();
        if (!isAdmin) {
            return false;
        }
        boolean staysAdmin = !disable && PermissionSet.of(newGrants, newAccess).isAdmin();
        return !staysAdmin && s.users().activeAdminCount() <= 1;
    }

    void register(Javalin app) {
        app.get("/api/permissions", ctx -> {
            Api.access(ctx);
            ctx.json(Arrays.stream(Permission.values()).map(p -> Map.of("key", p.key(), "scope", p.scope().name(),
                    "group", p.group(), "description", p.description())).toList());
        });

        app.get("/api/users", ctx -> {
            Api.access(ctx).require(Permission.USERS_MANAGE);
            ctx.json(s.users().listUsers());
        });

        app.post("/api/users", ctx -> {
            AccessContext access = Api.access(ctx);
            access.require(Permission.USERS_MANAGE);
            JsonNode body = Api.body(ctx);
            List<Long> roles = roleIds(body);
            List<String> limit = access(body);
            requireCoversLimit(access, limit);
            requireCovers(access, grantsOf(roles), limit, "Diese Rollenzuweisung");
            String email = UserService.validateEmail(body.path("email").asText(""), true);
            String username = Api.required(body, "username").trim();
            String password = body.path("password").asText("");
            boolean invite = password.isEmpty();
            if (invite && !s.mail().resetAvailable())
                throw new BadRequestResponse("Für Einladungen E-Mail und die öffentliche HTTPS-Panel-Adresse einrichten oder ein Passwort festlegen");
            String token = invite ? Ids.token(32) : null;
            UserService.User user = invite
                    ? s.users().createInvitedUser(username, email, roles, limit, token, System.currentTimeMillis() + INVITATION_TTL_MS)
                    : s.users().createUser(username, password, email, roles, limit);
            s.audit().log(access, "user.create", user.username(), limit.isEmpty() ? null : "Zugriff: " + String.join(", ", limit));
            if (invite && !deliverInvitation(user, token)) {
                ctx.status(502).json(Map.of("error", "Konto wurde angelegt, aber die Einladungs-E-Mail konnte nicht versendet werden. "
                        + "SMTP-Einstellungen prüfen und den Passwort-Link bei diesem Benutzer erneut senden.", "userCreated", true));
                return;
            }
            ctx.status(201).json(user);
        });

        app.post("/api/users/{id}/invitation", ctx -> {
            AccessContext access = Api.access(ctx);
            long id = Long.parseLong(ctx.pathParam("id"));
            synchronized (invitationLocks[Math.floorMod(id, invitationLocks.length)]) {
                UserService.User target = user(id);
                requireCanManage(access, target);
                if (target.disabled()) throw new BadRequestResponse("Deaktivierte Konten können keine Einladung erhalten");
                UserService.validateEmail(target.email(), true);
                if (!s.mail().resetAvailable()) throw new BadRequestResponse("E-Mail-Dienst und öffentliche HTTPS-Panel-Adresse müssen eingerichtet sein");
                String token = Ids.token(32);
                var previous = s.users().replacePasswordReset(target.id(), target.email(), token, System.currentTimeMillis() + INVITATION_TTL_MS);
                s.audit().log(access, "user.invitation", target.username());
                if (!deliverInvitation(target, token)) {
                    s.users().restorePasswordReset(target.id(), token, previous);
                    ctx.status(502).json(Map.of("error", "E-Mail konnte nicht versendet werden. SMTP-Einstellungen prüfen und erneut versuchen."));
                    return;
                }
                ctx.json(Api.ok());
            }
        });

        app.put("/api/users/{id}", ctx -> {
            AccessContext access = Api.access(ctx);
            UserService.User target = user(Long.parseLong(ctx.pathParam("id")));
            requireCanManage(access, target);
            JsonNode body = Api.body(ctx);
            List<Long> roles = body.has("roleIds") ? roleIds(body) : target.roles().stream().map(UserService.Role::id).toList();
            boolean disabled = body.has("disabled") ? body.path("disabled").asBoolean() : target.disabled();
            List<String> newGrants = grantsOf(roles);
            List<String> limit = body.has("access") ? access(body) : target.access();
            requireCoversLimit(access, limit);
            requireCovers(access, newGrants, limit, "Diese Rollenzuweisung");
            if (target.id() == access.userId() && !limit.equals(target.access()) && access.permissions().limited()) {
                throw new BadRequestResponse("Deinen eigenen Zugriff kann nur jemand ohne Beschränkung ändern");
            }

            if (target.id() == access.userId() && disabled) {
                throw new BadRequestResponse("Du kannst dich nicht selbst deaktivieren");
            }
            if (wouldRemoveLastAdmin(target, newGrants, limit, disabled)) {
                throw new BadRequestResponse("Das ist der letzte aktive Administrator");
            }
            if (body.has("email") && !body.path("email").asText("").trim().equals(target.email())) {
                s.users().setEmail(target.id(), body.path("email").asText(""));
            }
            s.users().setRoles(target.id(), roles);
            if (!limit.equals(target.access())) {
                s.users().setAccess(target.id(), limit);
                s.sessions().revokeAll(target.id());
            }
            if (disabled != target.disabled()) {
                s.users().setDisabled(target.id(), disabled);
                if (disabled) {
                    s.sessions().revokeAll(target.id());
                }
            }
            s.audit().log(access, "user.update", target.username(), "Rollen: " + roles
                    + (limit.isEmpty() ? "" : ", Zugriff: " + String.join(", ", limit)) + (disabled ? ", deaktiviert" : ""));
            ctx.json(user(target.id()));
        });

        app.post("/api/users/{id}/password", ctx -> {
            AccessContext access = Api.access(ctx);
            UserService.User target = user(Long.parseLong(ctx.pathParam("id")));
            requireCanManage(access, target);
            s.users().setPassword(target.id(), Api.required(Api.body(ctx), "password"));
            s.sessions().revokeAll(target.id());
            s.audit().log(access, "user.password", target.username());
            ctx.json(Api.ok());
        });

        app.post("/api/users/{id}/reset-2fa", ctx -> {
            AccessContext access = Api.access(ctx);
            UserService.User target = user(Long.parseLong(ctx.pathParam("id")));
            requireCanManage(access, target);
            s.users().setTotp(target.id(), null, false);
            s.audit().log(access, "user.2fa.reset", target.username());
            ctx.json(Api.ok());
        });

        app.post("/api/users/{id}/logout", ctx -> {
            AccessContext access = Api.access(ctx);
            UserService.User target = user(Long.parseLong(ctx.pathParam("id")));
            requireCanManage(access, target);
            s.sessions().revokeAll(target.id());
            s.audit().log(access, "user.logout", target.username());
            ctx.json(Api.ok());
        });

        app.delete("/api/users/{id}", ctx -> {
            AccessContext access = Api.access(ctx);
            UserService.User target = user(Long.parseLong(ctx.pathParam("id")));
            requireCanManage(access, target);
            if (target.id() == access.userId()) {
                throw new BadRequestResponse("Du kannst dich nicht selbst löschen");
            }
            if (wouldRemoveLastAdmin(target, List.of(), List.of(), true)) {
                throw new BadRequestResponse("Das ist der letzte aktive Administrator");
            }
            s.users().deleteUser(target.id());
            s.audit().log(access, "user.delete", target.username());
            ctx.json(Api.ok());
        });

        /* ---------------------------------------------------------------- roles */

        app.get("/api/roles", ctx -> {
            AccessContext access = Api.access(ctx);
            if (!access.can(Permission.ROLES_MANAGE)) {
                access.require(Permission.USERS_MANAGE);
            }
            ctx.json(s.users().listRoles());
        });

        app.post("/api/roles", ctx -> {
            AccessContext access = Api.access(ctx);
            access.require(Permission.ROLES_MANAGE);
            JsonNode body = Api.body(ctx);
            List<String> permissions = new ArrayList<>();
            body.path("permissions").forEach(p -> permissions.add(p.asText()));
            requireCovers(access, permissions, "Diese Rolle");
            UserService.Role role = s.users().createRole(Api.required(body, "name"), body.path("description").asText(""),
                    body.path("color").asText(null), permissions);
            s.audit().log(access, "role.create", role.name(), String.join(", ", role.permissions()));
            ctx.status(201).json(role);
        });

        app.put("/api/roles/{id}", ctx -> {
            AccessContext access = Api.access(ctx);
            access.require(Permission.ROLES_MANAGE);
            UserService.Role existing = s.users().findRole(Long.parseLong(ctx.pathParam("id")))
                    .orElseThrow(() -> new NotFoundResponse("Rolle nicht gefunden"));
            requireCovers(access, existing.permissions(), "Das Bearbeiten dieser Rolle");
            JsonNode body = Api.body(ctx);
            List<String> permissions = new ArrayList<>();
            body.path("permissions").forEach(p -> permissions.add(p.asText()));
            requireCovers(access, permissions, "Diese Rolle");
            UserService.Role role = s.users().updateRole(existing.id(), body.path("name").asText(existing.name()),
                    body.path("description").asText(existing.description()), body.path("color").asText(existing.color()),
                    permissions);
            s.audit().log(access, "role.update", role.name(), String.join(", ", role.permissions()));
            ctx.json(role);
        });

        app.delete("/api/roles/{id}", ctx -> {
            AccessContext access = Api.access(ctx);
            access.require(Permission.ROLES_MANAGE);
            UserService.Role existing = s.users().findRole(Long.parseLong(ctx.pathParam("id")))
                    .orElseThrow(() -> new NotFoundResponse("Rolle nicht gefunden"));
            requireCovers(access, existing.permissions(), "Das Löschen dieser Rolle");
            s.users().deleteRole(existing.id());
            s.audit().log(access, "role.delete", existing.name());
            ctx.json(Api.ok());
        });
    }
}
