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

1. Im Panel unter **Nodes → Node hinzufügen** einen Namen eingeben, z. B. `node-2`.
2. NexoNet zeigt einen Befehl mit Adresse und Schlüssel. Der Schlüssel wird nur einmal angezeigt.
3. Auf der neuen Maschine NexoNet installieren (Installationsskript oder von Hand) und den
   Befehl einmal ausführen:

   ```bash
   sudo systemctl stop nexonet
   cd /opt/nexonet
   sudo -u nexonet java -jar NexoNet.jar --data /opt/nexonet \
     --worker --head ws://10.0.0.1:2560 --name node-2 --secret <schlüssel>
   ```

   NexoNet speichert die Angaben in `config.json`. Mit Strg+C beenden und als Dienst starten:

   ```bash
   sudo systemctl start nexonet
   ```

4. Die Node erscheint im Panel mit grüner Lampe.

Ein Worker hat kein eigenes Panel; sein Port 8080 bleibt zu.

## Head-Node ohne eigene Server

Für größere Netzwerke kann die Head-Node nur das Panel betreiben:

```json
"resources": { "hostServices": false }
```

## Schlüssel erneuern oder Node entfernen

- **Neues Secret** trennt die Node sofort. Den neuen Befehl auf der Node ausführen.
- **Entfernen** sperrt die Node aus. Server, die dort noch laufen, verwaltet NexoNet nicht mehr –
  stoppe sie vorher.

## Fehlersuche

| Problem | Ursache |
| --- | --- |
| Node bleibt rot | Cluster-Port 2560 nicht erreichbar, falscher Schlüssel oder andere Version. Log der Worker-Node prüfen: `journalctl -u nexonet -n 50` |
| Server auf node-2 laufen, Spieler kommen aber nicht hin | `internalHost` auf node-2 steht noch auf `127.0.0.1`, oder die Firewall blockiert die Server-Ports aus dem privaten Netz |
| Server bleibt bei „Vorbereiten“ hängen | Der Worker kann Templates oder die Server-Jar nicht von der Head-Node laden – meist eine Firewall-Regel zwischen den Nodes |
