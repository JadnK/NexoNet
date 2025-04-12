package de.jadenk.nexonet.node;

import de.jadenk.nexonet.node.auth.Permission;
import de.jadenk.nexonet.node.auth.PermissionSet;
import org.junit.jupiter.api.Test;

import java.util.List;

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

    @Test
    void malformedGrantsAreRejected() {
        assertNull(PermissionSet.normalize("services.console@../../x"));
        assertNull(PermissionSet.normalize("DROP TABLE"));
        assertNull(PermissionSet.normalize(""));
    }
}
