# Statische und dynamische Server

Jeder Task ist entweder **dynamisch** oder **statisch**. Das legt fest, was mit den Dateien eines
Servers passiert, wenn er stoppt.

## Dynamisch – frisch bei jedem Start

Lobbys, Minigames, BedWars-Runden. Jeder Start beginnt mit einer leeren Kopie der Templates, beim
Stoppen wird der Ordner gelöscht. Was du dauerhaft ändern willst, gehört ins **Template** des Tasks.

### Dauerhafte Dateien und Ordner

Manche Dinge sollen trotzdem bleiben, z. B. die LuckPerms-Daten einer Lobby oder eine Statistik-Datei.
Trag sie am Task unter *Templates → Dauerhafte Dateien und Ordner* ein, ein Pfad pro Zeile:

```
plugins/LuckPerms
plugins/MeinPlugin/stats.yml
```

NexoNet sichert diese Pfade beim Stoppen und spielt sie beim nächsten Start wieder ein – nach den
Templates, sie haben also Vorrang. Die Konsole zeigt dabei „Dauerhaft: … gesichert / wiederhergestellt“.
Änderst du die Liste, gilt sie sofort auch für schon laufende Server.

Laufen mehrere Server eines Tasks gleichzeitig, teilen sie sich diese Kopie: Es gewinnt der, der zuletzt
stoppt. Die Kopie liegt auf der Node unter `services/persistent/<task>/` – läuft ein Task auf mehreren
Nodes, hat jede Node ihre eigene.

## Statisch – behält alles

Survival, CityBuild, Bauserver. Welten, Configs, Plugins und Spielerdaten bleiben erhalten. Statische
Tasks haben **kein eigenes Template**: Du verwaltest den Server direkt im Panel unter
*Services → Name → Dateien* und *Plugins*. Nur Plugins aus `global-server` (z. B. LuckPerms) kommen
weiterhin dazu, wenn sie fehlen oder aktualisiert wurden.

### Welt austauschen oder Dateien bearbeiten

1. *Services → CityBuild-1 → Stoppen.* Der Server bleibt als „Gestoppt“ in der Liste und startet nicht
   von selbst neu.
2. Unter *Dateien* die alten Welt-Ordner löschen (mehrere auf einmal: Häkchen setzen) und die neue Welt
   hochladen – den Ordner per Drag & Drop oder „Ordner hochladen“. Ein Balken zeigt den Fortschritt.
   Der Ordner muss so heißen wie `level-name` in der `server.properties`, `level.dat` direkt darin.
3. *Starten.*

*Dateien löschen* oben rechts setzt den Server komplett zurück – beim nächsten Start beginnt er neu.

## Geplanter Neustart

In der Task-Übersicht führt **Neustartplan** direkt zur Einstellung des jeweiligen Tasks.
Im Task-Editor unter **Automatischer Neustart** Uhrzeit, Zeitzone, Wochentage, Vorwarnung
(0–120 Sekunden) und Nachricht einstellen. Der Plan betrifft laufende Services des Tasks;
gestoppte Services bleiben gestoppt. Dynamische Services behalten wie üblich nur ihre
konfigurierten dauerhaften Pfade. Änderungen benötigen `tasks.resources`. Die Vorwarnung
erfolgt bei verbundenen Bridges im Spiel, andernfalls über `say`; bei Proxies ist eine
verbundene Bridge für die Meldung erforderlich. Fehler stehen im Node-Log.

Optional kann pro Task **Spieler vor Neustart in andere Lobby verschieben** aktiviert werden.
Die Proxy-Bridge versucht dann, Spieler des betroffenen Servers auf eine andere laufende,
nicht volle Lobby ohne Wartung zu verschieben. Auch andere Services mit gleichzeitigem
Neustarttermin sind als Ziel ausgeschlossen. Dafür muss die aktualisierte Bridge auf den
Proxies laufen; Proxies nach einem NexoNet-Update gegebenenfalls neu starten.
Der Neustart wartet mindestens zehn Sekunden nach dem Verschiebeversuch und kann dadurch
bei kurzer Vorwarnung entsprechend später stattfinden. Ist keine Lobby verfügbar, scheitert
der Wechsel oder kommen Spieler danach hinzu, wird trotzdem neu gestartet und sie können
getrennt werden. Fehler stehen im Proxy-Log. Standalone-Server und Proxy-Neustarts werden
nicht verschoben; ein Proxy-Wechsel ist damit nicht möglich.

Der Plan läuft nur, während die Head-Node läuft. Ein Termin wird pro Tag höchstens einmal
ausgelöst. Startet die Head-Node während der Vorwarnzeit neu, wird der noch bevorstehende
Termin erneut eingeplant; ein bereits verpasster Termin wird nicht nachgeholt.

Beim Spielertransfer reserviert die Head-Node freie Lobby-Plätze gemeinsam für alle unterstützten
Proxies. Dafür müssen die Proxy-Bridges nach dem Update neu gestartet werden. Die Reservierung
beruht auf zuletzt gemeldeten Spielerzahlen; gleichzeitige externe Verbindungen und verspätete
Meldungen können weiterhin zu fehlgeschlagenen Transfers führen. Auch ohne freien Platz wird
der Server wie geplant neu gestartet.
Bei der Zeitumstellung werden übersprungene Uhrzeiten auf die nächste gültige Uhrzeit verschoben;
eine doppelt vorkommende Uhrzeit wird nur beim ersten Auftreten berücksichtigt.

## Netzwerk-Wartungsplan

Unter **Einstellungen → Wartungsplan** kann eine einmalige oder wöchentliche Wartung mit
Beginn, Ende, Zeitzone und Vorwarnung eingerichtet werden. Liegt das Ende vor dem Beginn,
endet die Wartung am Folgetag. Beim Beginn werden Spieler ohne `nexonet.maintenance.bypass`
von verbundenen Proxies getrennt. Die Warnung wird einmal an verbundene Proxies gesendet;
ohne verbundene Proxies kann sie nicht zugestellt werden.
Der Plan wird auch nach einem Head-Neustart anhand der aktuellen Zeit angewendet. Manuelle
Task-Wartungen bleiben unabhängig vom Plan erhalten. Ausschalten oder Ändern des Plans
beendet nur dessen eigenen Wartungsmodus. Bei der Zeitumstellung werden übersprungene
Uhrzeiten nach vorne verschoben und doppelte Uhrzeiten beim ersten Auftreten berücksichtigt;
falls dadurch das Ende nicht nach dem Beginn liegt, entfällt dieser Termin.

Die Service-Konsole zeigt angemeldete Benutzer mit geöffnetem Live-Konsolenfenster.
Mehrere Tabs desselben Benutzers zählen als eine Person; bei HTTP-Ersatzbetrieb ist die
Zuschaueranzeige nicht verfügbar.

### Ältere Tasks

Hatte ein statischer Task vor Version 1.4 ein eigenes Template, nutzt NexoNet es nicht mehr. Das
Template bleibt unter *Templates* stehen, bis du es löschst.
