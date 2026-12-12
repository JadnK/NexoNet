# Sicherheit

## Unterstützte Versionen

| Version | Sicherheitsupdates |
| --- | --- |
| 1.0.x | ja |
| < 1.0 | nein |

## Lücke melden

Bitte melde Sicherheitslücken **nicht** als öffentliches Issue. Nutze stattdessen
[„Report a vulnerability“](https://github.com/JadnK/NexoNet/security/advisories/new) im
Security-Tab des Repositorys.

Hilfreich sind:

- betroffene Version und Konfiguration (z. B. Velocity oder BungeeCord, `runAsUser` an oder aus)
- Schritte zum Nachstellen
- was ein Angreifer damit erreicht

Du bekommst innerhalb einer Woche eine Antwort. Ist die Lücke bestätigt, erscheint ein Fix als
Patch-Release, und du wirst im Advisory genannt, wenn du möchtest.

## Was als Lücke zählt

Besonders interessiert uns alles, womit

- ein Unterserver oder Plugin Rechte im Panel oder auf anderen Servern bekommt,
- jemand ohne Proxy auf einen Unterserver kommt,
- ein Benutzer mehr Rechte bekommt, als seine Rollen erlauben,
- eine Worker-Node ohne gültigen Schlüssel in den Cluster kommt.

Nicht als Lücke zählt, was ein Benutzer mit Rechten tun kann, die laut [Härtung](docs/hardening.md)
Code-Ausführung bedeuten (`services.plugins`, `services.files` usw.).
