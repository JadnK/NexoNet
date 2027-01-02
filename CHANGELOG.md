# Changelog

Alle nennenswerten Änderungen an NexoNet. Das Format folgt
[Keep a Changelog](https://keepachangelog.com/de/1.1.0/), die Versionen
[Semantic Versioning](https://semver.org/lang/de/).

## [2.11.1] – 2027-01-02

### Behoben
- Nach dem Import eines Exports auf einem neuen Server fehlte der Container der Netzwerk-Datenbank. LuckPerms & Co. kamen nicht an ihre Daten („A database error occurred whilst loading permissions data“). NexoNet legt den Container jetzt beim Start selbst an und spielt die Datenbanken aus dem Import automatisch ein. Danach die Server einmal neu starten.
- „Netzwerk-Datenbank einspielen“ unter Backups scheiterte, wenn der Container erst angelegt werden musste: Die Dumps wurden eingespielt, bevor die Datenbank lief. Jetzt wartet NexoNet, bis sie antwortet.
- Fehlt der Container, zeigt die Seite Datenbank „Container neu anlegen“; Datenbanken aus einem Import werden danach gleich eingespielt.
- Der Installer nimmt den Benutzer `nexonet` in die Gruppe `docker` auf. Ohne das meldete die verwaltete Datenbank „keine Rechte für Docker“; die Meldung nennt jetzt den Befehl, der das behebt.

## [2.11.0] – 2027-01-01

### Neu
Discord → **Funktionen**: 65 Funktionen für den Bot, jede als Kachel mit Schalter und eigenen Einstellungen. Suche, Filter „Nur aktive“, Listen (z. B. Level-Rollen, Auto-Antworten) per Drag & Drop sortierbar.

- **Moderation (10):** /ban, /kick, /timeout, /untimeout, /warn mit automatischer Strafe ab X Verwarnungen, /warnings und /clearwarns, /purge, /slowmode, /lock und /unlock, Mod-Log. Die Befehle sieht in Discord nur, wer das passende Recht hat.
- **Auto-Mod (8):** Einladungen, Links (mit erlaubten Seiten), Wortfilter mit `*`, Großbuchstaben, Spam und Wiederholungen, Massen-Erwähnungen, Emoji-Spam, Zeilenflut – jeweils löschen, verwarnen oder Timeout, mit ausgenommenen Rollen und Kanälen. Team und Admins sind immer ausgenommen.
- **Server-Log (10):** gelöschte und bearbeitete Nachrichten, Beitritte (mit Kontoalter), Austritte, Banns, Rollen, Spitznamen, Timeouts, Sprachkanäle, Kanäle.
- **Level & XP (6):** XP für Nachrichten mit Abklingzeit und Sprachkanal-XP, Level-Aufstieg-Nachricht, Level-Rollen, /rank, /leaderboard.
- **Kanäle (9):** Auto-Antworten, Auto-Reaktionen, angeheftete Nachricht unten im Kanal, Vorschläge mit Abstimmung und Thread, automatisch veröffentlichen, Auto-Threads, Auto-Löschen, Zählspiel, „Nur Bilder & Links“.
- **Sprachkanäle (2):** eigene Sprachkanäle per „Join to create“, Zähler-Kanäle wie „👥 Mitglieder: 1284“ oder Spieler online.
- **Befehle (8) und Spaß (4):** /ping, /serverinfo, /userinfo, /avatar, /poll mit Live-Ergebnis, /giveaway mit Teilnehmen-Button, /remind, /say, /coinflip, /roll, /8ball, /choose.
- **NexoNet (3):** /status und /online mit den Spielern des Netzwerks, Bot-Status „42 Spieler online“.
- **Mitglieder (5):** Verifizierungs-Button, Boost-Danke, Rolle für Bots, Rollen beim Wiederkommen, Schutz vor neuen Konten.

Verwarnungen, Level, Gewinnspiele, Umfragen und Erinnerungen liegen in der NexoNet-Datenbank und sind im Datenbank- und im vollen Backup enthalten. Ist im Developer Portal der „Message Content Intent“ aus, verbindet sich der Bot trotzdem; die Funktionen, die ihn brauchen, sind im Panel markiert.

## [2.10.0] – 2027-01-01

### Neu
Der Discord-Bot lässt sich jetzt im Panel einrichten (Discord → neue Tabs). Jede Nachricht baust du in einem Editor mit Live-Vorschau im Discord-Look: Text, bis zu drei Embeds mit Farbe, Feldern, Bildern, Autor und Fußzeile, Platzhalter per Klick. Felder, Embeds, Buttons, Kategorien und Fragen verschiebst du per Ziehen am Griff – mit Maus, Finger oder Pfeiltasten.

- **Willkommen:** Nachricht in einen Kanal und/oder als DM, Rollen beim Beitritt, Abschiedsnachricht, Testnachricht per Klick. Platzhalter u. a. `{user}`, `{user.name}`, `{user.avatar}`, `{server}`, `{members}`.
- **Tickets:** Panel mit einem Button pro Kategorie (Farbe, Emoji, Reihenfolge). Pro Kategorie bis zu 5 Fragen, die vor dem Ticket als Formular kommen. Privater Kanal für Person und Support-Rollen, eigener Kanalname, Limit offener Tickets pro Person, Rollen erwähnen, „Übernehmen“ und „Schließen“ mit Rückfrage. Beim Schließen landet der Verlauf als Datei im Protokoll-Kanal (auf Wunsch auch per DM) und im Panel unter Ticket-Verlauf.
- **Rollen-Menüs:** Nachrichten mit Buttons, die eine Rolle geben oder nehmen; auf Wunsch nur eine Rolle pro Menü (z. B. Farben).
- **Eigene Befehle:** Slash-Befehle wie `/ip` mit eigener Antwort, auf Wunsch nur für den Fragenden sichtbar. Der Bot legt sie an und entfernt gelöschte wieder; andere Befehle bleiben unberührt.
- **Nachrichten:** Regeln, Infos, Ankündigungen mit Link-Buttons senden und später in Discord ändern – es bleibt dieselbe Nachricht.

Gesendete Panels und Nachrichten werden beim erneuten Senden in Discord geändert; wurden sie dort gelöscht, schickt der Bot sie neu. Einstellungen und Tickets liegen in der NexoNet-Datenbank und sind damit im Datenbank-Backup und im vollen Backup enthalten.

Für Tickets braucht der Bot zusätzlich „Kanäle verwalten“, „Dateien anhängen“ und „Nachrichtenverlauf lesen“, für Willkommen den „Server Members Intent“ und für lesbare Ticket-Verläufe den „Message Content Intent“ (beides im Developer Portal).

## [2.9.2] – 2026-12-31

### Behoben
- Große Backups und Exporte (z. B. das volle Backup mit mehreren GB) brechen nicht mehr bei rund 1 GB ab. NexoNet schickt die Größe vorab und sagt nginx bzw. Nginx Proxy Manager, die Datei nicht erst zwischenzuspeichern. Reißt die Verbindung trotzdem ab, setzt der Browser den Download mit „Fortsetzen“ an der Stelle fort, statt neu anzufangen. Gilt für volle Backups, Server-Backups, dynamische Backups und Datenbank-Backups.

## [2.9.1] – 2026-12-25

### Geändert
- Server ohne „Netzwerk-Funktionen“ behalten die NexoNet-Bridge wieder (2.9.0 hatte sie entfernt), damit das Panel Spieler und TPS zeigt. Nur LuckPerms kommt dort weiterhin nicht drauf.

## [2.9.0] – 2026-12-25

### Neu
- Zwei-Faktor-Anmeldung: „Diesen Browser 30 Tage merken“. Ein gemerkter Browser braucht beim Login nur noch das Passwort. Gilt nicht mehr nach neuem Passwort, Ausschalten oder neu Einrichten der 2FA; unter Konto lassen sich alle gemerkten Browser vergessen.
- Der 2FA-Code wird in sechs einzelne Felder getippt. Einfügen füllt alle, Rücktaste springt zurück, nach der letzten Ziffer geht der Login direkt los.
- Einzelne Rang-Dateien hochladen, z. B. `owner.yml` – der Dateiname ist der Rang, er wird angelegt oder aktualisiert:
  ```yaml
  weight: 1000
  prefix: "&4[Owner] "
  parents: [admin]
  permissions:
    - "*"
    - "-essentials.vanish.see"
  ```
  LuckPerms-Schreibweisen (`prefixes:`, `meta:` als Liste, `value:`/`context:`) gehen in derselben Datei.

### Geändert
- Server ohne „Netzwerk-Funktionen“ (eigener Tab, gehören nicht zum Proxy-Netzwerk) bekommen weder die NexoNet-Bridge noch LuckPerms. Vorhandene Jars werden beim nächsten Start entfernt, die Daten-Ordner bleiben. Das Panel zeigt für diese Server dann keine Spieler und keine TPS. Proxies behalten die Bridge, sie brauchen sie für ihre Server-Liste.

## [2.8.0] – 2026-12-24

### Neu
- Ränge als YAML hochladen: LuckPerms-Gruppendateien (`groups/*.yml`, mehrere auf einmal) oder eine eigene Rangliste in einer Datei:
  ```yaml
  ranks:
    vip:
      weight: 10
      prefix: "&6[VIP] "
      parents: [default]
      permissions:
        - essentials.hat
        - "-essentials.fly"            # verboten
        - worldedit.wand: {server: build}
  ```
  Vor dem Übernehmen zeigt das Panel, was neu ist, was sich ändert und was übersprungen wird. „Zusammenführen“ ergänzt vorhandene Ränge, „Ersetzen“ setzt sie genau auf den Stand der Datei. Danach gehen die Ränge in einem Rutsch an alle laufenden Server und Proxies.
- Ränge als YAML exportieren (im gleichen Format, wieder hochladbar).
- „LuckPerms auf allen Servern in der Netzwerk-Datenbank speichern“: NexoNet setzt vor jedem Start `storage-method` und `data:` in der LuckPerms-`config.yml` (Paper, Spigot, Purpur, Folia, Velocity, BungeeCord) auf die Netzwerk-Datenbank. Kommentare und alle anderen Einstellungen bleiben, fehlt die Datei, legt NexoNet eine kurze an. Greift ab dem nächsten Neustart, auch für Tasks ohne Datenbank-Zugang.

## [2.7.2] – 2026-12-23

### Behoben
- Die von NexoNet betriebene Datenbank (Docker) konnte keine Datenbanken mehr anlegen („Can't get stat of './…' (Errcode: 13 Permission denied)“) und wäre beim nächsten Neustart des Containers nicht mehr hochgekommen. Ursache: `install.sh` setzte bei jedem Lauf `chown -R nexonet` auf den ganzen NexoNet-Ordner, auch auf die Datenbank-Daten, die dem Datenbank-Benutzer im Container gehören müssen.
  - `install.sh` lässt `database/` jetzt in Ruhe.
  - NexoNet prüft die Besitzrechte beim Start und repariert sie über Docker (auch wenn der Container deswegen nicht mehr startet); beim Anlegen einer Datenbank ebenso, falls der Fehler auftritt.
- Update im Panel: Wurde das Panel während des Downloads oder Neustarts neu aufgebaut oder neu geladen, bot es das Update wieder zum Installieren an, statt auf den Neustart zu warten und dann neu zu laden. Ein laufendes Update wird jetzt weiter verfolgt.

## [2.7.1] – 2026-12-23

### Behoben
- „Dem Datenbank-Benutzer fehlt das Recht, Datenbanken anzulegen“ sagte nicht, welcher Benutzer und was zu tun ist. Jetzt steht der Benutzer, die Meldung der Datenbank und der passende Befehl da (MariaDB: `GRANT ALL PRIVILEGES ON *.* …`, PostgreSQL: `ALTER USER … CREATEDB`).
- Bei MariaDB bekam der Plugin-Benutzer Rechte auf neue Datenbanken nur als `'user'@'%'` – gab es ihn nur für `localhost` o. Ä., schlug das Anlegen fehl. Jetzt bekommt jeder Host-Eintrag des Benutzers die Rechte.

### Neu
- Eigene Datenbank: optionaler Admin-Zugang (z. B. root) unter „Datenbanken“. Damit legt NexoNet Datenbanken an und löscht sie; Plugins bekommen weiter den normalen Benutzer. Der Zugang wird vor dem Speichern getestet.

## [2.7.0] – 2026-12-23

### Neu
- Datenbank-Bereich zeigt den Inhalt: Klick auf eine Datenbank listet ihre Tabellen (mit geschätzter Zeilenzahl und Größe), Klick auf eine Tabelle zeigt die Zeilen.
  - Blättern (50 pro Seite), nach jeder Spalte sortieren, in allen Spalten suchen.
  - Zeilen bearbeiten, anlegen und löschen; NULL setzen; Standard- und Auto-Werte bleibt der Datenbank überlassen. Geändert wird immer genau eine Zeile über ihren Primärschlüssel – ohne Schlüssel nur ansehen.
  - Struktur-Ansicht (Spalten, Typen, Schlüssel, Standardwerte), CSV-Download, Tabelle leeren oder löschen (mit Namens-Bestätigung).
  - SQL-Konsole pro Datenbank (eine Anweisung, bis 1000 Ergebniszeilen, 60 s Zeitlimit).
  - Datenbanken löschen (außer der Netzwerk-Datenbank, die Plugins nutzen).
  - Änderungen, SQL-Anweisungen (außer reinen Abfragen) und Exporte stehen im Protokoll. Recht: `database.manage`.
  - Geht mit MariaDB/MySQL und PostgreSQL (auch Tabellen in anderen Schemas).

### Behoben
- Externe MariaDB/MySQL ohne TLS ließ sich nicht verbinden („ssl not enabled in the server“); NexoNet fällt dann auf eine unverschlüsselte Verbindung zurück, wie der mysql-Client.
- Release- und Build-Workflow scheiterten an „429 Too Many Requests“ von Maven Central: Auf GitHub Actions lädt Gradle zuerst vom Google-Spiegel von Maven Central und wiederholt fehlgeschlagene Downloads.

## [2.6.2] – 2026-12-23

### Behoben
- `/stop` im Spiel oder in der Server-Konsole galt als Absturz (rote Meldung, Discord-Warnung, Absturz-Zähler). NexoNet erkennt jetzt am Konsolen-Log, dass der Server sauber heruntergefahren ist („Stopping server“, bei Velocity „Shutting down the proxy“, bei BungeeCord „Closing listener“), und meldet „Auf dem Server gestoppt (/stop)“. Watchdog-Abstürze und „OutOfMemoryError“ zählen weiter als Absturz.
- `stop`, `restart` (Velocity: `shutdown`/`end`, BungeeCord: `end`) in der Panel-Konsole laufen jetzt wie der Stopp-Knopf, inklusive Stop-Timeout.

## [2.6.1] – 2026-12-22

### Behoben
- Der Templates-Tab lud langsam, weil NexoNet bei jedem Aufruf alle Templates samt Welten Datei für Datei durchzählte. Jetzt:
  - werden Größe und Dateizahl einmal gezählt und gemerkt; ältere Zahlen zeigt die Liste sofort und zählt im Hintergrund neu,
  - wird nach Änderungen im Dateimanager eines Templates neu gezählt,
  - liest das Zählen jede Datei nur noch einmal statt dreimal.
- Jeder Seitenaufruf im Panel (Anmeldestatus) hat dieselbe Zählung ausgelöst, obwohl nur die Template-Namen gebraucht wurden; das fällt weg. Mit 40 000 Dateien in den Templates: Templates-Liste 190 ms → 12 ms, Anmeldestatus 160 ms → 5 ms.

## [2.6.0] – 2026-12-22

### Neu
- Dateien und Ordner kopieren: Im Dateimanager eines Servers oder Templates Einträge auswählen und „Kopieren nach …“ wählen. Ziel ist ein Template oder ein anderer Server (statische zuerst), samt Zielordner, den man im Dialog durchklicken kann. Vorhandene Dateien bleiben, außer „Vorhandene Dateien überschreiben“ ist an. Große Mengen (mehr als 300 Dateien oder 64 MB) laufen als Hintergrund-Aufgabe mit Fortschritt.
  - Rechte: Lesen an der Quelle, Schreiben am Ziel; sind Plugin-Jars dabei, zusätzlich das Plugin-Recht am Ziel.
  - Das NexoNet-Bridge-Plugin wird nie mitkopiert.
  - Jede Kopie steht im Protokoll (`files.copy`).
- Auswählen geht jetzt auch ohne Schreibrecht (zum Kopieren).

### Geändert
- Das Panel ist auf dem Handy bedienbar:
  - Navigation als ausklappbares Menü statt einer Liste über der ganzen ersten Seite,
  - Dialoge erscheinen als Blatt von unten mit erreichbaren Knöpfen,
  - Listen (Services, Tasks, Templates, Benutzer, Spieler, Protokoll) blenden Nebenspalten aus,
  - im Dateimanager stehen Größe und Datum unter dem Namen, Aktionen hinter „⋯“,
  - größere Tipp-Flächen, Eingabefelder ohne automatisches Zoomen,
  - nichts ragt mehr seitlich über den Bildschirm (Ränge, Rollen, Datenbank, Einstellungen, Discord).

## [2.5.1] – 2026-12-22

### Behoben
- Ein Server konnte weiterlaufen, während das Panel ihn als gestoppt zeigte. Mit `services.runAsUser` beendete NexoNet nach einem Stop-Timeout nur den `sudo`-Prozess, der eigentliche Server lief weiter; dasselbe nach einem Absturz von NexoNet. Jetzt:
  - wird beim Beenden der Server selbst als Service-Benutzer beendet,
  - prüft NexoNet nach jedem Prozessende, dass vom Service nichts mehr läuft, bevor er als gestoppt gilt,
  - beendet NexoNet beim Start alle Server, die noch ohne NexoNet laufen (sie speichern dabei ihre Welten), bevor es etwas startet,
  - prüft NexoNet jede Minute und vor jedem Start, ob ein Server ohne NexoNet läuft, und beendet ihn.
  Server anderer NexoNet-Installationen auf derselben Maschine bleiben unberührt (neue Kennung `-Dnexonet.home`).

## [2.5.0] – 2026-12-22

### Neu
- Spieler-Profil: Spielzeit gesamt und pro Task, Besuche, „dabei seit“, zuletzt gesehen auf welchem Server, Ränge, Strafen (aktiv und insgesamt) und verknüpfter Discord-Account in einem Fenster. Jedes Profil hat einen eigenen Link (`/players/<uuid>`).
- Die Spielzeit wird ab diesem Update erfasst; für bekannte Spieler beginnt sie bei null.

### Geändert
- Discord-Rollen: Übertragen wird nur noch, was sich ändert (Rang gegeben/genommen, Rolle gegeben/genommen). Von Hand in Discord vergebene oder entfernte Rollen werden nicht mehr überschrieben, auch wenn sie nicht zum Rang im Spiel passen.

## [2.4.2] – 2026-12-22

### Behoben
- Strafen in derselben Millisekunde wurden in zufälliger Reihenfolge angezeigt; die neueste steht jetzt immer oben. Damit schlägt auch der Test im Build nicht mehr gelegentlich fehl.

## [2.4.1] – 2026-12-22

### Behoben
- Discord-Rollen: Nur der Rang, der vergeben oder entfernt wurde, ändert seine Rolle. Geerbte Ränge geben keine Rollen mehr (Owner bekam z. B. auch die Bürger-Rolle).

## [2.4.0] – 2026-12-22

### Neu
- Discord-Bereich im Panel (Recht `discord.manage`): Token eines vorhandenen Bots, Server, Status-Kanal. NexoNet legt nur den Befehl `/mc-verify` auf dem Server an; die übrigen Befehle des Bots bleiben unberührt.
- Verifizieren: `/mc-verify` in Discord antwortet nur dem Spieler mit einem Code, `/dc-verify CODE` auf dem Proxy verknüpft die Konten. Der Code gilt 5 Minuten und einmal; Fehlversuche sind begrenzt.
- Ränge und Rollen: Rang → Rolle, Rolle → Rang oder beide Richtungen, inklusive geerbter Ränge. Rollen-Änderungen kommen sofort an (mit „Server Members Intent“) oder spätestens nach fünf Minuten.
- Status-Kanal: eine Nachricht mit Online-Status, Spielerzahl und laufenden Servern, jede Minute aktualisiert.

## [2.3.0] – 2026-12-21

### Neu
- Backup beim automatischen Neustart: Der Task wird gesperrt und gestoppt, gesichert (statische Server einzeln, dynamische Tasks mit Templates und dauerhaften Dateien aller Nodes) und danach wieder gestartet. Ein fehlgeschlagenes Backup hält die Server nicht unten; Job, Backup-Status und Protokoll zeigen den Grund.

## [2.2.1] – 2026-12-21

### Behoben
- Mit `services.runAsUser` gibt NexoNet die Dateien eines statischen Servers direkt nach dem Stopp an die gemeinsame Gruppe zurück. Private Dateien, die Plugins wie spark als Service-Benutzer anlegen (z. B. `spark-*.tmp`), blockieren damit keine Backups, Exporte oder den Dateimanager mehr. Beim Start der Node werden auch ältere Ordner freigegeben; fehlt dafür die sudo-Regel, steht eine Warnung im Log.

## [2.2.0] – 2026-12-21

### Neu
- Backup-Bereich für manuelle und zeitgesteuerte Sicherungen gestoppter statischer Services auf Head- und Worker-Nodes, mit Download, fünf Sicherungen pro Service und Wiederherstellung; die bisherigen Dateien bleiben erhalten.
- Sicherung deaktivierter dynamischer Tasks mit Task-Konfiguration, Templates und dauerhaften Dateien aller Nodes.
- Wiederherstellung dynamischer Backups im Panel, einschließlich Worker-Daten. Vorschau mit Templates, mitnutzenden Tasks und Nodes; gemeinsam genutzte Templates werden nur ausgewählt und nur bei gestoppten Tasks ersetzt. Erst vorbereiten, dann tauschen, bei Fehlern zurückrollen.
- Vollständiger NexoNet-Export (Datenbank, Konfiguration, Templates, eigene Software, statische und dauerhafte Dateien aller Nodes, verwaltete Netzwerk-Datenbank) und Import in eine neue Installation im Einrichtungsschritt mit Setup-Code. Fehlende Nodes oder eine externe Datenbank müssen ausdrücklich ausgelassen werden; Worker-Daten werden beim Verbinden zugestellt.
- Separate SQLite-Datenbanksicherung der Head-Node.

### Geändert
- `backup.manage` beachtet die Zugriffseinschränkung von Benutzern; Datenbanksicherung und Export nur für Konten ohne Einschränkung. Downloads werden protokolliert.
- Template-Liste blendet interne Arbeitsordner aus.

### Behoben
- Backup-Wiederherstellungen prüfen und entpacken dieselben ZIP-Verzeichniseinträge; mehrdeutige Pfade und doppelte Einträge werden abgelehnt.

## [2.1.0] – 2026-12-21

### Neu
- Node-Anleitung mit Seitennavigation für VPN, WS, WSS, Einrichtung, Fehlersuche und Entfernung.

### Behoben
- Öffentliche Cluster-Adressen können ohne expliziten Port gespeichert werden; WS und WSS verwenden dann ihre Standardports.

## [2.0.0] – 2026-12-21

### Wichtig beim Update
- Bestehende Worker mit `ws://` verbinden sich nach dem Update nicht mehr automatisch: WSS mit gültigem Zertifikat einrichten oder unverschlüsseltes WS ausdrücklich nur für ein geschütztes VPN freigeben. Anleitung: [Cluster](docs/cluster.md).
- Für koordinierte Spieler-Verschiebungen müssen Proxy-Services nach dem Update neu gestartet werden.

### Neu
- Neue Benutzer können per E-Mail eingeladen werden und ihr Passwort über einen einmaligen Link selbst festlegen; alternativ bleibt die manuelle Passwortvergabe möglich.
- Option pro Task, Spieler vor einem geplanten Server-Neustart nach Möglichkeit auf eine andere Lobby zu verschieben.
- Worker verlangen standardmäßig WSS; unverschlüsseltes WS ist nur nach ausdrücklicher Freigabe für geschützte Netze möglich.

### Behoben
- Live-Verbindungen beachten die verpflichtende Zwei-Faktor-Anmeldung und entzogene Rechte für Audit, Nodes und Konsolen.
- Beim Aktivieren der Zwei-Faktor-Anmeldung werden andere Sitzungen abgemeldet; parallele Anmeldungen mit veraltetem 2FA-Status werden abgewiesen.
- Geplante Neustarts bleiben nach Änderungen oder einem Head-Neustart während der Vorwarnzeit eingeplant.
- Fehlgeschlagene erneute Einladungen verwerfen den bisherigen Passwort-Link nicht.
- Fehlende Templates verhindern den Service-Start auf Head und Worker; globale Standard-Templates können nicht versehentlich gelöscht werden.
- Node-Verbindungsdaten werden vor Anlage oder Secret-Wechsel validiert.
- Parallele Logins mit einem inzwischen geänderten Passwort werden abgewiesen.
- Die Head-Node koordiniert Lobby-Reservierungen bei gleichzeitigen Neustarts über mehrere Proxies.

## [1.14.0] – 2026-12-21

### Neu
- Zuschaueranzeige für Live-Konsolen und separat einstellbare Cluster-Adresse für Worker-Befehle
- Netzwerkweiter Wartungsplan mit einmaliger oder wöchentlicher Wiederholung und Vorwarnung
- Direkter Einstieg in automatische Neustartpläne aus der Task-Übersicht

## [1.13.0] – 2026-12-21

### Neu
- Node-Seite mit Tailscale-Einrichtung, Deinstallationsanleitung, Versionsanzeige und Worker-Update auf die Head-Version

### Behoben
- Worker konnten nach dem Verbinden bei der Anmeldung hängen bleiben, obwohl der Verbindungstest erfolgreich war

## [1.12.0] – 2026-12-21

### Neu
- Worker-Verbindung und Anmeldung vor der Installation testen; Installer für neue Linux-Worker mit systemd

## [1.11.0] – 2026-12-21

### Neu
- Planmäßige Service-Neustarts pro Task mit Uhrzeit, Zeitzone, Wochentagen und Vorwarnung

## [1.10.0] – 2026-12-21

### Neu
- Optionaler E-Mail-Dienst mit SMTP über STARTTLS oder TLS und HTML-Nachrichten. In den Einstellungen können einzelne Ereignisse und ihre Empfänger unabhängig von Discord gewählt und Testnachrichten versendet werden
- Benutzer haben eine E-Mail-Adresse, die in der Benutzerverwaltung geändert werden kann. Bestehende Konten behalten zunächst eine leere Adresse
- Passwort vergessen: zeitlich begrenzter, einmaliger E-Mail-Link; bestehende Sitzungen werden abgemeldet, eine aktivierte Zwei-Faktor-Anmeldung bleibt bestehen

### Sicherheit
- Der E-Mail-Dienst ist beim Update ausgeschaltet. Passwort-Links benötigen eine ausdrücklich konfigurierte HTTPS-Panel-Adresse; SMTP-Passwörter werden nicht im Panel zurückgegeben

## [1.9.2] – 2026-12-20

### Geändert
- Die Task-Teilrechte gelten jetzt einzeln: `tasks.software`, `tasks.resources`, `tasks.java` usw. funktionieren auch ohne `tasks.edit`, das nur noch Wartung, Pausieren, Whitelist und Lobby umfasst
- Neue Rechte `tasks.build` (Build getrennt von der Version) und `tasks.category` (Kategorie, bisher nur mit `tasks.manage`). Rollen mit `tasks.software` bekommen `tasks.build` beim Update einmal dazu
- Der Task-Name ist im Editor als fest gekennzeichnet

## [1.9.1] – 2026-12-20

### Geändert
- Software und Version eines Tasks lassen sich getrennt von Java freigeben: `tasks.software` umfasst nur noch Art, Version, Build und eigene Jar, das neue `tasks.java` Java, JVM-Flags, Programm-Argumente und Umgebungsvariablen. Rollen mit `tasks.software` bekommen `tasks.java` beim Update einmal dazu

## [1.9.0] – 2026-12-20

### Neu
- Update-Countdown: Bevor ein Update NexoNet neu startet, sehen alle Spieler auf jedem Server 10 Sekunden lang „NexoNet startet neu · Softwareupdate“ als Titel und im Chat. Der Countdown beginnt erst, wenn die neue Version geladen und geprüft ist; ist niemand online, wird nicht gewartet. Server mit älterer Bridge bekommen den Hinweis per `say`
- Netzwerk-Funktionen pro Task abschaltbar (Verhalten → Netzwerk-Funktionen): Solche Server, etwa für Freunde, bekommen keine Ränge, keine Netzwerk-Bans und -Mutes und kein `global-server`-Template, und ihr eigenes LuckPerms landet nicht in den Rängen des Netzwerks. Neue Tasks in einer Kategorie oder „ohne Proxy“ starten so
- Task-Einstellungen teilweise sperren: neue Rechte `tasks.resources` (RAM, Anzahl, Ports …), `tasks.software` (Version, Java, Flags …) und `tasks.advanced` (Templates, Plugin-API …) zusätzlich zu `tasks.edit`. Gesperrte Bereiche sind im Panel ausgegraut. Bestehende Rollen mit `tasks.edit` behalten beim Update alles

### Behoben
- CPU über 100 % bei Services: Der Wert ist jetzt der Anteil am ganzen Rechner statt pro Kern (ein voll ausgelasteter Kern auf 4 Kernen = 25 %)
- Arbeitsspeicher eines Servers zeigt den genutzten Heap von seinem Maximum; der größere Prozesswert (Java braucht mehr als den Heap) steht darunter
- Oben rechts stand dauerhaft „Verbinde“, wenn der Reverse-Proxy keine WebSockets durchlässt. Jetzt steht dort „Abfrage“ (das Panel aktualisiert per HTTP), beim Darüberfahren der Grund, und die Übersicht sagt, was im Nginx Proxy Manager einzuschalten ist
- System-Hinweise (EULA, interne Adresse, Absicherung) sehen nur Benutzer mit `settings.manage`

## [1.8.0] – 2026-12-20

### Neu
- Kategorien für Tasks, z. B. `Freunde` für Server, die nebenbei laufen: Übersicht, Services und Tasks haben dann oben eine Umschaltung zwischen Netzwerk, jeder Kategorie und Alle. Die Zahlen der Übersicht gelten für die gewählte Kategorie, „Task anlegen“ übernimmt sie
- Zugriff pro Benutzer: beim Anlegen oder Bearbeiten festlegen, dass die Rollen eines Benutzers nur für bestimmte Kategorien und Tasks gelten. Alles andere – Services, Tasks, Templates, Spieler – sieht er nicht. Neue Tasks einer freigegebenen Kategorie sind automatisch dabei
- Rollen-Rechte für ganze Kategorien: `services.console@#Freunde`

### Sicherheit
- Wer selbst auf einen Bereich beschränkt ist, kann nur innerhalb davon Zugriff vergeben, Tasks anlegen, löschen oder verschieben. Die Kategorie eines Tasks ändern braucht `tasks.manage`; Plugins können sie nicht setzen

## [1.7.2] – 2026-12-20

### Behoben
- Schwarzer Bildschirm beim Öffnen des Panels, bis Strg+Umschalt+F5: Alle Dateien im Jar tragen dasselbe Datum, darum meldete NexoNet dem Browser nach einem Update „unverändert“, und der behielt eine alte Seite, deren Skripte es nicht mehr gibt. Panel-Seiten werden jetzt nie zwischengespeichert, fehlende Skripte geben ein echtes 404 statt der Startseite, und schlägt ein Skript trotzdem fehl, lädt sich die Seite einmal selbst neu

### Geändert
- Fehlen NexoNet die Schreibrechte (z. B. Templates, die per SFTP als root angelegt wurden), sagt das Panel jetzt, welcher Ordner wem gehört, und nennt den passenden `chown`-Befehl. Beim Start prüft NexoNet Templates und statische Server und warnt im Log

## [1.7.1] – 2026-12-19

### Neu
- Eigene Dauer für Bans und Mutes: im Spieler-Fenster „Eigene Dauer …“ wählen und z. B. `30m`, `2h`, `1d 12h`, `2w` oder `3mo` eingeben – mit Vorschau, bis wann die Strafe gilt. `POST /api/punishments` nimmt `duration` auch als solchen Text

### Geändert
- Protokoll und Discord-Meldung nennen die Dauer genau („für 1 Tag 12 Stunden“, „für 30 Minuten“)

## [1.7.0] – 2026-12-19

### Neu
- Netzwerk-Datenbank (Panel → Datenbank): NexoNet erstellt eine MariaDB (empfohlen, MySQL-kompatibel) oder PostgreSQL in Docker – mit erzeugten Passwörtern, nur intern erreichbar, Daten im NexoNet-Ordner – oder verbindet eine vorhandene nach einem Verbindungstest
- Weitere Datenbanken im Panel anlegen, z. B. eine nur für LuckPerms
- Datenbank-Zugang pro Task: freigegebene Server bekommen die Zugangsdaten als Platzhalter `%nexonet_db_host%`, `%nexonet_db_password%`, `%nexonet_db_url%` … in ihren Config-Dateien, als Umgebungsvariablen `NEXONET_DB_*` und über `NexoNetApi.get().database()`. Plugins können sich den Zugang nicht selbst geben
- Java-API: `Database` mit `connect()`, `url()`, `url(name)` – für MariaDB mit dem MySQL-Treiber, der in Paper steckt
- Neues Recht `database.manage` für die Datenbank-Seite

### Behoben
- Ränge zeigten LuckPerms nur auf einem Teil der Server: Tasks, in deren Template-Liste `global-server` bzw. `global-proxy` fehlte – vor allem ältere statische Server –, bekamen die globalen Templates und damit LuckPerms nie. Das globale Template gilt jetzt immer

## [1.6.1] – 2026-12-18

### Behoben
- Umgebungsvariablen aus `startService(ServiceRequest…env(…))` und `POST /api/services` kamen nicht beim Server an – die Werte des Tasks haben sie überschrieben

## [1.6.0] – 2026-12-17

### Neu
- Java-API über die Bridge: `NexoNetApi.get()` funktioniert in jedem Plugin auf einem NexoNet-Server oder Proxy – ohne Panel-Adresse oder Token. Die Bridge liefert die API mit; Plugins binden sie als `compileOnly` ein und hängen von `NexoNetBridge` ab
- Plugin-API pro Task: Im Task-Editor legst du fest, was Plugins auf dessen Servern dürfen (Services starten und stoppen – auch nur für bestimmte Tasks –, Konsole, Spieler, Tasks, Bans). Lesen dürfen sie immer; Rechte können Plugins nicht selbst ändern
- Services mit eigenen Einstellungen starten: zusätzliche Templates, Umgebungsvariablen, Eigenschaften, RAM und Spielerlimit pro Instanz (`ServiceRequest`, auch über `POST /api/services`)
- Service-Eigenschaften: Plugins setzen z. B. `state=WAITING` oder `map=Castle` an ihrem Server; jedes Plugin und das Panel sieht sie
- Events: Service gestartet, gestoppt, geändert; Spieler online, offline, Serverwechsel
- API für Tasks (anlegen, ändern, löschen, Wartung), Bans und Mutes, Konsole lesen
- Aufrufe im Main-Thread lehnt die API ab, statt den Server hängen zu lassen

### Geändert
- `NexoNetApi` ist jetzt ein Interface; `NexoNetApi.builder()` für HTTP mit Token funktioniert weiter. `Service` hat die neuen Felder `properties` und `startedAt`

## [1.5.0] – 2026-12-17

### Neu
- Bans und Mutes: netzwerkweit, befristet oder dauerhaft, mit Grund und Verlauf im Spieler-Fenster unter „Strafen“; gebannte Spieler fliegen sofort raus, gemutete können weder chatten noch Privatnachrichten schreiben
- Spieler → „Gebannt & gemutet“ zeigt alles, was gerade gilt; gebannte und gemutete Spieler sind in den Listen markiert
- Neues Recht `players.punish`
- Discord-Benachrichtigungen: Absturz, mehrere Abstürze, Node getrennt, Wartung, Bans und Mutes, wartende Rang-Änderungen, neue Version – einzeln abschaltbar, mit Testnachricht
- API: `/api/punishments`

## [1.4.0] – 2026-12-17

### Neu
- Statische Server bleiben nach dem Stoppen als „Gestoppt“ in der Liste: Dateien und Plugins bearbeiten (z. B. eine Welt tauschen), dann „Starten“. Ein von Hand gestoppter statischer Server startet nicht mehr von selbst neu
- Statische Tasks haben kein eigenes Template mehr – du verwaltest sie direkt über ihre Dateien; Plugins aus `global-server` kommen weiterhin dazu
- Dynamische Tasks: „Dauerhafte Dateien und Ordner“ werden beim Stoppen gesichert und beim nächsten Start wieder eingespielt, z. B. `plugins/LuckPerms`
- Upload-Fortschritt mit Balken, Prozent, MB und Dateianzahl – in Dateien, Plugins und bei eigenen Jars
- Spieler-Fenster neu: Übersicht, Ränge und eigene Rechte pro Spieler (auch befristet oder nur für einen Task)
- Spieler mit eigenen Rechten werden in den Listen markiert
- „Alle Spieler“: jeder, der schon einmal online war, lässt sich auch offline verwalten; Unbekannte über Mojang suchen
- API: `POST /api/services/{name}/start`, `GET /api/players/known`

## [1.3.0] – 2026-12-17

### Neu
- Spieler: Klick auf einen Spieler öffnet ein Fenster mit Server, Proxy, UUID und Rängen – verschieben, mit eigenem Grund kicken, Ränge direkt bearbeiten
- Konsole: Tab vervollständigt Befehle des Servers, Spielernamen und Servernamen (mehrfach Tab blättert, Shift+Tab zurück)
- Ränge: Beim Eintippen einer Berechtigung schlägt das Panel alle Permissions vor, die LuckPerms auf den Servern kennt
- Wartung: Wird ein Task in Wartung gesetzt, landen Spieler ohne `nexonet.maintenance.bypass` sofort in einer anderen Lobby; bei Wartung des Proxys (ganzes Netzwerk) werden sie gekickt
- Services zeigen „Bridge veraltet – neu starten“, wenn ein Server noch mit der Bridge einer älteren Version läuft

### Behoben
- Proxy: Server-Einträge aus einer eigenen `velocity.toml` (z. B. `lobby`, `citybuild`) tauchten neben `Lobby-1` und `CityBuild-1` doppelt auf – NexoNet entfernt sie jetzt, auch aus der BungeeCord-`config.yml`
- Proxy: Nach einem Neustart bekam der Proxy manchmal Port 25566 statt 25565, weil der alte Port noch kurz belegt war; NexoNet wartet jetzt auf den Port

## [1.2.0] – 2026-12-17

### Neu
- Proxy-Befehle: Unter *Einstellungen → Proxy-Befehle* pro Befehl festlegen, ob ihn alle, nur Spieler mit `nexonet.command.<befehl>` oder niemand benutzen darf – z. B. `/server` nur fürs Team. Gilt auch für Server-Befehle wie `/plugins`, gesperrte Befehle verschwinden aus der Tab-Vervollständigung (Velocity)
- Java-API für Plugins (`nexonet-api`): Server starten, stoppen und abwarten, Spieler verschieben, Konsolenbefehle – über JitPack als `com.github.JadnK.NexoNet:nexonet-api` oder als Jar im Release
- API-Endpunkt `GET /api/network/commands` mit den Befehlen der laufenden Proxies

## [1.1.1] – 2026-12-17

### Behoben
- Ränge: Eine vorhandene LuckPerms-Datenbank auf einem Server (z. B. ein bestehendes CityBuild) wurde beim Abgleich teilweise überschrieben – vor allem der Rang `default` und Ränge mit gleichem Namen wie im Panel. NexoNet ändert jetzt nichts mehr, was schon auf einem Server existiert
- Ränge: Der Abgleich brach auf Servern mit LuckPerms ab, sobald dort Spieler mit Rängen gespeichert waren

### Neu
- Vorhandene Ränge und Spieler-Ränge eines Servers erscheinen unter „Aus dem Spiel“ als **Import** und lassen sich übernehmen oder verwerfen
- „Alle übernehmen“ und „Alle verwerfen“ für offene Änderungen

## [1.1.0] – 2026-12-17

### Neu
- Ränge im Spiel: Neue Seite „Ränge“ zum Anlegen und Bearbeiten von Rängen mit Prefix, Suffix, Gewicht, Vererbung und Rechten – auf Wunsch nur für einzelne Tasks
- Spielern Ränge geben, dauerhaft oder befristet; Spieler müssen dafür nicht online sein
- LuckPerms-Anbindung über die Bridge: NexoNet ist die Quelle, Server und Proxies werden automatisch abgeglichen – ohne MySQL oder Messaging-Dienst
- „LuckPerms installieren“ legt die passende Version in `global-server` und `global-proxy`
- Änderungen mit `/lp` im Spiel erscheinen unter „Aus dem Spiel“ und gelten erst nach Freigabe im ganzen Netzwerk
- Neue Rechte `ranks.view` und `ranks.manage`
- Dateimanager und Plugin-Listen: Mehrere Einträge auswählen (auch per Shift-Klick) und auf einmal löschen

## [1.0.6] – 2026-12-17

### Geändert
- Mit `services.runAsUser`: Gehören Dateien eines Servers einem anderen Benutzer (z. B. per SFTP hochgeladen), warnt die Konsole beim Start mit Beispieldatei und Reparaturbefehl, statt dass Plugins still an fehlenden Rechten scheitern
- Härtung: neuer Abschnitt „Dateien per SFTP“ mit den passenden ACL-Befehlen für Templates und statische Server

## [1.0.5] – 2026-12-17

### Neu
- Update-Prüfung: NexoNet sucht alle 6 Stunden nach einer neuen Version und fragt Admins im Panel, ob sie installiert werden soll
- Installation aus dem Panel: Download, Prüfung gegen `SHA256SUMS`, sauberes Herunterfahren und Neustart – mit systemd oder direkt im Terminal
- Worker-Nodes aktualisieren sich selbst auf die Version der Head-Node
- Einstellungen → Updates: Version, letzte Prüfung, „Jetzt prüfen“ und automatische Suche abschalten

## [1.0.4] – 2026-12-17

### Geändert
- Statische Server: Templates werden nur beim ersten Start komplett kopiert. Danach kommen nur noch fehlende Dateien dazu, und Plugin-Jars in `plugins/` werden aktualisiert – Welten, im Spiel geänderte Configs und die `server.properties` bleiben
- Whitelist bei statischen Servern: Die eigene Einstellung des Servers (`/whitelist on|off`) bleibt erhalten; nur wenn im Task „Whitelist“ an ist, erzwingt NexoNet sie

## [1.0.3] – 2026-12-17

### Neu
- Ordner hochladen im Dateimanager, per Button oder Drag & Drop – z. B. den Config-Ordner eines Plugins mit allen Unterordnern
- Task-Einstellung „Whitelist“ für Backend-Server

### Geändert
- Die Whitelist ist standardmäßig aus: NexoNet setzt `white-list` und `enforce-whitelist` bei jedem Start laut Task, egal was die Server-Version oder ein Template vorgibt

## [1.0.2] – 2026-12-17

### Behoben
- In Dialogen (Template, Benutzer, Node, Datei …) sprang der Fokus nach jedem Buchstaben aus dem Eingabefeld

## [1.0.1] – 2026-12-17

### Behoben
- Services-Seite blieb leer, wenn man sie über die Navigation geöffnet hat, solange sich kein Server änderte
- Ist die Live-Verbindung blockiert (Reverse-Proxy, Firewall, Virenscanner), laden Services, Nodes und Konsolen jetzt alle 3 Sekunden über HTTP
- Live-Verbindung hinter einem Reverse-Proxy: `X-Forwarded-Host` zählt bei `web.trustForwardedHeaders`, Standard-Ports werden ignoriert; abgelehnte Verbindungen stehen im Log

## [1.0.0] – 2026-12-14

Erste stabile Version. Konfiguration, Datenbank und API bleiben ab hier innerhalb von 1.x kompatibel.

### Neu
- Statische Server: gespeicherte Daten lassen sich im Task-Editor gezielt löschen
- Installationsskript für Linux mit systemd-Dienst und getrenntem Server-Benutzer
- Docker-Image und `compose.yaml`
- Vollständige Dokumentation: Installation, Härtung, Cluster, Rechte, API

### Geändert
- `services.runAsUser`: Dateien, die ein Server privat anlegt, werden vor dem Löschen zurückgeholt
- Statusmeldungen beim Starten erscheinen nicht mehr doppelt auf der Service-Seite

## [0.9.0] – 2026-11-22

### Neu
- Konto-Seite mit Sitzungsverwaltung, 2FA per QR-Code und API-Tokens
- Einstellungen: MOTD-Vorschau mit MiniMessage-Farben, Auto-Scaler pausieren
- Rollen-Editor mit Rechten pro Task und Template, inklusive Muster wie `BedWars*`

### Behoben
- Konsole und Jobs blieben auf Maschinen mit wenigen Kernen hängen. NexoNet nutzt für
  Prozess-Pipes keine virtuellen Threads mehr
- Auto-Scaler startete nach einem Absturz in schneller Folge neu; jetzt mit Backoff

## [0.8.0] – 2026-10-18

### Neu
- Neues Panel-Design mit Gleisbild auf der Übersicht
- Server als eigener Systembenutzer (`services.runAsUser`)
- Bereinigte Umgebungsvariablen für Server-Prozesse

### Geändert
- `.jar`-Uploads brauchen das eigene Recht `services.plugins` bzw. `templates.plugins`

## [0.7.0] – 2026-09-06

### Neu
- Automatischer Download von Eclipse Temurin, wenn ein Server eine fehlende Java-Version braucht
- Unterstützung für Minecraft 26.x (Java 25)
- Java-Verwaltung im Panel: erkannte Installationen, eigene Pfade, Downloads

### Geändert
- PaperMC, Folia und Velocity werden über die Fill-API v3 geladen

## [0.6.0] – 2026-06-13

### Neu
- Zwei-Faktor-Anmeldung (TOTP), optional für alle Pflicht
- API-Tokens für Skripte
- Protokoll aller Aktionen mit Filter nach Benutzer und Aktion
- Login-Sperre nach Fehlversuchen

## [0.5.0] – 2026-03-21

### Neu
- Auto-Scaler: Mindestanzahl, Hochskalieren bei vollen Servern, Stoppen leerer Server
- BungeeCord mit NexoNet-Guard gegen direkte Verbindungen auf Unterserver
- Purpur, Folia und Fabric als Server-Software
- Spigot über BuildTools
- `/hub` und `/lobby` auf den Proxies

## [0.4.0] – 2025-12-13

### Neu
- Plugin-Marktplatz: Modrinth, Hangar und SpigotMC
- Dateimanager mit Editor, Upload und ZIP-Download
- Plugin-Liste pro Server und Template

## [0.3.0] – 2025-09-27

### Neu
- Cluster: Worker-Nodes mit eigenem Schlüssel, HMAC-Anmeldung
- Templates und Server-Jars werden signiert an Worker übertragen
- Worker übernehmen laufende Server nach einem Verbindungsabbruch wieder

## [0.2.0] – 2025-06-14

### Neu
- Benutzer, Rollen und Rechte
- Keine Rechteausweitung: Rechte nur vergeben, die man selbst hat
- Spielerliste im Netzwerk, Spieler verschieben und kicken

## [0.1.0] – 2025-03-22

Erste Vorabversion.

### Neu
- Tasks für Paper und Velocity mit automatischem Download
- Templates
- Bridge-Plugins für Paper und Velocity, Server melden sich automatisch am Proxy an
- Web-Panel mit Live-Konsole
- Unterserver lauschen nur auf `127.0.0.1`, Velocity-Forwarding-Secret wird automatisch gesetzt

[1.7.2]: https://github.com/JadnK/NexoNet/compare/v1.7.1...v1.7.2
[1.7.1]: https://github.com/JadnK/NexoNet/compare/v1.7.0...v1.7.1
[1.7.0]: https://github.com/JadnK/NexoNet/compare/v1.6.1...v1.7.0
[1.6.1]: https://github.com/JadnK/NexoNet/compare/v1.6.0...v1.6.1
[1.6.0]: https://github.com/JadnK/NexoNet/compare/v1.5.0...v1.6.0
[1.5.0]: https://github.com/JadnK/NexoNet/compare/v1.4.0...v1.5.0
[1.4.0]: https://github.com/JadnK/NexoNet/compare/v1.3.0...v1.4.0
[1.3.0]: https://github.com/JadnK/NexoNet/compare/v1.2.0...v1.3.0
[1.2.0]: https://github.com/JadnK/NexoNet/compare/v1.1.1...v1.2.0
[1.1.1]: https://github.com/JadnK/NexoNet/compare/v1.1.0...v1.1.1
[1.1.0]: https://github.com/JadnK/NexoNet/compare/v1.0.6...v1.1.0
[1.0.6]: https://github.com/JadnK/NexoNet/compare/v1.0.5...v1.0.6
[1.0.5]: https://github.com/JadnK/NexoNet/compare/v1.0.4...v1.0.5
[1.0.4]: https://github.com/JadnK/NexoNet/compare/v1.0.3...v1.0.4
[1.0.3]: https://github.com/JadnK/NexoNet/compare/v1.0.2...v1.0.3
[1.0.2]: https://github.com/JadnK/NexoNet/compare/v1.0.1...v1.0.2
[1.0.1]: https://github.com/JadnK/NexoNet/compare/v1.0.0...v1.0.1
[1.0.0]: https://github.com/JadnK/NexoNet/compare/v0.9.0...v1.0.0
[0.9.0]: https://github.com/JadnK/NexoNet/compare/v0.8.0...v0.9.0
[0.8.0]: https://github.com/JadnK/NexoNet/compare/v0.7.0...v0.8.0
[0.7.0]: https://github.com/JadnK/NexoNet/compare/v0.6.0...v0.7.0
[0.6.0]: https://github.com/JadnK/NexoNet/compare/v0.5.0...v0.6.0
[0.5.0]: https://github.com/JadnK/NexoNet/compare/v0.4.0...v0.5.0
[0.4.0]: https://github.com/JadnK/NexoNet/compare/v0.3.0...v0.4.0
[0.3.0]: https://github.com/JadnK/NexoNet/compare/v0.2.0...v0.3.0
[0.2.0]: https://github.com/JadnK/NexoNet/compare/v0.1.0...v0.2.0
[0.1.0]: https://github.com/JadnK/NexoNet/releases/tag/v0.1.0
