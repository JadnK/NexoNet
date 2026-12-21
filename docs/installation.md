# Installation

NexoNet ist eine einzelne Jar. Sie enthält das Web-Panel, die Bridge-Plugins für die Server
und alles, was zum Laden der Server-Software nötig ist.

**Voraussetzungen**

- Java 21 oder neuer für NexoNet selbst. Für Server, die eine andere Java-Version brauchen,
  lädt NexoNet Eclipse Temurin automatisch herunter.
- Linux empfohlen (Debian, Ubuntu, Rocky, Arch …). Windows funktioniert für Tests und kleine Netzwerke.
- Pro Minecraft-Server etwa 1–2 GB RAM, NexoNet selbst braucht rund 300 MB.

## Linux mit Installationsskript

```bash
curl -fsSL https://raw.githubusercontent.com/JadnK/NexoNet/main/packaging/install.sh | sudo bash
```

Das Skript

1. installiert Java 21, falls keins da ist (apt, dnf oder pacman),
2. legt die Systembenutzer `nexonet` (NexoNet selbst) und `nexonet-mc` (die Minecraft-Server) an,
3. lädt die aktuelle Jar nach `/opt/nexonet`,
4. richtet sudo so ein, dass NexoNet Server als `nexonet-mc` starten darf – und sonst nichts,
5. installiert und startet den systemd-Dienst `nexonet`,
6. zeigt den Setup-Code.

Optionen (dafür das Skript erst herunterladen):

```bash
curl -fsSLO https://raw.githubusercontent.com/JadnK/NexoNet/main/packaging/install.sh
sudo bash install.sh --version 1.0.0       # bestimmte Version statt der neuesten
sudo bash install.sh --jar ./NexoNet.jar # lokale Jar statt Download
sudo bash install.sh --port 8090           # anderer Panel-Port
sudo bash install.sh --no-runas            # Server laufen als nexonet (nicht empfohlen)
```

Danach `http://<server-ip>:8080` öffnen, den Setup-Code eingeben und das Admin-Konto anlegen.
Bis die Einrichtung abgeschlossen ist, steht der Code auch in `/opt/nexonet/setup-token.txt`;
danach löscht NexoNet die Datei.

## Linux von Hand

```bash
sudo groupadd --system nexonet
sudo useradd --system --gid nexonet --home-dir /opt/nexonet --shell /usr/sbin/nologin nexonet
sudo mkdir -p /opt/nexonet
sudo curl -fL -o /opt/nexonet/NexoNet.jar \
  https://github.com/JadnK/NexoNet/releases/latest/download/NexoNet.jar
sudo chown -R nexonet:nexonet /opt/nexonet
sudo chmod 750 /opt/nexonet
sudo cp packaging/nexonet.service /etc/systemd/system/
sudo systemctl daemon-reload
sudo systemctl enable --now nexonet
journalctl -u nexonet -f    # zeigt den Setup-Code
```

Damit laufen die Server als derselbe Benutzer wie NexoNet. Für Netzwerke, auf denen andere Leute
Plugins hochladen, richte zusätzlich den getrennten Server-Benutzer ein: [Härtung](hardening.md).

## Zum Ausprobieren

```bash
mkdir nexonet && cd nexonet
curl -fLO https://github.com/JadnK/NexoNet/releases/latest/download/NexoNet.jar
java -jar NexoNet.jar
```

NexoNet legt seine Dateien im aktuellen Ordner an. Beenden mit `stop` oder Strg+C – laufende
Server werden sauber heruntergefahren.

## Windows

