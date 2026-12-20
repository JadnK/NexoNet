package de.jadenk.nexonet.node;

import de.jadenk.nexonet.node.auth.Permission;
import de.jadenk.nexonet.node.auth.PermissionSet;
import de.jadenk.nexonet.node.auth.ScopeIndex;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PermissionSetTest {

    @Test
    void wildcardGrantsEverything() {
        PermissionSet set = PermissionSet.of(List.of("*"));
        assertTrue(set.isAdmin());
        assertTrue(set.has(Permission.USERS_MANAGE, null));
        assertTrue(set.covers("*"));
    }

    @Test
    void scopedGrantOnlyMatchesItsTask() {
        PermissionSet set = PermissionSet.of(List.of("services.console@Lobby", "services.view"));
        assertTrue(set.has(Permission.SERVICES_CONSOLE, "Lobby"));
        assertTrue(set.has(Permission.SERVICES_CONSOLE, "lobby"));
        assertFalse(set.has(Permission.SERVICES_CONSOLE, "BedWars"));
        assertFalse(set.hasGlobal(Permission.SERVICES_CONSOLE));
        assertTrue(set.hasAny(Permission.SERVICES_CONSOLE));
        assertTrue(set.has(Permission.SERVICES_VIEW, "BedWars"));
    }

    @Test
    void wildcardScopes() {
        PermissionSet set = PermissionSet.of(List.of("services.command@BedWars*"));
        assertTrue(set.has(Permission.SERVICES_COMMAND, "BedWars"));
        assertTrue(set.has(Permission.SERVICES_COMMAND, "BedWars4x4"));
        assertFalse(set.has(Permission.SERVICES_COMMAND, "SkyWars"));
    }

    @Test
    void groupWildcard() {
        PermissionSet set = PermissionSet.of(List.of("services.*@Lobby"));
        assertTrue(set.has(Permission.SERVICES_FILES, "Lobby"));
        assertTrue(set.has(Permission.SERVICES_PLUGINS, "Lobby"));
        assertFalse(set.has(Permission.TASKS_EDIT, "Lobby"));
    }

    @Test
    void cannotHandOutMoreThanYouHave() {
        PermissionSet moderator = PermissionSet.of(List.of("services.console", "services.command@Lobby", "users.manage"));
        assertTrue(moderator.covers("services.console@BedWars"));
        assertTrue(moderator.covers("services.command@Lobby"));
        assertFalse(moderator.covers("services.command"));
        assertFalse(moderator.covers("services.command@BedWars"));
        assertFalse(moderator.covers("services.command@*"));
        assertFalse(moderator.covers("*"));
        assertFalse(moderator.covers("roles.manage"));
        assertFalse(moderator.covers("services.*"));
    }

    /** Lobby and BedWars belong to the main network, Survival and Creative to the category "Freunde". */
    @BeforeEach
    void categories() {
        Map<String, String> categories = Map.of("lobby", "", "bedwars", "", "survival", "Freunde", "creative", "Freunde");
        Map<String, Set<String>> templates = Map.of("survival", Set.of("Survival"), "shared", Set.of("Lobby", "Creative"));
        PermissionSet.useIndex(new ScopeIndex() {
            @Override
            public String categoryOf(String task) {
                return categories.getOrDefault(task.toLowerCase(), "");
            }

            @Override
            public Set<String> tasksUsingTemplate(String template) {
                return templates.getOrDefault(template.toLowerCase(), Set.of());
            }
        });
    }

    @AfterEach
    void resetIndex() {
        PermissionSet.useIndex(null);
    }

    @Test
    void categoryGrantMatchesTasksOfThatCategory() {
        PermissionSet set = PermissionSet.of(List.of("services.console@#Freunde", "templates.edit@#Freunde"));
        assertTrue(set.has(Permission.SERVICES_CONSOLE, "Survival"));
        assertTrue(set.has(Permission.SERVICES_CONSOLE, "creative"));
        assertFalse(set.has(Permission.SERVICES_CONSOLE, "Lobby"));
        assertTrue(set.has(Permission.TEMPLATES_EDIT, "Survival"));
        assertTrue(set.has(Permission.TEMPLATES_EDIT, "shared"));
        assertFalse(set.has(Permission.TEMPLATES_EDIT, "global-server"));
    }

    @Test
    void accessLimitNarrowsEveryTaskPermission() {
        PermissionSet friend = PermissionSet.of(List.of("services.*", "tasks.view", "ranks.view"), List.of("#Freunde"));
        assertTrue(friend.limited());
        assertTrue(friend.has(Permission.SERVICES_COMMAND, "Survival"));
        assertFalse(friend.has(Permission.SERVICES_COMMAND, "Lobby"));
        assertFalse(friend.hasGlobal(Permission.SERVICES_COMMAND));
        assertTrue(friend.has(Permission.TASKS_VIEW, "Creative"));
        assertTrue(friend.has(Permission.RANKS_VIEW, null), "global permissions stay as the roles say");
    }

    @Test
    void limitedWildcardIsNoAdmin() {
        PermissionSet set = PermissionSet.of(List.of("*"), List.of("Survival"));
        assertFalse(set.isAdmin());
        assertTrue(set.has(Permission.SERVICES_FILES, "Survival"));
        assertFalse(set.has(Permission.SERVICES_FILES, "BedWars"));
        assertTrue(set.has(Permission.TEMPLATES_EDIT, "survival"));
        assertFalse(set.has(Permission.TEMPLATES_EDIT, "global-server"));
        assertFalse(set.covers("*"));
    }

    @Test
    void limitedUsersOnlyHandOutAccessInsideTheirOwn() {
        PermissionSet friend = PermissionSet.of(List.of("services.*", "users.manage"), List.of("#Freunde"));
        assertTrue(friend.coversLimit(List.of("#Freunde")));
        assertTrue(friend.coversLimit(List.of("Survival")));
        assertFalse(friend.coversLimit(List.of("Lobby")));
        assertFalse(friend.coversLimit(List.of()), "no limit would mean everything");
        assertFalse(friend.coversLimit(List.of("#Netzwerk")));
        assertFalse(friend.covers("services.console"));
        assertTrue(friend.covers("services.console@Survival"));
        assertTrue(friend.covers("services.console@#Freunde"));
        assertFalse(friend.covers("services.console@#Andere"));
        assertTrue(PermissionSet.of(List.of("*")).coversLimit(List.of()));
    }

    @Test
    void limitedUsersMayHandOutRolesInsideTheirArea() {
        PermissionSet friendAdmin = PermissionSet.of(List.of("*"), List.of("#Freunde"));
        List<String> moderator = List.of("services.view", "services.console", "services.command", "tasks.view");
        assertFalse(friendAdmin.coversAll(moderator), "without a limit the role would reach the whole network");
        assertTrue(friendAdmin.coversAll(moderator, List.of("#Freunde")));
        assertTrue(friendAdmin.coversAll(moderator, List.of("Survival")));
        assertFalse(friendAdmin.coversAll(moderator, List.of("Lobby")));
        assertFalse(friendAdmin.coversAll(List.of("*"), List.of()));
        PermissionSet narrow = PermissionSet.of(List.of("services.view@Survival", "users.manage"), List.of("#Freunde"));
        assertFalse(narrow.coversAll(List.of("services.view"), List.of("#Freunde")), "holds it for one task only");
        assertFalse(narrow.coversAll(List.of("settings.manage"), List.of("#Freunde")));
    }

    @Test
    void categoryScopesAreValid() {
        assertTrue(PermissionSet.normalize("services.view@#Freunde") != null);
        assertNull(PermissionSet.normalize("services.view@#Freunde Server"));
    }

    @Test
    void malformedGrantsAreRejected() {
        assertNull(PermissionSet.normalize("services.console@../../x"));
        assertNull(PermissionSet.normalize("DROP TABLE"));
        assertNull(PermissionSet.normalize(""));
    }
}
