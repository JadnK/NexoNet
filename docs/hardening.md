# Härtung

NexoNet ist so gebaut, dass ein Unterserver keine Kontrolle über das Netzwerk bekommt – auch
dann nicht, wenn auf ihm ein bösartiges Plugin läuft. Diese Seite erklärt, was ab Werk geschützt
ist und was du zusätzlich einrichten solltest.

## Ab Werk

**Unterserver sind von außen nicht erreichbar.** Backend-Server binden an `network.internalHost`
(`127.0.0.1`). Spieler kommen nur über den Proxy herein. Server-Properties wie `server-ip`,
`online-mode` und die Forwarding-Einstellungen setzt NexoNet bei jedem Start neu – ein
Template kann sie nicht versehentlich überschreiben.

**Nur der eigene Proxy darf Spieler schicken.**
- Velocity: Modernes Forwarding mit einem geheimen Schlüssel, den NexoNet in
  `paper-global.yml` und `forwarding.secret` einträgt. Ohne den Schlüssel lehnt Paper jede
  Verbindung ab – auch eine mit gefälschter UUID.
- BungeeCord: Legacy-Forwarding allein ist nicht sicher. NexoNet hängt deshalb an jede Anmeldung
  einen geheimen Guard-Token an, den das Bridge-Plugin auf dem Server prüft
  (`PlayerHandshakeEvent`). Wer direkt auf den Server-Port verbindet, wird abgewiesen.

Beide Schlüssel erneuerst du unter Einstellungen → Sicherheit. Danach alle Server neu starten.

**Die Bridge darf melden, nicht steuern.** Jeder Server bekommt beim Start einen eigenen Token und
meldet sich damit auf `127.0.0.1:2550`. Erlaubt sind nur wenige Nachrichtentypen (bereit,
Spielerliste, Messwerte); die Rate ist begrenzt. Befehle an andere Server, Rechte oder
Panel-Aktionen gibt es auf diesem Kanal nicht – ein Plugin kann sich also nicht über die Bridge
Rechte im Panel geben.

**Das Panel.**
- Passwörter mit bcrypt (Kosten 12), Sitzungs-Tokens nur als SHA-256-Hash in der Datenbank
- Cookie `HttpOnly` und `SameSite=Strict`, dazu ein CSRF-Header für alle schreibenden Anfragen
- Login-Sperre nach mehreren Fehlversuchen
- Zwei-Faktor-Anmeldung (TOTP), auf Wunsch für alle Pflicht
- Niemand kann Rechte vergeben, die er selbst nicht hat – weder an Rollen noch an Benutzer
- Das Hochladen von `.jar`-Dateien ist ein eigenes Recht, getrennt vom Dateizugriff
- Der Setup-Code erscheint nur auf der Konsole und in `setup-token.txt` (Rechte 600)
- `config.json` und `nexonet.db` werden auf Rechte 600 gesetzt

**Server-Prozesse** bekommen eine bereinigte Umgebung: keine Umgebungsvariablen von NexoNet
außer denen, die die Bridge braucht.

## Server als eigener Benutzer (empfohlen)

Läuft ein Server als derselbe Systembenutzer wie NexoNet, kann ein Plugin dort alles lesen, was
NexoNet lesen kann – auch die Panel-Datenbank. Mit `services.runAsUser` starten alle Server als
eigener Benutzer. Das Installationsskript richtet das automatisch ein; von Hand geht es so:

```bash
sudo groupadd --system nexonet                      # falls noch nicht vorhanden
sudo useradd --system --gid nexonet --no-create-home --shell /usr/sbin/nologin nexonet-mc
```

Beide Benutzer teilen sich die Gruppe `nexonet`. NexoNet legt Server-Ordner gruppenschreibbar
an, alles andere höchstens gruppenlesbar.

`/etc/sudoers.d/nexonet` (mit `sudo visudo -f /etc/sudoers.d/nexonet` anlegen):

```
Defaults:nexonet umask=0007, umask_override
Defaults:nexonet env_keep += "NEXONET_SERVICE NEXONET_TASK NEXONET_TOKEN NEXONET_BRIDGE_URL NEXONET_GUARD_TOKEN NEXONET_NODE"
Defaults:nexonet !requiretty
nexonet ALL=(nexonet-mc) NOPASSWD: ALL
```