1. Java 21 installieren, z. B. [Temurin](https://adoptium.net/).
2. `NexoNet.jar` in einen eigenen Ordner legen, z. B. `C:\NexoNet`.
3. Eine `start.bat` daneben anlegen:

   ```bat
   @echo off
   java -jar NexoNet.jar
   pause
   ```

4. Doppelklick, Panel unter `http://localhost:8080` öffnen.

Die Windows-Firewall fragt beim ersten Start nach Java. Erlaube nur „Private Netzwerke“, solange
du nur im LAN testest. `services.runAsUser` gibt es unter Windows nicht.

## Docker

```bash
git clone https://github.com/JadnK/NexoNet.git
cd NexoNet
docker compose up -d
docker compose logs -f   # zeigt den Setup-Code
```

Die Daten liegen im Volume `nexonet-data`. In Docker laufen alle Server im selben Container und
als derselbe Benutzer; die Trennung aus der Härtungsanleitung gibt es dort nicht. Für Netzwerke mit
fremden Plugins ist die systemd-Installation die bessere Wahl.

## Hinter Nginx oder Nginx Proxy Manager

Das Panel sollte im Internet nur per HTTPS erreichbar sein. Beispiel für Nginx:

```nginx
server {
    listen 443 ssl http2;
    server_name panel.example.de;

    ssl_certificate     /etc/letsencrypt/live/panel.example.de/fullchain.pem;
    ssl_certificate_key /etc/letsencrypt/live/panel.example.de/privkey.pem;

    client_max_body_size 512m;   # Plugin- und Welt-Uploads

    location / {
        proxy_pass http://127.0.0.1:8080;
        proxy_http_version 1.1;
        proxy_set_header Upgrade $http_upgrade;     # Live-Konsole (WebSocket)
        proxy_set_header Connection "upgrade";
        proxy_set_header Host $host;
        proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
        proxy_set_header X-Forwarded-Proto $scheme;
        proxy_read_timeout 1h;
    }
}
```

In Nginx Proxy Manager: Proxy-Host auf `127.0.0.1:8080`, „Websockets Support“ einschalten,
SSL-Zertifikat anfordern und „Force SSL“ aktivieren.

Dann in `/opt/nexonet/config.json`:

```json
"web": {
  "host": "127.0.0.1",
  "port": 8080,
  "trustForwardedHeaders": true,
  "secureCookies": true
}
```

`host: 127.0.0.1` sorgt dafür, dass das Panel nur noch über den Reverse-Proxy erreichbar ist.
`trustForwardedHeaders` lässt NexoNet die echte IP im Protokoll und bei der Login-Sperre sehen –
schalte es nur ein, wenn wirklich ein Reverse-Proxy davor sitzt.

## Firewall

Mit ufw auf einer einzelnen Maschine:

```bash
sudo ufw allow 22/tcp
sudo ufw allow 25565/tcp   # Spieler
sudo ufw allow 443/tcp     # Panel über Reverse-Proxy (oder 8080 ohne)
sudo ufw enable
```

Die Ports der Unterserver (ab 40000) und der Bridge (2550) gehören nicht in die Firewall –
sie lauschen ohnehin nur auf `127.0.0.1`. Den Cluster-Port 2560 öffnest du nur für deine
eigenen Nodes, siehe [Cluster](cluster.md).

## config.json

Liegt im Datenordner und wird beim ersten Start angelegt. Änderungen gelten nach einem Neustart.
Netzwerk-Einstellungen wie MOTD oder Spielerlimit stehen nicht hier, sondern im Panel.

| Schlüssel | Standard | Bedeutung |
| --- | --- | --- |
| `name` | `node-1` | Name dieser Node |
| `web.host` / `web.port` | `0.0.0.0` / `8080` | Adresse des Panels |
| `web.trustForwardedHeaders` | `false` | `X-Forwarded-For` eines Reverse-Proxys auswerten |
| `web.secureCookies` | `false` | Sitzungs-Cookie nur über HTTPS senden |
| `network.publicHost` | `0.0.0.0` | Adresse, an die Proxies binden |
| `network.internalHost` | `127.0.0.1` | Adresse der Unterserver. Im Cluster die private IP dieser Node, nie eine öffentliche |
| `network.bridgePort` | `2550` | Interner Port, an den sich die Bridge-Plugins melden |
| `cluster.port` | `2560` | Port für weitere Nodes (nur Head-Node) |
| `resources.maxMemoryMb` | RAM − 1,5 GB | Arbeitsspeicher, den Server auf dieser Node zusammen nutzen dürfen |
| `resources.maxServices` | `64` | Höchstzahl Server auf dieser Node |
| `resources.hostServices` | `true` | `false` = diese Node startet selbst keine Server |
| `services.runAsUser` | leer | Linux: Server als dieser Benutzer starten, siehe [Härtung](hardening.md) |
| `services.stopTimeoutSeconds` | `30` | Wartezeit, bevor ein Server beim Stoppen hart beendet wird |
| `services.consoleBufferLines` | `2000` | Konsolenzeilen pro Server im Speicher |
| `services.keepCrashLogs` | `true` | Logs abgestürzter Server unter `services/crashes` aufheben |
| `services.autoDownloadJava` | `true` | Fehlende Java-Versionen automatisch laden |

## Befehle auf der Konsole

Für Notfälle, wenn das Panel nicht erreichbar ist. Dienst stoppen und NexoNet im Vordergrund starten:

```bash
sudo systemctl stop nexonet
sudo -u nexonet sh -c 'umask 0027; java -jar /opt/nexonet/NexoNet.jar --data /opt/nexonet'
```

```
status                       Übersicht
stop                         Node beenden (stoppt alle Server)
reset-password <benutzer>    Neues Zufallspasswort setzen
reset-2fa <benutzer>         Zwei-Faktor-Anmeldung entfernen
enable-user <benutzer>       Deaktiviertes Konto wieder aktivieren
setup-code                   Setup-Code erneut anzeigen
version                      Version anzeigen
```

## Update

**Im Panel:** NexoNet sucht alle 6 Stunden auf GitHub nach einer neuen Version. Gibt es eine, fragt
das Panel Admins beim Öffnen, ob sie installiert werden soll („Später“ blendet sie bis zur nächsten
Version aus). NexoNet lädt die Jar, prüft sie gegen die `SHA256SUMS` des Releases, stoppt alle
Server sauber und startet neu – als systemd-Dienst über `Restart=on-failure`, sonst startet es sich
selbst im selben Terminal neu. Worker-Nodes sehen beim Wiederverbinden die neue Version der
Head-Node und aktualisieren sich selbst. Abschalten lässt sich die Suche unter Einstellungen → Updates.

In Docker geht das nicht – dort `docker compose build --pull && docker compose up -d`.

**Von Hand:** Das Installationsskript erneut ausführen – es behält Konfiguration und Daten, tauscht nur die Jar
und startet den Dienst neu. Von Hand:

```bash
sudo systemctl stop nexonet
sudo curl -fL -o /opt/nexonet/NexoNet.jar \
  https://github.com/JadnK/NexoNet/releases/latest/download/NexoNet.jar
sudo chown nexonet:nexonet /opt/nexonet/NexoNet.jar
sudo systemctl start nexonet
```

Die Datenbank wird beim Start automatisch auf den neuen Stand gebracht. Weitere Nodes müssen
dieselbe Version haben; aktualisiere sie direkt danach genauso.

## Häufige Probleme

**Schwarzer Bildschirm nach einem Update.** Ab 1.7.2 behoben: Das Panel wird nicht mehr im Browser
zwischengespeichert, und lädt ein Skript nicht, lädt sich die Seite einmal selbst neu. Bei älteren
Versionen hilft Strg+Umschalt+F5.

**Oben rechts steht „Verbinde“ oder „Abfrage“ statt „Live“.** Der Reverse-Proxy lässt den WebSocket
für Live-Updates nicht durch. Im Nginx Proxy Manager beim Proxy-Host „Websockets Support“ einschalten,
bei eigenem Nginx die beiden Zeilen `proxy_set_header Upgrade` und `Connection` aus dem Beispiel oben
eintragen. Das Panel merkt das selbst und zeigt einen Hinweis in der Übersicht; bis dahin aktualisiert
es alle paar Sekunden per HTTP („Abfrage“). Beim Darüberfahren über die Anzeige steht der genaue Grund.

**Template anlegen oder Datei ändern geht nicht („darf … nicht schreiben“).** Der Ordner gehört einem
anderen Benutzer – meist, weil er per SSH/SFTP als `root` oder als eigener Benutzer angelegt wurde.
NexoNet läuft als `nexonet` und nennt den Befehl in der Meldung und beim Start im Log, z. B.:

```bash
sudo chown -R nexonet:nexonet /opt/nexonet/templates
```

Wer weiter per SFTP hochladen will, gibt sich und NexoNet gemeinsam Rechte – siehe
[Absicherung](hardening.md).

## Backup

Im Panel unter **Backups** können manuell gestoppte statische Services auf Head und Worker
gesichert und die letzten fünf Archive heruntergeladen werden. Während der Sicherung dürfen
Dateien nicht außerhalb des Panels verändert werden. Worker müssen dieselbe Version wie der Head
verwenden. Zeitpläne sichern ausschließlich bereits manuell gestoppte statische Services;
laufende Services werden nicht gestoppt und fehlgeschlagene Versuche nach fünf Minuten wiederholt.
Der letzte Status erscheint im Backup-Bereich. Für ein komplettes Backup siehe
[Vollständiger Export und Import](#vollständiger-export-und-import).
Die Wiederherstellung ist bei manuell gestoppten statischen Services auf Head und Worker möglich.
Die bisherigen Dateien bleiben als `.nexonet-previous-...` im statischen Service-Verzeichnis der
jeweiligen Node erhalten; der Pfad erscheint im Auftrag. Bei einem Verbindungsabbruch kann das
Ergebnis unklar sein: den Service gestoppt lassen und den Auftrag sowie die Dateien auf der Node
prüfen. Bei Unterbrechung des Verzeichnistauschs verhindert eine Datei
`.nexonet-restore-pending-<servicename>` den Start. Ihr Inhalt nennt den Service-, den alten und den
entpackten Backup-Ordner. Zuerst die Dateien manuell prüfen und den gewünschten Stand unter dem
Service-Namen wiederherstellen, erst danach die Markierung entfernen. Die Markierung schützt nicht
garantiert gegen Datenverlust durch einen Stromausfall oder Dateisystemfehler.
Worker laden das Archiv in eine temporäre Datei im Node-Datenverzeichnis; nach einem Prozessabbruch
kann eine `.nexonet-backup-restore-*.zip` zurückbleiben, die sensible Daten enthält und nach Prüfung
entfernt werden sollte. Die Übertragung ist auf 55 Minuten und 1 TiB Archivgröße begrenzt; das
entpackte Archiv darf ebenfalls höchstens 1 TiB groß sein.
Der Zugriff erfordert das Recht `backup.manage`; Backups können sensible Daten enthalten.
Benutzer mit eingeschränktem Zugriff sehen und bedienen nur Backups ihrer freigegebenen Tasks;
die Datenbanksicherung und der vollständige Export bleiben Konten ohne Einschränkung vorbehalten.
Downloads werden im Protokoll vermerkt.

Für dynamische Tasks können manuelle und tägliche Backups erstellt werden. Dafür den Task
deaktivieren und seine Services vollständig stoppen; alle registrierten Worker müssen verbunden
sein und dieselbe NexoNet-Version verwenden. Das Archiv enthält `task.json`, die wirksamen
Templates unter `templates/` und die dauerhaften Task-Dateien jeder Node unter
`nodes/<Node>/persistent/`. Temporäre Laufzeitverzeichnisse und ungespeicherte Daten laufender
Services sind nicht enthalten. Während eines Backups weder Templates noch dauerhafte Dateien
ändern, auch nicht im Panel; Änderungen werden bestmöglich erkannt, aber kein Dateisystem-Snapshot
erstellt. Der Task bleibt deaktiviert. Zeitpläne stoppen Services nicht und wiederholen fehlgeschlagene
Versuche nach fünf Minuten. Die letzten fünf Archive pro Task liegen unter `backup/.dynamic/`.

**Wiederherstellen** zeigt vorher, was das Archiv enthält: die Templates mit den Tasks, die sie
ebenfalls nutzen, und die Nodes mit ihrem Verbindungsstatus. Templates, die nur dieser Task nutzt,
sind vorausgewählt; gemeinsam genutzte Templates werden nur ersetzt, wenn du sie auswählst und alle
Tasks, die sie verwenden, gestoppt sind. Diese Tasks bleiben während der Wiederherstellung gesperrt.
Jede registrierte Node muss verbunden sein oder ausdrücklich ausgelassen werden; eine Node aus dem
Backup, die nicht mehr registriert ist, wird nur ausdrücklich ausgelassen. Eine Node ohne Daten im
Backup bekommt einen leeren dauerhaften Ordner.

Der Ablauf ist zweistufig: Zuerst werden alle Teile auf allen Nodes vorbereitet und entpackt, dann
nacheinander getauscht (dauerhafte Dateien, Templates, Task-Konfiguration). Schlägt ein Schritt fehl,
werden die bereits getauschten Teile zurückgerollt. Die bisherigen Dateien bleiben als
`.nexonet-previous-<Name>-<ID>` neben dem Original erhalten; die Pfade stehen im Job. Bleibt nach
einem Absturz eine `.nexonet-restore-pending-<Name>`-Markierung zurück, startet der Task bzw. wird
das Template nicht verwendet, bis die Dateien geprüft und die Markierung entfernt ist. Der Task ist
nach der Wiederherstellung deaktiviert.

Unter **NexoNet-Datenbank** lässt sich zusätzlich ein konsistenter SQLite-Snapshot der laufenden
Head-Node erstellen und herunterladen. Er berücksichtigt bereits bestätigte WAL-Daten, wird auf
Integrität geprüft und separat unter `backup/.system/database/` gespeichert; die letzten fünf
Archive bleiben erhalten. Er enthält Benutzerkonten, Sitzungen und vertrauliche Einstellungen.
Er enthält **keine** Node-Konfiguration, Templates, Serverdateien oder Netzwerkdatenbank und ist
deshalb kein vollständiges NexoNet-Backup. Nach einem
Prozessabbruch können temporäre `.database-snapshot-*`-Ordner unter `backup/` zurückbleiben, die
ebenfalls vertrauliche Daten enthalten.

### Backup beim nächtlichen Neustart

Im Task unter **Automatischer Neustart** sorgt **Beim Neustart ein Backup erstellen** dafür, dass
zur Neustart-Zeit statt eines einfachen Neustarts gesichert wird. Ablauf:

1. Vorwarnung und Spieler-Verschiebung wie beim normalen Neustart.
2. Der Task wird gesperrt (auch für die automatische Skalierung), alle seine Services werden gestoppt.
3. Statische Tasks: Jeder statische Server des Tasks wird gesichert, auch manuell angehaltene; die
   letzten fünf Backups pro Server bleiben. Dynamische Tasks: Konfiguration, Templates und dauerhafte
   Dateien aller Nodes, ohne dass der Task deaktiviert werden muss.
4. Die Sperre wird aufgehoben. Statische Server, die vorher liefen, starten wieder; dynamische
   Tasks starten wie eingestellt.

Schlägt das Backup fehl (z. B. weil eine Node offline ist), starten die Server trotzdem. Der Job
endet dann als fehlgeschlagen, der Grund steht unter **Backups → Geplante Backups** und im Protokoll.

### Vollständiger Export und Import

Unter **Backups → Vollständiger Export** entsteht ein Archiv mit dem ganzen NexoNet: Datenbank
(Benutzer, Rollen, Tasks, Einstellungen, Node-Zugänge), `config.json`, Templates, eigene Software
unter `software/custom/`, die Dateien aller statischen Services und die dauerhaften Task-Dateien
aller Nodes. Eine verwaltete Netzwerk-Datenbank wird als SQL-Dump mitgesichert. Voraussetzungen:

- Alle Services sind gestoppt – oder du lässt sie vom Export stoppen. Dann werden zuerst Starts
  gesperrt, Spieler benachrichtigt und alle Services gestoppt; danach starten die Tasks wie nach jedem
  Stopp wieder. Während des Exports nimmt das Panel keine Änderungen an (HTTP 423).
- Jede registrierte Node ist verbunden – oder wird ausdrücklich ausgelassen. Ausgelassene Nodes
  stehen im Manifest. Liegt ein statischer Service auf einer nicht registrierten Node, bricht der
  Export ab.
- Eine externe Netzwerk-Datenbank kann NexoNet nicht sichern. Der Export läuft dann nur, wenn du
  bestätigst, dass sie fehlt; das wird im Manifest vermerkt.

Das Recht `settings.manage` und ein Konto ohne Zugriffseinschränkung sind nötig. Die Archive liegen
unter `backup/.export/` und enthalten Passwort-Hashes und Zugangsdaten.

**Import:** nur in einer neuen Installation. Im Einrichtungsschritt **Aus einem Export
wiederherstellen** wählen, Setup-Code und Archiv angeben. NexoNet prüft das Archiv vollständig
(Format, Version nicht neuer als die installierte, Datenbank-Integrität, alle im Manifest genannten
Teile vorhanden) und startet dann neu. Beim Start werden die Daten übernommen, bevor Konfiguration
und Datenbank geladen werden; gibt es zu diesem Zeitpunkt schon ein Konto, wird nichts verändert.
Schlägt die Übernahme fehl, wird der vorherige Stand zurückgelegt und der Grund im
Einrichtungsschritt angezeigt. Die neue Head-Node übernimmt den Node-Namen der alten; Ports und
Adressen der neuen Maschine bleiben.

Daten für Worker-Nodes werden beim Import zurückgehalten und zugestellt, sobald sich die jeweilige
Node verbindet (auch manuell unter **Backups → Import**). Bis dahin starten auf dieser Node keine
Services, für die noch Daten ausstehen. Die Worker müssen dafür auf die neue Head-Node zeigen
(`cluster.headAddress` in ihrer `config.json`); ihre Zugangsdaten sind im Export enthalten. Die
Datenbank-Dumps spielst du unter **Backups → Import** in den verwalteten Container ein.

Wichtig sind:

| Pfad | Inhalt |
| --- | --- |
| `nexonet.db` | Benutzer, Rollen, Tasks, Einstellungen, Protokoll |
| `config.json` | Node-Konfiguration inklusive Cluster-Secret |
| `templates/` | Deine Templates und Plugins |
| `services/static/` | Welten und Daten statischer Server |

`software/`, `java/` und `cache/` lädt NexoNet bei Bedarf neu. Für ein konsistentes Backup der
Datenbank im laufenden Betrieb:

```bash
sudo -u nexonet sqlite3 /opt/nexonet/nexonet.db ".backup '/opt/nexonet/backup.db'"
```

## Discord

Unter **Discord** (Recht `discord.manage`) verbindest du einen vorhandenen Bot mit dem Netzwerk.

1. Im [Developer Portal](https://discord.com/developers/applications) unter **Bot** den Token kopieren
   und optional **Server Members Intent** einschalten (dann kommen Rollen-Änderungen sofort an,
   sonst spätestens nach fünf Minuten).
2. Den Bot mit den Scopes `bot` und `applications.commands` einladen, mit den Rechten
   *Rollen verwalten*, *Nachrichten senden* und *Links einbetten*. Die Rolle des Bots muss über
   allen Rollen stehen, die er vergeben soll.
3. Token, Server-ID und optional den Status-Kanal eintragen, aktivieren, speichern.

NexoNet legt auf dem Server nur den Befehl `/mc-verify` an und ändert keine anderen Befehle des Bots.
Läuft der Bot zusätzlich woanders (Tickets o. ä.), bekommen beide Programme die Ereignisse; jedes
beantwortet nur seine eigenen Befehle.

**Verifizieren:** `/mc-verify` in Discord → nur der Spieler sieht die Antwort mit einem Code →
`/dc-verify CODE` im Spiel (auf dem Proxy). Der Code gilt 5 Minuten und nur einmal, pro Spieler
sind fünf Versuche pro Minute erlaubt. `/dc-verify` ohne Code zeigt die aktuelle Verknüpfung.

**Ränge und Rollen:** Pro Zuordnung *Rang → Rolle*, *Rolle → Rang* oder *beide Richtungen*. Übertragen
wird nur, was sich seit dem letzten Abgleich geändert hat: Rollen, die du in Discord von Hand gibst
oder nimmst, bleiben so, auch wenn der Spieler den passenden Rang nicht hat. Es zählen nur die Ränge,
die ein Spieler selbst bekommen hat – geerbte nicht. Wer Owner bekommt, erhält also nur die
Owner-Rolle, nicht zusätzlich die Rollen der Ränge, von denen Owner erbt. `default` zählt nur bei
Spielern ohne eigenen Rang. Eine Rolle nimmt nur Ränge wieder weg, die sie selbst gegeben
hat. Beim Lösen einer Verknüpfung bleiben die Discord-Rollen, wie sie sind.

## Deinstallieren

```bash
sudo systemctl disable --now nexonet
sudo rm /etc/systemd/system/nexonet.service /etc/sudoers.d/nexonet
sudo userdel nexonet-mc; sudo userdel nexonet; sudo groupdel nexonet
sudo rm -r /opt/nexonet    # löscht auch alle Welten und Templates
```
