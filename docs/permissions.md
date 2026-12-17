# Rechte

Rechte hängen an Rollen, Rollen an Benutzern. Ein Benutzer kann mehrere Rollen haben; er bekommt
die Summe ihrer Rechte.

## Geltungsbereich

Viele Rechte lassen sich auf einzelne Tasks oder Templates beschränken. Im Rollen-Editor wählst du
dafür „Nur ausgewählte“. Intern sieht das so aus:

| Eintrag | Bedeutung |
| --- | --- |
| `services.console` | Konsole aller Server |
| `services.console@Lobby` | Konsole nur der Server des Tasks `Lobby` |
| `services.console@BedWars*` | Konsole aller Tasks, die mit `BedWars` beginnen |
| `services.*` | alle Service-Rechte für alle Tasks |
| `*` | alles (Administrator) |

Bei Service- und Task-Rechten bezieht sich der Bereich auf den **Task**, bei Template-Rechten auf
das **Template**.

## Alle Rechte

**Services** (Bereich: Task)

| Recht | Erlaubt |
| --- | --- |
| `services.view` | Services und ihren Status sehen |
| `services.power` | Services starten, stoppen und neu starten |
| `services.console` | Live-Konsole lesen |
| `services.command` | Befehle in die Konsole senden |
| `services.files` | Dateien von Services lesen und bearbeiten |
| `services.plugins` | Plugins (.jar) in Services hochladen und entfernen |
| `services.players` | Spieler kicken und auf andere Server verschieben |

**Tasks**

| Recht | Bereich | Erlaubt |
| --- | --- | --- |
| `tasks.view` | Task | Task-Einstellungen sehen |
| `tasks.edit` | Task | Task-Einstellungen ändern (Speicher, Anzahl, Wartung …) |
| `tasks.manage` | global | Tasks anlegen und löschen, gespeicherte Daten statischer Server löschen |

**Templates** (Bereich: Template, außer `templates.manage`)

| Recht | Erlaubt |
| --- | --- |
| `templates.view` | Templates und ihre Dateien sehen |
| `templates.edit` | Dateien in Templates bearbeiten |
| `templates.plugins` | Plugins (.jar) in Templates hochladen und entfernen |
| `templates.manage` | Templates anlegen und löschen |

**Software und System** (global)

| Recht | Erlaubt |
| --- | --- |
| `software.view` | Server-Software und Java-Versionen sehen |
| `software.manage` | Server-Software und Java herunterladen oder löschen |
| `marketplace.use` | Plugin-Marktplatz durchsuchen |
| `nodes.view` | Nodes und Auslastung sehen |
| `nodes.manage` | Nodes hinzufügen und entfernen |
| `users.manage` | Benutzer verwalten |
| `roles.manage` | Rollen und Berechtigungen verwalten |
| `audit.view` | Protokoll aller Aktionen sehen |
| `ranks.view` | Ränge im Spiel und Änderungen aus dem Spiel sehen |
| `ranks.manage` | Ränge und Spieler-Ränge ändern (praktisch Operator-Rechte im Spiel, siehe [Ränge](ranks.md)) |
| `players.punish` | Spieler netzwerkweit bannen, muten und Strafen aufheben |
| `settings.manage` | Netzwerk- und Sicherheitseinstellungen ändern |

Installieren aus dem Marktplatz braucht zusätzlich `templates.plugins` oder `services.plugins`
für das Ziel.

## Rechte im Spiel

Diese Rechte vergibst du unter **Ränge** (LuckPerms), nicht an Panel-Benutzer:

| Recht | Erlaubt |
| --- | --- |
| `nexonet.command.<befehl>` | einen Proxy-Befehl benutzen, der unter *Einstellungen → Proxy-Befehle* auf „Nur mit Recht“ steht, z. B. `nexonet.command.server` |
| `nexonet.maintenance.bypass` | das Netzwerk und Server in Wartung betreten; wer es nicht hat, fliegt beim Einschalten der Wartung sofort raus bzw. landet in einer anderen Lobby |
| `nexonet.full.bypass` | auch rein, wenn das Netzwerk voll ist |

Wer `*` hat (z. B. ein Admin-Rang), hat auch jedes `nexonet.command.<befehl>` – teste Sperren mit einem
Spieler ohne Team-Rang. Neue Regeln brauchen die Bridge ab 1.2.0 auf dem Proxy: Zeigt die Service-Liste
„Bridge veraltet – neu starten“, starte den Proxy einmal neu.

Proxy-Befehle prüft der Proxy, bevor ein Befehl weitergeht. Eine Regel für `/plugins` gilt deshalb auch
für den Befehl der Paper-Server, ebenso für `/bukkit:plugins`. Mit Velocity verschwinden gesperrte Befehle
auch aus der Tab-Vervollständigung; BungeeCord blockt nur das Ausführen.

## Keine Rechteausweitung

Wer `users.manage` oder `roles.manage` hat, kann trotzdem nur Rechte weitergeben, die er selbst
besitzt. Ein Supporter mit `services.console@Lobby` und `users.manage` kann anderen höchstens
die Lobby-Konsole geben – sich selbst oder anderen aber keine Administrator-Rolle.
Systemrollen lassen sich nicht löschen, und der letzte aktive Administrator kann weder gelöscht
noch deaktiviert werden.

## Vorlagen

NexoNet legt bei der Einrichtung drei Rollen an:

| Rolle | Rechte |
| --- | --- |
| Administrator | `*` |
| Moderator | `services.view`, `services.console`, `services.command`, `services.players`, `services.power`, `tasks.view` |
| Beobachter | `services.view`, `tasks.view`, `nodes.view` |

## Beispiele

**Lobby-Supporter**: darf Lobby-Logs lesen und Spieler verschieben, aber nichts starten.

```
services.view@Lobby
services.console@Lobby
services.players@Lobby
```

**Minigame-Entwickler**: darf eigene Plugins auf den Testservern ausprobieren.

```
services.*@Dev*
tasks.view@Dev*
tasks.edit@Dev*
templates.*@Dev
marketplace.use
```

**Build-Team**: arbeitet auf dem statischen Bauserver, auch mit WorldEdit-Schematics.

```
services.view@Build
services.power@Build
services.console@Build
services.command@Build
services.files@Build
```
