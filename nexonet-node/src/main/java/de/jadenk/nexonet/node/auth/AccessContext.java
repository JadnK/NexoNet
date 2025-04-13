package de.jadenk.nexonet.node.auth;

import io.javalin.http.ForbiddenResponse;

/** The authenticated caller of a request: user, effective permissions and client address. */
public record AccessContext(UserService.User user, PermissionSet permissions, String ip, boolean viaApiToken,
                            String sessionToken) {

    public long userId() {
        return user.id();
    }

    public String username() {
        return user.username();
    }

    public boolean can(Permission permission) {
        return permissions.hasGlobal(permission);
    }

    public boolean can(Permission permission, String scope) {
        return permissions.has(permission, scope);
    }

    public boolean canAny(Permission permission) {
        return permissions.hasAny(permission);
    }

    public void require(Permission permission) {
        if (!can(permission)) {
            throw new ForbiddenResponse("Fehlende Berechtigung: " + permission.key());
        }
    }

    public void require(Permission permission, String scope) {
        if (!can(permission, scope)) {
            throw new ForbiddenResponse("Fehlende Berechtigung: " + permission.key() + "@" + scope);
        }
    }

    public void requireAny(Permission permission) {
        if (!canAny(permission)) {
            throw new ForbiddenResponse("Fehlende Berechtigung: " + permission.key());
        }
    }
}
