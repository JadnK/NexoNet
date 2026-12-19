# Netzwerk-Datenbank

Eine gemeinsame SQL-Datenbank für Plugins auf allen Servern: LuckPerms, Economy, Statistiken, eigene Plugins.
Einrichten im Panel unter **System → Datenbank** (Recht „Netzwerk-Datenbank“, `database.manage`).

## Welche Datenbank?

**MariaDB** – sie spricht MySQL, und MySQL unterstützen fast alle Minecraft-Plugins. PostgreSQL können deutlich
weniger Plugins. NexoNet kann beides.

## Einrichten

| | |
| --- | --- |
| **Von NexoNet erstellen** | NexoNet startet MariaDB 11.4 oder PostgreSQL 17 in Docker. Passwörter werden erzeugt, der Port ist nur auf der internen Adresse erreichbar (`network.internalHost`, Standard `127.0.0.1`), die Daten liegen in `database/<mariadb\|postgresql>` im NexoNet-Ordner. Der Container startet mit dem Rechner neu (`--restart unless-stopped`). |
| **Eigene verbinden** | Host, Port, Datenbank, Benutzer und Passwort einer vorhandenen Datenbank. NexoNet testet die Verbindung, bevor es sie übernimmt. |

Für „Von NexoNet erstellen“ braucht der Rechner Docker, und der Benutzer, unter dem NexoNet läuft, muss es
benutzen dürfen (Gruppe `docker`). Das Panel zeigt an, ob Docker bereit ist.

**Trennen** stoppt einen von NexoNet erstellten Container, die Daten bleiben. „Erstellen“ startet ihn später
wieder mit denselben Daten.

Weitere Datenbanken (z. B. eine nur für LuckPerms) legst du unter **Datenbanken** an; der Netzwerk-Benutzer darf
sie nutzen.

## Wer die Zugangsdaten bekommt

Nur Server von Tasks, die du unter **Zugang** anhakst (auch im Task-Editor unter „Plugin-API“). Plugins können
sich diesen Zugang nicht selbst geben. Er gilt ab dem nächsten Start eines Servers. Ein Server mit Zugang bekommt:

### Platzhalter in Config-Dateien

NexoNet ersetzt sie beim Start in Text-Configs (`.yml`, `.properties`, `.conf`, `.toml`, `.json` …) im
Server-Ordner, in `config/` und in `plugins/`:

| Platzhalter | |
| --- | --- |
| `%nexonet_db_type%` | `mariadb` oder `postgresql` (passt direkt für LuckPerms `storage-method`) |
| `%nexonet_db_host%` | Host |
| `%nexonet_db_port%` | Port |
| `%nexonet_db_address%` | `host:port` |
| `%nexonet_db_name%` | Datenbank (`nexonet`) |
| `%nexonet_db_user%` | Benutzer |
| `%nexonet_db_password%` | Passwort |
| `%nexonet_db_url%` | JDBC-URL |

Beispiel LuckPerms – `plugins/LuckPerms/config.yml` im Template:

```yaml
storage-method: '%nexonet_db_type%'
data:
  address: '%nexonet_db_address%'
  database: 'luckperms'          # oder '%nexonet_db_name%'
  username: '%nexonet_db_user%'
  password: '%nexonet_db_password%'
```

Setz die Platzhalter in Anführungszeichen – ein Wert, der mit `%` beginnt, ist sonst kein gültiges YAML.
Hat ein Task keinen Zugang, bleiben die Platzhalter stehen und die Konsole des Servers sagt das beim Start.

Bei **statischen** Servern wird die Datei nur beim ersten Mal aus dem Template kopiert; danach bleibt die
ausgefüllte Version stehen. Leg `plugins/LuckPerms` nicht unter „Dauerhafte Dateien“ ab, wenn die Config aus dem
Template kommen soll – sonst überschreibt die gespeicherte alte Config die neue.

### Umgebungsvariablen

`NEXONET_DB_TYPE`, `NEXONET_DB_HOST`, `NEXONET_DB_PORT`, `NEXONET_DB_NAME`, `NEXONET_DB_USER`,
`NEXONET_DB_PASSWORD`, `NEXONET_DB_URL`.

### Java-API

```java
Database db = NexoNetApi.get().database().orElseThrow();
try (Connection c = db.connect()) {
    // …
}
```

`db.url()`, `db.user()` und `db.password()` gehen direkt in einen Connection-Pool wie HikariCP. Andere
Datenbanken auf demselben Server: `db.url("luckperms")` oder `db.connect("luckperms")`.

Die JDBC-URL nutzt für MariaDB das Schema `jdbc:mysql://` – der MySQL-Treiber ist in Paper schon enthalten.
Für PostgreSQL bringt dein Plugin den Treiber selbst mit.

Ohne Zugang wirft `database()` eine `NexoNetException` mit `forbidden()`; ist keine Datenbank eingerichtet, ist
das Ergebnis leer. Über HTTP (`NexoNetApi.builder()`) braucht der Token das Recht `database.manage`.

## Mehrere Nodes

Server auf anderen Nodes erreichen die Datenbank unter der Adresse, die bei **Host** steht. Für eine von NexoNet
erstellte Datenbank ist das die interne Adresse des Heads (`network.internalHost`); steht sie auf `127.0.0.1`,
erreichen nur Server auf dem Head-Rechner die Datenbank. Stell sie dann auf die private IP des Heads.
