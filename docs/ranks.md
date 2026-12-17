# Ränge im Spiel (LuckPerms)

NexoNet verwaltet die Ränge und Rechte deiner Spieler zentral im Panel und schreibt sie über
[LuckPerms](https://luckperms.net) auf jeden Server und jeden Proxy. Eine MySQL-Datenbank oder ein
Messaging-Dienst für LuckPerms ist nicht nötig: Die NexoNet-Bridge, die ohnehin auf jedem Server läuft,
überträgt die Ränge.

## Einrichten

1. Panel → **Ränge** → **LuckPerms installieren**. NexoNet lädt LuckPerms von Modrinth in die
   Templates `global-server` (Paper-Version) und `global-proxy` (Velocity- oder BungeeCord-Version,
   je nach Einstellung *Netzwerk → Proxy*).
2. Server und Proxies neu starten. Oben auf der Seite steht danach, auf welchen Servern LuckPerms läuft.

Tasks, die das globale Template nicht benutzen, bekommen LuckPerms nicht automatisch. Leg die Jar dann
in das Template des Tasks – über den Marktplatz oder per Upload. Statische Server bekommen LuckPerms aus
`global-server` beim nächsten Start.

## Ränge

Unter **Ränge** legst du Ränge an und bearbeitest sie:

| Feld | In LuckPerms |
| --- | --- |
| Name | Gruppenname (`a–z`, `0–9`, `_`, `-`) |
| Anzeigename | `displayname.<text>` |
| Gewicht | `weight.<zahl>` – höher gewinnt bei Prefix und Rechten |
| Prefix / Suffix | `prefix.<gewicht>.<text>` mit `&`-Farbcodes; die Vorschau zeigt, wie es im Chat aussieht |
| Erbt von | `group.<rang>` |
| Rechte | beliebige Berechtigungen, erlaubt oder verboten |

Bei jedem Recht wählst du unter **Gilt auf**, ob es überall gilt oder nur auf den Servern eines Tasks.
Dafür meldet die Bridge LuckPerms die Kontexte `nexonet-task=<Task>` und `nexonet-service=<Server>`.
Beispiel: `essentials.fly` nur auf `Lobby` erlauben. Im Spiel kannst du die Kontexte auch selbst nutzen,
etwa `/lp group vip permission set essentials.fly true nexonet-task=Lobby`.

Beim Eintippen einer Berechtigung schlägt das Panel alles vor, was LuckPerms auf den laufenden Servern
kennt – von Plugins registriert oder schon einmal geprüft.

**Mehrere einfügen** nimmt eine Liste an, eine Berechtigung pro Zeile; ein `-` davor verbietet sie.

Den Rang `default` gibt es immer. Er gehört zu LuckPerms und lässt sich bearbeiten, aber nicht löschen.
Wird ein Rang gelöscht, entfernt NexoNet auch die Vererbung von ihm aus allen anderen Rängen und Spielern.

## Spieler

Unter **Spieler** gibst du einen Spielernamen ein. NexoNet sucht ihn zuerst auf den laufenden Servern,
dann bei Mojang – der Spieler muss also nicht online sein. Ränge lassen sich dauerhaft oder für
1, 7, 30 oder 90 Tage vergeben; LuckPerms nimmt sie nach Ablauf selbst wieder weg.
**Zurücksetzen** lässt dem Spieler nur noch `default`.

## Spieler verwalten

Unter **Spieler** öffnet ein Klick ein Fenster pro Spieler – online wie offline:

- **Übersicht**: wo er gerade ist (oder wann er zuletzt da war), UUID, verschieben und kicken.
- **Ränge**: Ränge geben oder nehmen, auch befristet.
- **Eigene Rechte**: Rechte nur für diesen Spieler, erlaubt oder verboten, überall oder nur auf einem Task,
  auch befristet. Ein verbotenes eigenes Recht schlägt ein Recht aus einem Rang.

Spieler mit eigenen Rechten tragen in allen Listen die Markierung „eigene Rechte“; unter
*Alle Spieler* filtert „Nur mit eigenen Rechten“ danach. *Alle Spieler* zeigt jeden, der schon einmal im
Netzwerk war. Wer noch nie da war, findest du über „… bei Mojang suchen“.

## Bans und Mutes

Im Fenster eines Spielers unter **Strafen** bannst oder mutest du ihn netzwerkweit – für 1 Stunde, 1 Tag,
7 oder 30 Tage oder dauerhaft, immer mit Grund. Der Spieler sieht den Grund und wie lange die Strafe gilt.

- **Ban**: Der Proxy lässt ihn nicht mehr rein. Ist er online, fliegt er sofort raus.
- **Mute**: Er kann nicht chatten und keine Privatnachrichten schreiben (`/msg`, `/tell`, `/r`, `/me`, …).
  Das prüft der Server, auf dem er ist, weil Velocity signierte Chatnachrichten nicht abfangen kann.

Eine neue Strafe derselben Art ersetzt die alte. **Aufheben** beendet sie sofort; der Verlauf bleibt
stehen. *Spieler → Gebannt & gemutet* zeigt alles, was gerade gilt. Dafür braucht man `players.punish`.

## Änderungen aus dem Spiel

NexoNet ist die Quelle der Ränge. Ändert jemand im Spiel etwas mit `/lp` (oder ein Plugin über die
LuckPerms-API), gilt das zuerst nur auf diesem einen Server. Die Änderung erscheint im Panel unter
**Aus dem Spiel**, mit allem, was hinzukam oder wegfiel:

- **Übernehmen** speichert sie in NexoNet und verteilt sie auf alle Server.
- **Verwerfen** setzt den Server auf den Stand von NexoNet zurück. Eine im Spiel neu angelegte Gruppe
  wird dort wieder gelöscht.

Das ist Absicht: Ein Server mit einem bösartigen Plugin könnte sich sonst selbst `*` geben, und das
würde im ganzen Netzwerk gelten. Wer es bequemer will, schaltet
*Änderungen aus dem Spiel automatisch übernehmen* ein. Dann reicht allerdings LuckPerms-Zugriff auf
einem einzigen Server, um Ränge für alle zu ändern.

## Vorhandene LuckPerms-Daten übernehmen

Hat ein Server schon eine LuckPerms-Datenbank (z. B. `plugins/LuckPerms/luckperms-h2-v2.mv.db` von
einem bestehenden CityBuild), überschreibt NexoNet davon nichts. Beim ersten Abgleich erscheinen
die Ränge und Spieler mit eigenen Rängen unter **Aus dem Spiel** mit der Markierung **Import** –
auch der Rang `default`, wenn er dort Rechte hat:

- **Übernehmen** holt den Stand ins Panel und verteilt ihn auf alle Server.
- **Verwerfen** heißt: Auf diesem Server gilt ab jetzt NexoNets Stand, die Daten dort werden ersetzt
  oder gelöscht. Das Panel fragt vorher nach.

Mit **Alle übernehmen** geht es bei vielen Einträgen in einem Schritt. Spieler, die nur einzelne
Rechte ohne Rang haben, werden nicht als Import erkannt – gib ihnen danach einen Rang im Panel.

Die Datenbank tauschst du nur bei gestopptem Server aus, sonst schreibt LuckPerms beim Stoppen den
alten Stand zurück. Mit `services.runAsUser` die Rechte danach wieder setzen (siehe [Härtung](hardening.md)).

## Rechte im Panel

| Recht | Erlaubt |
| --- | --- |
| `ranks.view` | Ränge, Spieler-Ränge und offene Änderungen sehen |
| `ranks.manage` | Ränge anlegen, ändern und löschen, Spielern Ränge geben, Änderungen aus dem Spiel übernehmen |

`ranks.manage` heißt praktisch Operator-Rechte im Spiel: Wer es hat, kann sich selbst `*` geben.
Vergib es so vorsichtig wie `settings.manage`. „LuckPerms installieren“ braucht zusätzlich
`templates.plugins` für `global-server` und `global-proxy`.

## Wie es technisch läuft

- NexoNet speichert die Ränge als LuckPerms-Einträge in seiner eigenen Datenbank.
- Bei jeder Änderung und wenn sich ein Server verbindet, schickt NexoNet den vollständigen Stand an die
  Bridges. Die Bridge schreibt ihn über die LuckPerms-API in den Speicher von LuckPerms auf diesem Server.
- Von NexoNet verwaltete Gruppen und Spieler tragen den Meta-Eintrag `nexonet.managed`.
- Läuft auf einem Server kein LuckPerms, tut die Bridge dort nichts – der Rest von NexoNet läuft normal weiter.
