# Cluster

Eine NexoNet-Installation kann Server auf mehreren Maschinen verteilen. Die erste Installation
ist die **Head-Node**: Sie hat das Panel, die Datenbank und die Templates. Weitere Maschinen
laufen als **Worker** und starten nur Server.

```
                    Spieler
                       │ 25565
              ┌────────▼────────┐
              │  Head-Node      │  Panel :8080
              │  Proxy-1        │  Cluster :2560 ◄────────┐
              │  Lobby-1        │                         │ ws + signierte Downloads
              └────────┬────────┘                         │
                       │ privates Netz (10.0.0.0/24)       │
              ┌────────▼────────┐                ┌───────┴─────────┐
              │  node-2         │                │  node-3         │
              │  BedWars-1..4   │                │  SkyWars-1..6   │
              └─────────────────┘                └─────────────────┘
```

## Wie die Nodes zusammenarbeiten

- Ein Worker verbindet sich per WebSocket mit dem Cluster-Port der Head-Node. Die Anmeldung läuft
  über einen eigenen Schlüssel pro Node (HMAC-Challenge – der Schlüssel selbst wird nie gesendet).
- Templates und Server-Jars lädt der Worker bei Bedarf über signierte Anfragen auf demselben Port.
  Er braucht keinen Zugang zum Panel und keine Datenbank.
- Der Auto-Scaler verteilt Server auf die Node mit dem meisten freien Arbeitsspeicher. Im Task
  kannst du Nodes festlegen.
- Bricht die Verbindung ab, laufen die Server auf dem Worker weiter. Nach dem Wiederverbinden
  übernimmt die Head-Node sie wieder.

Alle Nodes müssen dieselbe NexoNet-Version haben.

## Netzwerk vorbereiten

Proxies müssen die Unterserver auf allen Nodes erreichen. Dafür brauchen die Maschinen ein
privates Netz: ein VLAN bei deinem Hoster, WireGuard oder Tailscale. Öffentliche IPs sind für
Unterserver tabu, weil Backends hinter dem Proxy im Offline-Modus laufen.

Auf **jeder** Node in `config.json` die private IP eintragen:

```json
"network": { "internalHost": "10.0.0.2" }
```

Firewall auf jeder Node:

```bash
# Unterserver nur aus dem privaten Netz
sudo ufw allow from 10.0.0.0/24 to any port 40000:41000 proto tcp
```

Auf der Head-Node zusätzlich:

```bash
sudo ufw allow from 10.0.0.0/24 to any port 2560 proto tcp
```

## Node hinzufügen

Im Panel unter **Nodes → Anleitung** findest du eine Schritt-für-Schritt-Anleitung für VPN,
WS, WSS und die Fehlersuche. Sie ist auch während des Hinzufügens und Verbindens verfügbar.

1. Im Panel unter **Nodes → Node hinzufügen** einen Namen eingeben, z. B. `node-2`.
2. Unter **Einstellungen → Cluster-Adresse** eine `wss://`-Adresse für neue Befehle
   hinterlegen, z. B. `wss://cluster.example.de`. Ohne expliziten Port gelten 443 für WSS
   und 80 für WS; ein anderer Port kann mit `:Port` angegeben werden.
   Der Cluster-Listener selbst spricht kein TLS: Ein TLS-Reverse-Proxy mit gültigem
   Zertifikat muss WebSocket und HTTP-Anfragen an den Cluster-Port weiterleiten. Leer schlägt
   den Panel-Host und Cluster-Port mit `wss://` vor, richtet aber keinen TLS-Proxy ein.
   Die angezeigte Head-Adresse prüfen und gegebenenfalls durch die private IP oder einen
   DNS-only-Namen mit Cluster-Port ersetzen. Eine über Cloudflare geproxte Panel-Domain
   funktioniert für den direkten Cluster-Port nicht.
3. Den Testbefehl auf dem Worker ausführen und das einmalig angezeigte Secret verdeckt eingeben.
   Er prüft die WebSocket-Anmeldung, ohne eine aktive Node zu ersetzen. Der Test benötigt Linux,
   curl und Java 21 oder neuer und muss zu einer Head-Node mit Test-Unterstützung verbinden.
4. Den Installationsbefehl ausführen, Secret und private IP des Workers eingeben. Auf einem neuen
   Linux-Server richtet er den systemd-Dienst ein und startet ihn. Er benötigt zusätzlich sudo
   und Python 3 und installiert bei Bedarf Java 21; bestehende Installationen werden nicht überschrieben.
