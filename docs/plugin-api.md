# Java-API für Plugins

Mit `nexonet-api` steuert ein Plugin (oder jedes andere Java-Programm) dein Netzwerk: Server starten
und stoppen, auf einen fertigen Server warten, Spieler verschieben, Konsolenbefehle schicken. Typischer
Fall ist ein BedWars-Plugin in der Lobby, das für jede Runde einen frischen Server startet.

Die Bibliothek spricht die [HTTP-API](api.md) mit einem API-Token. Sie läuft ab Java 17, also auch in
Paper-, Velocity- und BungeeCord-Plugins.

## Einbinden (IntelliJ)

Die Bibliothek kommt über [JitPack](https://jitpack.io/#JadnK/NexoNet) direkt aus dem GitHub-Release.
Die Version ist der Tag, z. B. `v1.2.0`.

**Gradle** (`build.gradle.kts`):

```kotlin
repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
    maven("https://jitpack.io")
}

dependencies {
    compileOnly("io.papermc.paper:paper-api:1.21.4-R0.1-SNAPSHOT")
    implementation("com.github.JadnK.NexoNet:nexonet-api:v1.2.0")
}
```

**Maven** (`pom.xml`):

```xml
<repositories>
  <repository>
    <id>jitpack.io</id>
    <url>https://jitpack.io</url>
  </repository>
</repositories>

<dependency>
  <groupId>com.github.JadnK.NexoNet</groupId>
  <artifactId>nexonet-api</artifactId>
  <version>v1.2.0</version>
</dependency>
```

Danach in IntelliJ einmal *Gradle → Reload* (bzw. *Maven → Reload Project*). Die Bibliothek muss in
dein Plugin-Jar, z. B. mit dem Shadow-Plugin (`com.gradleup.shadow`) oder dem Maven Shade Plugin.
Gson musst du nicht mitliefern, das bringen Paper, Velocity und BungeeCord selbst mit.

Ohne Gradle oder Maven: Jedes Release enthält `nexonet-api-<version>.jar`. In IntelliJ unter
*File → Project Structure → Libraries → +* hinzufügen.

## Token anlegen

Der Token hat die Rechte des Panel-Kontos, zu dem er gehört. Gib dem Plugin deshalb ein eigenes Konto:

1. **Rollen**: neue Rolle „BedWars-Plugin“ mit `services.view`, `services.power@BedWars` und – falls das
   Plugin Spieler verschieben soll – `services.players`.
2. **Benutzer**: Benutzer `bedwars-plugin` mit dieser Rolle anlegen.
3. Als dieser Benutzer anmelden: **Konto → API-Tokens → Token erstellen**. Der Token (`nxt_…`) wird
   nur einmal angezeigt.

So kann das Plugin nur BedWars-Server starten und stoppen, aber nichts anderes im Netzwerk ändern.

## Verbinden

```java
NexoNetApi api = NexoNetApi.builder()
        .url("https://panel.example.de")      // oder http://127.0.0.1:8080, wenn das Plugin auf derselben Maschine läuft
        .token(getConfig().getString("nexonet.token"))
        .build();
```

Alternativ ohne Config-Datei: Trag am Task unter *Java & Start → Umgebungsvariablen* `NEXONET_API_URL`
und `NEXONET_API_TOKEN` ein und verbinde mit `NexoNetApi.fromEnvironment()`. `NexoNetApi.currentService()`
und `NexoNetApi.currentTask()` sagen dem Plugin, auf welchem Server es selbst läuft.

## Beispiel: Runde starten

```java
public final class BedWarsLobby extends JavaPlugin {

    private NexoNetApi api;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        api = NexoNetApi.builder()
                .url(getConfig().getString("nexonet.url"))
                .token(getConfig().getString("nexonet.token"))
                .build();
    }

    @Override
    public void onDisable() {
        api.close();
    }

    /** Startet eine neue Runde und schickt die Spieler hin, sobald der Server bereit ist. */
    public void startRound(List<Player> players) {
        api.async(() -> {
            String server = api.startService("BedWars");              // z. B. "BedWars-4"
            api.awaitRunning(server, Duration.ofMinutes(2));
            return server;
        }).whenComplete((server, error) -> Bukkit.getScheduler().runTask(this, () -> {
            if (error != null) {
                players.forEach(p -> p.sendMessage("§cKeine Runde frei: " + error.getMessage()));
                return;
            }
            players.forEach(p -> api.async(() -> api.sendPlayer(p.getUniqueId(), server)));
        }));
    }
}
```

Auf dem BedWars-Server selbst beendet sich die Runde am Ende so:

```java
NexoNetApi.currentService().ifPresent(self -> api.async(() -> api.stopService(self)));
```

Ein dynamischer Server wird beim Stoppen gelöscht – die nächste Runde startet wieder frisch aus dem Template.

**Wichtig:** Alle Methoden warten auf die Antwort von NexoNet. Ruf sie nie im Main-Thread des Servers auf,
sondern mit `api.async(...)` oder dem Scheduler. Callbacks laufen auf einem NexoNet-Thread – für alles,
was die Welt oder Spieler anfasst, zurück in den Main-Thread wechseln (`runTask`).

## Alle Methoden

| Methode | Macht |
| --- | --- |
| `services()`, `services(task)`, `service(name)` | Services mit Status, Port, Spielern |
| `startService(task)`, `startServices(task, n)` | Neue Services starten, gibt die Namen zurück |
| `awaitRunning(name, timeout)`, `awaitState(...)` | Warten, bis ein Service läuft (oder gestoppt ist) |
| `stopService`, `restartService`, `killService` | Stoppen (dynamisch = löschen), neu starten, hart beenden |
| `command(service, line)`, `console(service, lines)` | Konsolenbefehl senden, Konsole lesen |
| `deleteStaticService(task, service)` | Gespeicherte Daten eines statischen Servers löschen |
| `tasks()`, `task(name)` | Tasks lesen |
| `setMaintenance(task, on)`, `setEnabled(task, on)` | Wartung, Task an/aus |
| `players()`, `player(name)`, `player(uuid)` | Spieler im ganzen Netzwerk |
| `sendPlayer(uuid, service)`, `kickPlayer(uuid, reason)` | Spieler verschieben, kicken |
| `broadcast(miniMessage)` | Nachricht an alle |
| `async(...)` | Aufruf im Hintergrund, gibt ein `CompletableFuture` zurück |

Fehler kommen als `NexoNetException`. `e.forbidden()` heißt, dem Konto fehlt ein Recht;
`e.notFound()`, dass Task, Service oder Spieler nicht existieren.

Alles andere – Tasks anlegen, Dateien, Templates – geht über die [HTTP-API](api.md).
