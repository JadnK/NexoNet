# HTTP-API

Alles, was das Panel kann, geht auch per API – das Panel nutzt selbst nur diese Schnittstelle.

## Anmeldung

Erstelle unter **Konto → API-Tokens** einen Token. Er hat dieselben Rechte wie dein Konto und wird
nur einmal angezeigt.

```bash
curl -H "Authorization: Bearer nxt_..." https://panel.example.de/api/services
```

Anfragen mit Token brauchen keinen CSRF-Header. Antworten sind JSON; Fehler kommen mit passendem
Statuscode und `{"error": "…"}`.

Für Plugins in Java gibt es eine fertige Bibliothek: [Java-API für Plugins](plugin-api.md).

## Benutzer einladen

`POST /api/users` legt mit `username`, `email`, `roleIds` und `access` ein Konto an. Ohne
`password` wird eine Einladungs-E-Mail versendet; dazu müssen SMTP und die öffentliche
HTTPS-Panel-Adresse eingerichtet sein. Mit `password` wird das Passwort direkt gesetzt.
Bei einem Zustellfehler antwortet die API mit Status 502 und `userCreated: true`: Das Konto
existiert bereits. `POST /api/users/{id}/invitation` versendet einen neuen einmaligen
24-Stunden-Passwort-Link und ersetzt eventuell vorhandene Links.

## Wichtige Endpunkte

**Services**

| Methode | Pfad | Beschreibung |
| --- | --- | --- |
| GET | `/api/services` | Alle sichtbaren Services mit Status, Spielern, Messwerten |
| GET | `/api/services/{name}` | Ein Service |
| POST | `/api/services` | Services starten: `{"task": "BedWars", "count": 2}` |
| POST | `/api/services/{name}/stop` | Stoppen (genauso `restart` und `kill`) |
| POST | `/api/services/{name}/start` | Gestoppten statischen Service wieder starten |

`POST /api/services` nimmt neben `task` und `count` optional `templates`, `env`, `properties`, `memoryMb`
und `maxPlayers` – eigene Einstellungen für die neuen Services (nur dynamische Tasks).
| POST | `/api/services/{name}/command` | Befehl senden: `{"line": "say Hallo"}` |
| GET | `/api/services/{name}/console?lines=200` | Letzte Konsolenzeilen |
| GET | `/api/services/{name}/files?path=plugins` | Ordnerinhalt |
| GET | `/api/services/{name}/files/content?path=server.properties` | Dateiinhalt |
| POST | `/api/services/{name}/files/upload?path=plugins` | Hochladen: Multipart `files`, für Ordner zusätzlich `paths` mit dem relativen Pfad je Datei |
| GET | `/api/services/{name}/plugins` | Installierte Plugins mit Name und Version |

**Tasks**

| Methode | Pfad | Beschreibung |
| --- | --- | --- |
| GET | `/api/tasks` | Alle Tasks |
| POST | `/api/tasks` | Task anlegen |
| PUT | `/api/tasks/{name}` | Task ändern |
| POST | `/api/tasks/{name}/maintenance` | Wartung: `{"enabled": true}` |
| GET | `/api/tasks/{name}/static` | Gespeicherte Daten statischer Services |
| DELETE | `/api/tasks/{name}` | Task löschen (stoppt seine Services) |

**Netzwerk und Spieler**

| Methode | Pfad | Beschreibung |
| --- | --- | --- |
| GET | `/api/overview` | Zahlen für die Übersicht |
| GET | `/api/players` | Alle Spieler im Netzwerk |
| GET | `/api/players/known?q=Name` | Spieler, die schon einmal online waren (auch offline) |
| POST | `/api/players/{uuid}/send` | Auf einen Server schicken: `{"target": "Lobby-2"}` |
| POST | `/api/players/{uuid}/kick` | Kicken: `{"reason": "…"}` |
| POST | `/api/network/broadcast` | Nachricht an alle: `{"message": "<yellow>Neustart in 5 Minuten"}` |

**Ränge (LuckPerms)**

