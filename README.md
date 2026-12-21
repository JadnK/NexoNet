<p align="center">
  <img src="nexonet-web/public/favicon.svg" width="72" alt="">
</p>

<h1 align="center">NexoNet</h1>

<p align="center">
  Cloud-System für Minecraft-Netzwerke – komplett im Browser bedient.<br>
  Eine Jar, ein Web-Panel, beliebig viele Server.
</p>

<p align="center">
  <a href="https://github.com/JadnK/NexoNet/actions/workflows/build.yml"><img src="https://github.com/JadnK/NexoNet/actions/workflows/build.yml/badge.svg" alt="Build"></a>
  <a href="https://github.com/JadnK/NexoNet/releases/latest"><img src="https://img.shields.io/github/v/release/JadnK/NexoNet?label=Release" alt="Release"></a>
  <img src="https://img.shields.io/badge/Java-21%2B-e3b23c" alt="Java 21+">
  <a href="LICENSE"><img src="https://img.shields.io/github/license/JadnK/NexoNet" alt="Lizenz"></a>
</p>

![Übersicht mit Gleisbild](docs/images/dashboard.png)

NexoNet startet, stoppt und skaliert deine Minecraft-Server automatisch – wie CloudNet,
aber ohne Konsolenbefehle. Alles, was du sonst in einer SSH-Sitzung tippst, machst du im Panel:
Server anlegen, Konsole lesen, Dateien bearbeiten, Plugins hochladen, Spieler verschieben,
Rechte vergeben.

## Was drin ist

**Server verwalten**
- Tasks für Paper, Purpur, Folia, Spigot, Fabric, Velocity, BungeeCord oder eine eigene Jar
- NexoNet lädt die Server-Software selbst (PaperMC, Purpur, Fabric, BuildTools für Spigot) und prüft die Prüfsumme
- Fehlt die passende Java-Version, lädt NexoNet Eclipse Temurin nach – Minecraft 26.x mit Java 25 läuft ohne Handarbeit
- Auto-Scaler: Mindestanzahl online halten, bei vollen Servern hochskalieren, leere wieder stoppen
- Templates, die in Reihenfolge in jeden Server kopiert werden
- Statische Server (Survival-Welten) und dynamische (Minigames, frisch bei jedem Start) – mit dauerhaften Ordnern auch für dynamische, siehe [Server](docs/servers.md)
- Automatischer Neustart nach Abstürzen, Crash-Logs werden aufgehoben

**Im Browser**
- Live-Konsole mit Befehlseingabe und Tab-Vervollständigung (Befehle, Spieler, Server), Dateimanager mit Editor, Upload per Drag & Drop, mehrere Dateien auf einmal löschen
- Plugin-Marktplatz: Modrinth, Hangar und SpigotMC durchsuchen und mit einem Klick in ein Template oder einen laufenden Server installieren
- Spielerliste über das ganze Netzwerk, Spieler kicken oder auf einen anderen Server schicken
- Ränge und Rechte im Spiel: im Panel anlegen, Spielern geben (auch befristet), per LuckPerms auf allen Servern und Proxies – siehe [Ränge](docs/ranks.md)
- MOTD, Wartungsmodus, Spielerlimit, `/hub` – direkt im Panel, ohne Proxy-Neustart
- Proxy-Befehle sperren: `/server`, `/plugins` & Co. nur fürs Team, ohne Extra-Plugin
- Bans und Mutes netzwerkweit, befristet, mit Grund und Verlauf – direkt im Spieler-Fenster
- Discord- und optionale E-Mail-Benachrichtigungen bei Abstürzen, getrennten Nodes, Wartung, Strafen und Updates – siehe [Benachrichtigungen](docs/notifications.md)
- Netzwerk-Datenbank: NexoNet erstellt eine MariaDB oder PostgreSQL in Docker oder verbindet deine eigene; freigegebene Tasks bekommen die Zugangsdaten als Platzhalter (`%nexonet_db_host%` …) in ihren Configs, als Umgebungsvariablen und über die Java-API – siehe [Datenbank](docs/database.md)
- Java-API für eigene Plugins – ohne Panel-Adresse oder Token direkt über die Bridge: Runden mit eigener Map starten, Spieler verschieben, Tasks anlegen, Events; was ein Plugin darf, legst du pro Task fest – siehe [Java-API](docs/plugin-api.md)
- Das Gleisbild zeigt, welcher Proxy auf welche Server verteilt und was gerade läuft

