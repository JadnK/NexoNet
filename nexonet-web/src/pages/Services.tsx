import { useMemo, useState } from "react";
import { useNavigate } from "react-router-dom";
import { api, enc, type Service, type Task } from "../api";
import { useCan } from "../auth";
import { useLive } from "../live";
import { bytes, cpuPercent, since } from "../format";
import { Empty, Modal, Field, PageHeader, StateLabel, useFeedback, useLoad } from "../ui";
import { CategoryTabs, useCategory } from "../components/Categories";

export default function Services() {
  const services = useLive<Service[]>("services", []);
  const tasks = useLoad(() => api.get<Task[]>("/api/tasks"));
  const { can } = useCan();
  const navigate = useNavigate();
  const { toast, fail } = useFeedback();
  const [filter, setFilter] = useState("");
  const [task, setTask] = useState("");
  const [starting, setStarting] = useState(false);
  const [startTask, setStartTask] = useState("");
  const [count, setCount] = useState(1);
  const category = useCategory(tasks.data);
  const shownTasks = (tasks.data ?? []).filter((t) => category.matches(t.name));

  const visible = useMemo(
    () =>
      services.filter(
        (s) =>
          category.matches(s.task) &&
          (!task || s.task === task) &&
          (!filter || `${s.name} ${s.node} ${s.task}`.toLowerCase().includes(filter.toLowerCase())),
      ),
    [services, filter, task, category],
  );

  const startable = shownTasks.filter((t) => can("services.power", t.name));

  const act = async (service: Service, action: "stop" | "restart" | "kill") => {
    try {
      await api.post(`/api/services/${enc(service.name)}/${action}`);
      toast(`${service.name}: ${action === "stop" ? "wird gestoppt" : action === "restart" ? "startet neu" : "beendet"}`);
    } catch (e) {
      fail(e);
    }
  };

  const start = async () => {
    try {
      const result = await api.post<{ started: string[] }>("/api/services", { task: startTask, count });
      toast(`Gestartet: ${result.started.join(", ")}`);
      setStarting(false);
    } catch (e) {
      fail(e);
    }
  };

  return (
    <>
      <PageHeader
        title="Services"
        sub="Alle laufenden Server und Proxies im Netzwerk. Der Auto-Scaler hält jeden Task auf seiner Mindestanzahl."
        actions={
          startable.length > 0 && (
            <button
              className="btn primary"
              onClick={() => {
                setStartTask(startable[0].name);
                setCount(1);
                setStarting(true);
              }}
            >
              Service starten
            </button>
          )
        }
      />
      <CategoryTabs category={category} />
      <div className="row" style={{ marginBottom: 12 }}>
        <input placeholder="Suchen nach Name, Node, Task" value={filter} onChange={(e) => setFilter(e.target.value)} style={{ maxWidth: 320 }} />
        <select value={task} onChange={(e) => setTask(e.target.value)} style={{ maxWidth: 220 }}>
          <option value="">Alle Tasks</option>
          {shownTasks.map((t) => (
            <option key={t.name} value={t.name}>
              {t.name}
            </option>
          ))}
        </select>
      </div>
      <div className="table-wrap">
        <table className="table" data-mh="3 4 6 7 8 9">
          <thead>
            <tr>
              <th>Service</th>
              <th>Zustand</th>
              <th>Node</th>
              <th>Adresse</th>
              <th className="right">Spieler</th>
              <th className="right">TPS</th>
              <th className="right">RAM</th>
              <th className="right">CPU</th>
              <th>Läuft seit</th>
              <th />
            </tr>
          </thead>
          <tbody>
            {visible.map((s) => (
              <tr key={s.name} className="clickable" onClick={() => navigate(`/services/${enc(s.name)}`)}>
                <td>
                  <div className="name">{s.name}</div>
                  <div className="faint small">
                    {s.environment.toLowerCase()} {s.version}
                    {s.staticService ? " · statisch" : ""}
                  </div>
                </td>
                <td>
                  <StateLabel state={s.state} />
                  {s.message && s.state !== "RUNNING" && <div className="faint small">{s.message}</div>}
                  {s.properties && Object.keys(s.properties).length > 0 && (
                    <div className="faint small mono">
                      {Object.entries(s.properties)
                        .slice(0, 3)
                        .map(([k, v]) => `${k}=${v}`)
                        .join(" · ")}
                    </div>
                  )}
                  {s.bridgeOutdated && s.state === "RUNNING" && (
                    <div className="small" style={{ color: "var(--yellow)" }} title="Die NexoNet-Bridge auf diesem Server stammt von einer älteren Version. Neue Funktionen wie Proxy-Befehle greifen erst nach einem Neustart.">
                      Bridge veraltet – neu starten
                    </div>
                  )}
                </td>
                <td>{s.node}</td>
                <td className="mono small">{s.port ? `${s.host ?? ""}:${s.port}` : "–"}</td>
                <td className="right">
                  {s.onlinePlayers}/{s.maxPlayers}
                </td>
                <td className="right">{s.tps != null ? s.tps.toFixed(1) : "–"}</td>
                <td className="right nowrap">{s.rss ? bytes(s.rss) : "–"}</td>
                <td className="right">{s.state === "RUNNING" ? cpuPercent(s.cpu) : "–"}</td>
                <td className="nowrap muted">{s.startedAt ? since(s.startedAt) : "–"}</td>
                <td className="actions" onClick={(e) => e.stopPropagation()}>
                  {can("services.power", s.task) && (
                    <>
                      <button className="btn ghost small" onClick={() => act(s, "restart")} disabled={s.state !== "RUNNING"}>
                        Neustart
                      </button>
                      <button className="btn ghost small" onClick={() => act(s, "stop")}>
                        Stopp
                      </button>
                    </>
                  )}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
        {visible.length === 0 && (
          <Empty title={services.length ? "Kein Service passt zum Filter" : "Noch keine Services"}>
            {services.length ? undefined : "Lege einen Task an – der Auto-Scaler startet die Services dann von selbst."}
          </Empty>
        )}
      </div>

      {starting && (
        <Modal
          title="Service starten"
          onClose={() => setStarting(false)}
          footer={
            <>
              <button className="btn ghost" onClick={() => setStarting(false)}>
                Abbrechen
              </button>
              <button className="btn primary" onClick={start}>
                Starten
              </button>
            </>
          }
        >
          <Field label="Task">
            <select value={startTask} onChange={(e) => setStartTask(e.target.value)}>
              {startable.map((t) => (
                <option key={t.name} value={t.name}>
                  {t.name} ({t.environment.toLowerCase()} {t.version})
                </option>
              ))}
            </select>
          </Field>
          <Field label="Anzahl" hint="Zusätzlich zu den bereits laufenden. Die Höchstanzahl des Tasks gilt weiter.">
            <input type="number" min={1} max={20} value={count} onChange={(e) => setCount(Number(e.target.value))} />
          </Field>
        </Modal>
      )}
    </>
  );
}
