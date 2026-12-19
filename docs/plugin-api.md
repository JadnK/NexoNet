# Java-API für Plugins

Mit `nexonet-api` steuert ein Plugin dein Netzwerk: Server starten (auch mit eigenen Einstellungen pro
Runde), stoppen, Spieler verschieben, bannen, Tasks anlegen – und auf Ereignisse reagieren. Typischer Fall:
ein BedWars-Plugin in der Lobby, das für jede Runde einen frischen Server startet.

**Auf einem NexoNet-Server braucht das Plugin keine Panel-Adresse und keinen Token.** Die API merkt selbst,
dass sie auf einem Server oder Proxy von NexoNet läuft, und spricht über die Bridge direkt mit NexoNet.

## Einbinden (IntelliJ)

Die Bibliothek kommt über [JitPack](https://jitpack.io/#JadnK/NexoNet) aus dem GitHub-Release. Die Version
ist der Tag, z. B. `v1.6.0`. Sie wird nur zum **Kompilieren** gebraucht – zur Laufzeit liefert die
NexoNet-Bridge sie mit. Also `compileOnly`, nicht mit ins Plugin-Jar packen.

**Gradle** (`build.gradle.kts`):

```kotlin
repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
    maven("https://jitpack.io")
}

dependencies {
    compileOnly("io.papermc.paper:paper-api:1.21.4-R0.1-SNAPSHOT")
    compileOnly("com.github.JadnK.NexoNet:nexonet-api:v1.6.0")
}
```

**Maven**: Repository `https://jitpack.io`, Abhängigkeit `com.github.JadnK.NexoNet:nexonet-api:v1.6.0`
mit `<scope>provided</scope>`.

Dann die Bridge als Abhängigkeit eintragen, damit dein Plugin nach ihr lädt:

| Plattform | Eintrag |
| --- | --- |
| Paper/Spigot (`plugin.yml`) | `depend: [NexoNetBridge]` |
| BungeeCord (`bungee.yml`) | `depends: [NexoNetBridge]` |
| Velocity | `@Plugin(..., dependencies = @Dependency(id = "nexonet-bridge"))` |

## Verbinden

```java
NexoNetApi api = NexoNetApi.get();
```

Das ist alles. `NexoNetApi.available()` sagt, ob das Plugin gerade auf einem NexoNet-Server läuft.

**Wichtig:** Jeder Aufruf wartet auf NexoNet. Im Main-Thread des Servers lehnt die API ihn ab – nutze
`api.async(...)` und wechsle für alles, was die Welt oder Spieler anfasst, zurück in den Main-Thread.

## Was ein Plugin darf

| | |
| --- | --- |
| **Immer** | Services, Tasks, Spieler und Strafen lesen; Eigenschaften des eigenen Servers setzen; Events |
| **Nach Freigabe** | Alles, was das Netzwerk ändert |

Freigeben im Panel: *Tasks → Lobby → Plugin-API*, z. B. „Services starten und stoppen – nur für BedWars“.
Ohne Freigabe kommt eine `NexoNetException` mit `forbidden() == true` und einer Meldung, was fehlt. Ein
Plugin kann sich selbst keine Rechte geben, auch nicht über `updateTask`.

| Freigabe | Methoden |
| --- | --- |
| Services starten und stoppen | `startService`, `startStaticService`, `stopService`, `restartService`, `killService` |
| Konsolenbefehle senden / Konsole lesen | `command` / `console` |
| Spieler verschieben und kicken | `sendPlayer`, `kickPlayer` |
| Task-Einstellungen und Wartung ändern | `updateTask`, `setMaintenance`, `setEnabled` |
| Tasks anlegen und löschen | `createTask`, `deleteTask`, `deleteStaticService` |
| Spieler bannen und muten | `ban`, `mute`, `unban`, `unmute` |
| Konsolenbefehle für alle Tasks | `broadcast` |

## Beispiel: BedWars-Runden

In der Lobby (Task `Lobby` hat „Services starten und stoppen“ für `BedWars`):

```java
public final class BedWarsLobby extends JavaPlugin {

    private final NexoNetApi api = NexoNetApi.get();

    /** Freie Runde suchen – sonst eine neue auf der gewünschten Map starten. */
    public void play(Player player, String map) {
        api.async(() -> api.services("BedWars").stream()
                        .filter(s -> s.running() && s.hasSpace() && s.is("state", "WAITING") && s.is("map", map))
                        .findFirst()
                        .map(Service::name)
                        .orElseGet(() -> {
                            String name = api.startService(ServiceRequest.of("BedWars")
                                    .template("map-" + map.toLowerCase())   // nach den Templates des Tasks
                                    .env("MAP", map)                         // System.getenv("MAP") in der Runde
                                    .property("map", map)
                                    .maxPlayers(8));
                            api.awaitRunning(name, Duration.ofMinutes(2));
                            return name;
                        }))
           .thenAccept(server -> api.async(() -> api.sendPlayer(player.getUniqueId(), server)))
           .exceptionally(error -> {
               Bukkit.getScheduler().runTask(this, () -> player.sendMessage("§cKeine Runde frei: " + error.getMessage()));
               return null;
           });
    }
}
```

In der Runde selbst (Task `BedWars`, braucht keine Freigabe für die eigenen Eigenschaften):

```java
NexoNetApi api = NexoNetApi.get();
String map = System.getenv("MAP");

api.async(() -> api.setProperty("state", "WAITING"));   // Lobby sieht: Runde nimmt Spieler
// … Spiel startet
api.async(() -> api.setProperty("state", "INGAME"));
// … Spiel vorbei: Runde beendet sich selbst (braucht "Services starten und stoppen" für BedWars)
api.async(() -> api.stopService(api.self().name()));
```

Eigenschaften sieht jedes Plugin sofort in `Service#properties()`, das Panel zeigt sie am Service.
Ein dynamischer Server wird beim Stoppen gelöscht – die nächste Runde startet frisch.

## Datenbank

Ist im Panel eine Netzwerk-Datenbank eingerichtet und hat der Task Datenbank-Zugang:

```java
Database db = api.database().orElseThrow();
try (Connection c = db.connect()) {
    // MariaDB über den MySQL-Treiber, den Paper mitbringt
}
```

Mehr dazu, auch zu den Platzhaltern für Configs: [Datenbank](database.md).

## Events

```java
api.onServiceStart(service -> log("läuft: " + service.name()));
api.onServiceStop(service -> log("weg: " + service.name()));
api.onServiceUpdate(service -> updateSigns(service));          // auch bei geänderten Eigenschaften
api.onPlayerJoin(player -> log(player.name() + " ist online"));
api.onPlayerSwitch(player -> log(player.name() + " → " + player.server()));
Subscription sub = api.onPlayerQuit(player -> log(player.name() + " ist weg"));
sub.cancel();                                                   // wieder abmelden
```

Events laufen auf einem NexoNet-Thread und kommen spätestens nach etwa 1,5 Sekunden an.

## Alle Methoden

| Methode | Macht |
| --- | --- |
| `services()`, `services(task)`, `service(name)`, `self()` | Services mit Zustand, Port, Spielern und Eigenschaften |
| `startService(task)`, `startServices(task, n)` | Neue Services starten, gibt die Namen zurück |
| `startService(ServiceRequest)` | Neuer Service mit eigenen Templates, Umgebungsvariablen, Eigenschaften, RAM, Spielerlimit |
| `awaitRunning(name, timeout)`, `awaitState(...)` | Warten, bis ein Service läuft (oder gestoppt ist) |
| `stopService`, `restartService`, `killService`, `startStaticService` | Stoppen (dynamisch = löschen), neu starten, hart beenden, statischen wieder starten |
| `command(service, line)`, `console(service, lines)` | Konsolenbefehl senden, Konsole lesen |
| `setProperty(key, value)`, `removeProperty(key)` | Eigenschaften des eigenen Servers (max. 32, je 256 Zeichen) |
| `tasks()`, `task(name)` | Tasks lesen |
| `createTask(TaskRequest)`, `updateTask(name, TaskRequest)`, `deleteTask(name)` | Tasks anlegen, ändern (nur gesetzte Felder), löschen |
| `setMaintenance(task, on)`, `setEnabled(task, on)` | Wartung, Task an/aus |
| `deleteStaticService(task, service)` | Gespeicherte Daten eines statischen Servers löschen |
| `players()`, `player(name)`, `player(uuid)` | Spieler im ganzen Netzwerk |
| `sendPlayer(uuid, service)`, `kickPlayer(uuid, reason)`, `broadcast(text)` | Spieler verschieben, kicken, Nachricht an alle |
| `ban(...)`, `mute(...)`, `unban(uuid)`, `unmute(uuid)` | Strafen; Dauer `null` = dauerhaft |
| `punishments(uuid)`, `activePunishments()` | Strafen lesen |
| `onServiceStart/Stop/Update`, `onPlayerJoin/Quit/Switch` | Events |
| `async(...)` | Aufruf im Hintergrund, gibt ein `CompletableFuture` zurück |

Fehler kommen als `NexoNetException`: `forbidden()` = Freigabe fehlt, `notFound()` = gibt es nicht.

## Außerhalb des Netzwerks

Für einen Discord-Bot oder ein Web-Backend, das nicht auf einem NexoNet-Server läuft, gibt es dieselbe API
über HTTP mit einem API-Token. Hier ist die Bibliothek eine normale Abhängigkeit (`implementation`):

```java
NexoNetApi api = NexoNetApi.builder()
        .url("https://panel.example.de")
        .token("nxt_...")            // Panel → Konto → API-Tokens
        .build();
```

Der Token hat die Rechte seines Panel-Kontos – lege dafür einen eigenen Benutzer mit passender Rolle an.
`setProperty` geht nur über die Bridge; Events kommen per Abfrage alle 2 Sekunden.

## Von 1.2 auf 1.6 umsteigen

`NexoNetApi` ist jetzt ein Interface. Code mit `NexoNetApi.builder()…build()` läuft unverändert weiter.
`Service` hat zwei neue Felder (`properties`, `startedAt`) – wer den Record selbst erzeugt, muss sie ergänzen.
