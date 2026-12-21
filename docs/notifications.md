# Benachrichtigungen (Discord und E-Mail)

NexoNet schreibt in einen Discord-Kanal, wenn im Netzwerk etwas passiert.

## Discord einrichten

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

## E-Mail einrichten

Der E-Mail-Dienst ist standardmäßig vollständig ausgeschaltet. Unter **Einstellungen → E-Mail**
aktivieren, SMTP-Server, Port, STARTTLS oder TLS, Absender und gegebenenfalls Benutzername und
Passwort eintragen. Das Zertifikat des Servers wird geprüft. Anschließend eine Testadresse eingeben
und **Test senden** wählen; dabei werden die Einstellungen gespeichert. Zum Entfernen eines
gespeicherten SMTP-Passworts die entsprechende Option auswählen und speichern.

Für Passwort-Links zusätzlich die öffentliche HTTPS-Adresse des Panels ohne Pfad konfigurieren,
zum Beispiel `https://panel.example.com`. Der Reverse-Proxy muss HTTPS für das Panel bereitstellen.
Adressen bestehender Benutzer können unter **Benutzer → Bearbeiten** ergänzt werden. Neue Benutzer
und das erste Admin-Konto benötigen eine Adresse; jede nichtleere Adresse darf nur einmal vorkommen.

Beim Anlegen eines Benutzers ist **Einladungslink per E-Mail senden** vorausgewählt. Der Empfänger
legt sein Passwort über den einmaligen, 24 Stunden gültigen Link selbst fest. Alternativ kann beim
Anlegen ein Passwort manuell gesetzt werden; das funktioniert auch ohne E-Mail-Dienst. Das erste
Admin-Konto wird weiterhin bei der Einrichtung mit Passwort angelegt.
Schlägt der Versand fehl, bleibt das Konto bestehen und die Verwaltung meldet den Fehler. Nach
Korrektur der SMTP-Einstellungen kann unter **Benutzer → Passwort-Link senden** ein neuer Link
verschickt werden. Ein neuer Link ersetzt den bisherigen; ein bestehendes Passwort bleibt bis zur
Verwendung gültig. Schlägt das erneute Versenden fehl, bleibt der vorherige Link gültig, sofern
er nicht inzwischen anderweitig ersetzt oder ungültig gemacht wurde.

Für Ereignis-Mails die gewünschten Benutzer explizit als Empfänger auswählen und die einzelnen
Ereignisse einschalten. Die Auswahl ist unabhängig von Discord. Deaktivierte Konten und Konten ohne
Adresse erhalten keine Ereignis-Mails. Die Nachrichten können Details zum gesamten Netzwerk enthalten;
deshalb nur vertrauenswürdige Empfänger auswählen. Dieselbe Meldung wird höchstens einmal pro Minute,
insgesamt höchstens 20-mal pro Minute ausgelöst.

Bei **Passwort vergessen** wird an die hinterlegte Adresse ein 30 Minuten gültiger, einmaliger Link
gesendet. Die Antwort verrät nicht, ob die Adresse einem aktiven Konto gehört. Ein neues Passwort
meldet bestehende Panel-Sitzungen ab, lässt API-Tokens und eine eingerichtete Zwei-Faktor-Anmeldung
jedoch unverändert. Eine Änderung der Adresse oder des Passworts sowie das Deaktivieren des Kontos
machen vorhandene Links ungültig. Alternativ bleibt `reset-password name` auf der Head-Konsole nutzbar.

Beim Ausschalten werden weder Ereignis-, Einladungs- noch Passwort-E-Mails versendet; die Wiederherstellung per
E-Mail ist ebenfalls abgeschaltet. SMTP-Fehler stehen im Log. Das SMTP-Passwort wird nicht an das
Panel zurückgegeben, liegt aber in der Datenbank der Head-Node: Datenverzeichnis und Backups müssen
entsprechend geschützt werden.
