import { lazy, Suspense, useEffect, useRef, useState } from "react";
import { Link, useNavigate, useParams } from "react-router-dom";
import { api, enc, type Service } from "../api";
import { useCan } from "../auth";
import { useLive } from "../live";
import { bytes, cpuPercent, dateTime, since } from "../format";
import FileManager from "../components/FileManager";
import PluginList from "../components/PluginList";
import { Empty, PageHeader, Sparkline, StateLabel, Tabs, useFeedback } from "../ui";

const Terminal = lazy(() => import("../components/Terminal"));

type Tab = "console" | "files" | "plugins" | "players" | "info";

function platform(environment: string) {
  if (environment === "VELOCITY") return "velocity";
  if (environment === "BUNGEECORD") return "bungeecord";
  if (environment === "FABRIC") return "fabric";
  return "paper";
}

export default function ServiceDetail() {
  const { name = "" } = useParams();
  const services = useLive<Service[]>("services", []);
  const [initial, setInitial] = useState<Service | null>(null);
  const [missing, setMissing] = useState(false);
  const { can } = useCan();
  const { toast, fail, confirm } = useFeedback();
  const navigate = useNavigate();
  const [tab, setTab] = useState<Tab>("console");
  const history = useRef<{ cpu: number[]; rss: number[]; players: number[] }>({ cpu: [], rss: [], players: [] });

  useEffect(() => {
    api.get<Service>(`/api/services/${enc(name)}`).then(setInitial).catch(() => setMissing(true));
    history.current = { cpu: [], rss: [], players: [] };
  }, [name]);

  const live = services.find((s) => s.name === name);

  // A stopped static server has no console – open its files instead.
  useEffect(() => {
    if (live?.staticService && live.state === "STOPPED" && tab === "console") setTab("files");
  }, [live?.state, live?.staticService, tab]);
  const service = live ?? (services.length === 0 ? initial : null);

  useEffect(() => {
    if (!live || live.state !== "RUNNING") return;
    const h = history.current;
    h.cpu = [...h.cpu, live.cpu].slice(-90);
    h.rss = [...h.rss, live.rss].slice(-90);
    h.players = [...h.players, live.onlinePlayers].slice(-90);
  }, [live]);

  if (!service) {
    return (
      <>
        <PageHeader title={name} crumb={<Link to="/services">Services</Link>} />
        <div className="panel">
          <Empty title={missing || services.length ? "Dieser Service läuft nicht mehr" : "Lade …"}>
            {missing || services.length
              ? "Dynamische Services werden beim Stoppen gelöscht. Der Auto-Scaler startet bei Bedarf einen neuen."
              : undefined}
          </Empty>
        </div>
      </>
    );
  }

  const act = async (action: "stop" | "restart" | "kill") => {
    if (action === "kill") {
      const ok = await confirm({
        title: `${service.name} hart beenden?`,
        text: "Der Prozess wird sofort beendet, ohne Welten zu speichern. Nur nutzen, wenn ein normaler Stopp hängt.",
        confirm: "Hart beenden",
        danger: true,
      });
      if (!ok) return;
    }
    try {
      await api.post(`/api/services/${enc(service.name)}/${action}`);
      toast(`${service.name}: ${action === "stop" ? "wird gestoppt" : action === "restart" ? "startet neu" : "beendet"}`);
      if (action !== "restart" && !service.staticService) navigate("/services");
      if (action === "stop" && service.staticService) {
        toast(`${service.name} wird gestoppt – danach kannst du Dateien ändern und ihn wieder starten`);
      }
    } catch (e) {
      fail(e);
    }
  };

  const stopped = service.staticService && service.state === "STOPPED";

  const start = async () => {
    try {
      await api.post(`/api/services/${enc(service.name)}/start`);
      toast(`${service.name} startet`);
      setTab("console");
    } catch (e) {
      fail(e);
    }
  };

  const deleteData = async () => {
    const ok = await confirm({
      title: `Alle Dateien von ${service.name} löschen?`,
      text: "Welten, Configs, Plugins und Spielerdaten dieses Servers werden endgültig gelöscht. Beim nächsten Start beginnt er neu.",
      confirm: "Endgültig löschen",
      danger: true,
    });
    if (!ok) return;
    try {
      await api.del(`/api/tasks/${enc(service.task)}/static/${enc(service.name)}`);
      toast(`Dateien von ${service.name} gelöscht`);
      navigate("/services");
    } catch (e) {
      fail(e);
    }
  };

  const proxy = service.environment === "VELOCITY" || service.environment === "BUNGEECORD";
  const canFiles = can("services.files", service.task) || can("services.plugins", service.task);

  return (
    <>
      <PageHeader
        crumb={
          <>
            <Link to="/services">Services</Link> · <Link to={`/tasks/${enc(service.task)}`}>{service.task}</Link>
          </>
        }
        title={service.name}
        sub={
          <span className="row" style={{ gap: 16 }}>
            <StateLabel state={service.state} />
            <span>
              {service.environment.toLowerCase()} {service.version}
              {service.build && service.build !== "latest" ? ` #${service.build}` : ""}
            </span>
            <span className="mono small">
              {service.node} · {service.host}:{service.port}
            </span>
            {service.startedAt > 0 && <span>seit {since(service.startedAt)}</span>}
            {!service.bridgeConnected && !service.noBridge && service.state === "RUNNING" && <span className="tag">Bridge nicht verbunden</span>}
          </span>
        }
        actions={
          stopped ? (
            <>
              {can("tasks.manage") && (
                <button className="btn ghost danger" onClick={deleteData}>
                  Dateien löschen
                </button>
              )}
              {can("services.power", service.task) && (
                <button className="btn primary" onClick={start}>
                  Starten
                </button>
              )}
            </>
          ) : (
            can("services.power", service.task) && (
            <>
              <button className="btn" onClick={() => act("restart")}>
                Neu starten
              </button>
              <button className="btn" onClick={() => act("stop")}>
                Stoppen
              </button>
              <button className="btn danger" onClick={() => act("kill")}>
                Hart beenden
              </button>
            </>
            )
          )
        }
      />
      {service.properties && Object.keys(service.properties).length > 0 && (
        <p className="tags" title="Von Plugins über die NexoNet-API gesetzt">
          {Object.entries(service.properties).map(([key, value]) => (
            <span className="tag mono" key={key}>
              {key}={value}
            </span>
          ))}
        </p>
      )}
      {stopped ? (
        <p className="muted">
          {service.name} ist gestoppt{service.held ? " und startet erst, wenn du auf „Starten“ klickst" : ""}. Dateien und
          Plugins kannst du jetzt gefahrlos ändern, z. B. eine Welt austauschen.
        </p>
      ) : (
        service.message && service.state !== "RUNNING" && service.state !== "STARTING" && <p className="muted">{service.message}</p>
      )}

      <Tabs<Tab>
        value={tab}
        onChange={setTab}
        tabs={[
          { id: "console", label: "Konsole", hidden: !can("services.console", service.task) || stopped },
          { id: "files", label: "Dateien", hidden: !canFiles },
          { id: "plugins", label: "Plugins", hidden: !canFiles || service.environment === "CUSTOM" },
          { id: "players", label: `Spieler (${service.onlinePlayers})` },
          { id: "info", label: "Leistung" },
        ]}
      />

      {tab === "console" && can("services.console", service.task) && (
        <Suspense fallback={<div className="console console-screen" />}>
          <Terminal service={service.name} canCommand={can("services.command", service.task)} />
        </Suspense>
      )}
      {tab === "files" && canFiles && (
        <>
          {!service.staticService && (
            <p className="muted small">
              Dieser Service ist dynamisch: Änderungen gehen beim Stoppen verloren. Dauerhafte Änderungen gehören ins
              Template – oder du trägst den Pfad am Task unter „Dauerhafte Dateien und Ordner“ ein.
            </p>
          )}
          <FileManager
            base={`/api/services/${enc(service.name)}`}
            label={service.name}
            source={{ kind: "service", name: service.name, task: service.task }}
            canWrite={can("services.files", service.task)}
            canPlugins={can("services.plugins", service.task)}
          />
        </>
      )}
      {tab === "plugins" && canFiles && (
        <PluginList
          base={`/api/services/${enc(service.name)}`}
          canManage={can("services.plugins", service.task)}
          target={{ type: "service", name: service.name, platform: platform(service.environment) }}
          note={service.staticService ? undefined : "Plugins hier gelten nur bis zum nächsten Stopp – dauerhaft über das Template."}
        />
      )}
      {tab === "players" && (
        <PlayerTable service={service} proxy={proxy} canManage={can("services.players", service.task)} />
      )}
      {tab === "info" && (
        <div className="grid-3">
          <div className="panel">
            <div className="panel-body">
              <div className="muted small">CPU (Anteil am ganzen Rechner)</div>
              <h2>{service.state === "RUNNING" ? cpuPercent(service.cpu) : "–"}</h2>
              <Sparkline values={history.current.cpu} max={1} />
            </div>
          </div>
          <div className="panel">
            <div className="panel-body">
              <div className="muted small">Arbeitsspeicher</div>
              {service.heapMax > 0 ? (
                <>
                  <h2>
                    {bytes(service.heapUsed)} <span className="faint small">von {bytes(service.heapMax)} Heap</span>
                  </h2>
                  <div className="faint small">Prozess insgesamt {bytes(service.rss)} – Java braucht über den Heap hinaus Speicher</div>
                </>
              ) : (
                <h2>
                  {bytes(service.rss)} <span className="faint small">Prozess · {service.memoryMb} MB Heap eingestellt</span>
                </h2>
              )}
              <Sparkline values={history.current.rss} />
            </div>
          </div>
          <div className="panel">
            <div className="panel-body">
              <div className="muted small">{proxy ? "Spieler" : "TPS / MSPT"}</div>
              <h2>
                {proxy
                  ? service.onlinePlayers
                  : service.tps != null
                    ? `${service.tps.toFixed(1)} / ${service.mspt?.toFixed(1) ?? "–"} ms`
                    : "–"}
              </h2>
              <Sparkline values={history.current.players} />
            </div>
          </div>
          <div className="panel" style={{ gridColumn: "1 / -1" }}>
            <div className="panel-body">
              <table className="table">
                <tbody>
                  <tr><td className="muted">Heap (Java)</td><td>{bytes(service.heapUsed)} von {bytes(service.heapMax)}</td></tr>
                  <tr><td className="muted">Prozess-ID</td><td className="mono">{service.pid || "–"}</td></tr>
                  <tr><td className="muted">Erstellt</td><td>{dateTime(service.createdAt)}</td></tr>
                  <tr><td className="muted">Art</td><td>{service.staticService ? "Statisch (Dateien bleiben erhalten)" : "Dynamisch (frisch aus Templates)"}</td></tr>
                  <tr><td className="muted">Bridge</td><td>{service.bridgeConnected ? "Verbunden" : service.noBridge ? "Keine – nicht im Netzwerk" : "Nicht verbunden"}</td></tr>
                </tbody>
              </table>
            </div>
          </div>
        </div>
      )}
    </>
  );
}

