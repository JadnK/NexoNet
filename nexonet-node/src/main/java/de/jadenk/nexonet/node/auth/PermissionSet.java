package de.jadenk.nexonet.node.auth;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Effective permissions of a user, combined from all roles.
 *
 * <p>Grant syntax:
 * <ul>
 *     <li>{@code *} – everything</li>
 *     <li>{@code services.*} – every permission of a group</li>
 *     <li>{@code services.console} – permission for every task</li>
 *     <li>{@code services.console@Lobby} – permission for one task (or template)</li>
 *     <li>{@code services.console@BedWars*} – wildcard scope</li>
 * </ul>
 */
public final class PermissionSet {

    public static final PermissionSet EMPTY = new PermissionSet(List.of());

    private final Set<String> grants;
    private final boolean all;

    private PermissionSet(Collection<String> grants) {
        Set<String> normalized = new LinkedHashSet<>();
        for (String grant : grants) {
            String clean = normalize(grant);
            if (clean != null) {
                normalized.add(clean);
            }
        }
        this.grants = Set.copyOf(normalized);
        this.all = this.grants.contains("*");
    }

    public static PermissionSet of(Collection<String> grants) {
        return new PermissionSet(grants);
    }

    /** Normalizes a grant string or returns {@code null} when it is malformed. */
    public static String normalize(String grant) {
        if (grant == null) {
            return null;
        }
        String clean = grant.trim();
        if (clean.isEmpty()) {
            return null;
        }
        if (clean.equals("*")) {
            return clean;
        }
        int at = clean.indexOf('@');
        String key = (at < 0 ? clean : clean.substring(0, at)).toLowerCase(Locale.ROOT);
        String scope = at < 0 ? null : clean.substring(at + 1).trim();
        if (!key.matches("[a-z]+\\.([a-z]+|\\*)")) {
            return null;
        }
        if (scope != null) {
            if (!scope.matches("[A-Za-z0-9_\\-*]{1,64}")) {
                return null;
            }
            return key + "@" + scope;
        }
        return key;
    }

    public boolean isAdmin() {
        return all;
    }

    public List<String> grants() {
        return new ArrayList<>(grants);
    }

    /** True when the permission is held for at least one scope (used to show navigation entries). */
    public boolean hasAny(Permission permission) {
        if (all) {
            return true;
        }
        for (String grant : grants) {
            if (keyMatches(grantKey(grant), permission.key())) {
                return true;
            }
        }
        return false;
    }

    /** True when the permission is held without scope restriction. */
    public boolean hasGlobal(Permission permission) {
        if (all) {
            return true;
        }
        for (String grant : grants) {
            if (grant.indexOf('@') < 0 && keyMatches(grant, permission.key())) {
                return true;
            }
        }
        return false;
    }

    /** True when the permission is held for the given scope (task or template name). */
    public boolean has(Permission permission, String scope) {
        if (all) {
            return true;
        }
        if (scope == null || permission.scope() == Permission.Scope.GLOBAL) {
            return hasGlobal(permission);
        }
        for (String grant : grants) {
            int at = grant.indexOf('@');
            String key = at < 0 ? grant : grant.substring(0, at);
            if (!keyMatches(key, permission.key())) {
                continue;
            }
            if (at < 0 || scopeMatches(grant.substring(at + 1), scope)) {
                return true;
            }
        }
        return false;
    }

    /**
     * True when this set contains everything {@code grant} would give. Used to stop users from
     * handing out permissions they do not hold themselves.
     */
    public boolean covers(String grant) {
        String clean = normalize(grant);
        if (clean == null) {
            return false;
        }
        if (all) {
            return true;
        }
        if (clean.equals("*")) {
            return false;
        }
        int at = clean.indexOf('@');
        String key = at < 0 ? clean : clean.substring(0, at);
        String scope = at < 0 ? null : clean.substring(at + 1);
        List<Permission> affected = new ArrayList<>();
        for (Permission permission : Permission.values()) {
            if (keyMatches(key, permission.key())) {
                affected.add(permission);
            }
        }
        if (affected.isEmpty()) {
            return false;
        }
        for (Permission permission : affected) {
            if (scope == null) {
                if (!hasGlobal(permission)) {
                    return false;
                }
            } else if (scope.contains("*")) {
                if (!hasGlobal(permission) && !grants.contains(permission.key() + "@" + scope)) {
                    return false;
                }
            } else if (!has(permission, scope)) {
                return false;
            }
        }
        return true;
    }

    public boolean coversAll(Collection<String> other) {
        for (String grant : other) {
            if (!covers(grant)) {
                return false;
            }
        }
        return true;
    }

    private static String grantKey(String grant) {
        int at = grant.indexOf('@');
        return at < 0 ? grant : grant.substring(0, at);
    }

    private static boolean keyMatches(String grantKey, String permissionKey) {
        if (grantKey.equals(permissionKey)) {
            return true;
        }
        if (grantKey.endsWith(".*")) {
            String prefix = grantKey.substring(0, grantKey.length() - 1);
            return permissionKey.startsWith(prefix);
        }
        return false;
    }

    static boolean scopeMatches(String pattern, String value) {
        if (!pattern.contains("*")) {
            return pattern.equalsIgnoreCase(value);
        }
        String regex = Pattern.quote(pattern).replace("*", "\\E.*\\Q");
        return Pattern.compile(regex, Pattern.CASE_INSENSITIVE).matcher(value).matches();
    }
}
