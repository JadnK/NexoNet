# Benachrichtigungen (Discord)

NexoNet schreibt in einen Discord-Kanal, wenn im Netzwerk etwas passiert.

## Einrichten

1. In Discord: Kanal-Einstellungen → *Integrationen* → *Webhooks* → *Neuer Webhook* → *Webhook-URL kopieren*.
2. Im Panel: *Einstellungen → Benachrichtigungen*, die URL einfügen, **Testnachricht** klicken.
3. Auswählen, worüber NexoNet schreiben soll, und speichern.

## Ereignisse

| Ereignis | Wann |
| --- | --- |
| Server abgestürzt | Ein Service endet unerwartet |
| Mehrere Abstürze hintereinander | 3 Abstürze eines Tasks in 2 Minuten – automatische Starts pausieren |
| Node getrennt | Eine Node verliert die Verbindung zum Head |
| Wartung an oder aus | Jemand schaltet die Wartung eines Tasks (oder des Proxys = ganzes Netzwerk) |
| Bans und Mutes | Ein Spieler wird gebannt, gemutet oder die Strafe aufgehoben |
| Rang-Änderung aus dem Spiel wartet | Eine `/lp`-Änderung oder ein Import wartet auf Freigabe |
| Neue NexoNet-Version | Die automatische Update-Prüfung hat eine neue Version gefunden |

Niemand wird erwähnt (`@everyone` und Rollen sind abgeschaltet). Dieselbe Meldung kommt höchstens einmal
pro Minute, insgesamt höchstens 20 pro Minute – ein Crash-Loop flutet den Kanal nicht.

Die Webhook-URL ist ein Geheimnis: Wer sie kennt, kann in den Kanal schreiben. Sie steht nur für Benutzer
mit `settings.manage` im Panel.
