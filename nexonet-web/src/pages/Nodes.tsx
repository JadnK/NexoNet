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

  const showJoin = (info: JoinInfo) => {
    setJoin(info);
    setHeadAddress(info.headAddress);
  };
  const shellQuote = (value: string) => "'" + value.replace(/'/g, "'\\''") + "'";
  const workerCommand = (mode: "--test" | "--install") => {
    if (!join) return "";
    const url = `https://raw.githubusercontent.com/JadnK/NexoNet/v${join.version}/packaging/worker-install.sh`;
    return `tmp=$(mktemp) && curl -fsSL ${shellQuote(url)} -o "$tmp" && bash "$tmp" ${mode} --head ${shellQuote(headAddress.trim())} --name ${shellQuote(join.name)} --version ${shellQuote(join.version)}; status=$?; rm -f "$tmp"; (exit "$status")`;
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
    if (!(await confirm({ title: `${node.name} entfernen?`, text: "Die Node kann sich danach nicht mehr verbinden. Laufende Services dort werden nicht mehr verwaltet.", confirm: "Entfernen", danger: true }))) return;
    try {
      await api.del(`/api/nodes/${enc(node.name)}`);
      toast(`${node.name} entfernt`);
    } catch (e) {
      fail(e);
    }
  };

  return (
    <>
      <PageHeader
        title="Nodes"
        sub="Maschinen, auf denen Services laufen. Die Head-Node mit dem Panel zählt mit, weitere Worker verbinden sich über den Cluster-Port."
        actions={
          can("nodes.manage") && (
            <button className="btn primary" onClick={() => { setName(""); setAdding(true); }}>
              Node hinzufügen
            </button>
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
                <td className="small muted">{node.stats.os ?? "–"}</td>
                <td className="actions">
                  {can("nodes.manage") && !node.local && (
                    <>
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
          <Field label="Name der neuen Node" hint="z. B. node-2 oder game-01">
            <input value={name} onChange={(e) => setName(e.target.value)} onKeyDown={(e) => e.key === "Enter" && add()} />
          </Field>
          <p className="muted small">
            Danach bekommst du Befehle zum Testen und Installieren. Die Node verbindet sich mit einem eigenen Schlüssel.
          </p>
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
