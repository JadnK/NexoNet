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
 *     <li>{@code services.console@#Freunde} – every task of a category (templates: those its tasks use)</li>
 * </ul>
 *
 * <p>A user can also carry an <em>access limit</em>: a list of tasks, wildcards and {@code #categories}. Then every
 * task or template permission from the roles only applies inside that limit, whatever the roles say. Global
 * permissions (users, settings …) are not affected – those are given or not given through the roles.
 */
public final class PermissionSet {

    public static final PermissionSet EMPTY = new PermissionSet(List.of(), List.of());
    public static final String SCOPE_PATTERN = "#?[A-Za-z0-9_\\-*]{1,64}";

    private static volatile ScopeIndex index = ScopeIndex.EMPTY;

    private final Set<String> grants;
    private final boolean all;
    /** Empty = no limit. */
    private final List<String> limit;

    private PermissionSet(Collection<String> grants, Collection<String> limit) {
        Set<String> normalized = new LinkedHashSet<>();
        for (String grant : grants) {
            String clean = normalize(grant);
            if (clean != null) {
                normalized.add(clean);
            }
        }
        this.grants = Set.copyOf(normalized);
        this.all = this.grants.contains("*");
        List<String> cleanLimit = new ArrayList<>();
        if (limit != null) {
            for (String entry : limit) {
                if (entry != null && entry.trim().matches(SCOPE_PATTERN)) {
                    cleanLimit.add(entry.trim());
                }
            }
        }
        this.limit = List.copyOf(cleanLimit);
    }

    public static PermissionSet of(Collection<String> grants) {
        return new PermissionSet(grants, List.of());
    }

    public static PermissionSet of(Collection<String> grants, Collection<String> limit) {
        return new PermissionSet(grants, limit);
    }

    /** Tells permission checks where to look up categories and template users. Set once by the head node. */
    public static void useIndex(ScopeIndex scopeIndex) {
        index = scopeIndex == null ? ScopeIndex.EMPTY : scopeIndex;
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
            if (!scope.matches(SCOPE_PATTERN)) {
                return null;
            }
            return key + "@" + scope;
        }
        return key;
    }

    /** Full access: the wildcard grant without an access limit. */
    public boolean isAdmin() {
        return all && limit.isEmpty();
    }

    public boolean limited() {
        return !limit.isEmpty();
    }

    public List<String> limit() {
        return limit;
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
        if (limited() && permission.scope() != Permission.Scope.GLOBAL) {
            return false;
        }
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
        if (scope == null || permission.scope() == Permission.Scope.GLOBAL) {
            return hasGlobal(permission);
        }
        if (limited() && !withinLimit(permission.scope(), scope)) {
            return false;
        }
        if (all) {
            return true;
        }
        for (String grant : grants) {
            int at = grant.indexOf('@');
            String key = at < 0 ? grant : grant.substring(0, at);
            if (!keyMatches(key, permission.key())) {
                continue;
            }
            if (at < 0 || grantScopeMatches(grant.substring(at + 1), scope, permission.scope())) {
                return true;
            }
        }
        return false;
    }

    /** True when a task or template lies inside the access limit (always true without a limit). */
    public boolean withinLimit(Permission.Scope kind, String scope) {
        if (!limited()) {
            return true;
        }
        for (String entry : limit) {
            if (kind == Permission.Scope.TEMPLATE) {
                if (!entry.startsWith("#") && scopeMatches(entry, scope)) {
                    return true;
                }
                for (String task : index.tasksUsingTemplate(scope)) {
                    if (entryMatchesTask(entry, task)) {
                        return true;
                    }
                }
            } else if (entryMatchesTask(entry, scope)) {
                return true;
            }
        }
        return false;
    }

    /** True when a task with this name and category would lie inside the access limit (before it exists). */
    public boolean limitAllows(String task, String category) {
        if (!limited()) {
            return true;
        }
        for (String entry : limit) {
            if (entry.startsWith("#")) {
                if (category != null && !category.isEmpty() && entry.substring(1).equalsIgnoreCase(category)) {
                    return true;
                }
            } else if (scopeMatches(entry, task)) {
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
        if (isAdmin()) {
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
            if (scope == null || permission.scope() == Permission.Scope.GLOBAL) {
                if (!hasGlobal(permission)) {
                    return false;
                }
            } else if (scope.contains("*") || scope.startsWith("#")) {
                // a pattern grows with every new task, so only someone who holds the same pattern may hand it out
                boolean held = hasGlobal(permission) || ((all || grantedWithoutScope(permission)
                        || grants.contains(permission.key() + "@" + scope)
                        || grants.contains(groupKey(permission) + "@" + scope)) && limitContains(scope));
                if (!held) {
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

    /**
     * Like {@link #coversAll(Collection)}, for a user who gets the access limit {@code targetLimit}. When that limit
     * lies inside this one, task and template grants count only there – so a role such as Moderator
     * ({@code services.console} for every task) may be given if this set holds it for every task, too.
     */
    public boolean coversAll(Collection<String> other, Collection<String> targetLimit) {
        boolean inside = targetLimit != null && !targetLimit.isEmpty() && coversLimit(targetLimit);
        for (String grant : other) {
            if (!covers(grant) && !(inside && coversInsideLimit(grant))) {
                return false;
            }
        }
        return true;
    }

    private boolean coversInsideLimit(String grant) {
        String clean = normalize(grant);
        if (clean == null) {
            return false;
        }
        if (clean.equals("*")) {
            return all;
        }
        int at = clean.indexOf('@');
        String key = at < 0 ? clean : clean.substring(0, at);
        boolean any = false;
        for (Permission permission : Permission.values()) {
            if (!keyMatches(key, permission.key())) {
                continue;
            }
            any = true;
            boolean held = permission.scope() == Permission.Scope.GLOBAL ? hasGlobal(permission)
                    : all || grantedWithoutScope(permission);
            if (!held) {
                return false;
            }
        }
        return any;
    }

    /**
     * True when someone with this set may give (or keep) the access limit {@code other}. Without an own limit
     * anything goes; with one, the other limit must exist and stay inside it.
     */
    public boolean coversLimit(Collection<String> other) {
        if (!limited()) {
            return true;
        }
        if (other == null || other.isEmpty()) {
            return false;
        }
        for (String entry : other) {
            boolean pattern = entry.startsWith("#") || entry.contains("*");
            if (!limitContains(entry) && (pattern || !withinLimit(Permission.Scope.TASK, entry))) {
                return false;
            }
        }
        return true;
    }

    /** A role grants it for every task – the access limit, if any, still applies on top. */
    private boolean grantedWithoutScope(Permission permission) {
        for (String grant : grants) {
            if (grant.indexOf('@') < 0 && keyMatches(grant, permission.key())) {
                return true;
            }
        }
        return false;
    }

    private boolean limitContains(String entry) {
        if (!limited()) {
            return true;
        }
        for (String own : limit) {
            if (own.equalsIgnoreCase(entry)) {
                return true;
            }
        }
        return false;
    }

    private static String groupKey(Permission permission) {
        String key = permission.key();
        return key.substring(0, key.indexOf('.')) + ".*";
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

    /** A grant's scope against a task or template name. Categories reach templates through the tasks using them. */
    private static boolean grantScopeMatches(String pattern, String scope, Permission.Scope kind) {
        if (pattern.startsWith("#")) {
            if (kind == Permission.Scope.TEMPLATE) {
                for (String task : index.tasksUsingTemplate(scope)) {
                    if (categoryMatches(pattern, task)) {
                        return true;
                    }
                }
                return false;
            }
            return categoryMatches(pattern, scope);
        }
        return scopeMatches(pattern, scope);
    }

    private static boolean entryMatchesTask(String entry, String task) {
        return entry.startsWith("#") ? categoryMatches(entry, task) : scopeMatches(entry, task);
    }

    private static boolean categoryMatches(String pattern, String task) {
        String category = index.categoryOf(task);
        return category != null && !category.isEmpty() && pattern.substring(1).equalsIgnoreCase(category);
    }

    static boolean scopeMatches(String pattern, String value) {
        if (!pattern.contains("*")) {
            return pattern.equalsIgnoreCase(value);
        }
        String regex = Pattern.quote(pattern).replace("*", "\\E.*\\Q");
        return Pattern.compile(regex, Pattern.CASE_INSENSITIVE).matcher(value).matches();
    }
}
