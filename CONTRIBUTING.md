# Mitarbeiten

Danke, dass du NexoNet verbessern willst. Bugs und Ideen gehören in die
[Issues](https://github.com/JadnK/NexoNet/issues), Sicherheitslücken bitte wie in
[SECURITY.md](SECURITY.md) beschrieben.

## Aufbau

| Modul | Inhalt |
| --- | --- |
| `nexonet-node` | Die eigentliche Anwendung: Prozesse, Auto-Scaler, Cluster, Web-API. Java 21 |
| `nexonet-web` | Das Panel. React 19, TypeScript, Vite |
| `nexonet-bridge` | Plugin für Paper/Folia, Velocity und BungeeCord. Java 17, läuft in jedem Server |
| `nexonet-protocol` | Gemeinsame Konstanten zwischen Node und Bridge |

Die Node bettet beim Bauen die Bridge-Jar und das gebaute Panel ein – heraus kommt eine einzige
Jar.

## Bauen

Voraussetzungen: JDK 21. Node.js lädt Gradle selbst herunter.

```bash
./gradlew build                                # alles inklusive Tests
./gradlew build -Pnexonet.skipWeb=true       # ohne Panel, schneller fürs Backend
./gradlew build -Pnexonet.downloadNode=false # Node.js aus dem PATH verwenden
```

Ergebnis: `nexonet-node/build/libs/NexoNet-<version>.jar`

## Panel entwickeln

```bash
# Terminal 1: NexoNet mit Testdaten starten
mkdir -p run && cd run && java -jar ../nexonet-node/build/libs/NexoNet-*.jar --port 8080

# Terminal 2: Vite mit Hot Reload, leitet /api an Port 8080 weiter
cd nexonet-web
npm ci
npm run dev
```

Das Panel läuft dann auf `http://localhost:5173`. Mit `NEXONET_API=http://host:port npm run dev`
zeigst du auf eine andere Instanz.

## Regeln

- Neue API-Endpunkte prüfen Rechte über `AccessContext` – immer mit Task- oder Template-Bereich,
  wo es einen gibt.
- Alles, was ein Server-Prozess an NexoNet schickt, ist nicht vertrauenswürdig. Die Bridge darf
  nur melden, nie steuern.
- Dateipfade aus Anfragen laufen durch `SafeFs`.
- Texte im Panel sind deutsch, im Satzbau, ohne Großbuchstaben-Labels.
- Code, Kommentare und Commit-Messages dürfen deutsch oder englisch sein, aber pro Datei einheitlich.

## Pull Requests

1. Fork, Branch von `main`.
2. `./gradlew build` muss durchlaufen.
3. Beschreibe im PR, was sich für Benutzer ändert, und trag es unter „Unreleased“ im
   [CHANGELOG](CHANGELOG.md) ein.
