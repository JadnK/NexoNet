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
| `services.console@#Freunde` | Konsole aller Tasks der Kategorie `Freunde` – auch solcher, die später dazukommen |
| `services.*` | alle Service-Rechte für alle Tasks |
| `*` | alles (Administrator) |

Bei Service- und Task-Rechten bezieht sich der Bereich auf den **Task**, bei Template-Rechten auf
das **Template**. Eine Kategorie (`#Freunde`) gilt bei Template-Rechten für die Templates, die Tasks
dieser Kategorie nutzen – die globalen Templates gehören zu keiner Kategorie.

## Task-Einstellungen teilweise sperren

Jeder Teil der Task-Einstellungen hat ein eigenes Recht. Die Rechte sind unabhängig voneinander: Wer nur
`tasks.software@Lobby` hat (und `tasks.view@Lobby`, um den Task zu öffnen), darf genau Software und Version
der Lobby ändern – sonst nichts.

| Recht | Was es freigibt |
| --- | --- |
| `tasks.edit` | Grundeinstellungen: Wartung, Pausieren (Automatisch starten), Whitelist, Lobby und Lobby-Priorität |
| `tasks.resources` | Arbeitsspeicher, Mindest-/Höchstanzahl, Spieler pro Service, Start-Port, Nodes, Startreihenfolge, Auto-Scale |
| `tasks.software` | Server-Software (Art), Version, eigene Jar |
| `tasks.build` | Build. Wechselt jemand mit `tasks.software` die Version, springt der Build auch ohne dieses Recht auf „Neuester“ |
| `tasks.java` | Java-Version, JVM-Voreinstellung, JVM-Flags, Programm-Argumente, Umgebungsvariablen |
| `tasks.advanced` | Templates, dauerhafte Pfade, statisch, ohne Proxy, Netzwerk-Funktionen, Plugin-API, Datenbank-Zugang |
| `tasks.category` | Kategorie (oder `tasks.manage`). Bestimmt mit, wer den Task sieht |

Der **Name** eines Tasks ist nach dem Anlegen fest – Services (`Name-1`), Templates und Rechte hängen an ihm.

Ein Supporter mit `tasks.edit@Lobby` darf so die Lobby in Wartung schicken, aber nicht ihren RAM erhöhen.
Im Panel sieht er die gesperrten Bereiche ausgegraut; der Server lehnt Änderungen daran ab und nennt das
fehlende Recht.

Beim Update bekommen Rollen, die `tasks.edit` hatten, die neuen Rechte mit demselben Bereich dazu, und
Rollen mit `tasks.software` zusätzlich `tasks.java` und `tasks.build` – für sie ändert sich also nichts.
Wer sperren will, nimmt sie danach im Rollen-Editor weg.

## Kategorien und Zugriff pro Benutzer

Jeder Task kann eine **Kategorie** haben (Task bearbeiten → Software → Kategorie), z. B. `Freunde`
für Server, die du nebenbei für Freunde hostest. Tasks ohne Kategorie gehören zum **Netzwerk**.
Gibt es mindestens eine Kategorie, zeigen Übersicht, Services und Tasks oben eine Umschaltung:
Netzwerk, jede Kategorie und Alle. Die Zahlen der Übersicht (Spieler, Services, Tasks) gelten dann
nur für die gewählte Kategorie.

Beim Anlegen oder Bearbeiten eines Benutzers legst du unter **Zugriff** fest, wo seine Rollen
gelten: überall oder nur für bestimmte Kategorien und Tasks. Ein Freund mit der Rolle Moderator und
dem Zugriff „Kategorie Freunde“ hat dort Konsole, Befehle und Neustart – sieht vom Netzwerk aber
nichts, weder Services noch Tasks, Templates oder Spieler. Neue Tasks in der Kategorie sind sofort
mit drin.

- Der Zugriff schränkt nur Task- und Template-Rechte ein. Globale Rechte wie `users.manage` oder
  `ranks.manage` gibt man über die Rollen – oder eben nicht.
- Selbst ein Benutzer mit `*` und beschränktem Zugriff ist kein Administrator.
- Wer selbst beschränkt ist, kann anderen nur Zugriff innerhalb seines eigenen Bereichs geben,
  nur dort Tasks anlegen und löschen und keine Tasks aus seinem Bereich herausschieben.
- Die Kategorie eines Tasks ändern darf nur, wer `tasks.manage` hat. Plugins können sie über die
  Plugin-API nicht ändern.
- Wird der Zugriff eines Benutzers geändert, wird er überall abgemeldet.

Server für Freunde haben oft eigene Plugins und Rechte. Schalte dafür im Task unter Verhalten die
**Netzwerk-Funktionen** aus: Dann bekommen sie weder die Ränge noch die Bans und Mutes des Netzwerks
noch das Template `global-server` (LuckPerms & Co.), und ihr eigenes LuckPerms wird nicht in die Ränge
des Netzwerks übernommen. Neue Tasks in einer Kategorie und neue Tasks „ohne Proxy“ starten so.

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
