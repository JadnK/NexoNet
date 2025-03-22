# NexoNet

Cloud-System für Minecraft-Netzwerke, das komplett über den Browser bedient wird.
Ähnlich wie CloudNet, nur ohne Konsole: Server anlegen, starten, Konsole lesen – alles im Panel.

> Vorabversion. Konfiguration und Datenbank können sich bis 1.0 noch ändern.

## Was geht schon

- Tasks für Paper und Velocity, die Server-Jar lädt NexoNet selbst
- Templates
- Server melden sich automatisch am Proxy an
- Live-Konsole im Browser
- Unterserver lauschen nur auf `127.0.0.1` und lassen nur den eigenen Proxy rein

## Starten

Java 21 oder neuer.

```bash
java -jar NexoNet.jar
```

Das Panel läuft auf `http://<server-ip>:8080`.

## Bauen

```bash
./gradlew build
```

Die Jar liegt danach in `nexonet-node/build/libs/`.

## Lizenz

MIT
