package de.jadenk.nexonet.node.web;

import com.fasterxml.jackson.databind.JsonNode;
import de.jadenk.nexonet.node.HeadServices;
import de.jadenk.nexonet.node.auth.AccessContext;
import de.jadenk.nexonet.node.auth.Permission;
import de.jadenk.nexonet.node.auth.PermissionSet;
import de.jadenk.nexonet.node.auth.UserService;
import io.javalin.Javalin;
import io.javalin.http.BadRequestResponse;
import io.javalin.http.ForbiddenResponse;
import io.javalin.http.NotFoundResponse;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * Users and roles. Every change goes through an escalation check: nobody can create, assign or
 * edit a role that grants more than they hold themselves, and nobody can touch an account that
 * has more rights than they do.
 */
final class UserRoutes {

    private final HeadServices s;

    UserRoutes(HeadServices services) {
        this.s = services;
    }

    private List<Long> roleIds(JsonNode body) {
        List<Long> ids = new ArrayList<>();
        body.path("roleIds").forEach(n -> ids.add(n.asLong()));
        return ids;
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
        if (!access.permissions().coversAll(grants)) {
            throw new ForbiddenResponse(what + " würde Rechte vergeben, die du selbst nicht hast");
        }
    }

    private UserService.User user(long id) {
        return s.users().findUser(id).orElseThrow(() -> new NotFoundResponse("Benutzer nicht gefunden"));
    }

    private void requireCanManage(AccessContext access, UserService.User target) {
        access.require(Permission.USERS_MANAGE);
        if (!access.permissions().coversAll(target.grants())) {
            throw new ForbiddenResponse("Dieser Benutzer hat mehr Rechte als du");
        }
    }

    private boolean wouldRemoveLastAdmin(UserService.User target, List<String> newGrants, boolean disable) {
        boolean isAdmin = !target.disabled() && PermissionSet.of(target.grants()).isAdmin();
        if (!isAdmin) {
            return false;
        }
        boolean staysAdmin = !disable && PermissionSet.of(newGrants).isAdmin();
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
            requireCovers(access, grantsOf(roles), "Diese Rollenzuweisung");
            UserService.User user = s.users().createUser(Api.required(body, "username").trim(), Api.required(body, "password"), roles);
            s.audit().log(access, "user.create", user.username());
            ctx.status(201).json(user);
        });

        app.put("/api/users/{id}", ctx -> {
            AccessContext access = Api.access(ctx);
            UserService.User target = user(Long.parseLong(ctx.pathParam("id")));
            requireCanManage(access, target);
            JsonNode body = Api.body(ctx);
            List<Long> roles = body.has("roleIds") ? roleIds(body) : target.roles().stream().map(UserService.Role::id).toList();
            boolean disabled = body.has("disabled") ? body.path("disabled").asBoolean() : target.disabled();
            List<String> newGrants = grantsOf(roles);
            requireCovers(access, newGrants, "Diese Rollenzuweisung");
            if (target.id() == access.userId() && disabled) {
                throw new BadRequestResponse("Du kannst dich nicht selbst deaktivieren");
            }
            if (wouldRemoveLastAdmin(target, newGrants, disabled)) {
                throw new BadRequestResponse("Das ist der letzte aktive Administrator");
            }
            s.users().setRoles(target.id(), roles);
            if (disabled != target.disabled()) {
                s.users().setDisabled(target.id(), disabled);
                if (disabled) {
                    s.sessions().revokeAll(target.id());
                }
            }
            s.audit().log(access, "user.update", target.username(), "Rollen: " + roles + (disabled ? ", deaktiviert" : ""));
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
            if (wouldRemoveLastAdmin(target, List.of(), true)) {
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
