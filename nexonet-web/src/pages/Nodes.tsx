import { useState } from "react";
import { api, enc, type NodeView } from "../api";
import { useCan } from "../auth";
import { useLive } from "../live";
import { bytes, duration, mb, relTime } from "../format";
import { Bar, CopyField, Field, Lamp, Modal, Notice, PageHeader, useFeedback } from "../ui";

interface JoinInfo {
  name: string;
  secret: string;
  headAddress: string;
  version: string;
}

export default function Nodes() {
  const nodes = useLive<NodeView[]>("nodes", []);
  const { can } = useCan();
  const { toast, fail, confirm } = useFeedback();
  const [adding, setAdding] = useState(false);
  const [name, setName] = useState("");
  const [join, setJoin] = useState<JoinInfo | null>(null);
  const [headAddress, setHeadAddress] = useState("");
  const [allowInsecure, setAllowInsecure] = useState(false);
  const [guide, setGuide] = useState<"add" | "remove" | null>(null);

  const showJoin = (info: JoinInfo) => {
    setJoin(info);
    setHeadAddress(info.headAddress);
    setAllowInsecure(false);
  };
  const shellQuote = (value: string) => "'" + value.replace(/'/g, "'\\''") + "'";
  const workerCommand = (mode: "--test" | "--install") => {
    if (!join) return "";
    const url = `https://raw.githubusercontent.com/JadnK/NexoNet/v${join.version}/packaging/worker-install.sh`;
    return `tmp=$(mktemp) && curl -fsSL ${shellQuote(url)} -o "$tmp" && bash "$tmp" ${mode} --head ${shellQuote(headAddress.trim())} --name ${shellQuote(join.name)} --version ${shellQuote(join.version)}${allowInsecure ? " --allow-insecure-cluster" : ""}; status=$?; rm -f "$tmp"; (exit "$status")`;
  };

  const add = async () => {
    try {
      showJoin(await api.post<JoinInfo>("/api/nodes", { name }));
      setAdding(false);
    } catch (e) {
      fail(e);
    }
  };

  const rotate = async (node: NodeView) => {
    if (!(await confirm({ title: `Secret von ${node.name} erneuern?`, text: "Die Node wird getrennt und muss mit dem neuen Secret neu gestartet werden.", confirm: "Erneuern" }))) return;
    try {
      showJoin(await api.post<JoinInfo>(`/api/nodes/${enc(node.name)}/rotate`));
    } catch (e) {
      fail(e);
    }
  };

  const remove = async (node: NodeView) => {
    if (!(await confirm({ title: `${node.name} entfernen?`, text: "Die Node wird nur aus dem Panel entfernt, nicht automatisch deinstalliert. Laufende Services dort werden danach nicht mehr verwaltet. Nutze anschließend die Deinstallationsanleitung.", confirm: "Entfernen", danger: true }))) return;
    try {
      await api.del(`/api/nodes/${enc(node.name)}`);
      toast(`${node.name} entfernt`);
      setGuide("remove");
    } catch (e) {
      fail(e);
    }
  };

  const update = async (node: NodeView) => {
    if (!(await confirm({ title: `${node.name} aktualisieren?`, text: "Die Node lädt die Version der Head-Node und startet neu. Laufende Services auf diesem Worker werden dabei gestoppt; dynamische, nicht persistent gespeicherte Daten gehen verloren.", confirm: "Update starten" }))) return;
    try {
      await api.post(`/api/nodes/${enc(node.name)}/update`, {});
      toast(`Update für ${node.name} angefordert. Fortschritt im Worker-Log prüfen.`);
    } catch (e) {
      fail(e);
    }
  };
  const newer = (a?: string, b?: string) => {
    if (!a?.match(/^\d+\.\d+\.\d+$/) || !b?.match(/^\d+\.\d+\.\d+$/)) return false;
    const av = a.split(".").map(Number), bv = b.split(".").map(Number);
    for (let i = 0; i < 3; i++) {
      if (av[i] !== bv[i]) return av[i] > bv[i];
    }
    return false;
  };
  const headVersion = nodes.find((node) => node.local)?.stats.version;

  return (
    <>
      <PageHeader
        title="Nodes"
        sub="Maschinen, auf denen Services laufen. Die Head-Node mit dem Panel zählt mit, weitere Worker verbinden sich über den Cluster-Port."
        actions={
          can("nodes.manage") && (
            <>
            <button className="btn ghost" onClick={() => setGuide("add")}>Anleitung</button>
            <button className="btn ghost" onClick={() => setGuide("remove")}>Deinstallation</button>
            <button className="btn primary" onClick={() => { setName(""); setAdding(true); }}>
              Node hinzufügen
            </button>
            </>
          )
        }
      />
      <div className="table-wrap">
        <table className="table">
          <thead>
            <tr>
              <th>Node</th>
              <th>Adresse</th>
              <th style={{ width: "16%" }}>CPU</th>
              <th style={{ width: "18%" }}>Arbeitsspeicher</th>
              <th className="right">Services</th>
              <th>Java</th>
              <th>NexoNet</th>
              <th>System</th>
              <th />
            </tr>
          </thead>
          <tbody>
            {nodes.map((node) => (
              <tr key={node.name}>
                <td>
                  <span className="state">
                    <Lamp color={node.connected ? "green" : "red"} />
                    <span className="name">{node.name}</span>
                  </span>
                  <div className="faint small">
                    {node.local ? "Head-Node" : node.connected ? `seit ${duration(node.stats.uptimeMs)}` : `zuletzt ${relTime(node.lastSeenAt)}`}
                  </div>
                </td>
                <td className="mono small">{node.stats.address ?? "–"}</td>
                <td>
                  {node.connected && (
                    <>
                      <div className="small muted">
                        {Math.round(node.stats.cpuLoad * 100)} % · {node.stats.cores} Kerne
                      </div>
                      <Bar value={node.stats.cpuLoad} max={1} />
                    </>
                  )}
                </td>
                <td>
                  {node.connected && (
                    <>
                      <div className="small muted">
                        {mb(node.stats.reservedMb)} von {mb(node.stats.maxMemoryMb)} vergeben · {bytes(node.stats.memoryAvailable)} frei
                      </div>
                      <Bar value={node.stats.reservedMb} max={node.stats.maxMemoryMb} />
                    </>
                  )}
                </td>
                <td className="right">
                  {node.stats.services}
                  <span className="faint"> / {node.stats.maxServices}</span>
                </td>
                <td className="small">{node.stats.javaVersions.join(", ") || "–"}</td>
                <td className="small">{node.connected ? node.stats.version || "Wird geladen …" : "Offline"}</td>
                <td className="small muted">{node.stats.os ?? "–"}</td>
                <td className="actions">
                  {can("nodes.manage") && !node.local && (
                    <>
                      {node.connected && newer(headVersion, node.stats.version) && (
                        <button className="btn ghost small" onClick={() => update(node)}>
                          Auf {headVersion} aktualisieren
                        </button>
                      )}
                      <button className="btn ghost small" onClick={() => rotate(node)}>
                        Neues Secret
                      </button>
                      <button className="btn ghost small" onClick={() => remove(node)}>
                        Entfernen
                      </button>
                    </>
                  )}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>

      {adding && (
        <Modal
          title="Node hinzufügen"
          onClose={() => setAdding(false)}
          footer={
            <>
              <button className="btn ghost" onClick={() => setAdding(false)}>
                Abbrechen
              </button>
              <button className="btn primary" onClick={add}>
                Anlegen
              </button>
            </>
          }
        >
          <Notice>Für Head und Worker an verschiedenen Standorten zuerst ein privates Netzwerk (z. B. Tailscale) einrichten. Die Anleitung findest du unter „Anleitung“ auf dieser Seite.</Notice>
          <Field label="Name der neuen Node" hint="z. B. node-2 oder game-01">
            <input value={name} onChange={(e) => setName(e.target.value)} onKeyDown={(e) => e.key === "Enter" && add()} />
          </Field>
          <p className="muted small">
            Danach bekommst du Befehle zum Testen und Installieren. Die Node verbindet sich mit einem eigenen Schlüssel.
          </p>
        </Modal>
      )}

      {guide && (
        <Modal title={guide === "add" ? "Nodes über Tailscale verbinden" : "Worker deinstallieren"} onClose={() => setGuide(null)} wide footer={<button className="btn primary" onClick={() => setGuide(null)}>Schließen</button>}>
          {guide === "add" ? (
            <>
              <p>Auf Head und Worker Tailscale installieren, anmelden und die jeweilige private IP anzeigen:</p>
              <CopyField value={"curl -fsSL https://tailscale.com/install.sh | sh\nsudo tailscale up\ntailscale ip -4"} />
              <p>In <code>/opt/nexonet/config.json</code> auf jeder Maschine <code>network.internalHost</code> auf deren eigene Tailscale-IP setzen. Änderungen erfordern einen Neustart und stoppen laufende Services.</p>
              <p>Beim Hinzufügen als Cluster-Adresse <code>ws://HEAD-TAILSCALE-IP:2560</code> verwenden und im Verbindungsdialog WS ausdrücklich für das geschützte VPN erlauben. Beim Installer die Tailscale-IP des Workers eingeben. Den Cluster-Port und die verwendeten Backend-Ports nur zwischen den Nodes freigeben, nicht öffentlich.</p>
            </>
          ) : (
            <>
              <Notice>Das Entfernen im Panel deinstalliert den Worker nicht automatisch. Stoppen beendet seine Services; nicht persistente Daten dynamischer Services können dabei gelöscht werden.</Notice>
              <p>Auf dem Worker ausführen. Die Konfiguration und Serverdaten bleiben erhalten, soweit sie beim Stoppen nicht als dynamische Daten entfernt werden:</p>
              <CopyField value={"sudo python3 -c 'import json,sys; c=json.load(open(\"/opt/nexonet/config.json\")); sys.exit(0 if c.get(\"role\") == \"WORKER\" else \"Abbruch: Keine Worker-Node\")' && \\\nsudo systemctl disable --now nexonet && \\\nsudo rm -f /etc/systemd/system/nexonet.service && \\\nsudo systemctl daemon-reload && \\\nsudo rm -f /opt/nexonet/NexoNet.jar"} />
              <p>Danach die Node im Panel entfernen. Diese Befehle gelten für die Standardinstallation unter <code>/opt/nexonet</code>.</p>
            </>
          )}
        </Modal>
      )}

      {join && (
        <Modal title={`Node ${join.name} verbinden`} onClose={() => setJoin(null)} wide footer={<button className="btn primary" onClick={() => setJoin(null)}>Fertig</button>}>
          <Notice>Das Secret wird nur jetzt angezeigt. Wer es kennt, kann sich als diese Node ausgeben.</Notice>
          <ol style={{ margin: 0, paddingLeft: 20, display: "flex", flexDirection: "column", gap: 10 }}>
            <li>
              <Field label="Direkte Cluster-Adresse der Head-Node" hint="Private IP oder DNS-only-Domain mit Cluster-Port; keine Cloudflare-Proxy-Domain.">
                <input value={headAddress} onChange={(e) => setHeadAddress(e.target.value)} />
              </Field>
              <label><input type="checkbox" checked={allowInsecure} onChange={(e) => setAllowInsecure(e.target.checked)} /> Unverschlüsseltes WS ausdrücklich erlauben (nur über geschütztes VPN)</label>
              <p className="muted small">WSS benötigt einen TLS-Reverse-Proxy mit gültigem Zertifikat vor dem Cluster-Port. WS ohne geschütztes VPN kann den Worker gefährden.</p>
              <div>Secret (nur einmal angezeigt; beim Befehl verdeckt eingeben):</div>
              <CopyField value={join.secret} />
            </li>
            <li>
              Verbindung und Anmeldung testen (Linux, curl und Java 21+ erforderlich):
              <CopyField value={workerCommand("--test")} />
            </li>
            <li>
              Auf einem neuen Linux-Server installieren und systemd-Dienst starten (sudo und Python 3 erforderlich):
              <CopyField value={workerCommand("--install")} />
            </li>
          </ol>
          <p className="muted small">Die Installation fragt nach der privaten IP des Workers. Eine vorhandene NexoNet-Installation wird nicht überschrieben; bei Secret-Wechsel die bestehende Konfiguration manuell aktualisieren.</p>
          <p className="muted small">Die Befehle benötigen die veröffentlichte NexoNet-Version {join.version} auf GitHub.</p>
          <p className="muted small">Die angezeigte Adresse ist nur ein Vorschlag. Öffne den Cluster-Port ausschließlich für deine Nodes, vorzugsweise über ein privates Netz oder VPN.</p>
        </Modal>
      )}
    </>
  );
}