**Benutzer und Rechte**
- Benutzer mit Rollen, Zwei-Faktor-Anmeldung, API-Tokens und optionaler Passwort-Wiederherstellung per E-Mail
- Rechte pro Task oder Template: „Konsole nur für die Lobby“ ist eine Zeile im Rollen-Editor
- Niemand kann Rechte vergeben, die er selbst nicht hat
- Jede Aktion steht im Protokoll – mit Benutzer, Zeit und IP

**Abgesichert gegen Backdoors**
- Unterserver lauschen nur intern (`127.0.0.1` oder privates Netz) und lassen nur Spieler vom eigenen Proxy herein – mit Velocity-Forwarding-Secret oder dem NexoNet-Guard bei BungeeCord
- Die Bridge-Verbindung eines Servers kennt nur ihren eigenen Token und darf nur melden, nicht steuern
- Optional laufen alle Server als eigener Systembenutzer. Ein bösartiges Plugin kommt dann weder an die Panel-Datenbank noch an Templates oder die Server-Jars – siehe [Härtung](docs/hardening.md)

**Mehrere Maschinen**
- Weitere Nodes verbinden sich mit einem eigenen Schlüssel zur Head-Node; Templates und Server-Jars werden automatisch übertragen – siehe [Cluster](docs/cluster.md)

## Schnellstart

Du brauchst einen Linux-Server mit systemd. Java 21 installiert das Skript bei Bedarf mit.

```bash
curl -fsSL https://raw.githubusercontent.com/JadnK/NexoNet/main/packaging/install.sh | sudo bash
```

Das Skript legt Systembenutzer an, installiert NexoNet nach `/opt/nexonet` und startet es als
systemd-Dienst. Am Ende zeigt es den Setup-Code. Öffne `http://<server-ip>:8080`, gib den Code
ein und lege dein Admin-Konto an.

Ohne Skript geht es auch so:

```bash
mkdir nexonet && cd nexonet
curl -fLO https://github.com/JadnK/NexoNet/releases/latest/download/NexoNet.jar
java -jar NexoNet.jar
```

Alle Wege (systemd, Windows, Docker, hinter Nginx) stehen in der [Installationsanleitung](docs/installation.md).

| Port | Wofür | Öffnen? |
| --- | --- | --- |
| 8080 | Web-Panel | ja, oder per Reverse-Proxy mit HTTPS |
| 25565 | Proxy (Spieler) | ja |
| 2560 | Cluster (weitere Nodes) | nur für deine eigenen Nodes |
| 2550, 40000+ | Bridge und Unterserver | nein, bleiben intern |

## Screenshots

| Konsole | Plugins finden |
| --- | --- |
| ![Live-Konsole eines Servers](docs/images/console.png) | ![Plugin-Marktplatz](docs/images/marketplace.png) |

| Task bearbeiten | Einstellungen |
| --- | --- |
| ![Task-Editor](docs/images/task.png) | ![Netzwerk-Einstellungen mit MOTD-Vorschau](docs/images/settings.png) |

## Dokumentation

- [Installation](docs/installation.md) – systemd, Windows, Docker, Reverse-Proxy, Updates, Backups
- [Härtung](docs/hardening.md) – Server als eigener Benutzer, Firewall, HTTPS
- [Cluster](docs/cluster.md) – weitere Nodes anbinden
- [Rechte](docs/permissions.md) – alle Berechtigungen und Beispiele
- [Ränge](docs/ranks.md) – Ränge im Spiel mit LuckPerms
- [Datenbank](docs/database.md) – gemeinsame MariaDB/PostgreSQL für Plugins
- [Server](docs/servers.md) – statisch und dynamisch, Welten tauschen, dauerhafte Ordner
- [Benachrichtigungen](docs/notifications.md) – Meldungen in einen Discord-Kanal
- [API](docs/api.md) – HTTP-API mit API-Tokens
- [Java-API für Plugins](docs/plugin-api.md) – Server aus einem Plugin starten und stoppen, z. B. für BedWars
- [Entwicklung](CONTRIBUTING.md) – selbst bauen und mitarbeiten

## Selbst bauen

```bash
git clone https://github.com/JadnK/NexoNet.git
cd NexoNet
./gradlew build
```

Die fertige Jar liegt in `nexonet-node/build/libs/`. Gradle lädt Node.js für das Panel selbst herunter.

## Lizenz

[MIT](LICENSE) © Jaden Kasche. Minecraft ist eine Marke von Mojang Studios; NexoNet ist kein offizielles Produkt.
