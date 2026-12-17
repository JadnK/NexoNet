package de.jadenk.nexonet.node.task;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class ServiceTaskTest {

    @Test
    void staticTasksKeepOnlyGlobalTemplates() {
        ServiceTask task = ServiceTask.defaults("CityBuild", Environment.PAPER);
        task.staticServices = true;
        task.maxOnline = 1;
        task.templates = new ArrayList<>(List.of("global-server", "CityBuild"));
        assertEquals(List.of("global-server"), task.effectiveTemplates(), "old tasks: own template is ignored at start");
        task.validate();
        assertEquals(List.of("global-server"), task.templates);
    }

    @Test
    void persistentPathsAreCleanedAndChecked() {
        ServiceTask task = ServiceTask.defaults("Lobby", Environment.PAPER);
        task.persistentPaths = new ArrayList<>(List.of("/plugins/LuckPerms/", "world", "world", "  "));
        task.validate();
        assertEquals(List.of("plugins/LuckPerms", "world"), task.persistentPaths);

        task.persistentPaths = new ArrayList<>(List.of("../../etc"));
        assertThrows(IllegalArgumentException.class, task::validate);

        ServiceTask stat = ServiceTask.defaults("CityBuild", Environment.PAPER);
        stat.staticServices = true;
        stat.maxOnline = 1;
        stat.persistentPaths = new ArrayList<>(List.of("world"));
        stat.validate();
        assertTrue(stat.persistentPaths.isEmpty(), "static servers keep everything anyway");
    }
}