`nexonet` darf damit Befehle nur als `nexonet-mc` ausführen, nicht als root. Die `umask`
sorgt dafür, dass Dateien, die ein Server anlegt, für NexoNet löschbar bleiben. Legt ein Plugin
trotzdem private Dateien an, gibt `nexonet-mc` sie vor dem Löschen per `chmod` wieder frei.

Im systemd-Dienst muss `UMask=0027` gesetzt sein (steht in `packaging/nexonet.service` schon drin),
und in `config.json`:

```json
"services": { "runAsUser": "nexonet-mc" }
```

Dann `sudo systemctl restart nexonet`. Die Warnung auf der Übersicht verschwindet.

**Was ein Plugin dann noch kann**

| Versuch | Ergebnis |
| --- | --- |
| Panel-Datenbank, `config.json` oder Setup-Code lesen | verboten |
| Plugin in ein Template legen (Backdoor für alle künftigen Server) | verboten |
| `NexoNet.jar` oder heruntergeladene Server-Jars verändern | verboten |
| Im eigenen Server-Ordner schreiben | erlaubt |
| Dateien anderer laufender Server ändern | möglich, alle teilen sich `nexonet-mc` |

Willst du einzelne Server stärker trennen – etwa eine Spielwiese, auf der Fremde Plugins hochladen
dürfen –, lass sie auf einer eigenen Node laufen, siehe [Cluster](cluster.md).

## Dateien per SFTP (z. B. WinSCP)

Mit `services.runAsUser` gehören die Dateien `nexonet`, die Server laufen als `nexonet-mc`. Lädst du
mit deinem eigenen SSH-Benutzer Dateien hoch, gehören sie dir – ohne die folgenden Rechte kann der
Server sie nicht lesen („no permission to read config“), und NexoNet kann das nicht selbst ändern.
Einmalig einrichten (`jaden` durch deinen SSH-Benutzer ersetzen):

```bash
sudo apt install -y acl
sudo setfacl -m u:jaden:x /opt/nexonet /opt/nexonet/services

# Templates: du schreibst, NexoNet liest – die Server selbst können Templates nicht ändern
sudo setfacl -R -m u:jaden:rwX -m d:u:jaden:rwX -m u:nexonet:rwX -m d:u:nexonet:rwX /opt/nexonet/templates

# Statische Server: du, NexoNet und der Server-Benutzer lesen und schreiben
sudo setfacl -R -m u:jaden:rwX -m d:u:jaden:rwX -m g:nexonet:rwX -m d:g:nexonet:rwX /opt/nexonet/services/static
```

Die `d:`-Einträge gelten für alles, was später hochgeladen wird. Findet NexoNet beim Start eines
Servers trotzdem Dateien, die es nicht freigeben kann, steht eine Warnung mit dem passenden
`chown`-Befehl in der Konsole des Servers.

## Rechte bewusst vergeben

Einige Rechte bedeuten in der Praxis Code-Ausführung auf dem Server:

- `services.files` und `templates.edit`: Konfigurationsdateien können Befehle enthalten
  (z. B. Startskripte von Plugins)
- `services.plugins` und `templates.plugins`: eine Jar ist beliebiger Code
- `services.command`: Konsolenbefehle wie `op` oder Plugin-Befehle

Vergib sie nur an Leute, denen du den Server auch per SSH geben würdest – oder schränke sie auf
einzelne Tasks ein (`services.plugins@Minigame`), siehe [Rechte](permissions.md).

## Panel absichern

- Panel nur per HTTPS freigeben, am besten hinter Nginx (siehe [Installation](installation.md)),
  mit `web.host: 127.0.0.1` und `web.secureCookies: true`
- Zwei-Faktor-Anmeldung für alle verlangen (Einstellungen → Sicherheit)
- API-Tokens mit Ablaufdatum erstellen und für jeden Zweck einen eigenen
- Das Protokoll gelegentlich nach `auth.failed` durchsuchen

## Firewall

- Offen: Proxy-Port (25565), Panel (443 über Reverse-Proxy) und SSH
- Cluster-Port 2560 nur für die IPs deiner Nodes
- Server-Ports ab 40000 und die Bridge (2550) nie öffnen

## Sicherheitslücke gefunden?

Bitte nicht als öffentliches Issue melden, sondern wie in [SECURITY.md](../SECURITY.md) beschrieben.