function PlayerTable({ service, proxy, canManage }: { service: Service; proxy: boolean; canManage: boolean }) {
  const services = useLive<Service[]>("services", []);
  const { toast, fail } = useFeedback();
  const targets = services.filter((s) => s.environment !== "VELOCITY" && s.environment !== "BUNGEECORD" && s.state === "RUNNING");

  if (service.players.length === 0) {
    return (
      <div className="panel">
        <Empty title="Niemand online" />
      </div>
    );
  }
  return (
    <div className="table-wrap">
      <table className="table">
        <thead>
          <tr>
            <th>Spieler</th>
            {proxy && <th>Server</th>}
            <th>UUID</th>
            {proxy && canManage && <th />}
          </tr>
        </thead>
        <tbody>
          {service.players.map((player) => (
            <tr key={player.uuid}>
              <td className="name">{player.name}</td>
              {proxy && <td>{player.server ?? "–"}</td>}
              <td className="mono small faint">{player.uuid}</td>
              {proxy && canManage && (
                <td className="actions">
                  <select
                    defaultValue=""
                    style={{ width: 170, display: "inline-block", minHeight: 28, padding: "2px 8px" }}
                    onChange={async (e) => {
                      const target = e.target.value;
                      e.target.value = "";
                      if (!target) return;
                      try {
                        await api.post(`/api/players/${player.uuid}/send`, { target });
                        toast(`${player.name} → ${target}`);
                      } catch (err) {
                        fail(err);
                      }
                    }}
                  >
                    <option value="">Verschieben nach …</option>
                    {targets.map((t) => (
                      <option key={t.name} value={t.name}>
                        {t.name}
                      </option>
                    ))}
                  </select>{" "}
                  <button
                    className="btn ghost small"
                    onClick={async () => {
                      try {
                        await api.post(`/api/players/${player.uuid}/kick`, { reason: "Vom Server geworfen" });
                        toast(`${player.name} gekickt`);
                      } catch (err) {
                        fail(err);
                      }
                    }}
                  >
                    Kicken
                  </button>
                </td>
              )}
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}