| Methode | Pfad | Beschreibung |
| --- | --- | --- |
| GET | `/api/ranks` | Ränge, Spieler mit Rang, offene Änderungen aus dem Spiel, LuckPerms je Server |
| PUT | `/api/ranks/groups/{name}` | Rang anlegen oder ersetzen: `{"nodes": [{"key": "essentials.fly", "value": true, "contexts": {}}]}` |
| DELETE | `/api/ranks/groups/{name}` | Rang löschen |
| PUT | `/api/ranks/users/{uuid}` | Ränge eines Spielers setzen: `{"name": "Notch", "nodes": [{"key": "group.vip", "value": true, "contexts": {}, "expiry": 1798000000}]}` |
| DELETE | `/api/ranks/users/{uuid}` | Spieler auf `default` zurücksetzen |
| GET | `/api/ranks/lookup?name=Notch` | UUID zu einem Spielernamen |
| POST | `/api/ranks/pending/{id}/accept` | Änderung aus dem Spiel übernehmen (`reject` verwirft sie) |

Einträge sind LuckPerms-Nodes. `contexts` darf `nexonet-task`, `nexonet-service`, `server` und `world`
enthalten, `expiry` ist ein Unix-Zeitstempel in Sekunden. Siehe [Ränge](ranks.md).

**Strafen**

| Methode | Pfad | Beschreibung |
| --- | --- | --- |
| GET | `/api/punishments` | Alle aktiven Bans und Mutes (`?uuid=` = Verlauf eines Spielers) |
| POST | `/api/punishments` | `{"kind": "ban", "uuid": "…", "name": "Notch", "reason": "Cheating", "duration": 86400}` – Dauer in Sekunden oder als Text wie `"30m"`, `"1d 12h"`, `"2w"`, `"3mo"` (Zahl ohne Einheit = Minuten); 0 = dauerhaft |
| POST | `/api/punishments/{id}/revoke` | Strafe aufheben |

**Software und Marktplatz**

| Methode | Pfad | Beschreibung |
| --- | --- | --- |
| GET | `/api/software/{type}/versions` | Versionen, z. B. `paper`, `velocity` |
| GET | `/api/marketplace/search?source=modrinth&q=luckperms` | Plugins suchen (`modrinth`, `hangar`, `spigot`) |
| POST | `/api/marketplace/install` | Installieren, siehe unten |
| GET | `/api/jobs/{id}` | Status eines Downloads |

```json
{
  "source": "modrinth",
  "projectId": "Vebnzrzj",
  "targetType": "template",
  "targetName": "Lobby"
}
```

`targetType` ist `template` oder `service`. Ohne `versionId` nimmt NexoNet die neueste passende Version.

### Netzwerk-Datenbank

Alle Endpunkte brauchen das Recht `database.manage`. Mehr in [Datenbank](database.md).

| Methode | Pfad | Zweck |
| --- | --- | --- |
| GET | `/api/database` | Status, Adresse, Datenbanken, Zugang pro Task (`?secrets=true` mit Passwort) |
| POST | `/api/database/managed` | `{"kind":"mariadb"}` – NexoNet erstellt sie in Docker (läuft im Hintergrund, `busy` zeigt den Stand) |
| POST | `/api/database/external` | `{"kind","host","port","database","user","password"}` – vorhandene verbinden |
| POST | `/api/database/test` | Verbindung testen |
| POST | `/api/database/disconnect` | Trennen (ein erstellter Container wird gestoppt, Daten bleiben) |
| POST | `/api/database/container/{stop\|start}` | Erstellten Container stoppen oder starten |
| POST | `/api/database/databases` | `{"name":"luckperms"}` – weitere Datenbank anlegen |
| PUT | `/api/database/access` | `{"tasks":{"Lobby":true}}` – Datenbank-Zugang pro Task |
| GET | `/api/database/connection` | Zugangsdaten (für `NexoNetApi.builder()…database()`) |

## Beispiel: Wartung per Skript

```bash
#!/usr/bin/env bash
API=https://panel.example.de/api
AUTH="Authorization: Bearer $NEXONET_TOKEN"

curl -fsS -H "$AUTH" -H "Content-Type: application/json" \
  -d '{"message":"<red>Das Netzwerk geht in 5 Minuten in Wartung"}' $API/network/broadcast
sleep 300
for task in Lobby BedWars; do
  curl -fsS -H "$AUTH" -H "Content-Type: application/json" \
    -d '{"enabled":true}' $API/tasks/$task/maintenance
done
```

## Live-Updates

Das Panel bekommt Änderungen über einen WebSocket auf `/api/ws`. Nach dem Verbinden abonniert
der Client Themen:

```json
{"type": "sub", "topic": "services"}
{"type": "sub", "topic": "console:Lobby-1"}
```

Themen: `services`, `nodes`, `jobs`, `tasks`, `audit`, `console:<service>`. Für jedes Thema gelten
dieselben Rechte wie bei den HTTP-Endpunkten.
