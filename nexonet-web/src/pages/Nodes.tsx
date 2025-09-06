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
  command: string;
}

export default function Nodes() {
  const nodes = useLive<NodeView[]>("nodes", []);
  const { can } = useCan();
  const { toast, fail, confirm } = useFeedback();
  const [adding, setAdding] = useState(false);
  const [name, setName] = useState("");
  const [join, setJoin] = useState<JoinInfo | null>(null);

  const add = async () => {
    try {
      setJoin(await api.post<JoinInfo>("/api/nodes", { name }));
      setAdding(false);
    } catch (e) {
      fail(e);
    }
  };

  const rotate = async (node: NodeView) => {
    if (!(await confirm({ title: `Secret von ${node.name} erneuern?`, text: "Die Node wird getrennt und muss mit dem neuen Secret neu gestartet werden.", confirm: "Erneuern" }))) return;
    try {
      setJoin(await api.post<JoinInfo>(`/api/nodes/${enc(node.name)}/rotate`));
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
            Danach bekommst du einen Befehl, den du auf dem neuen Server ausführst. Er verbindet sich mit einem eigenen,
            geheimen Schlüssel.
          </p>
        </Modal>
      )}

      {join && (
        <Modal title={`Node ${join.name} verbinden`} onClose={() => setJoin(null)} wide footer={<button className="btn primary" onClick={() => setJoin(null)}>Fertig</button>}>
          <Notice>Das Secret wird nur jetzt angezeigt. Wer es kennt, kann sich als diese Node ausgeben.</Notice>
          <ol style={{ margin: 0, paddingLeft: 20, display: "flex", flexDirection: "column", gap: 10 }}>
            <li>Kopiere <code>NexoNet.jar</code> auf den neuen Server (Java 21 oder neuer).</li>
            <li>
              Starte dort einmal mit diesem Befehl – danach reicht <code>java -jar NexoNet.jar</code>:
              <div style={{ marginTop: 6 }}>
                <CopyField value={join.command} />
              </div>
            </li>
            <li>
              Öffne den Cluster-Port der Head-Node (<code>{join.headAddress.replace("ws://", "")}</code>) nur für diese
              Node – am besten über ein privates Netz oder VPN.
            </li>
            <li>
              Setze auf der neuen Node in <code>config.json</code> <code>network.internalHost</code> auf ihre private
              IP, damit Proxies ihre Server erreichen.
            </li>
          </ol>
        </Modal>
      )}
    </>
  );
}
