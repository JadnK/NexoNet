package de.jadenk.nexonet.node.task;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
    void globalTemplateAlwaysApplies() {
        // a static task saved before global templates were listed: LuckPerms in global-server must still arrive
        ServiceTask old = ServiceTask.defaults("Survival", Environment.PAPER);
        old.staticServices = true;
        old.maxOnline = 1;
        old.templates = new ArrayList<>(List.of("Survival"));
        assertEquals(List.of("global-server"), old.effectiveTemplates());

        ServiceTask lobby = ServiceTask.defaults("Lobby", Environment.PAPER);
        lobby.templates = new ArrayList<>(List.of("Lobby"));
        assertEquals(List.of("global-server", "Lobby"), lobby.effectiveTemplates());

        ServiceTask proxy = ServiceTask.defaults("Proxy", Environment.VELOCITY);
        proxy.templates = new ArrayList<>(List.of("global-proxy", "Proxy"));
        assertEquals(List.of("global-proxy", "Proxy"), proxy.effectiveTemplates());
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

    @Test
    void tasksApartFromTheNetworkGetNoGlobalTemplate() {
        ServiceTask friends = ServiceTask.defaults("Survival", Environment.PAPER);
        friends.networkFeatures = false;
        friends.validate();
        assertEquals(List.of("Survival"), friends.effectiveTemplates());
        friends.staticServices = true;
        friends.validate();
        assertTrue(friends.effectiveTemplates().isEmpty(), "static and apart: only its own files");
        ServiceTask proxy = ServiceTask.defaults("Proxy2", Environment.VELOCITY);
        proxy.networkFeatures = false;
        assertFalse(proxy.effectiveTemplates().contains("global-proxy"));
    }

    @Test
    void restartScheduleChecksTimeZoneDaysAndWarning() {
        ServiceTask task = ServiceTask.defaults("Lobby", Environment.PAPER);
        task.validate();
        assertFalse(task.autoRestart.enabled);
        task.autoRestart.enabled = true;
        task.autoRestart.time = "25:00";
        assertThrows(IllegalArgumentException.class, task::validate);
        task.autoRestart.time = "04:30";
        task.autoRestart.zone = "Not/AZone";
        assertThrows(IllegalArgumentException.class, task::validate);
        task.autoRestart.zone = "Europe/Berlin";
        task.autoRestart.days = new ArrayList<>();
        assertThrows(IllegalArgumentException.class, task::validate);
        task.autoRestart.days = new ArrayList<>(List.of(1, 7, 1));
        task.autoRestart.warningSeconds = 121;
        assertThrows(IllegalArgumentException.class, task::validate);
        task.autoRestart.warningSeconds = 60;
        task.validate();
        assertEquals(List.of(1, 7), task.autoRestart.days);
    }
}
