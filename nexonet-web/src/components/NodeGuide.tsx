import { useState } from "react";
import { CopyField, Modal, Notice } from "../ui";

type GuideSection = "overview" | "vpn" | "ws" | "wss" | "install" | "troubleshooting" | "remove";

const sections: { id: GuideSection; label: string }[] = [
  { id: "overview", label: "Überblick" },
  { id: "vpn", label: "VPN einrichten" },
  { id: "ws", label: "WS über VPN" },
  { id: "wss", label: "WSS & Reverse-Proxy" },
  { id: "install", label: "Worker verbinden" },
  { id: "troubleshooting", label: "Fehler beheben" },
  { id: "remove", label: "Worker entfernen" },
];

export default function NodeGuide({ initial, onClose }: { initial: "add" | "remove"; onClose: () => void }) {
  const [section, setSection] = useState<GuideSection>(initial === "remove" ? "remove" : "overview");
  return (
    <Modal title="Node-Anleitung" onClose={onClose} wide footer={<button className="btn primary" onClick={onClose}>Schließen</button>}>
      <div className="node-guide">
        <nav className="node-guide-nav" aria-label="Themen der Node-Anleitung">
          {sections.map((item) => (
            <button type="button" key={item.id} className={section === item.id ? "active" : ""}
              aria-current={section === item.id ? "page" : undefined} onClick={() => setSection(item.id)}>
              {item.label}
            </button>
          ))}
        </nav>
        <div className="node-guide-content">
          {section === "overview" && <>
            <h3>Head und Worker verbinden</h3>
            <p>Die Head-Node betreibt das Panel. Ein Worker verbindet sich zur Head-Node und startet dort zugewiesene Services. Proxies müssen die Backend-Server aller Nodes über ein privates Netzwerk erreichen können.</p>
            <p><strong>Empfohlen:</strong> Tailscale oder WireGuard zwischen allen Nodes einrichten und für den Cluster WS durch dieses VPN nutzen. Alternativ schützt WSS die Cluster-Verbindung per TLS; für die Backend-Server brauchst du weiterhin ein privates Netzwerk.</p>
            <Notice>Ein VLAN oder privates Hosting-Netz ist nicht automatisch verschlüsselt. Backend-Ports und den direkten Cluster-Port niemals öffentlich freigeben.</Notice>
            <p>Beginne links mit „VPN einrichten“ und wähle anschließend „WS über VPN“ oder „WSS &amp; Reverse-Proxy“.</p>
          </>}
          {section === "vpn" && <>
            <h3>Privates Netzwerk mit Tailscale</h3>
            <ol>
              <li>Installiere Tailscale auf Head und Worker nach der <a href="https://tailscale.com/download" target="_blank" rel="noreferrer">offiziellen Anleitung</a>, melde beide Geräte im selben Tailnet an und zeige auf beiden die jeweilige IP an:</li>
            </ol>
            <CopyField value="tailscale ip -4" />
            <ol start={2}>
              <li>Trage auf jeder Node in <code>/opt/nexonet/config.json</code> unter <code>network.internalHost</code> ihre <strong>eigene</strong> Tailscale-IP ein. Bestehende Einstellungen im Bereich <code>network</code> beibehalten; beim neuen Worker fragt der Installer danach.</li>
              <li>Erlaube den Nodes gegenseitig die benötigten Backend-Ports und der Head-Node den Cluster-Port (standardmäßig TCP 2560) über Tailnet- und Firewall-Regeln. Backend-Ports nicht öffentlich freigeben.</li>
              <li>Nach einer Konfigurationsänderung NexoNet auf der betroffenen Node neu starten und danach die Verbindung testen.</li>
            </ol>
            <Notice>Beim Neustart stoppen laufende Services; nicht persistent gespeicherte Daten dynamischer Services können verloren gehen.</Notice>
          </>}
          {section === "ws" && <>
            <h3>WS durch das VPN</h3>
            <p>Verwende nach der VPN-Einrichtung die Tailscale-IP der <strong>Head-Node</strong>, zum Beispiel:</p>
            <CopyField value="ws://HEAD-TAILSCALE-IP:2560" />
            <ol>
              <li>Adresse unter <strong>Einstellungen → Cluster-Adresse</strong> speichern oder beim Verbinden der Node eintragen. 2560 ist der standardmäßige Cluster-Port der Head-Node.</li>
              <li>Im Verbindungsdialog <strong>„Unverschlüsseltes WS ausdrücklich erlauben“</strong> auswählen und Test- und Installationsbefehl auf dem Worker ausführen.</li>
              <li>Bei einem bestehenden Worker in dessen <code>config.json</code> unter <code>cluster</code> die <code>headAddress</code> anpassen und <code>allowInsecureTransport</code> auf <code>true</code> setzen. Das bestehende Secret und andere Einstellungen beibehalten und den Worker neu starten.</li>
            </ol>
            <Notice>WS selbst verschlüsselt oder authentifiziert den Transport nicht. Nur verwenden, wenn das VPN beide Geräte und den gesamten Verbindungsweg schützt.</Notice>
          </>}
          {section === "wss" && <>
            <h3>WSS mit Nginx Proxy Manager</h3>
            <p>WSS benötigt am Cluster-Host einen TLS-Reverse-Proxy mit gültigem Zertifikat. Der Worker braucht kein eigenes Zertifikat. Der direkte NexoNet-Cluster-Port spricht selbst kein TLS.</p>
            <ol>
              <li>DNS für die Cluster-Domain auf den erreichbaren Reverse-Proxy zeigen lassen und in Nginx Proxy Manager einen Proxy-Host für diese Domain anlegen.</li>
              <li><strong>Scheme:</strong> <code>http</code>. <strong>Forward Hostname / IP:</strong> die vom Proxy erreichbare IP der Head-Node. <strong>Forward Port:</strong> den Cluster-Port der Head-Node, standardmäßig <code>2560</code>. Websockets Support aktivieren.</li>
              <li>Unter SSL ein gültiges Zertifikat für genau diese Domain auswählen und HTTPS erzwingen. Der Proxy muss sowohl WebSocket- als auch HTTP-Anfragen an die Head-Node weiterleiten.</li>
              <li>Im Panel als Cluster-Adresse z. B. <code>wss://cluster.example.de</code> speichern. Ohne Port verwendet WSS <code>443</code>; nur bei einem anderen externen Port diesen ergänzen. Der Worker verbindet sich nicht direkt mit Port 2560.</li>
            </ol>
            <Notice>Läuft der Proxy in Docker, zeigt 127.0.0.1 normalerweise auf den Container, nicht auf den Host. WSS schützt nicht automatisch die Backend-Server oder die Verbindung vom Proxy zur Head-Node.</Notice>
          </>}
          {section === "install" && <>
            <h3>Worker hinzufügen</h3>
            <ol>
              <li>Unter <strong>Nodes → Node hinzufügen</strong> einen Namen vergeben. Das einmalig angezeigte Secret vertraulich behandeln und nicht weitergeben.</li>
              <li>Die Cluster-Adresse im Verbindungsdialog prüfen. Für WS über ein geschütztes VPN die ausdrückliche Freigabe auswählen; für WSS ist sie nicht nötig.</li>
              <li>Auf dem Worker den angezeigten Testbefehl ausführen und das Secret verdeckt eingeben. Der Test benötigt Linux, curl und Java 21 oder neuer und ersetzt keine aktive Verbindung.</li>
              <li>Danach den Installationsbefehl ausführen. Er fragt nach Secret und privater IP des Workers, benötigt sudo und Python 3 und überschreibt keine bestehende Installation.</li>
              <li>Im Panel die Verbindung prüfen. Auf dem Worker zeigen die Logs den Status:</li>
            </ol>
            <CopyField value="sudo journalctl -u nexonet -f" />
            <p>Die Befehle laden die veröffentlichte Version der Head-Node. Bei einem bereits installierten Worker Konfiguration und Secret manuell aktualisieren statt erneut zu installieren.</p>
          </>}
          {section === "troubleshooting" && <>
            <h3>Verbindung prüfen</h3>
            <p><strong>Timeout:</strong> DNS, Firewall, VPN-Regeln und den richtigen Port prüfen. Bei WS über VPN den direkten Cluster-Port 2560 erreichen; bei WSS den externen Proxy-Port, meist 443.</p>
            <p><strong>WSS-Zertifikatsfehler:</strong> Domain, Zertifikat und DNS am Reverse-Proxy prüfen. Der Worker muss dem Zertifikat vertrauen; IP-Adressen passen nicht zu jedem Domain-Zertifikat.</p>
            <p><strong>WebSocket-Handshake fehlgeschlagen:</strong> Im Proxy WebSocket-Unterstützung aktivieren und auf HTTP, die erreichbare Head-IP und Port 2560 weiterleiten – nicht zurück auf den eigenen HTTPS-Port 443.</p>
            <p><strong>Node abgelehnt:</strong> Name und Secret in der Worker-Konfiguration prüfen. Secret nicht in Logs oder Screenshots veröffentlichen.</p>
            <p><strong>Node verbunden, Spieler kommen nicht auf Server:</strong> <code>network.internalHost</code> und die privaten Backend-Ports auf allen Nodes prüfen.</p>
            <CopyField value="sudo journalctl -u nexonet -n 100 --no-pager" />
          </>}
          {section === "remove" && <>
            <h3>Worker entfernen</h3>
            <Notice>Das Entfernen im Panel deinstalliert den Worker nicht automatisch. Stoppen beendet seine Services; nicht persistente Daten dynamischer Services können dabei gelöscht werden.</Notice>
            <p>Auf dem Worker ausführen. Die Konfiguration und Serverdaten bleiben erhalten, soweit sie beim Stoppen nicht als dynamische Daten entfernt werden:</p>
            <CopyField value={"sudo python3 -c 'import json,sys; c=json.load(open(\"/opt/nexonet/config.json\")); sys.exit(0 if c.get(\"role\") == \"WORKER\" else \"Abbruch: Keine Worker-Node\")' && \\\nsudo systemctl disable --now nexonet && \\\nsudo rm -f /etc/systemd/system/nexonet.service && \\\nsudo systemctl daemon-reload && \\\nsudo rm -f /opt/nexonet/NexoNet.jar"} />
            <p>Danach die Node im Panel entfernen. Diese Befehle gelten für die Standardinstallation unter <code>/opt/nexonet</code>.</p>
          </>}
        </div>
      </div>
    </Modal>
  );
}
