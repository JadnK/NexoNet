package de.jadenk.nexonet.node.auth;

import java.util.Arrays;
import java.util.Optional;

/**
 * Panel permissions. Scoped permissions can be granted for every task/template or limited to
 * specific ones with {@code permission@Scope} (wildcards allowed, e.g.
 * {@code services.console@BedWars*}).
 */
public enum Permission {

    SERVICES_VIEW("services.view", Scope.TASK, "Services", "Services und ihren Status sehen"),
    SERVICES_POWER("services.power", Scope.TASK, "Services", "Services starten, stoppen und neu starten"),
    SERVICES_CONSOLE("services.console", Scope.TASK, "Services", "Live-Konsole lesen"),
    SERVICES_COMMAND("services.command", Scope.TASK, "Services", "Befehle in die Konsole senden"),
    SERVICES_FILES("services.files", Scope.TASK, "Services", "Dateien von Services lesen und bearbeiten"),
    SERVICES_PLUGINS("services.plugins", Scope.TASK, "Services", "Plugins (.jar) in Services hochladen und entfernen"),
    SERVICES_PLAYERS("services.players", Scope.TASK, "Services", "Spieler kicken und auf andere Server verschieben"),

    TASKS_VIEW("tasks.view", Scope.TASK, "Tasks", "Task-Einstellungen sehen"),
    TASKS_EDIT("tasks.edit", Scope.TASK, "Tasks", "Grundeinstellungen eines Tasks: Wartung, Pausieren, Whitelist, Lobby"),
    TASKS_RESOURCES("tasks.resources", Scope.TASK, "Tasks", "Arbeitsspeicher, Anzahl, Spieler, Ports, Nodes und Auto-Scale eines Tasks ändern"),
    TASKS_SOFTWARE("tasks.software", Scope.TASK, "Tasks", "Server-Software (Art), Version und eigene Jar eines Tasks ändern"),
    TASKS_BUILD("tasks.build", Scope.TASK, "Tasks", "Build eines Tasks ändern (beim Versionswechsel springt er auch ohne dieses Recht auf „Neuester“)"),
    TASKS_JAVA("tasks.java", Scope.TASK, "Tasks", "Java, JVM-Flags, Programm-Argumente und Umgebungsvariablen eines Tasks ändern"),
    TASKS_ADVANCED("tasks.advanced", Scope.TASK, "Tasks", "Templates, statisch/ohne Proxy, Netzwerk-Funktionen, Plugin-API und Datenbank-Zugang eines Tasks ändern"),
    TASKS_CATEGORY("tasks.category", Scope.TASK, "Tasks", "Kategorie eines Tasks ändern (bestimmt mit, wer ihn sieht)"),
    TASKS_MANAGE("tasks.manage", Scope.GLOBAL, "Tasks", "Tasks anlegen und löschen"),

    TEMPLATES_VIEW("templates.view", Scope.TEMPLATE, "Templates", "Templates und ihre Dateien sehen"),
    TEMPLATES_EDIT("templates.edit", Scope.TEMPLATE, "Templates", "Dateien in Templates bearbeiten"),
    TEMPLATES_PLUGINS("templates.plugins", Scope.TEMPLATE, "Templates", "Plugins (.jar) in Templates hochladen und entfernen"),
    TEMPLATES_MANAGE("templates.manage", Scope.GLOBAL, "Templates", "Templates anlegen und löschen"),

    SOFTWARE_VIEW("software.view", Scope.GLOBAL, "Software", "Server-Software und Java-Versionen sehen"),
    SOFTWARE_MANAGE("software.manage", Scope.GLOBAL, "Software", "Server-Software und Java herunterladen oder löschen"),
    MARKETPLACE_USE("marketplace.use", Scope.GLOBAL, "Software", "Plugin-Marktplatz durchsuchen"),

    RANKS_VIEW("ranks.view", Scope.GLOBAL, "Spiel", "Ränge, ihre Rechte und Spieler-Ränge im Spiel sehen"),
    RANKS_MANAGE("ranks.manage", Scope.GLOBAL, "Spiel", "Ränge und Rechte im Spiel ändern und Spielern Ränge geben"),
    PLAYERS_PUNISH("players.punish", Scope.GLOBAL, "Spiel", "Spieler im ganzen Netzwerk bannen, muten und Strafen aufheben"),

    NODES_VIEW("nodes.view", Scope.GLOBAL, "System", "Nodes und Auslastung sehen"),
    NODES_MANAGE("nodes.manage", Scope.GLOBAL, "System", "Nodes hinzufügen und entfernen"),
    USERS_MANAGE("users.manage", Scope.GLOBAL, "System", "Benutzer verwalten"),
    ROLES_MANAGE("roles.manage", Scope.GLOBAL, "System", "Rollen und Berechtigungen verwalten"),
    AUDIT_VIEW("audit.view", Scope.GLOBAL, "System", "Protokoll aller Aktionen sehen"),
    BACKUP_MANAGE("backup.manage", Scope.GLOBAL, "System", "Backups erstellen und herunterladen (enthält alle Serverdateien)"),
    SETTINGS_MANAGE("settings.manage", Scope.GLOBAL, "System", "Netzwerk- und Sicherheitseinstellungen ändern"),
    DATABASE_MANAGE("database.manage", Scope.GLOBAL, "System", "Netzwerk-Datenbank einrichten und ihre Zugangsdaten sehen"),
    DISCORD_MANAGE("discord.manage", Scope.GLOBAL, "System", "Discord-Bot einrichten und Verknüpfungen verwalten");

    public enum Scope { GLOBAL, TASK, TEMPLATE }

    private final String key;
    private final Scope scope;
    private final String group;
    private final String description;

    Permission(String key, Scope scope, String group, String description) {
        this.key = key;
        this.scope = scope;
        this.group = group;
        this.description = description;
    }

    public String key() {
        return key;
    }

    public Scope scope() {
        return scope;
    }

    public String group() {
        return group;
    }

    public String description() {
        return description;
    }

    public static Optional<Permission> byKey(String key) {
        return Arrays.stream(values()).filter(p -> p.key.equalsIgnoreCase(key)).findFirst();
    }
}