5. Die Node erscheint im Panel mit grüner Lampe. Bei Problemen: `journalctl -u nexonet -f`.

Die Befehle laden die zur Head-Version passende veröffentlichte Version von GitHub. Eine
Entwicklerversion ohne veröffentlichten Tag lässt sich damit nicht installieren.

Ein Worker hat kein eigenes Panel; sein Port 8080 bleibt zu.

### Privates Netz mit Tailscale

Auf Head und Worker Tailscale nach der [offiziellen Anleitung](https://tailscale.com/download)
installieren, beide im selben Tailnet anmelden und jeweils `tailscale ip -4` ausführen. In
`config.json` auf jeder Maschine `network.internalHost` auf deren eigene Tailscale-IP setzen.
Als Cluster-Adresse beim Hinzufügen `ws://HEAD-TAILSCALE-IP:2560` angeben und die ausdrückliche
Freigabe für unverschlüsseltes WS auswählen; der Installer fragt
nach der Tailscale-IP des Workers. Der Cluster-Port und alle benötigten Backend-Ports müssen
zwischen den Nodes über Tailscale erreichbar sein. Firewall-Regeln und Tailnet-Zugriffsregeln
entsprechend konfigurieren; Backend-Ports nicht öffentlich freigeben. Die Verwendung von `ws://`
ohne VPN oder TLS verschlüsselt den Clusterverkehr nicht.

**Bestehende Worker:** Nach dem Update wird `ws://` standardmäßig abgelehnt. Bevor der Worker
aktualisiert wird, WSS am Head einrichten und `cluster.headAddress` anpassen. Alternativ nur in
einem vertrauenswürdigen, geschützten VPN auf dem Worker in `config.json` unter `cluster` explizit
`"allowInsecureTransport": true` setzen. Beim manuellen Start ist dafür auch
`--allow-insecure-cluster` verfügbar; die Einstellung bleibt gespeichert. WS ohne VPN schützt weder
den Datenverkehr noch die Identität des Head. Änderungen an der Worker-Konfiguration erfordern einen Neustart.

Änderungen an `config.json` erfordern einen Neustart der jeweiligen Node. Dabei werden deren
laufende Services gestoppt; nicht persistente Daten dynamischer Services können verloren gehen.

## Node-Version und Updates

Auf der Nodes-Seite zeigt NexoNet die laufende Version verbundener Nodes an. Ist die Head-Version
neuer, kann ein Update auf diese Version angefordert werden. Der Worker lädt das entsprechende
Release und startet neu; laufende Services werden gestoppt. Eine akzeptierte Anforderung ist noch
keine Bestätigung für den erfolgreichen Abschluss: Worker-Log und Versionsanzeige prüfen.
Ältere Worker ohne diese Update-Funktion melden eine unbekannte Methode; ihr bisheriger
automatischer Update-Mechanismus beim Neuverbinden bleibt erhalten.

## Head-Node ohne eigene Server

Für größere Netzwerke kann die Head-Node nur das Panel betreiben:

```json
"resources": { "hostServices": false }
```

## Schlüssel erneuern oder Node entfernen

- **Neues Secret** trennt die Node sofort. Bei einer bestehenden Installation in
  `/opt/nexonet/config.json` `cluster.secret` aktualisieren und den Dienst neu starten; dabei
  werden die auf der Node laufenden Services beendet.
- **Entfernen** sperrt die Node aus. Server, die dort noch laufen, verwaltet NexoNet nicht mehr –
  stoppe sie vorher.
- Das Entfernen deinstalliert den Worker nicht. Eine Anleitung zum Entfernen von Dienst und
  Programmdatei unter Erhalt der Konfiguration und statischer Daten steht auf der Nodes-Seite.
  Bereits installierte Worker besitzen keine Berechtigung, ihren systemweiten Dienst selbst zu
  entfernen. Beim Stoppen können nicht persistente dynamische Daten gelöscht werden.

## Fehlersuche

| Problem | Ursache |
| --- | --- |
| Node bleibt rot | Cluster-Port 2560 nicht erreichbar, falscher Schlüssel oder andere Version. Log der Worker-Node prüfen: `journalctl -u nexonet -n 50` |
| Server auf node-2 laufen, Spieler kommen aber nicht hin | `internalHost` auf node-2 steht noch auf `127.0.0.1`, oder die Firewall blockiert die Server-Ports aus dem privaten Netz |
| Server bleibt bei „Vorbereiten“ hängen | Der Worker kann Templates oder die Server-Jar nicht von der Head-Node laden – meist eine Firewall-Regel zwischen den Nodes |
